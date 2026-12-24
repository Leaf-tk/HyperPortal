// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;

import com.github.leaf.hyperportal.util.PortalLog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * ScreenRecognition-only Live Photo MP4 locator. Runs exclusively on the
 * ScreenRec DELIVER_EXECUTOR background thread, never on the main thread and
 * never touches the single-finger drag pipeline.
 *
 * <p>Budgets: BFS depth &le; 5, visited nodes &le; 400, reflection walk &le; 150ms.
 * Local cache files are verified by ISO-BMFF {@code ftyp} magic before reading;
 * remote http(s) URLs are downloaded with a 15MB cap, 3s wall-clock timeout and
 * {@code ftyp} magic check. Callers must gracefully fall back to the static
 * cover image when this returns {@code null}.
 */
final class ScreenRecLivePhoto {
    private static final String TAG = "DragSharePoC";

    private static final int MAX_DEPTH = 5;
    private static final int MAX_NODES = 400;
    private static final long WALK_BUDGET_MS = 150L;
    private static final long MAX_VIDEO_BYTES = 15L * 1024L * 1024L;
    private static final long MIN_VIDEO_BYTES = 64L * 1024L;
    private static final int MAX_LOCAL_FILE_PROBES = 40;
    private static final int MAX_URL_CANDIDATES = 12;
    private static final int MAX_URL_DOWNLOADS = 3;
    private static final long PER_DOWNLOAD_TIMEOUT_MS = 3000L;

    private static final String[] IMAGE_EXTENSIONS = {
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".avif"
    };

    static final class Mp4Source {
        final File file;
        final byte[] bytes;
        final String desc;

        Mp4Source(File file, byte[] bytes, String desc) {
            this.file = file;
            this.bytes = bytes;
            this.desc = desc;
        }
    }

    private static final class WalkItem {
        final Object obj;
        final int depth;
        final String hint;

        WalkItem(Object obj, int depth, String hint) {
            this.obj = obj;
            this.depth = depth;
            this.hint = hint;
        }
    }

    private static final class UrlCandidate {
        final String url;
        final int score;
        final String hint;

        UrlCandidate(String url, int score, String hint) {
            this.url = url;
            this.score = score;
            this.hint = hint;
        }
    }

    private static final class ClassPlan {
        final Field[] fields;
        final Method[] getters;

        ClassPlan(Field[] fields, Method[] getters) {
            this.fields = fields;
            this.getters = getters;
        }
    }

    private static final Map<Class<?>, ClassPlan> sPlanCache = new WeakHashMap<>();

    private ScreenRecLivePhoto() {
    }

    /**
     * Find a verified MP4 for a live candidate. May be slow (up to deadlineMs);
     * MUST only be called from a background worker thread.
     */
    static Mp4Source findMp4(Object ctxObj, View liveView, View coverView,
                             int livePhotoVersion, long deadlineMs) {
        long overallStart = System.currentTimeMillis();
        long walkDeadline = SystemClock.uptimeMillis() + WALK_BUDGET_MS;
        long nowWall = System.currentTimeMillis();
        if (nowWall >= deadlineMs) {
            return null;
        }
        long effectiveDeadline = Math.min(deadlineMs, nowWall + 5000L);
        long walkStartMs = SystemClock.uptimeMillis();

        List<UrlCandidate> urls = new ArrayList<>();
        List<File> localFiles = new ArrayList<>();
        List<String> localPaths = new ArrayList<>();
        int[] counters = new int[3]; // 0 = nodes, 1 = unused, 2 = ops

        ArrayDeque<WalkItem> queue = new ArrayDeque<>();
        Set<Object> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());

        // Seed priority-ordered roots: player live view, cover view, ancestor tags/fields.
        enqueue(queue, liveView, 0, "liveView");
        if (coverView != null && coverView != liveView) {
            enqueue(queue, coverView, 0, "coverView");
            if (coverView instanceof ImageView) {
                Drawable d = ((ImageView) coverView).getDrawable();
                if (d != null) enqueue(queue, d, 1, "coverDrawable");
            }
        }
        if (liveView != null) {
            enqueueTags(liveView, queue, 0);
            ViewParent p = liveView.getParent();
            for (int level = 1; p instanceof ViewGroup && level <= 3; level++) {
                ViewGroup g = (ViewGroup) p;
                enqueueTags(g, queue, 1);
                // Custom fields declared on a small wrapper container often hold the
                // feed item model / player controller (ViewHolder, VideoModel, etc.).
                if (g.getChildCount() <= 24) {
                    enqueueCustomParentFields(g, queue, 1);
                }
                if (g.getChildCount() > 24) break;
                p = g.getParent();
            }
            if (liveView instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) liveView;
                int n = Math.min(vg.getChildCount(), 8);
                for (int i = 0; i < n; i++) {
                    View child = vg.getChildAt(i);
                    if (child instanceof TextureView || child instanceof SurfaceView
                            || isPlayerLikeClass(child.getClass().getName())) {
                        enqueue(queue, child, 1, "playerChild");
                    }
                }
            }
        }

        while (!queue.isEmpty() && counters[0] < MAX_NODES) {

            if ((counters[2]++ & 7) == 0 && SystemClock.uptimeMillis() > walkDeadline) {
                break;
            }
            WalkItem item = queue.poll();
            Object node = item.obj;
            if (node == null || !seen.add(node)) {
                continue;
            }
            counters[0]++;
            if (counters[0] >= MAX_NODES) break;

            if (node instanceof File) {
                File f = (File) node;
                if ((isExplicitMp4Path(f.getName()) || localFiles.size() < MAX_LOCAL_FILE_PROBES)
                        && !localFiles.contains(f) && localFiles.size() < 48) {
                    localFiles.add(f);
                }
                continue;
            }
            if (node instanceof String) {
                handleString((String) node, item.hint, livePhotoVersion, urls, localPaths);
                continue;
            }
            if (node instanceof Uri) {
                handleString(node.toString(), item.hint, livePhotoVersion, urls, localPaths);
                continue;
            }
            if (node instanceof URL) {
                URL u = (URL) node;
                handleString(u.toString(), item.hint, livePhotoVersion, urls, localPaths);
                String path = u.getPath();
                if (path != null && path.startsWith("/")) {
                    handleLocalPath(path, item.hint, localPaths);
                }
                continue;
            }
            if (node instanceof byte[]) {
                byte[] b = (byte[]) node;
                if (b.length >= MIN_VIDEO_BYTES && b.length <= MAX_VIDEO_BYTES
                        && isMp4(b, b.length)) {
                    Mp4Source direct = new Mp4Source(null, b, "bytes");
                    logResult(direct, livePhotoVersion, walkStartMs, "bytes");
                    return direct;
                }
                continue;
            }
            if (node instanceof ByteBuffer) {
                byte[] b = extractMp4FromByteBuffer((ByteBuffer) node);
                if (b != null) {
                    Mp4Source direct = new Mp4Source(null, b, "bytebuffer");
                    logResult(direct, livePhotoVersion, walkStartMs, "bytebuffer");
                    return direct;
                }
                continue;
            }

            if (item.depth >= MAX_DEPTH) {
                continue;
            }
            if (node instanceof android.content.Context || node instanceof android.app.Activity
                    || node instanceof android.content.res.Resources
                    || node instanceof android.os.Handler || node instanceof Thread
                    || node instanceof Class || node instanceof ClassLoader) {
                continue;
            }

            // Nested Views (e.g. children reached via fields): inspect only their tags so we
            // never wander into an entire Activity / RecyclerView hierarchy.
            if (node instanceof View) {
                View v = (View) node;
                if (v != liveView && v != coverView) {
                    enqueueTags(v, queue, item.depth + 1);
                    continue;
                }
            }

            if (node instanceof Map) {
                int i = 0;
                for (Object entryObj : ((Map<?, ?>) node).entrySet()) {
                    if (i++ >= 16 || queue.size() > 600) break;
                    try {
                        Map.Entry<?, ?> e = (Map.Entry<?, ?>) entryObj;
                        Object k = e.getKey();
                        String hint = k != null ? String.valueOf(k) : item.hint;
                        Object val = e.getValue();
                        if (val != null) enqueue(queue, val, item.depth + 1, hint);
                    } catch (Throwable ignored) {
                    }
                }
                continue;
            }
            if (node instanceof Iterable) {
                int i = 0;
                for (Object val : (Iterable<?>) node) {
                    if (i++ >= 16 || queue.size() > 600) break;
                    if (val != null) enqueue(queue, val, item.depth + 1, item.hint);
                }
                continue;
            }
            if (node.getClass().isArray()) {
                int len = Math.min(Array.getLength(node), 16);
                for (int i = 0; i < len && queue.size() <= 600; i++) {
                    Object val = Array.get(node, i);
                    if (val != null) enqueue(queue, val, item.depth + 1, item.hint);
                }
                continue;
            }

            Class<?> type = node.getClass();
            String typeName = type.getName();
            if (isSkippedPackage(typeName)) {
                continue;
            }
            ClassPlan plan = getClassPlan(type);
            for (Field field : plan.fields) {
                if ((counters[2]++ & 15) == 0 && SystemClock.uptimeMillis() > walkDeadline) {
                    break;
                }
                try {
                    Object value = field.get(node);
                    if (value != null) {
                        enqueue(queue, value, item.depth + 1, field.getName());
                    }
                } catch (Throwable ignored) {
                }
            }
            if (item.depth < MAX_DEPTH) {
                for (Method m : plan.getters) {
                    if ((counters[2]++ & 15) == 0 && SystemClock.uptimeMillis() > walkDeadline) {
                        break;
                    }
                    try {
                        Object value = m.invoke(node);
                        if (value != null) {
                            enqueue(queue, value, item.depth + 1, m.getName());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        // Pass 2 (still on background thread): probe local file candidates by ftyp magic.
        int probes = 0;
        for (File f : localFiles) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                logResult(fromFile, livePhotoVersion, walkStartMs, "file");
                return fromFile;
            }
        }
        // Local paths collected as strings.
        for (String path : localPaths) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            File f = fileFromPathString(path);
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                logResult(fromFile, livePhotoVersion, walkStartMs, "path");
                return fromFile;
            }
        }

        // Pass 3: download highest-ranked http(s) MP4 candidates with strict budget.
        if (!urls.isEmpty() && ctxObj != null) {
            Collections.sort(urls, new Comparator<UrlCandidate>() {
                @Override
                public int compare(UrlCandidate a, UrlCandidate b) {
                    return Integer.compare(b.score, a.score);
                }
            });
            int tried = 0;
            for (UrlCandidate uc : urls) {
                long now = System.currentTimeMillis();
                if (tried >= MAX_URL_DOWNLOADS || now >= effectiveDeadline) break;
                tried++;
                Mp4Source dl = downloadMp4(uc.url, Math.min(effectiveDeadline, now + PER_DOWNLOAD_TIMEOUT_MS));
                if (dl != null) {
                    dl = new Mp4Source(dl.file, dl.bytes, "url score=" + uc.score);
                    logResult(dl, livePhotoVersion, walkStartMs, "url");
                    return dl;
                }
            }
        }
        PortalLog.i(TAG, "screenrec-live mp4 miss liveView="
                + (liveView != null ? liveView.getClass().getSimpleName() : "null")
                + " v=" + livePhotoVersion + " nodes=" + counters[0]
                + " urls=" + urls.size() + " localFiles=" + localFiles.size()
                + " walkMs=" + (SystemClock.uptimeMillis() - walkStartMs)
                + " totalMs=" + (System.currentTimeMillis() - overallStart));
        return null;
    }

    private static void logResult(Mp4Source s, int version, long walkStartMs, String kind) {
        long size = s.file != null ? s.file.length() : (s.bytes != null ? s.bytes.length : 0L);
        String origin = s.file != null
                ? s.file.getAbsolutePath()
                : s.desc;
        if (origin.length() > 180) {
            int q = origin.indexOf('?');
            origin = (q > 0 ? origin.substring(0, q) : origin);
            if (origin.length() > 180) origin = origin.substring(0, 180);
        }
        PortalLog.i(TAG, "screenrec-live mp4 found kind=" + kind + " v=" + version
                + " size=" + size + " src=" + origin
                + " walkMs=" + (SystemClock.uptimeMillis() - walkStartMs));
    }

    private static void enqueue(ArrayDeque<WalkItem> q, Object obj, int depth, String hint) {
        if (obj != null && q.size() < 900) {
            q.add(new WalkItem(obj, depth, hint != null ? hint : ""));
        }
    }

    private static void enqueueTags(View v, ArrayDeque<WalkItem> q, int depth) {
        try {
            Object tag = v.getTag();
            if (tag != null) enqueue(q, tag, depth, "tag");
        } catch (Throwable ignored) {
        }
        try {
            Field f = findFieldOnClass(v.getClass(), "mKeyedTags");
            if (f != null) {
                Object raw = f.get(v);
                if (raw instanceof SparseArray) {
                    SparseArray<?> tags = (SparseArray<?>) raw;
                    for (int i = 0; i < Math.min(tags.size(), 12); i++) {
                        Object val = tags.valueAt(i);
                        if (val != null) enqueue(q, val, depth, "keyedTag");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void enqueueCustomParentFields(ViewGroup g, ArrayDeque<WalkItem> q, int depth) {
        try {
            for (Class<?> c = g.getClass();
                 c != null && c != ViewGroup.class && c != View.class && c != Object.class;
                 c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || View.class.isAssignableFrom(ft)
                            || android.content.Context.class.isAssignableFrom(ft)) {
                        continue;
                    }
                    String pkg = ft.getName();
                    if (pkg.startsWith("java.") || pkg.startsWith("android.")) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(g);
                        if (val != null) enqueue(q, val, depth, f.getName());
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isSkippedPackage(String typeName) {
        return typeName.startsWith("java.")
                || typeName.startsWith("javax.")
                || typeName.startsWith("android.")
                || typeName.startsWith("androidx.")
                || typeName.startsWith("kotlin.")
                || typeName.startsWith("dalvik.");
    }

    private static boolean isPlayerLikeClass(String clsName) {
        String l = clsName.toLowerCase(Locale.US);
        return l.contains("player") || l.contains("textureviewproxy") || l.contains("livephoto");
    }

    private static boolean isExplicitMp4Path(String s) {
        return s != null && s.toLowerCase(Locale.US).endsWith(".mp4");
    }

    private static void handleLocalPath(String raw, String hint, List<String> localPaths) {
        if (raw == null) return;
        String s = raw.trim();
        if (s.startsWith("file://")) s = Uri.parse(s).getPath();
        if (s == null || !s.startsWith("/")) return;
        if (s.length() < 8 || s.length() > 1024) return;
        if (isExplicitMp4Path(s) || looksLikeVideoHint(hint) || looksLikeVideoHint(s)) {
            if (localPaths.size() < 24 && !localPaths.contains(s)) {
                localPaths.add(s);
            }
        }
    }

    private static void handleString(String raw, String hint, int version,
                                     List<UrlCandidate> urls, List<String> localPaths) {
        if (raw == null) return;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 2048) return;
        if (s.startsWith("file://") || (s.startsWith("/") && !s.startsWith("//"))) {
            handleLocalPath(s, hint, localPaths);
            return;
        }
        String norm = s.startsWith("//") ? "https:" + s : s;
        int score = scoreVideoUrl(norm, hint, version);
        if (score <= 0) return;
        for (int i = 0; i < urls.size(); i++) {
            UrlCandidate old = urls.get(i);
            if (old.url.equals(norm)) {
                if (score > old.score) urls.set(i, new UrlCandidate(norm, score, hint));
                return;
            }
        }
        if (urls.size() < MAX_URL_CANDIDATES) {
            urls.add(new UrlCandidate(norm, score, hint));
        } else {
            // Keep list bounded: replace lowest score if strictly better.
            int minIdx = 0;
            for (int i = 1; i < urls.size(); i++) {
                if (urls.get(i).score < urls.get(minIdx).score) minIdx = i;
            }
            if (score > urls.get(minIdx).score) {
                urls.set(minIdx, new UrlCandidate(norm, score, hint));
            }
        }
    }

    private static boolean looksLikeVideoHint(String hint) {
        if (hint == null) return false;
        String h = hint.toLowerCase(Locale.US);
        return h.contains("video") || h.contains("play") || h.contains("mp4")
                || h.contains("live") || h.contains("motion") || h.contains("media");
    }

    /**
     * Package-private for unit-style verification if needed. Higher is better;
     * 0 means not a plausible video URL.
     */
    static int scoreVideoUrl(String url, String fieldHint, int livePhotoVersion) {
        if (url == null) return 0;
        String u = url.trim();
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return 0;
        if (u.length() < 10 || u.length() > 2048) return 0;
        String lower = u.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;

        // Reject pure static image URLs unless explicitly an mp4 stream.
        for (String ext : IMAGE_EXTENSIONS) {
            if (path.endsWith(ext) && !lower.contains(".mp4")) {
                return 0;
            }
        }

        String hint = fieldHint != null ? fieldHint.toLowerCase(Locale.US) : "";
        int score = 0;
        if (lower.contains(".mp4")) score += 100;
        if (path.contains("/video/") || path.contains("video/tos") || path.contains("/play/")
                || path.contains("play_addr") || path.contains("playaddr")
                || path.contains("/stream/") || lower.contains("livephoto")
                || lower.contains("live_photo") || lower.contains("motionphoto")) {
            score += 45;
        }
        if (lower.contains("video")) score += 20;
        if (lower.contains("play") || lower.contains("stream")) score += 15;
        if (lower.contains("live") || lower.contains("motion")) score += 10;
        if (lower.contains("douyinvod") || lower.contains("ixigua") || lower.contains("bytev")
                || lower.contains("kwaicdn") || lower.contains("gifshow")
                || (lower.contains("xhscdn") && (lower.contains("video") || path.contains("stream")))) {
            score += 20;
        }
        if (hint.contains("mp4")) score += 40;
        else if (hint.contains("video") || hint.contains("play") || hint.contains("live")
                || hint.contains("motion")) score += 15;
        else if (hint.contains("url") || hint.contains("uri") || hint.contains("src")) score += 5;

        if (hint.contains("cover") || hint.contains("thumb") || hint.contains("avatar")) {
            score -= 40;
        }
        // For images that end in an image extension in query (e.g. imageView2), still penalize.
        if (!lower.contains(".mp4") && lower.contains("image") && score < 100) {
            score -= 15;
        }
        if (livePhotoVersion >= 2 && score >= 25 && !pathHasImageExtension(path)) {
            // Douyin v2 relaxes .mp4 suffix requirement on non-cover stream URLs.
            if (score < 60) score = 60;
        }
        return score >= 60 ? score : 0;
    }

    private static boolean pathHasImageExtension(String path) {
        for (String ext : IMAGE_EXTENSIONS) {
            if (path.endsWith(ext)) return true;
        }
        return false;
    }

    private static Mp4Source tryLocalFile(File f) {
        if (f == null) return null;
        try {
            if (!f.isFile() || !f.canRead()) return null;
            long len = f.length();
            if (len < MIN_VIDEO_BYTES || len > MAX_VIDEO_BYTES) return null;
            byte[] head = readFileHead(f, 16);
            if (!isMp4(head, head != null ? head.length : 0)) return null;
            // Header passed ftyp + brand check: read bounded payload once.
            byte[] data = readFileBounded(f, MAX_VIDEO_BYTES);
            if (data == null || data.length < MIN_VIDEO_BYTES || !isMp4(data, data.length)) {
                return null;
            }
            // Keep the file itself (zero-copy PFD path) and carry no large byte[] copy.
            return new Mp4Source(f, null, "local");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] extractMp4FromByteBuffer(ByteBuffer src) {
        try {
            ByteBuffer dup = src.duplicate();
            int remaining = dup.remaining();
            if (remaining < MIN_VIDEO_BYTES || remaining > MAX_VIDEO_BYTES) return null;
            if (dup.position() < 0) return null;
            ByteBuffer headDup = dup.duplicate();
            byte[] head = new byte[12];
            if (headDup.remaining() < 12) return null;
            headDup.get(head);
            if (!isMp4(head, head.length)) return null;
            byte[] data = new byte[remaining];
            dup.get(data);
            return isMp4(data, data.length) ? data : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** ISO-BMFF ftyp box check, excluding HEIF/AVIF still-image brands. */
    static boolean isMp4(byte[] data, int length) {
        if (data == null || length < 12 || data.length < 12) return false;
        if (data[4] != 'f' || data[5] != 't' || data[6] != 'y' || data[7] != 'p') return false;
        long boxSize = ((long) (data[0] & 0xFF) << 24) | ((long) (data[1] & 0xFF) << 16)
                | ((long) (data[2] & 0xFF) << 8) | (data[3] & 0xFFL);
        if (boxSize != 1L && boxSize < 16L) return false;
        String brand = new String(new byte[]{data[8], data[9], data[10], data[11]}, StandardCharsetsUS_ASCII());
        return !("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                || "hevx".equals(brand) || "mif1".equals(brand) || "msf1".equals(brand)
                || "avif".equals(brand) || "avis".equals(brand));
    }

    private static java.nio.charset.Charset StandardCharsetsUS_ASCII() {
        return java.nio.charset.StandardCharsets.US_ASCII;
    }

    private static Mp4Source downloadMp4(String urlStr, long deadlineWallMs) {
        HttpURLConnection conn = null;
        long start = System.currentTimeMillis();
        try {
            long budget = deadlineWallMs - start;
            if (budget <= 200L) return null;
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            int connectTimeout = (int) Math.min(2000L, Math.max(500L, budget));
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout((int) Math.min(2500L, Math.max(500L, budget)));
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            long contentLen = conn.getContentLengthLong();
            if (contentLen > MAX_VIDEO_BYTES) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
                byte[] buf = new byte[65536];
                long total = 0L;
                int n;
                int headBytes = 0;
                byte[] headProbe = new byte[16];
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_VIDEO_BYTES) return null;
                    if (System.currentTimeMillis() > deadlineWallMs) return null;
                    if (headBytes < 16) {
                        int copy = Math.min(16 - headBytes, n);
                        System.arraycopy(buf, 0, headProbe, headBytes, copy);
                        headBytes += copy;
                        if (headBytes >= 12 && !isMp4(headProbe, headBytes)) {
                            // Not an ISO-BMFF MP4 (e.g. HTML error page, image, JSON).
                            return null;
                        }
                    }
                    out.write(buf, 0, n);
                }
                byte[] data = out.toByteArray();
                if (data.length < MIN_VIDEO_BYTES || !isMp4(data, data.length)) return null;
                return new Mp4Source(null, data, "download");
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static File fileFromPathString(String s) {
        if (s == null) return null;
        String p = s.startsWith("file://") ? Uri.parse(s).getPath() : s;
        if (p == null || p.isEmpty()) return null;
        return new File(p);
    }

    private static byte[] readFileHead(File f, int maxLen) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[maxLen];
            int off = 0;
            while (off < maxLen) {
                int n = in.read(buf, off, maxLen - off);
                if (n <= 0) break;
                off += n;
            }
            if (off < maxLen) {
                byte[] exact = new byte[off];
                System.arraycopy(buf, 0, exact, 0, off);
                return exact;
            }
            return buf;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static byte[] readFileBounded(File f, long maxBytes) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            return readStreamBounded(in, maxBytes);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static byte[] readStreamBounded(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        long total = 0L;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static ClassPlan getClassPlan(Class<?> type) {
        synchronized (sPlanCache) {
            ClassPlan cached = sPlanCache.get(type);
            if (cached != null) return cached;
        }
        List<Field> fields = new ArrayList<>();
        List<Method> getters = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            if (c == View.class || c == android.content.Context.class) break;
            for (Field f : c.getDeclaredFields()) {
                try {
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || f.isSynthetic()) continue;
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || ft.isEnum() || ft == Class.class) continue;
                    if (View.class.isAssignableFrom(ft)
                            || android.content.Context.class.isAssignableFrom(ft)
                            || android.graphics.drawable.Drawable.class.isAssignableFrom(ft)
                            || android.graphics.Bitmap.class.isAssignableFrom(ft)) {
                        continue;
                    }
                    String fn = ft.getName();
                    if (fn.startsWith("java.lang.") && ft != String.class) continue;
                    f.setAccessible(true);
                    fields.add(f);
                } catch (Throwable ignored) {
                }
            }
            if (getters.size() < 20) {
                Method[] declared = null;
                try {
                    declared = c.getDeclaredMethods();
                } catch (Throwable ignored) {
                }
                if (declared != null) {
                    for (Method m : declared) {
                        if (getters.size() >= 20) break;
                        try {
                            int mod = m.getModifiers();
                            if (Modifier.isStatic(mod) || m.getParameterCount() != 0) continue;
                            String name = m.getName();
                            if (!name.startsWith("get") || name.length() <= 3 || "getClass".equals(name)) continue;
                            Class<?> rt = m.getReturnType();
                            if (rt.isPrimitive() || rt == void.class || rt == Class.class
                                    || android.content.Context.class.isAssignableFrom(rt)) {
                                continue;
                            }
                            if (View.class.isAssignableFrom(rt)) {
                                String nl = name.toLowerCase(Locale.US);
                                if (!nl.contains("video") && !nl.contains("player")) continue;
                            }
                            String nl = name.toLowerCase(Locale.US);
                            boolean interesting = nl.contains("url") || nl.contains("uri")
                                    || nl.contains("path") || nl.contains("file")
                                    || nl.contains("video") || nl.contains("play")
                                    || nl.contains("media") || nl.contains("source")
                                    || nl.contains("model") || nl.contains("info")
                                    || nl.contains("data") || nl.contains("live")
                                    || nl.contains("motion") || nl.contains("addr")
                                    || nl.contains("cache") || nl.contains("player");
                            if (!interesting && getters.size() >= 10) continue;
                            m.setAccessible(true);
                            getters.add(m);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        ClassPlan plan = new ClassPlan(fields.toArray(new Field[0]), getters.toArray(new Method[0]));
        synchronized (sPlanCache) {
            sPlanCache.put(type, plan);
        }
        return plan;
    }

    private static Field findFieldOnClass(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}

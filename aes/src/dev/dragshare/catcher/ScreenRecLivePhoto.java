// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import android.app.Activity;
import android.net.Uri;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import com.github.leaf.hyperportal.util.PortalLog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * ScreenRecognition-only Live Photo MP4 locator. Runs ONLY on the background
 * DELIVER_EXECUTOR thread. Never touches the single-finger drag flow.
 *
 * <p>Field-read-first design (no arbitrary app getter invocations that can block
 * on MediaPlayer/IPC): transparent unwrapping of List/Map/Lazy/LiveData/
 * ViewModelLazy, priority-ordered object expansion (depth &le; 5, objects &le; 400,
 * walk &le; 150ms), plus direct type/field-name chains for XHS LivePhotoInfo
 * (livePhoto.media.stream.h264/h265[].url) and Douyin Video/ImageUrlStruct
 * (UrlModel.urlList / bitRate.playAddr.urlList). Strings and files are harvested
 * immediately on discovery so they never consume the object-node budget.
 *
 * <p>Local files and downloaded URLs are both verified by ISO-BMFF {@code ftyp}
 * magic (HEIF/AVIF still-image brands rejected). Downloads cap at 15MB with a 3s
 * per-URL wall timeout. Callers must fall back to the static cover on null.
 */
final class ScreenRecLivePhoto {
    private static final String TAG = "DragSharePoC";

    private static final int MAX_DEPTH = 5;
    private static final int MAX_OBJECT_NODES = 400;
    private static final long WALK_BUDGET_MS = 150L;
    private static final int MAX_INLINE_OPS = 12000;
    private static final int MAX_FIELDS_PER_CLASS = 48;
    private static final long MAX_VIDEO_BYTES = 15L * 1024L * 1024L;
    private static final long MIN_VIDEO_BYTES = 64L * 1024L;
    private static final int MAX_LOCAL_FILE_PROBES = 40;
    private static final int MAX_URL_CANDIDATES = 16;
    private static final int MAX_URL_DOWNLOADS = 3;
    private static final long PER_DOWNLOAD_TIMEOUT_MS = 3000L;

    private static final String[] IMAGE_EXTENSIONS = {
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".avif",
    };
    private static final String[] PRIORITY_FIELD_KEYWORDS = {
            "livephoto", "live_photo", "playaddr", "play_addr", "playurl", "url", "urls",
            "videourl", "video", "play", "mp4", "stream", "h264", "h265", "media",
            "imageslist", "imagelist", "images", "livephoto", "live", "motion", "note",
            "image", "photo", "aweme", "model", "data", "state", "item", "bean", "param",
            "source", "src", "info", "content", "list", "listdata",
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

    private static final class FieldPlan {
        final Field[] fields;
        final Method[] frescoGetters;

        FieldPlan(Field[] fields, Method[] frescoGetters) {
            this.fields = fields;
            this.frescoGetters = frescoGetters;
        }
    }

    private static final class WalkState {
        final long overallWalkDeadlineUptime;
        long phaseDeadlineUptime;
        int inlineOps;
        int objectNodes;
        int stringsScanned;
        boolean walkExpired;
        byte[] foundBytesInMemory;
        final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
        @SuppressWarnings("unchecked")
        final ArrayDeque<WalkItem>[] buckets = new ArrayDeque[]{new ArrayDeque<>(), new ArrayDeque<>(), new ArrayDeque<>(), new ArrayDeque<>()};
        final ArrayList<UrlCandidate> urls = new ArrayList<>();
        final ArrayList<File> localFiles = new ArrayList<>();
        final ArrayList<String> localPaths = new ArrayList<>();
        final ArrayList<String> diagRejectedUrls = new ArrayList<>();
        final int livePhotoVersion;

        WalkState(int livePhotoVersion, long overallWalkDeadlineUptime) {
            this.livePhotoVersion = livePhotoVersion;
            this.overallWalkDeadlineUptime = overallWalkDeadlineUptime;
            this.phaseDeadlineUptime = overallWalkDeadlineUptime;
        }


        boolean expired() {
            if (walkExpired) return true;
            if (foundBytesInMemory != null) return true;
            if ((inlineOps & 31) == 0 || inlineOps > MAX_INLINE_OPS) {
                if (inlineOps > MAX_INLINE_OPS
                        || SystemClock.uptimeMillis() > overallWalkDeadlineUptime
                        || SystemClock.uptimeMillis() > phaseDeadlineUptime) {
                    walkExpired = true;
                }
            }
            return walkExpired;
        }

        boolean timeExpired() {
            return SystemClock.uptimeMillis() > overallWalkDeadlineUptime
                    || SystemClock.uptimeMillis() > phaseDeadlineUptime;
        }

        void clearQueues() {
            for (ArrayDeque<WalkItem> q : buckets) q.clear();
            seen.clear();
            inlineOps = 0;
            walkExpired = false;
        }
    }

    private static final Map<String, FieldPlan> sCompositePlanCache = new HashMap<>();
    private static final Map<Class<?>, Map<String, Field>> sFieldLookupCache = new WeakHashMap<>();

    private ScreenRecLivePhoto() {
    }

    // ---------------------------------------------------------------------
    // Foreground Activity resolution (shared with ScreenRecViewCollector)
    // ---------------------------------------------------------------------

    static Activity findForegroundActivity(View root, String pkg) {
        Activity fallback = null;
        try {
            Object at = Class.forName("android.app.ActivityThread")
                    .getMethod("currentActivityThread").invoke(null);
            Field f = findFieldOnClass(at.getClass(), "mActivities");
            Object raw = f != null ? f.get(at) : null;
            if (raw instanceof Map) {
                List<Activity> acts = new ArrayList<>();
                for (Object rec : ((Map<?, ?>) raw).values()) {
                    if (rec == null) continue;
                    try {
                        Field af = findFieldOnClass(rec.getClass(), "activity");
                        Object a = af != null ? af.get(rec) : null;
                        if (a instanceof Activity) {
                            Activity act = (Activity) a;
                            if (act.isFinishing() || act.isDestroyed()) continue;
                            String ap = act.getPackageName();
                            if (pkg != null && !pkg.equals(ap)) continue;
                            acts.add(act);
                            if (root != null && act.getWindow() != null
                                    && act.getWindow().getDecorView() == root) {
                                return act;
                            }
                            boolean resumed = isRecordResumed(rec);
                            if (resumed && root != null && act.getWindow() != null
                                    && act.getWindow().getDecorView().isAttachedToWindow()
                                    && root.getWindowToken() != null
                                    && act.getWindow().getDecorView().getWindowToken() == root.getWindowToken()) {
                                return act;
                            }
                            if (resumed && fallback == null) fallback = act;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (fallback == null && !acts.isEmpty()) {
                    for (Activity a : acts) {
                        try {
                            if (a.hasWindowFocus()) return a;
                        } catch (Throwable ignored) {
                        }
                    }
                    fallback = acts.get(0);
                }
            }
        } catch (Throwable ignored) {
        }
        Activity tracked = Bridge.getTrackedActivity();
        if (tracked != null && !tracked.isFinishing() && !tracked.isDestroyed()) {
            if (pkg == null || pkg.equals(tracked.getPackageName())) {
                if (fallback == null || (root != null && tracked.getWindow() != null
                        && tracked.getWindow().getDecorView() == root)) {
                    return tracked;
                }
            }
        }
        return fallback;
    }

    private static boolean isRecordResumed(Object rec) {
        try {
            Field rf = findFieldOnClass(rec.getClass(), "isResumed");
            return rf != null && rf.getBoolean(rec);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------------
    // Entry point
    // ---------------------------------------------------------------------

    static Mp4Source findMp4(android.content.Context ctx, View liveView, View coverView,
                             Activity activity, int livePhotoVersion, long deadlineMs) {
        long overallStartMs = System.currentTimeMillis();
        long walkStartUptime = SystemClock.uptimeMillis();
        long overallWalkDeadline = walkStartUptime + WALK_BUDGET_MS;
        long nowWall = System.currentTimeMillis();
        if (nowWall >= deadlineMs || liveView == null) return null;
        long effectiveDeadline = Math.min(deadlineMs, nowWall + 6000L);

        WalkState s = new WalkState(livePhotoVersion, overallWalkDeadline);

        // Phase 1: item-local roots (liveView/coverView tags & custom fields, ancestor tags).
        seedViewLocalRoots(s, liveView, coverView);
        runObjectWalk(s);
        if (s.foundBytesInMemory != null) {
            logFound(new Mp4Source(null, s.foundBytesInMemory, "memory"), livePhotoVersion, walkStartUptime, "bytes");
            return new Mp4Source(null, s.foundBytesInMemory, "memory");
        }

        // Phase 2: broader roots (ancestor custom fields, Activity & Fragment model fields).
        if (!s.timeExpired()) {
            s.clearQueues();
            seedBroadRoots(s, liveView, coverView, activity);
            runObjectWalk(s);
            if (s.foundBytesInMemory != null) {
                Mp4Source res = new Mp4Source(null, s.foundBytesInMemory, "memory");
                logFound(res, livePhotoVersion, walkStartUptime, "bytes");
                return res;
            }
        }

        // Pass 2 (local disk): ftyp magic probes on collected File / path candidates.
        int probes = 0;
        for (File f : s.localFiles) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                logFound(fromFile, livePhotoVersion, walkStartUptime, "file");
                return fromFile;
            }
        }
        for (String path : s.localPaths) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            File f = fileFromPathString(path);
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                logFound(fromFile, livePhotoVersion, walkStartUptime, "path");
                return fromFile;
            }
        }

        // Pass 3 (network): download highest-scored http(s) video candidates.
        if (!s.urls.isEmpty() && ctx != null) {
            Collections.sort(s.urls, new Comparator<UrlCandidate>() {
                @Override
                public int compare(UrlCandidate a, UrlCandidate b) {
                    return Integer.compare(b.score, a.score);
                }
            });
            int tried = 0;
            for (UrlCandidate uc : s.urls) {
                long now = System.currentTimeMillis();
                if (tried >= MAX_URL_DOWNLOADS || now >= effectiveDeadline) break;
                tried++;
                Mp4Source dl = downloadMp4(uc.url, Math.min(effectiveDeadline, now + PER_DOWNLOAD_TIMEOUT_MS));
                if (dl != null) {
                    Mp4Source res = new Mp4Source(dl.file, dl.bytes,
                            "url#" + tried + " score=" + uc.score);
                    logFound(res, livePhotoVersion, walkStartUptime, "url");
                    return res;
                } else {
                    PortalLog.i(TAG, "screenrec-live dl fail score=" + uc.score
                            + " url=" + shortUrl(uc.url));
                }
            }
        }

        // Diagnostic: print a few rejected URLs + paths so we can learn new URL patterns.
        StringBuilder diag = new StringBuilder();
        int shown = 0;
        for (String u : s.diagRejectedUrls) {
            if (shown++ >= 4) break;
            diag.append(" [").append(shortUrl(u)).append("]");
        }
        PortalLog.i(TAG, "screenrec-live mp4 miss liveView="
                + (liveView != null ? liveView.getClass().getSimpleName() : "null")
                + " act=" + (activity != null ? activity.getClass().getSimpleName() : "null")
                + " v=" + livePhotoVersion + " objNodes=" + s.objectNodes
                + " strings=" + s.stringsScanned + " urls=" + s.urls.size()
                + " localFiles=" + s.localFiles.size() + " localPaths=" + s.localPaths.size()
                + " walkMs=" + (SystemClock.uptimeMillis() - walkStartUptime)
                + " totalMs=" + (System.currentTimeMillis() - overallStartMs)
                + (diag.length() > 0 ? " rejectedUrls=" + diag : ""));
        return null;
    }

    private static void logFound(Mp4Source s, int version, long walkStartUptime, String kind) {
        long size = s.file != null ? s.file.length() : (s.bytes != null ? s.bytes.length : 0L);
        PortalLog.i(TAG, "screenrec-live mp4 found kind=" + kind + " v=" + version
                + " size=" + size + " src=" + shortUrl(s.desc)
                + " walkMs=" + (SystemClock.uptimeMillis() - walkStartUptime));
    }

    private static String shortUrl(String url) {
        if (url == null) return "null";
        int q = url.indexOf('?');
        String s = q > 0 ? url.substring(0, q) : url;
        if (s.length() > 150) s = s.substring(0, 150);
        return s;
    }

    // ---------------------------------------------------------------------
    // Root seeding (two phases: item-local vs broad)
    // ---------------------------------------------------------------------

    private static void seedViewLocalRoots(WalkState s, View liveView, View coverView) {
        // 1. Target player view + cover view tags and custom fields.
        enqueueViewTagsAndFields(s, liveView, "lv", 0);
        if (coverView != null && coverView != liveView) {
            enqueueViewTagsAndFields(s, coverView, "cv", 0);
        }
        // 2. Immediate ancestors (up to 4 levels): tags are O(1) and hold ViewHolder/model.
        collectAncestorTagsOnly(s, liveView, 4);
        if (coverView != null && coverView != liveView) {
            collectAncestorTagsOnly(s, coverView, 4);
        }
        // 3. Direct children of liveView if it is a player container.
        if (liveView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) liveView;
            int n = Math.min(vg.getChildCount(), 6);
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child instanceof TextureView || isLiveContainerName(child.getClass().getName())) {
                    enqueueViewTagsAndFields(s, child, "child" + i, 1);
                }
            }
        }
    }

    private static void seedBroadRoots(WalkState s, View liveView, View coverView, Activity activity) {
        // Ancestor custom fields (parent controllers / containers holding item models).
        collectAncestorFields(s, liveView, 5);
        if (coverView != null && coverView != liveView) {
            collectAncestorFields(s, coverView, 5);
        }
        // Activity custom fields + ViewModelLazy/Lazy fields + Fragments' app fields.
        if (activity != null) {
            scanCustomFieldsOf(s, activity, android.app.Activity.class.getName(), "act", 1, 40);
            collectFragmentsOfActivity(s, activity);
        }
    }

    private static void enqueueViewTagsAndFields(WalkState s, View v, String tagPrefix, int objDepth) {
        if (v == null) return;
        enqueueViewTags(s, v, tagPrefix, objDepth);
        scanCustomFieldsOf(s, v, View.class.getName(), tagPrefix, objDepth, MAX_FIELDS_PER_CLASS);
    }

    private static void enqueueViewTags(WalkState s, View v, String tagPrefix, int objDepth) {
        try {
            Object tag = v.getTag();
            if (tag != null) scanValue(tag, objDepth, tagPrefix + ".tag", s);
        } catch (Throwable ignored) {
        }
        try {
            Field f = findFieldOnClass(v.getClass(), "mKeyedTags");
            if (f != null) {
                Object raw = f.get(v);
                if (raw instanceof SparseArray) {
                    SparseArray<?> tags = (SparseArray<?>) raw;
                    for (int i = 0; i < Math.min(tags.size(), 16); i++) {
                        Object val = tags.valueAt(i);
                        if (val != null) scanValue(val, objDepth, tagPrefix + ".ktag" + i, s);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectAncestorTagsOnly(WalkState s, View start, int maxLevels) {
        ViewParent p = start.getParent();
        for (int level = 1; p instanceof ViewGroup && level <= maxLevels; level++) {
            ViewGroup g = (ViewGroup) p;
            enqueueViewTags(s, g, "p" + level, 1);
            p = g.getParent();
        }
    }

    private static void collectAncestorFields(WalkState s, View start, int maxLevels) {
        ViewParent p = start.getParent();
        for (int level = 1; p instanceof ViewGroup && level <= maxLevels; level++) {
            ViewGroup g = (ViewGroup) p;
            scanCustomFieldsOf(s, g, ViewGroup.class.getName(), "pf" + level, 1, 24);
            p = g.getParent();
        }
    }

    private static void collectFragmentsOfActivity(WalkState s, Activity activity) {
        try {
            Method m = activity.getClass().getMethod("getSupportFragmentManager");
            Object fm = m.invoke(activity);
            if (fm == null) return;
            Method getF = fm.getClass().getMethod("getFragments");
            Object listObj = getF.invoke(fm);
            if (!(listObj instanceof List)) return;
            List<?> frags = (List<?>) listObj;
            int n = Math.min(frags.size(), 16);
            for (int i = 0; i < n; i++) {
                Object frag = frags.get(i);
                if (frag == null) continue;
                scanCustomFieldsOf(s, frag, "androidx.fragment.app.Fragment", "f" + i, 1, 48);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scanCustomFieldsOf(WalkState s, Object target, String stopSuperclassName,
                                           String prefix, int objDepth, int maxFields) {
        try {
            FieldPlan plan = getFieldPlan(target.getClass(), stopSuperclassName);
            Field[] fields = plan.fields;
            int count = Math.min(fields.length, maxFields);
            for (int i = 0; i < count; i++) {
                Field f = fields[i];
                try {
                    Object val = f.get(target);
                    if (val != null) {
                        scanValue(val, objDepth, prefix + "." + f.getName(), s);
                    }
                } catch (Throwable ignored) {
                }
                if (s.timeExpired()) return;
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------
    // Priority object walk (pure field reads; Fresco getSourceUri only)
    // ---------------------------------------------------------------------

    private static void runObjectWalk(WalkState s) {
        int nodes = 0;
        while (nodes < MAX_OBJECT_NODES) {
            if (s.foundBytesInMemory != null || s.timeExpired()) return;
            WalkItem item = pollNext(s);
            if (item == null) return;
            Object obj = item.obj;
            if (obj == null) continue;
            if (s.seen.put(obj, Boolean.TRUE) != null) continue;
            nodes++;
            s.objectNodes++;
            if ((nodes & 3) == 0 && s.timeExpired()) return;

            FieldPlan plan = getFieldPlan(obj.getClass(), defaultStopSuperclass(obj));
            for (Field f : plan.fields) {
                try {
                    Object val = f.get(obj);
                    if (val != null) {
                        scanValue(val, item.depth + 1, pathHint(item.hint, f.getName()), s);
                    }
                } catch (Throwable ignored) {
                }
                if (s.foundBytesInMemory != null || s.timeExpired()) return;
            }
            for (Method gm : plan.frescoGetters) {
                try {
                    Object val = gm.invoke(obj);
                    if (val != null) {
                        scanValue(val, item.depth + 1, item.hint + "." + gm.getName() + "()", s);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static WalkItem pollNext(WalkState s) {
        for (ArrayDeque<WalkItem> q : s.buckets) {
            if (!q.isEmpty()) return q.pollFirst();
        }
        return null;
    }

    private static String defaultStopSuperclass(Object obj) {
        if (obj instanceof ViewGroup) return ViewGroup.class.getName();
        if (obj instanceof View) return View.class.getName();
        String cn = obj.getClass().getName();
        if (cn.startsWith("androidx.fragment.")) return "androidx.fragment.app.Fragment";
        if (cn.startsWith("android.app.") && obj instanceof android.app.Fragment) return "android.app.Fragment";
        if (obj instanceof Activity) return Activity.class.getName();
        return null; // plain model object: walk up to Object
    }

    // ---------------------------------------------------------------------
    // Inline value scanner: leaves & containers never use object node budget
    // ---------------------------------------------------------------------

    private static void scanValue(Object v, int objDepth, String hint, WalkState s) {
        if (v == null || s.foundBytesInMemory != null) return;
        s.inlineOps++;
        if (s.inlineOps > MAX_INLINE_OPS || (s.inlineOps & 31) == 0 && s.timeExpired()) {
            s.walkExpired = true;
            return;
        }
        if (v instanceof String) {
            handleStringLeaf((String) v, hint, s);
            return;
        }
        if (v instanceof Uri || v instanceof URL) {
            handleStringLeaf(v.toString(), hint, s);
            return;
        }
        if (v instanceof File) {
            addLocalFileCandidate((File) v, s);
            return;
        }
        if (v instanceof byte[]) {
            byte[] b = (byte[]) v;
            if (b.length >= MIN_VIDEO_BYTES && b.length <= MAX_VIDEO_BYTES && isMp4(b, b.length)) {
                s.foundBytesInMemory = b;
            }
            return;
        }
        if (v instanceof ByteBuffer) {
            byte[] b = extractMp4FromByteBuffer((ByteBuffer) v);
            if (b != null) s.foundBytesInMemory = b;
            return;
        }
        if (v instanceof Number || v instanceof Boolean || v instanceof Character
                || v instanceof Enum || v instanceof Class) {
            return;
        }

        Class<?> cls = v.getClass();
        String cn = cls.getName();

        // Containers are depth-transparent.
        if (v instanceof Map) {
            int i = 0;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (i++ >= 24 || s.expired()) break;
                Object key = e.getKey();
                String ks = key != null ? String.valueOf(key) : "k";
                if (ks.length() > 24) ks = ks.substring(0, 24);
                scanValue(e.getValue(), objDepth, hint + "." + ks, s);
            }
            return;
        }
        if (v instanceof Iterable) {
            int i = 0;
            for (Object elem : (Iterable<?>) v) {
                if (i++ >= 32 || s.expired()) break;
                scanValue(elem, objDepth, hint + "[" + i + "]", s);
            }
            return;
        }
        if (cls.isArray()) {
            if (v instanceof Object[]) {
                Object[] arr = (Object[]) v;
                int n = Math.min(arr.length, 16);
                for (int i = 0; i < n && !s.expired(); i++) {
                    scanValue(arr[i], objDepth, hint + "[" + i + "]", s);
                }
            }
            return;
        }

        // Transparent value holders (backing fields only -> never trigger lazy compute).
        if (isLazyHolder(cls, cn)) {
            Object val = readBackingField(v, new String[]{"_value", "value"});
            if (val != null && val != v && !(val instanceof LazyMarker)) {
                // Skip SynchronizedLazyImpl's sentinel (object of kotlin.jvm.internal class)
                if (!isLazySentinel(cls, val)) {
                    scanValue(val, objDepth, hint + ".lazyVal", s);
                }
            }
            return;
        }
        if (cn.startsWith("androidx.lifecycle.") && cn.contains("LiveData")) {
            Object val = readBackingField(v, new String[]{"mData"});
            if (val != null && val != v) {
                scanValue(val, objDepth, hint + ".ldVal", s);
            }
            return;
        }
        if ("androidx.lifecycle.ViewModelLazy".equals(cn)) {
            Object vm = readBackingField(v, new String[]{"cached"});
            if (vm != null) scanValue(vm, objDepth + 1, hint + ".vm", s);
            return;
        }
        if ("android.util.Pair".equals(cn)) {
            Object first = readFieldDirect(v, "first");
            Object second = readFieldDirect(v, "second");
            scanValue(first, objDepth, hint + ".first", s);
            scanValue(second, objDepth, hint + ".second", s);
            return;
        }

        if (isSkippedObjectClass(cn)) {
            return;
        }

        // Known direct model chain fast paths (pure field reads, bounded, depth-free O(1)).
        if (tryDirectModelHarvest(v, hint, s)) {
            if (s.foundBytesInMemory != null || s.timeExpired()) return;
        }

        // View objects other than the roots we already seeded: only inspect tags.
        if (v instanceof View) {
            if (objDepth <= MAX_DEPTH && !s.seen.containsKey(v)) {
                s.seen.put(v, Boolean.TRUE);
                enqueueViewTags(s, (View) v, hint, objDepth);
            }
            return;
        }

        if (objDepth > MAX_DEPTH) {
            harvestBoundaryLeaves(v, s);
            return;
        }
        s.buckets[bucketFor(v, hint)].addLast(new WalkItem(v, objDepth, hint));
    }

    private static final class LazyMarker {
    }

    private static boolean isLazyHolder(Class<?> cls, String cn) {
        if (!cn.startsWith("kotlin.")) return false;
        // kotlin.Lazy interface or kotlin.SynchronizedLazyImpl / UnsafeLazyImpl / SafePublicationLazyImpl
        if (cls.getSimpleName().contains("Lazy") || "kotlin.Lazy".equals(cn)) return true;
        try {
            for (Class<?> iface : cls.getInterfaces()) {
                if ("kotlin.Lazy".equals(iface.getName())) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isLazySentinel(Class<?> holderCls, Object val) {
        // SynchronizedLazyImpl uses an internal sentinel object before first init;
        // after init _value is the real value. We avoid calling getValue() entirely.
        String hc = holderCls.getName();
        if (!hc.contains("Lazy")) return false;
        Class<?> vc = val.getClass();
        if (vc.getEnclosingClass() == holderCls || vc.getName().startsWith(hc + "$")) {
            // Inner classes of a Lazy impl can be its UNINITIALIZED sentinel.
            return val.toString() != null && val.toString().contains("UNINITIALIZED");
        }
        return false;
    }

    private static int bucketFor(Object v, String hint) {
        String cn = v.getClass().getName().toLowerCase(Locale.US);
        String h = hint != null ? hint.toLowerCase(Locale.US) : "";
        if (cn.endsWith("video") || cn.contains("urlmodel") || cn.contains("livephoto")
                || cn.contains("videostream") || h.contains("livephoto") || h.contains("playaddr")
                || h.contains("videourl") || h.contains("playurl") || h.endsWith(".video")
                || h.contains(".video[") || h.contains("mp4")) {
            return 0;
        }
        if (cn.contains("model") || cn.contains("info") || cn.contains("bean")
                || cn.contains("param") || cn.contains("note") || cn.contains("aweme")
                || cn.contains("image") || cn.contains("datasource") || cn.contains("holder")
                || h.contains("video") || h.contains("url") || h.contains("play")
                || h.contains("stream") || h.contains("note") || h.contains("model")
                || h.contains("images") || h.contains("media") || h.contains("param")
                || h.contains("tag") || h.contains("vm")) {
            return 1;
        }
        return 2;
    }

    // ---------------------------------------------------------------------
    // Direct known-structure chains (field-name based, exact for our 2 apps)
    // ---------------------------------------------------------------------

    /**
     * Harvests URLs directly from known model structures without consuming BFS
     * depth. Returns true if it matched a known model structure.
     */
    private static boolean tryDirectModelHarvest(Object obj, String hint, WalkState s) {
        Class<?> cls = obj.getClass();
        // 1. XHS NoteImage (livePhoto field) / LivePhotoInfo carrier (media.stream).
        Field livePhotoField = findFieldFast(cls, "livePhoto");
        if (livePhotoField != null) {
            try {
                Object lp = livePhotoField.get(obj);
                harvestXhsLivePhotoInfo(lp, hint + ".livePhoto", s);
            } catch (Throwable ignored) {
            }
            return true;
        }
        // XHS LivePhotoInfo itself (has field 'media' of VideoMedia and 'image' of VideoImage).
        if ("com.xingin.arch.model.note.media.image.LivePhotoInfo".equals(cls.getName())
                || hasVideoMediaField(cls)) {
            harvestXhsLivePhotoInfo(obj, hint, s);
            return true;
        }

        // 2. Douyin Video / BitRate: fields of type UrlModel (or subclass VideoUrlModel).
        Field[] urlModelFields = findUrlModelFields(cls);
        if (urlModelFields.length > 0) {
            for (Field uf : urlModelFields) {
                if (s.timeExpired() || s.foundBytesInMemory != null) break;
                String fn = uf.getName().toLowerCase(Locale.US);
                if (fn.contains("cover") || fn.contains("background")) continue;
                try {
                    Object um = uf.get(obj);
                    if (um != null) {
                        harvestUrlModel(um, hint + "." + uf.getName(), s);
                    }
                } catch (Throwable ignored) {
                }
            }
            // Also bitRate list on VideoUrlModel -> BitRate objects holding playAddr UrlModel.
            try {
                Field bf = findFieldFast(cls, "bitRate");
                if (bf != null && bf.get(obj) instanceof List) {
                    List<?> rates = (List<?>) bf.get(obj);
                    int n = Math.min(rates.size(), 8);
                    for (int i = 0; i < n; i++) {
                        Object br = rates.get(i);
                        if (br == null) continue;
                        Field pf = findFieldFast(br.getClass(), "playAddr");
                        Object pa = pf != null ? pf.get(br) : null;
                        if (pa != null) harvestUrlModel(pa, hint + ".bitRate.playAddr", s);
                        Field df = findFieldFast(br.getClass(), "downloadAddr");
                        Object da = df != null ? df.get(br) : null;
                        if (da != null) harvestUrlModel(da, hint + ".bitRate.downloadAddr", s);
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        // 3. JSON string carrier: mDashVideoModelString handled via String leaf scanner.
        return false;
    }

    private static void harvestXhsLivePhotoInfo(Object livePhotoInfo, String hint, WalkState s) {
        if (livePhotoInfo == null || s.timeExpired()) return;
        try {
            Field mf = findFieldFast(livePhotoInfo.getClass(), "media");
            Object media = mf != null ? mf.get(livePhotoInfo) : null;
            if (media == null) return;
            Field sf = findFieldFast(media.getClass(), "stream");
            Object stream = sf != null ? sf.get(media) : null;
            if (stream == null) return;
            for (String codec : new String[]{"h264", "h265", "h266"}) {
                Field cf = findFieldFast(stream.getClass(), codec);
                Object listObj = cf != null ? cf.get(stream) : null;
                if (!(listObj instanceof List)) continue;
                List<?> items = (List<?>) listObj;
                int n = Math.min(items.size(), 8);
                for (int i = 0; i < n; i++) {
                    Object item = items.get(i);
                    if (item == null) continue;
                    Field urlF = findFieldFast(item.getClass(), "url");
                    Object url = urlF != null ? urlF.get(item) : null;
                    if (url instanceof String) {
                        handleStringLeaf((String) url, hint + "." + codec + "[" + i + "].url", s);
                    }
                    Field buF = findFieldFast(item.getClass(), "backupUrls");
                    Object bu = buF != null ? buF.get(item) : null;
                    if (bu instanceof List) {
                        int bn = Math.min(((List<?>) bu).size(), 6);
                        for (int j = 0; j < bn; j++) {
                            Object u2 = ((List<?>) bu).get(j);
                            if (u2 instanceof String) {
                                handleStringLeaf((String) u2, hint + "." + codec + ".backupUrls[" + j + "]", s);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void harvestUrlModel(Object um, String hint, WalkState s) {
        try {
            // urlList field (inherited from UrlModel on VideoUrlModel)
            Field ul = findFieldFast(um.getClass(), "urlList");
            Object listObj = ul != null ? ul.get(um) : null;
            if (listObj instanceof List) {
                List<?> urls = (List<?>) listObj;
                int n = Math.min(urls.size(), 10);
                for (int i = 0; i < n; i++) {
                    Object o = urls.get(i);
                    if (o instanceof String) {
                        handleStringLeaf((String) o, hint + ".urlList[" + i + "]", s);
                    }
                }
            }
            Field uriF = findFieldFast(um.getClass(), "uri");
            Object uriObj = uriF != null ? uriF.get(um) : null;
            if (uriObj instanceof String && ((String) uriObj).startsWith("http")) {
                handleStringLeaf((String) uriObj, hint + ".uri", s);
            }
            // VideoUrlModel's mDashVideoModelString sometimes holds JSON with URLs
            Field dashF = findFieldFast(um.getClass(), "mDashVideoModelString");
            Object dash = dashF != null ? dashF.get(um) : null;
            if (dash instanceof String) {
                handleStringLeaf((String) dash, hint + ".dashJson", s);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasVideoMediaField(Class<?> cls) {
        Field f = findFieldFast(cls, "media");
        return f != null && f.getType().getName().contains("VideoMedia");
    }

    private static Field[] findUrlModelFields(Class<?> cls) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] declared;
            try {
                declared = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : declared) {
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
                if (isUrlModelClass(f.getType())) {
                    try {
                        f.setAccessible(true);
                        out.add(f);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return out.toArray(new Field[0]);
    }

    private static boolean isUrlModelClass(Class<?> t) {
        if (t == null || t.isPrimitive()) return false;
        String n = t.getName();
        if (n.endsWith("UrlModel") || n.endsWith(".UrlModel")) return true;
        for (Class<?> s = t.getSuperclass(); s != null && s != Object.class; s = s.getSuperclass()) {
            if (s.getName().endsWith("UrlModel")) return true;
        }
        return false;
    }

    private static void harvestBoundaryLeaves(Object v, WalkState s) {
        try {
            FieldPlan plan = getFieldPlan(v.getClass(), defaultStopSuperclass(v));
            int count = Math.min(plan.fields.length, 20);
            for (int i = 0; i < count; i++) {
                Field f = plan.fields[i];
                Class<?> ft = f.getType();
                if (ft == String.class || ft == Uri.class || isUrlModelClass(ft)) {
                    try {
                        Object val = f.get(v);
                        if (val instanceof String || val instanceof Uri) {
                            scanValue(val, MAX_DEPTH, pathHint("b", f.getName()), s);
                        } else if (val != null) {
                            harvestUrlModel(val, f.getName(), s);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isSkippedObjectClass(String cn) {
        return cn.startsWith("java.")
                || cn.startsWith("javax.")
                || cn.startsWith("android.")
                || cn.startsWith("androidx.")
                || cn.startsWith("kotlin.")
                || cn.startsWith("dalvik.")
                || cn.startsWith("org.json.");
    }

    // ---------------------------------------------------------------------
    // URL scoring & candidates
    // ---------------------------------------------------------------------

    private static void handleStringLeaf(String raw, String hint, WalkState s) {
        if (raw == null) return;
        String str = raw.trim();
        if (str.isEmpty() || str.length() > 65536) return;

        s.stringsScanned++;
        if (str.startsWith("/data/") || str.startsWith("/storage/") || str.startsWith("/mnt/")) {
            if (str.length() <= 1024 && s.localPaths.size() < 48 && !s.localPaths.contains(str)) {
                s.localPaths.add(str);
            }
        } else if (str.startsWith("file://")) {
            String p = Uri.parse(str).getPath();
            if (p != null && p.length() <= 1024 && s.localPaths.size() < 48 && !s.localPaths.contains(p)) {
                s.localPaths.add(p);
            }
        }

        if (str.length() <= 2048 && (str.startsWith("http://") || str.startsWith("https://"))) {
            String norm = normalizeUrl(str);
            addScoredUrl(norm, hint, s);
            return;
        }
        if (str.startsWith("//") && str.length() <= 2048) {
            addScoredUrl("https:" + str, hint, s);
            return;
        }

        // JSON or embedded URL list string (e.g. VideoUrlModel.mDashVideoModelString or videoInfo).
        if (str.length() >= 24 && str.indexOf("http") >= 0) {
            int from = 0;
            int foundCount = 0;
            while (foundCount < 16) {
                int idx = str.indexOf("http", from);
                if (idx < 0) break;
                // Skip escaped slashes in JSON ("https:\/\/...") or handle by stripping backslashes.
                String sub = str.substring(idx, Math.min(str.length(), idx + 2048));
                StringBuilder clean = new StringBuilder(Math.min(sub.length(), 512));
                for (int i = 0; i < sub.length() && clean.length() < 2048; i++) {
                    char c = sub.charAt(i);
                    if (c == '\\') {
                        continue; // JSON unicode/escape separator (https:\/\/ -> https://)
                    }
                    if (c == '"' || c == '\'' || c == '<' || c == '>' || c == ' ' || c == ')' || c == ']') break;
                    clean.append(c);
                }
                String u = clean.toString();
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    addScoredUrl(normalizeUrl(u), hint + ".jsonUrl", s);
                    foundCount++;
                }
                from = idx + 4;
            }
        }
    }

    private static String normalizeUrl(String raw) {
        String s = raw.trim();
        return s.startsWith("//") ? "https:" + s : s;
    }

    private static void addScoredUrl(String url, String hint, WalkState s) {
        int score = scoreVideoUrl(url, hint, s.livePhotoVersion);
        if (score <= 0) {
            if (s.diagRejectedUrls.size() < 12 && url.startsWith("http")) {
                s.diagRejectedUrls.add(url);
            }
            return;
        }
        for (int i = 0; i < s.urls.size(); i++) {
            UrlCandidate old = s.urls.get(i);
            if (old.url.equals(url)) {
                if (score > old.score) s.urls.set(i, new UrlCandidate(url, score, hint));
                return;
            }
        }
        if (s.urls.size() < MAX_URL_CANDIDATES) {
            s.urls.add(new UrlCandidate(url, score, hint));
        } else {
            int minIdx = 0;
            for (int i = 1; i < s.urls.size(); i++) {
                if (s.urls.get(i).score < s.urls.get(minIdx).score) minIdx = i;
            }
            if (score > s.urls.get(minIdx).score) {
                s.urls.set(minIdx, new UrlCandidate(url, score, hint));
            }
        }
    }

    static int scoreVideoUrl(String url, String fieldHint, int livePhotoVersion) {
        if (url == null) return 0;
        String u = url.trim();
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return 0;
        if (u.length() < 10 || u.length() > 2048) return 0;
        String lower = u.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        String query = q >= 0 ? lower.substring(q + 1) : "";

        // Extract host for image/video domain separation.
        String host = "";
        int schemeEnd = lower.indexOf("://");
        if (schemeEnd >= 0) {
            int slash = lower.indexOf('/', schemeEnd + 3);
            host = slash > 0 ? lower.substring(schemeEnd + 3, slash) : lower.substring(schemeEnd + 3);
            int at = host.lastIndexOf('@');
            if (at >= 0) host = host.substring(at + 1);
            int colon = host.indexOf(':');
            if (colon > 0) host = host.substring(0, colon);
        }

        boolean explicitMp4 = lower.contains(".mp4");
        // Pure static image URL (extension or known image-only host / image CDN transform query).
        for (String ext : IMAGE_EXTENSIONS) {
            if (path.endsWith(ext) && !explicitMp4) return 0;
        }
        if (!explicitMp4) {
            if (host.contains("douyinpic") || host.contains("sns-img")
                    || host.contains("sns-webpic") || host.contains("sns-note-i")
                    || host.contains("qpic.cn") || query.contains("imageview2")) {
                return 0;
            }
        }

        String hint = fieldHint != null ? fieldHint.toLowerCase(Locale.US) : "";
        int score = 0;
        if (explicitMp4) score += 100;

        boolean videoHost = host.contains("douyinvod") || host.contains("sns-video")
                || host.contains("bytev") || host.contains("ixigua") || host.contains("kwaicdn")
                || host.startsWith("v3-") || host.startsWith("v26-") || host.startsWith("v1-")
                || host.contains("video") && (host.contains("xhscdn") || host.contains("kuaishou"));
        if (videoHost) score += 50;

        if (path.contains("/video/") || path.contains("video/tos") || path.contains("/play/")
                || path.contains("play_addr") || path.contains("playaddr") || path.contains("/stream/")
                || query.contains("play_addr") || query.contains("video_id")
                || lower.contains("livephoto") || lower.contains("live_photo")
                || lower.contains("motionphoto")) {
            score += 45;
        }
        if (lower.contains("video")) score += 15;
        if (lower.contains("stream") || lower.contains("play")) score += 10;
        if (lower.contains("live") || lower.contains("motion")) score += 8;

        if (hint.contains("mp4")) score += 35;
        else if (hint.contains("video") || hint.contains("play") || hint.contains("live")
                || hint.contains("motion") || hint.contains("stream")) score += 20;
        else if (hint.contains("url") || hint.contains("uri") || hint.contains("src")
                || hint.contains("json")) score += 8;

        if (hint.contains("cover") || hint.contains("thumb") || hint.contains("avatar")) {
            score -= 35;
        }

        if (livePhotoVersion >= 2 && score >= 20) {
            // Douyin v2 scheme: accept non-image video/model stream URLs broadly.
            score = Math.max(score, 60);
        }
        return score >= 50 ? score : 0;
    }

    private static void addLocalFileCandidate(File f, WalkState s) {
        if (f == null || s.localFiles.size() >= 48) return;
        String p = f.getAbsolutePath();
        for (File existing : s.localFiles) {
            if (existing.getPath().equals(p)) return;
        }
        s.localFiles.add(f);
    }

    private static boolean isLiveContainerName(String clsName) {
        String l = clsName.toLowerCase(Locale.US);
        return l.contains("textureview") || l.contains("surfaceview")
                || l.contains("livephoto") || l.contains("textureviewproxy")
                || l.contains("playerkitview") || l.contains("simplayerview");
    }

    static boolean isLivePlayerContainerName(String clsName) {
        return isLiveContainerName(clsName);
    }

    // ---------------------------------------------------------------------
    // Local MP4 verification & download helpers (same strict magic rules)
    // ---------------------------------------------------------------------

    private static Mp4Source tryLocalFile(File f) {
        if (f == null) return null;
        try {
            if (!f.isFile() || !f.canRead()) return null;
            long len = f.length();
            if (len < MIN_VIDEO_BYTES || len > MAX_VIDEO_BYTES) return null;
            byte[] head = readFileHead(f, 16);
            if (!isMp4(head, head != null ? head.length : 0)) return null;
            return new Mp4Source(f, null, f.getAbsolutePath());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] extractMp4FromByteBuffer(ByteBuffer src) {
        try {
            ByteBuffer dup = src.duplicate();
            int remaining = dup.remaining();
            if (remaining < MIN_VIDEO_BYTES || remaining > MAX_VIDEO_BYTES) return null;
            ByteBuffer headDup = dup.duplicate();
            if (headDup.remaining() < 16) return null;
            byte[] head = new byte[16];
            headDup.get(head);
            if (!isMp4(head, head.length)) return null;
            byte[] data = new byte[remaining];
            dup.get(data);
            return isMp4(data, data.length) ? data : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isMp4(byte[] data, int length) {
        if (data == null || length < 12 || data.length < 12) return false;
        if (data[4] != 'f' || data[5] != 't' || data[6] != 'y' || data[7] != 'p') return false;
        long boxSize = ((long) (data[0] & 0xFF) << 24) | ((long) (data[1] & 0xFF) << 16)
                | ((long) (data[2] & 0xFF) << 8) | (data[3] & 0xFFL);
        if (boxSize != 1L && boxSize < 16L) return false;
        String brand = new String(new byte[]{data[8], data[9], data[10], data[11]}, StandardCharsets.US_ASCII);
        return !("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                || "hevx".equals(brand) || "mif1".equals(brand) || "msf1".equals(brand)
                || "avif".equals(brand) || "avis".equals(brand));
    }

    private static Mp4Source downloadMp4(String urlStr, long deadlineWallMs) {
        HttpURLConnection conn = null;
        long start = System.currentTimeMillis();
        try {
            long budget = deadlineWallMs - start;
            if (budget <= 200L) return null;
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout((int) Math.min(2000L, Math.max(500L, budget)));
            conn.setReadTimeout((int) Math.min(2000L, Math.max(500L, budget)));
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                PortalLog.i(TAG, "screenrec-live http code=" + code + " url=" + shortUrl(urlStr));
                return null;
            }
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
                            PortalLog.i(TAG, "screenrec-live dl not ftyp url=" + shortUrl(urlStr));
                            return null;
                        }
                    }
                    out.write(buf, 0, n);
                }
                byte[] data = out.toByteArray();
                if (data.length < MIN_VIDEO_BYTES || !isMp4(data, data.length)) return null;
                return new Mp4Source(null, data, "download");
            }
        } catch (Throwable t) {
            PortalLog.i(TAG, "screenrec-live dl err " + t.getClass().getSimpleName()
                    + " url=" + shortUrl(urlStr));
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

    // ---------------------------------------------------------------------
    // Reflection plans & field caches
    // ---------------------------------------------------------------------

    private static FieldPlan getFieldPlan(Class<?> type, String stopSuperclassName) {
        String key = type.getName() + "@" + (stopSuperclassName != null ? stopSuperclassName : "");
        synchronized (sCompositePlanCache) {
            FieldPlan cached = sCompositePlanCache.get(key);
            if (cached != null) return cached;
        }
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            if (stopSuperclassName != null && c.getName().equals(stopSuperclassName)) break;
            if (c == View.class || c == ViewGroup.class || c == Activity.class) break;
            Field[] declared;
            try {
                declared = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : declared) {
                try {
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || f.isSynthetic()) continue;
                    Class<?> ft = f.getType();
                    if (!isAllowedFieldType(ft)) continue;
                    f.setAccessible(true);
                    fields.add(f);
                } catch (Throwable ignored) {
                }
            }
        }
        // Stable priority sort by field name relevance so URL/video/live fields come first.
        Collections.sort(fields, new Comparator<Field>() {
            @Override
            public int compare(Field a, Field b) {
                return Integer.compare(fieldPriority(a.getName()), fieldPriority(b.getName()));
            }
        });
        if (fields.size() > MAX_FIELDS_PER_CLASS) {
            fields = new ArrayList<>(fields.subList(0, MAX_FIELDS_PER_CLASS));
        }

        Method[] frescoGetters = new Method[0];
        if (isFrescoImageRequest(type.getName())) {
            List<Method> gms = new ArrayList<>();
            for (String mname : new String[]{"getSourceUri", "getSourceFile", "getUri"}) {
                try {
                    Method m = type.getMethod(mname);
                    m.setAccessible(true);
                    gms.add(m);
                } catch (Throwable ignored) {
                }
            }
            frescoGetters = gms.toArray(new Method[0]);
        }
        FieldPlan plan = new FieldPlan(fields.toArray(new Field[0]), frescoGetters);
        synchronized (sCompositePlanCache) {
            if (sCompositePlanCache.size() > 512) sCompositePlanCache.clear();
            sCompositePlanCache.put(key, plan);
        }
        return plan;
    }

    private static boolean isFrescoImageRequest(String cn) {
        return cn.contains("imagepipeline.request.ImageRequest");
    }

    private static boolean isAllowedFieldType(Class<?> ft) {
        if (ft.isPrimitive() || ft.isEnum() || ft == Class.class) return false;
        if (View.class.isAssignableFrom(ft) || android.content.Context.class.isAssignableFrom(ft)) {
            return false;
        }
        if (ft == android.graphics.drawable.Drawable.class
                || android.graphics.drawable.Drawable.class.isAssignableFrom(ft)) {
            return false;
        }
        if (ft.getName().startsWith("android.graphics.")) return false;
        if (android.os.Handler.class.isAssignableFrom(ft) || Runnable.class.isAssignableFrom(ft)) return false;
        if (Thread.class.isAssignableFrom(ft) || ClassLoader.class.isAssignableFrom(ft)) return false;
        if (android.content.Intent.class.isAssignableFrom(ft)
                || android.os.Bundle.class.isAssignableFrom(ft)) {
            return false;
        }
        if (ft == String.class || CharSequence.class.isAssignableFrom(ft)
                || ft == File.class || ft == Uri.class || ft == URL.class
                || java.util.List.class.isAssignableFrom(ft) || java.util.Map.class.isAssignableFrom(ft)
                || java.util.Set.class.isAssignableFrom(ft) || ft == ByteBuffer.class) {
            return true;
        }
        String n = ft.getName();
        if (n.startsWith("java.lang.") || n.startsWith("java.lang.reflect.")
                || n.startsWith("java.io.") || n.startsWith("java.nio.")
                || n.startsWith("android.") || n.startsWith("androidx.") && !isLifecycleValueHolder(n)) {
            return false;
        }
        return true;
    }

    private static boolean isLifecycleValueHolder(String typeName) {
        return typeName.contains("LiveData") || typeName.equals("androidx.lifecycle.ViewModelLazy");
    }

    private static int fieldPriority(String name) {
        String l = name.toLowerCase(Locale.US);
        for (int i = 0; i < PRIORITY_FIELD_KEYWORDS.length; i++) {
            if (l.equals(PRIORITY_FIELD_KEYWORDS[i])) return i * 10;
        }
        for (int i = 0; i < PRIORITY_FIELD_KEYWORDS.length; i++) {
            if (l.contains(PRIORITY_FIELD_KEYWORDS[i])) return i * 10 + 2;
        }
        return 1000;
    }

    private static String pathHint(String parent, String child) {
        String p = parent + "." + child;
        return p.length() <= 96 ? p : p.substring(p.length() - 96);
    }

    private static Field findFieldFast(Class<?> cls, String name) {
        Map<String, Field> map;
        synchronized (sFieldLookupCache) {
            map = sFieldLookupCache.get(cls);
            if (map == null) {
                map = new WeakHashMap<>();
                sFieldLookupCache.put(cls, map);
            }
        }
        synchronized (map) {
            Field cached = map.get(name);
            if (cached != null) return cached;
            Field found = null;
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    found = f;
                    break;
                } catch (NoSuchFieldException ignored) {
                } catch (Throwable ignored) {
                    break;
                }
            }
            if (found != null) map.put(name, found);
            return found;
        }
    }

    private static Object readBackingField(Object target, String[] names) {
        for (String n : names) {
            Field f = findFieldOnClass(target.getClass(), n);
            if (f != null) {
                try {
                    return f.get(target);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object readFieldDirect(Object target, String name) {
        try {
            Field f = target.getClass().getField(name);
            return f.get(target);
        } catch (Throwable ignored) {
            Field f = findFieldOnClass(target.getClass(), name);
            if (f != null) {
                try {
                    return f.get(target);
                } catch (Throwable ignoredInner) {
                }
            }
            return null;
        }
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

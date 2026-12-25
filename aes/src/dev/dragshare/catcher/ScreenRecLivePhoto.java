// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import android.app.Activity;
import android.net.Uri;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.SurfaceView;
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
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
        final String coverUrl;
        final List<String> coverUrls;

        Mp4Source(File file, byte[] bytes, String desc) {
            this(file, bytes, desc, null, null);
        }

        Mp4Source(File file, byte[] bytes, String desc, String coverUrl) {
            this(file, bytes, desc, coverUrl, null);
        }

        Mp4Source(File file, byte[] bytes, String desc, String coverUrl, List<String> coverUrls) {
            this.file = file;
            this.bytes = bytes;
            this.desc = desc;
            this.coverUrl = coverUrl;
            this.coverUrls = coverUrls;
        }

        Mp4Source withCoverUrls(List<String> urls) {
            return new Mp4Source(file, bytes, desc, coverUrl, urls);
        }
    }

    /** A single live model object (XHS NoteImage/LivePhotoInfo, Douyin ImageUrlStruct/Video)
     * whose MP4 URLs and cover URLs belong together — never mix URLs across two hits. */
    private static final class ModelHit {
        final List<String> mp4Urls = new ArrayList<>();
        final List<String> coverUrls = new ArrayList<>();
        final List<String> localPaths = new ArrayList<>();
        final List<String> contentUris = new ArrayList<>();
        String identity; // uri or fileId
        int minObjDepth;
        int listIndex = -1;
        int noteIndex = -1;
        boolean identityMatched;
        boolean positionMatched;

        ModelHit(int depth) {
            this.minObjDepth = depth;
        }
    }

    private static final java.util.concurrent.ThreadFactory sDaemonThreadFactory =
            new java.util.concurrent.ThreadFactory() {
                private final java.util.concurrent.atomic.AtomicInteger seq =
                        new java.util.concurrent.atomic.AtomicInteger();
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "hp-live-io-" + seq.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            };

    /** Fixed small pool for serial helpers; prevents unbounded thread growth. */
    private static final java.util.concurrent.ExecutorService sIoPool =
            java.util.concurrent.Executors.newFixedThreadPool(4, sDaemonThreadFactory);

    /** Dedicated bounded pool for parallel mirror races (<= 3 sockets per race). */
    private static final java.util.concurrent.ThreadPoolExecutor sRacePool =
            new java.util.concurrent.ThreadPoolExecutor(4, 10, 30L,
                    java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>(32),
                    sDaemonThreadFactory,
                    new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    /** Hard wall-clock bounded execution; interrupts and lets caller release resources on timeout. */
    static <T> T runHardTimeout(long timeoutMs, final java.util.concurrent.Callable<T> task) {
        if (timeoutMs <= 0L) return null;
        final java.util.concurrent.Future<T> fut = sIoPool.submit(task);
        try {
            return fut.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            fut.cancel(true);
            return null;
        }
    }

    private static final Map<String, Long> sFailedHostUntil = new java.util.concurrent.ConcurrentHashMap<>();

    private static String extractHost(String url) {
        try {
            String s = url;
            int p = s.indexOf("://");
            if (p >= 0) s = s.substring(p + 3);
            int slash = s.indexOf('/');
            if (slash > 0) s = s.substring(0, slash);
            return s.toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isHostCoolingDown(String url) {
        String h = extractHost(url);
        Long until = sFailedHostUntil.get(h);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            sFailedHostUntil.remove(h);
            return false;
        }
        return true;
    }

    private static void markHostHttpRejected(String url) {
        String h = extractHost(url);
        if (!h.isEmpty()) sFailedHostUntil.put(h, System.currentTimeMillis() + 30_000L);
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
        boolean collectModels;
        boolean allowBareVideo;
        final List<ModelHit> modelHits = new ArrayList<>();
        final IdentityHashMap<Object, Boolean> modelSeen = new IdentityHashMap<>();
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
        return findMp4(ctx, liveView, coverView, activity, livePhotoVersion, deadlineMs,
                -1, -1, liveView instanceof TextureView || liveView instanceof SurfaceView);
    }

    /** Pre-built once-per-snapshot Activity + recursive Fragment Live Photo model index. */
    static final class PageModelIndex {
        final List<ModelHit> hits;

        PageModelIndex(List<ModelHit> hits) {
            this.hits = hits != null ? hits : Collections.<ModelHit>emptyList();
        }
    }

    static PageModelIndex buildPageModelIndex(Activity activity, int livePhotoVersion) {
        if (activity == null) return new PageModelIndex(Collections.<ModelHit>emptyList());
        long now = SystemClock.uptimeMillis();
        WalkState s = new WalkState(livePhotoVersion, now + 180L);
        s.collectModels = true;
        s.allowBareVideo = false;
        s.phaseDeadlineUptime = now + 150L;
        seedXhsNoteDetailDirect(s, activity);
        scanCustomFieldsOf(s, activity, android.app.Activity.class.getName(), "act", 1, 40);
        collectFragmentsOfActivity(s, activity);
        runObjectWalk(s, 640);
        s.collectModels = false;
        pruneEmptyModelHits(s.modelHits);
        mergeOverlappingModelHits(s.modelHits);
        return new PageModelIndex(new ArrayList<>(s.modelHits));
    }

    /** Zero-network deterministic probe result returned immediately for instant Live badge UI. */
    static final class ProbeResult {
        final Mp4Source localMp4;
        final List<String> mp4Urls;
        final List<String> coverUrls;
        final String desc;

        ProbeResult(Mp4Source localMp4, List<String> mp4Urls, List<String> coverUrls, String desc) {
            this.localMp4 = localMp4;
            this.mp4Urls = mp4Urls != null ? mp4Urls : Collections.<String>emptyList();
            this.coverUrls = coverUrls != null ? coverUrls : Collections.<String>emptyList();
            this.desc = desc;
        }
    }

    /**
     * Strictly zero-network Live Photo probe (cloud-rule direct paths + viewTokens
     * from Fresco seed + local XHS preload cache). Runs before any remote downloads
     * so HyperPortal can light up the "实况" badge in milliseconds.
     */
    static ProbeResult probeLiveMeta(android.content.Context ctx, View liveView, View coverView,
                                     Activity activity, int livePhotoVersion,
                                     int adapterPosition, int currentPageIndex,
                                     boolean allowBroadSearch, PageModelIndex pageIndex,
                                     List<String> seedUrls) {
        if (liveView == null) return null;
        long startUptime = SystemClock.uptimeMillis();
        Set<String> viewTokens = buildViewTokens(liveView, coverView, seedUrls);

        ModelHit bestHit = null;
        boolean trusted = false;
        String hitSource = null;

        // 0. Cloud-rule direct extractors (OPPO rule.db id=69 / id=70).
        if (livePhotoVersion >= 2) {
            ModelHit horizonHit = tryExtractDouyinHorizonHit(liveView, livePhotoVersion, viewTokens);
            if (horizonHit != null) {
                bestHit = horizonHit;
                trusted = true;
                hitSource = "dy-horizon";
            }
            if (!trusted) {
                ModelHit commentHit = tryExtractDouyinCommentItemHit(liveView, livePhotoVersion, viewTokens);
                if (commentHit != null) {
                    bestHit = commentHit;
                    trusted = true;
                    hitSource = "dy-comment";
                }
            }
        }

        WalkState s = new WalkState(livePhotoVersion, startUptime + 110L);
        s.allowBareVideo = allowBroadSearch;

        // 1. Strict view-own scope (e.g. XHS CommentSinglePictureView).
        if (!trusted) {
            WalkState sOwn = new WalkState(livePhotoVersion, SystemClock.uptimeMillis() + 50L);
            sOwn.collectModels = true;
            sOwn.allowBareVideo = allowBroadSearch;
            sOwn.phaseDeadlineUptime = SystemClock.uptimeMillis() + 40L;
            enqueueViewTagsAndFields(sOwn, liveView, "lv", 0);
            if (coverView != null && coverView != liveView) {
                enqueueViewTags(sOwn, coverView, "cv", 0);
                scanCustomFieldsOf(sOwn, coverView, View.class.getName(), "cvf", 0, 20);
            }
            runObjectWalk(sOwn, 160);
            sOwn.collectModels = false;
            pruneEmptyModelHits(sOwn.modelHits);
            mergeOverlappingModelHits(sOwn.modelHits);
            if (!sOwn.modelHits.isEmpty()) {
                ModelHit ownHit = selectModelHit(sOwn.modelHits, viewTokens, adapterPosition, currentPageIndex);
                if (ownHit != null && (sOwn.modelHits.size() <= 1
                        || ownHit.identityMatched || ownHit.positionMatched)) {
                    bestHit = ownHit;
                    trusted = true;
                    hitSource = "view-own";
                    s.modelHits.addAll(sOwn.modelHits);
                }
            }
        }

        // 2. Card-local scope.
        if (!trusted) {
            View cardRoot = findCardRoot(liveView);
            s.collectModels = true;
            s.allowBareVideo = allowBroadSearch;
            seedCardScopedRoots(s, liveView, coverView, cardRoot);
            s.phaseDeadlineUptime = SystemClock.uptimeMillis() + 75L;
            runObjectWalk(s, 320);
            s.collectModels = false;
            pruneEmptyModelHits(s.modelHits);
            mergeOverlappingModelHits(s.modelHits);
            ModelHit cand = selectModelHit(s.modelHits, viewTokens, adapterPosition, currentPageIndex);
            if (cand != null && (s.modelHits.size() <= 1
                    || cand.identityMatched || cand.positionMatched)) {
                bestHit = cand;
                trusted = true;
                hitSource = "card";
            }
        }

        // 3. Exact URL token / hex-id match against pre-built PageModelIndex (XHS NoteDetailActivity etc.).
        if ((!trusted || bestHit == null) && !viewTokens.isEmpty()) {
            List<ModelHit> identityHits = new ArrayList<>();
            if (pageIndex != null) {
                for (ModelHit mh : pageIndex.hits) {
                    if (hitMatchesTokens(mh, viewTokens)) identityHits.add(mh);
                }
            }
            mergeOverlappingModelHits(identityHits);
            if (identityHits.size() == 1) {
                bestHit = identityHits.get(0);
                bestHit.identityMatched = true;
                trusted = true;
                hitSource = "page-token";
            }
        }

        if (trusted && bestHit != null) {
            List<String> coverUrls = new ArrayList<>(bestHit.coverUrls);
            List<String> mp4Urls = pickBestModelMp4Urls(bestHit, livePhotoVersion, 4);
            Mp4Source localMp4 = null;
            for (String lp : bestHit.localPaths) {
                Mp4Source fromFile = tryLocalFile(fileFromPathString(lp));
                if (fromFile != null) {
                    localMp4 = fromFile.withCoverUrls(coverUrls);
                    hitSource = hitSource + "+local";
                    break;
                }
            }
            if (localMp4 == null && ctx != null) {
                for (String uriStr : bestHit.contentUris) {
                    Mp4Source fromUri = readContentUriMp4(ctx, uriStr, 800L);
                    if (fromUri != null) {
                        localMp4 = fromUri.withCoverUrls(coverUrls);
                        hitSource = hitSource + "+curi";
                        break;
                    }
                }
            }
            if (localMp4 == null) {
                int localProbes = 0;
                for (File f : s.localFiles) {
                    if (localProbes++ >= 8) break;
                    Mp4Source fromFile = tryLocalFile(f);
                    if (fromFile != null) {
                        localMp4 = fromFile.withCoverUrls(coverUrls);
                        hitSource = hitSource + "+cardfile";
                        break;
                    }
                }
            }
            if (localMp4 == null && ctx != null && !mp4Urls.isEmpty()) {
                Mp4Source cached = tryXhsPreloadCache(ctx, mp4Urls);
                if (cached != null) {
                    localMp4 = cached.withCoverUrls(coverUrls);
                    hitSource = hitSource + "+xhs-cache";
                }
            }
            if (localMp4 != null || !mp4Urls.isEmpty()) {
                PortalLog.i(TAG, "screenrec-live probe hit src=" + hitSource
                        + " local=" + (localMp4 != null) + " urls=" + mp4Urls.size()
                        + " covers=" + coverUrls.size() + " tokens=" + viewTokens.size()
                        + " tookMs=" + (SystemClock.uptimeMillis() - startUptime));
                return new ProbeResult(localMp4, mp4Urls, coverUrls, hitSource);
            }
        }

        // 4. Broad surface-only fallback (real TextureView / SurfaceView only, still ZERO network).
        if (allowBroadSearch && SystemClock.uptimeMillis() < startUptime + 160L) {
            WalkState sb = new WalkState(livePhotoVersion, startUptime + 160L);
            sb.allowBareVideo = true;
            seedViewLocalRoots(sb, liveView, coverView);
            seedBroadRoots(sb, liveView, coverView, activity);
            runObjectWalk(sb, MAX_OBJECT_NODES);
            Mp4Source localMp4 = null;
            if (sb.foundBytesInMemory != null) {
                localMp4 = new Mp4Source(null, sb.foundBytesInMemory, "memory");
            }
            if (localMp4 == null) {
                int probes = 0;
                for (File f : sb.localFiles) {
                    if (probes++ >= 20) break;
                    localMp4 = tryLocalFile(f);
                    if (localMp4 != null) break;
                }
            }
            if (localMp4 == null) {
                int probes = 0;
                for (String lp : sb.localPaths) {
                    if (probes++ >= 20) break;
                    localMp4 = tryLocalFile(fileFromPathString(lp));
                    if (localMp4 != null) break;
                }
            }
            List<String> broadUrls = new ArrayList<>();
            Collections.sort(sb.urls, new Comparator<UrlCandidate>() {
                @Override
                public int compare(UrlCandidate a, UrlCandidate b) {
                    return Integer.compare(b.score, a.score);
                }
            });
            for (UrlCandidate uc : sb.urls) {
                if (broadUrls.size() >= 3) break;
                if (!looksLikeImageUrl(uc.url.toLowerCase(Locale.US)) && !broadUrls.contains(uc.url)) {
                    broadUrls.add(uc.url);
                }
            }
            if (localMp4 == null && ctx != null && !broadUrls.isEmpty()) {
                localMp4 = tryXhsPreloadCache(ctx, broadUrls);
            }
            if (localMp4 != null || !broadUrls.isEmpty()) {
                PortalLog.i(TAG, "screenrec-live probe broad local=" + (localMp4 != null)
                        + " urls=" + broadUrls.size() + " tokens=" + viewTokens.size()
                        + " tookMs=" + (SystemClock.uptimeMillis() - startUptime));
                return new ProbeResult(localMp4, broadUrls, null, "broad");
            }
        }

        PortalLog.i(TAG, "screenrec-live probe miss liveView=" + liveView.getClass().getSimpleName()
                + " modelGroups=" + s.modelHits.size() + " trusted=" + trusted
                + " adapterPos=" + adapterPosition + " pageIdx=" + currentPageIndex
                + " tokens=" + viewTokens.size()
                + " pageHits=" + (pageIndex != null ? pageIndex.hits.size() : -1)
                + " tookMs=" + (SystemClock.uptimeMillis() - startUptime));
        return null;
    }

    /** Cloud-rule direct extractor for Douyin FlowPageActivity HorizonViewPager (rule.db id=69). */
    private static ModelHit tryExtractDouyinHorizonHit(View start, int livePhotoVersion, Set<String> viewTokens) {
        try {
            ViewParent p = start.getParent();
            ViewGroup hvp = null;
            for (int i = 0; p instanceof ViewGroup && i < 10; i++) {
                ViewGroup g = (ViewGroup) p;
                String cn = g.getClass().getName();
                if (cn.contains("HorizonViewPager")) {
                    hvp = g;
                    break;
                }
                if (cn.contains("ViewPager2")) {
                    int cur = invokeIntMethod(g, "getCurrentItem", -1);
                    if (cur >= 0) {
                        for (int c = 0; c < g.getChildCount(); c++) {
                            View ch = g.getChildAt(c);
                            if (ch instanceof ViewGroup && isRecyclerViewClass(ch.getClass())) {
                                try {
                                    Object vh = ch.getClass().getMethod("findViewHolderForAdapterPosition", int.class).invoke(ch, cur);
                                    Object iv = vh != null ? readFieldDirect(vh, "itemView") : null;
                                    if (iv instanceof View) hvp = findDescendantByClassName((View) iv, "HorizonViewPager", 4);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                    if (hvp != null) break;
                }
                p = g.getParent();
            }
            if (hvp == null) return null;
            int cur = invokeIntMethod(hvp, "getCurrentItem", -1);
            Object adapter = hvp.getClass().getMethod("getAdapter").invoke(hvp);
            if (adapter == null) return null;
            FieldPlan plan = getFieldPlan(adapter.getClass(), "androidx.recyclerview.widget.RecyclerView$Adapter");
            for (int i = 0; i < Math.min(plan.fields.length, 20); i++) {
                Field f = plan.fields[i];
                if (!List.class.isAssignableFrom(f.getType())) continue;
                Object listObj = f.get(adapter);
                if (!(listObj instanceof List)) continue;
                List<?> list = (List<?>) listObj;
                if (list.isEmpty()) continue;
                ModelHit tokenMatch = null;
                ModelHit curMatch = null;
                for (int idx = 0; idx < Math.min(list.size(), 30); idx++) {
                    Object elem = list.get(idx);
                    if (elem == null) continue;
                    Object urlStruct = readFieldDirect(elem, "urlStruct");
                    if (urlStruct == null) urlStruct = elem;
                    Object videoObj = readFieldDirect(urlStruct, "video");
                    if (videoObj == null) videoObj = readFieldDirect(urlStruct, "liveVideo");
                    if (videoObj == null || videoObj instanceof String) continue;
                    ModelHit mh = new ModelHit(0);
                    mh.listIndex = idx;
                    collectVideoMp4Urls(videoObj, mh.mp4Urls, livePhotoVersion);
                    if (mh.mp4Urls.isEmpty()) continue;
                    addListStringsFromField(urlStruct, "urlList", mh.coverUrls, true);
                    addListStringsFromField(urlStruct, "watermarkFreeDownloadUrlList", mh.coverUrls, true);
                    Object uri = readFieldDirect(urlStruct, "uri");
                    if (uri instanceof String && !((String) uri).isEmpty()) mh.identity = (String) uri;
                    if (idx == cur) curMatch = mh;
                    if (!viewTokens.isEmpty() && hitMatchesTokens(mh, viewTokens)) {
                        mh.identityMatched = true;
                        tokenMatch = mh;
                        break;
                    }
                }
                if (tokenMatch != null) return tokenMatch;
                if (curMatch != null && (start instanceof TextureView || start instanceof SurfaceView)) {
                    return curMatch;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ViewGroup findDescendantByClassName(View root, String nameSubstr, int maxDepth) {
        if (root == null || maxDepth < 0) return null;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            if (vg.getClass().getName().contains(nameSubstr)) return vg;
            for (int i = 0; i < Math.min(vg.getChildCount(), 8); i++) {
                ViewGroup hit = findDescendantByClassName(vg.getChildAt(i), nameSubstr, maxDepth - 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    /** Cloud-rule direct extractor for Douyin CommentRecyclerView item (rule.db id=70 pattern). */
    private static ModelHit tryExtractDouyinCommentItemHit(View start, int livePhotoVersion, Set<String> viewTokens) {
        try {
            View child = start;
            ViewParent p = start.getParent();
            for (int i = 0; p instanceof ViewGroup && i < 16; i++) {
                ViewGroup g = (ViewGroup) p;
                if (isRecyclerViewClass(g.getClass())) {
                    ModelHit hit = extractCommentHitFromRecyclerView(g, child, livePhotoVersion, viewTokens);
                    if (hit != null) return hit;
                }
                child = g;
                p = g.getParent();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ModelHit extractCommentHitFromRecyclerView(ViewGroup rv, View itemView,
                                                              int livePhotoVersion, Set<String> viewTokens) {
        Object vh = null;
        try {
            vh = rv.getClass().getMethod("getChildViewHolder", View.class).invoke(rv, itemView);
        } catch (Throwable ignored) {
        }
        if (vh == null) {
            try {
                ViewGroup.LayoutParams lp = itemView.getLayoutParams();
                if (lp != null) vh = readFieldDirect(lp, "mViewHolder");
            } catch (Throwable ignored) {
            }
        }
        int pos = -1;
        if (vh != null) {
            pos = invokeIntMethod(vh, "getBindingAdapterPosition", -1);
            if (pos < 0) pos = invokeIntMethod(vh, "getAdapterPosition", -1);
        }
        WalkState s = new WalkState(livePhotoVersion, SystemClock.uptimeMillis() + 35L);
        s.collectModels = true;
        s.allowBareVideo = false;
        if (vh != null) {
            scanCustomFieldsOf(s, vh, "androidx.recyclerview.widget.RecyclerView$ViewHolder", "dyvh", 0, 24);
        }
        try {
            Object adapter = rv.getClass().getMethod("getAdapter").invoke(rv);
            if (adapter != null && pos >= 0) {
                scanAdapterLists(s, adapter, pos, "dyad");
            }
        } catch (Throwable ignored) {
        }
        runObjectWalk(s, 140);
        s.collectModels = false;
        pruneEmptyModelHits(s.modelHits);
        mergeOverlappingModelHits(s.modelHits);
        if (!s.modelHits.isEmpty()) {
            ModelHit best = selectModelHit(s.modelHits, viewTokens, pos, -1);
            if (best != null && (best.identityMatched || s.modelHits.size() == 1)) {
                return best;
            }
        }

        // Fallback: scan attached child ViewHolders on this RecyclerView and match strictly by viewTokens.
        if (viewTokens != null && !viewTokens.isEmpty()) {
            WalkState sr = new WalkState(livePhotoVersion, SystemClock.uptimeMillis() + 45L);
            sr.collectModels = true;
            sr.allowBareVideo = false;
            int count = Math.min(rv.getChildCount(), 16);
            for (int c = 0; c < count && !sr.timeExpired(); c++) {
                View ch = rv.getChildAt(c);
                if (ch == null) continue;
                Object cvh = null;
                try {
                    cvh = rv.getClass().getMethod("getChildViewHolder", View.class).invoke(rv, ch);
                } catch (Throwable ignored) {
                }
                if (cvh == null) {
                    try {
                        ViewGroup.LayoutParams lp = ch.getLayoutParams();
                        if (lp != null) cvh = readFieldDirect(lp, "mViewHolder");
                    } catch (Throwable ignored) {
                    }
                }
                if (cvh != null) {
                    scanCustomFieldsOf(sr, cvh, "androidx.recyclerview.widget.RecyclerView$ViewHolder", "dycvh" + c, 0, 20);
                }
            }
            runObjectWalk(sr, 240);
            sr.collectModels = false;
            pruneEmptyModelHits(sr.modelHits);
            mergeOverlappingModelHits(sr.modelHits);
            if (!sr.modelHits.isEmpty()) {
                List<ModelHit> tokenHits = new ArrayList<>();
                for (ModelHit mh : sr.modelHits) {
                    if (hitMatchesTokens(mh, viewTokens)) {
                        mh.identityMatched = true;
                        tokenHits.add(mh);
                    }
                }
                mergeOverlappingModelHits(tokenHits);
                if (tokenHits.size() == 1) {
                    return tokenHits.get(0);
                }
            }
        }
        return null;
    }

    private static void scanAdapterLists(WalkState s, Object adapter, int pos, String prefix) {
        if (adapter == null || pos < 0) return;
        try {
            FieldPlan plan = getFieldPlan(adapter.getClass(), "androidx.recyclerview.widget.RecyclerView$Adapter");
            for (int i = 0; i < Math.min(plan.fields.length, 24); i++) {
                Field f = plan.fields[i];
                Object val = f.get(adapter);
                if (val == null) continue;
                if (val instanceof List) {
                    List<?> list = (List<?>) val;
                    if (pos < list.size()) {
                        Object item = list.get(pos);
                        if (item != null) {
                            scanValue(item, 0, prefix + "." + f.getName() + "[" + pos + "]", s);
                        }
                    }
                } else if (!(val instanceof View) && !(val instanceof String)
                        && !isSkippedObjectClass(val.getClass().getName())) {
                    // 1-hop wrapper lookup (e.g. ListAdapter/AsyncListDiffer or custom data holder).
                    FieldPlan innerPlan = getFieldPlan(val.getClass(), null);
                    for (int j = 0; j < Math.min(innerPlan.fields.length, 16); j++) {
                        Field inf = innerPlan.fields[j];
                        if (!List.class.isAssignableFrom(inf.getType())) continue;
                        try {
                            Object innerVal = inf.get(val);
                            if (innerVal instanceof List) {
                                List<?> list = (List<?>) innerVal;
                                if (pos < list.size()) {
                                    Object item = list.get(pos);
                                    if (item != null) {
                                        scanValue(item, 0, prefix + "." + f.getName() + "." + inf.getName() + "[" + pos + "]", s);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        if (s.timeExpired()) return;
                    }
                }
                if (s.timeExpired()) return;
            }
        } catch (Throwable ignored) {
        }
    }

    /** Cloud-rule direct seeder for XHS NoteDetailActivity -> finishInterceptor -> noteFeed (rule.db id=71). */
    private static void seedXhsNoteDetailDirect(WalkState s, Activity activity) {
        if (activity == null || !activity.getClass().getName().contains("NoteDetailActivity")) return;
        try {
            Object interceptor = readFieldDirect(activity, "finishInterceptor");
            if (interceptor == null) return;
            Object repo = readFieldDirect(interceptor, "e");
            if (repo == null) return;
            Object holder = readFieldDirect(repo, "u");
            if (holder == null) return;
            Object noteFeed = readFieldDirect(holder, "d");
            if (noteFeed == null) return;
            Object nf = readFieldDirect(noteFeed, "noteFeed");
            if (nf == null) nf = noteFeed;
            Object imageList = readFieldDirect(nf, "imageList");
            if (imageList == null) imageList = readFieldDirect(nf, "imagesList");
            if (imageList != null) {
                scanValue(imageList, 0, "xhs.direct.imageList", s);
            }
        } catch (Throwable ignored) {
        }
    }

    static Mp4Source findMp4(android.content.Context ctx, View liveView, View coverView,
                             Activity activity, int livePhotoVersion, long deadlineMs,
                             int adapterPosition, int currentPageIndex,
                             boolean allowBroadSearch) {
        return findMp4(ctx, liveView, coverView, activity, livePhotoVersion, deadlineMs,
                adapterPosition, currentPageIndex, allowBroadSearch, null);
    }

    static Mp4Source findMp4(android.content.Context ctx, View liveView, View coverView,
                             Activity activity, int livePhotoVersion, long deadlineMs,
                             int adapterPosition, int currentPageIndex,
                             boolean allowBroadSearch, PageModelIndex pageIndex) {
        long overallStartMs = System.currentTimeMillis();
        long walkStartUptime = SystemClock.uptimeMillis();
        long overallWalkDeadline = walkStartUptime + WALK_BUDGET_MS + 60L;
        long nowWall = System.currentTimeMillis();
        if (nowWall >= deadlineMs || liveView == null) return null;
        // Hard cap per candidate well inside session TTL; Bridge passes its own cap too.
        long effectiveDeadline = Math.min(deadlineMs, nowWall + 8200L);

        WalkState s = new WalkState(livePhotoVersion, overallWalkDeadline);
        Set<String> viewTokens = buildViewTokens(liveView, coverView);

        // Phase 0a: strict view-own scope (liveView + coverView tags/fields ONLY).
        // Prevents card/RecyclerView sibling items from polluting a single view-owned model
        // (e.g. XHS CommentSinglePictureView holding its own CommentPictureInfo).
        ModelHit bestHit = null;
        boolean trusted = false;
        WalkState sOwn = new WalkState(livePhotoVersion, SystemClock.uptimeMillis() + 55L);
        sOwn.collectModels = true;
        sOwn.phaseDeadlineUptime = SystemClock.uptimeMillis() + 45L;
        if (liveView != null) enqueueViewTagsAndFields(sOwn, liveView, "lv", 0);
        if (coverView != null && coverView != liveView) {
            enqueueViewTags(sOwn, coverView, "cv", 0);
            scanCustomFieldsOf(sOwn, coverView, View.class.getName(), "cvf", 0, 20);
        }
        runObjectWalk(sOwn, 160);
        sOwn.collectModels = false;
        pruneEmptyModelHits(sOwn.modelHits);
        mergeOverlappingModelHits(sOwn.modelHits);
        if (!sOwn.modelHits.isEmpty()) {
            ModelHit ownHit = selectModelHit(sOwn.modelHits, viewTokens, adapterPosition, currentPageIndex);
            boolean ownTrusted = ownHit != null && (sOwn.modelHits.size() <= 1
                    || ownHit.identityMatched || ownHit.positionMatched);
            if (ownTrusted) {
                bestHit = ownHit;
                trusted = true;
                s.modelHits.addAll(sOwn.modelHits);
            }
        }

        // Phase 0b: card-local scoped model matching (cardRoot + RV ViewHolder/Adapter or VP).
        if (!trusted) {
            View cardRoot = findCardRoot(liveView);
            s.collectModels = true;
            seedCardScopedRoots(s, liveView, coverView, cardRoot);
            s.phaseDeadlineUptime = SystemClock.uptimeMillis() + 90L;
            runObjectWalk(s, 320);
            s.collectModels = false;
            pruneEmptyModelHits(s.modelHits);
            mergeOverlappingModelHits(s.modelHits);

            bestHit = selectModelHit(s.modelHits, viewTokens, adapterPosition, currentPageIndex);
            trusted = bestHit != null && (s.modelHits.size() <= 1
                    || bestHit.identityMatched || bestHit.positionMatched);
        }

        // Phase 0b: exact URL token/hex-id match against ancestor/Activity models.
        // Reuses shared PageModelIndex when available to avoid repeating full Activity BFS.
        if ((!trusted || bestHit == null) && !viewTokens.isEmpty()) {
            List<ModelHit> identityHits = new ArrayList<>();
            if (pageIndex != null) {
                for (ModelHit mh : pageIndex.hits) {
                    if (hitMatchesTokens(mh, viewTokens)) identityHits.add(mh);
                }
            }
            if (identityHits.isEmpty()) {
                WalkState s0b = new WalkState(livePhotoVersion,
                        SystemClock.uptimeMillis() + (pageIndex != null ? 80L : 120L));
                s0b.collectModels = true;
                s0b.phaseDeadlineUptime = SystemClock.uptimeMillis() + (pageIndex != null ? 70L : 110L);
                collectAncestorFields(s0b, liveView, 5);
                if (coverView != null && coverView != liveView) collectAncestorFields(s0b, coverView, 4);
                if (pageIndex == null) {
                    seedBroadRoots(s0b, liveView, coverView, activity);
                    runObjectWalk(s0b, 520);
                } else {
                    runObjectWalk(s0b, 260);
                }
                s0b.collectModels = false;
                pruneEmptyModelHits(s0b.modelHits);
                mergeOverlappingModelHits(s0b.modelHits);
                for (ModelHit mh : s0b.modelHits) {
                    if (hitMatchesTokens(mh, viewTokens)) identityHits.add(mh);
                }
            }
            mergeOverlappingModelHits(identityHits);
            if (identityHits.size() == 1) {
                bestHit = identityHits.get(0);
                bestHit.identityMatched = true;
                trusted = true;
            }
        }

        List<String> coverUrls = bestHit != null ? bestHit.coverUrls : null;
        String coverUrlHint = bestHit != null ? firstNonEmpty(bestHit.coverUrls) : null;
        List<String> candidateMp4Urls = trusted && bestHit != null
                ? pickBestModelMp4Urls(bestHit, livePhotoVersion, 4) : new ArrayList<String>();

        // 1. Local cache on model paths (zero network IO).
        if (bestHit != null) {
            for (String lp : bestHit.localPaths) {
                if (System.currentTimeMillis() > effectiveDeadline) break;
                Mp4Source fromFile = tryLocalFile(fileFromPathString(lp));
                if (fromFile != null) {
                    Mp4Source res = fromFile.withCoverUrls(coverUrls);
                    logFound(res, livePhotoVersion, walkStartUptime, "model-local");
                    return res;
                }
            }
            for (String uriStr : bestHit.contentUris) {
                long now = System.currentTimeMillis();
                if (now >= effectiveDeadline) break;
                Mp4Source fromUri = readContentUriMp4(ctx, uriStr, Math.min(1200L, effectiveDeadline - now));
                if (fromUri != null) {
                    Mp4Source res = fromUri.withCoverUrls(coverUrls);
                    logFound(res, livePhotoVersion, walkStartUptime, "model-curi");
                    return res;
                }
            }
        }

        // Card-local File objects (tag holds a local File directly).
        int localProbes0 = 0;
        for (File f : s.localFiles) {
            if (System.currentTimeMillis() > effectiveDeadline || localProbes0++ >= 8) break;
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                Mp4Source res = fromFile.withCoverUrls(coverUrls);
                logFound(res, livePhotoVersion, walkStartUptime, "card-file");
                return res;
            }
        }

        // 2. XHS live_photo_netcache preload cache (local file, zero network, works even
        //    for thumbnails whose model lived in Activity/Fragment). Try trusted model
        //    URLs first; for broad-surface anchors try any .mp4 URL already seen on card.
        List<String> cacheProbeUrls = new ArrayList<>(candidateMp4Urls);
        if (allowBroadSearch && cacheProbeUrls.size() < 4) {
            for (UrlCandidate uc : s.urls) {
                if (cacheProbeUrls.size() >= 4) break;
                if (uc.url.toLowerCase(Locale.US).contains(".mp4") && !cacheProbeUrls.contains(uc.url)) {
                    cacheProbeUrls.add(uc.url);
                }
            }
        }
        if (ctx != null && !cacheProbeUrls.isEmpty()) {
            Mp4Source cached = tryXhsPreloadCache(ctx, cacheProbeUrls);
            if (cached != null) {
                Mp4Source res = cached.withCoverUrls(coverUrls);
                logFound(res, livePhotoVersion, walkStartUptime, "xhs-preload-cache");
                return res;
            }
        }

        // 3. Parallel mirror race for trusted model MP4 URLs (<=3 URLs concurrently,
        //    first complete MP4 wins; respects real TUN/proxy TTFB ~1-2.5s).
        if (ctx != null && !candidateMp4Urls.isEmpty()) {
            long raceBudget = Math.min(5600L, effectiveDeadline - System.currentTimeMillis());
            Mp4Source raced = raceDownloadMp4(candidateMp4Urls, raceBudget);
            if (raced != null) {
                Mp4Source res = raced.withCoverUrls(coverUrls);
                logFound(res, livePhotoVersion, walkStartUptime, "model-race");
                return res;
            }
        }

        // Thumbnails never use global page URLs (would pair sibling videos with wrong covers).
        if (!allowBroadSearch) {
            PortalLog.i(TAG, "screenrec-live local-only miss liveView="
                    + (liveView != null ? liveView.getClass().getSimpleName() : "null")
                    + " modelGroups=" + s.modelHits.size()
                    + " trusted=" + trusted
                    + " adapterPos=" + adapterPosition + " pageIdx=" + currentPageIndex
                    + " urlsInBest=" + (bestHit != null ? bestHit.mp4Urls.size() : 0)
                    + " tokens=" + viewTokens.size()
                    + " pageHits=" + (pageIndex != null ? pageIndex.hits.size() : -1)
                    + " totalMs=" + (System.currentTimeMillis() - overallStartMs));
            return null;
        }

        // Phase 1: item-local generic walk (tags & fields on view and nearby ancestors).
        if (SystemClock.uptimeMillis() < overallWalkDeadline) {
            s.clearQueues();
            s.phaseDeadlineUptime = Math.min(overallWalkDeadline, SystemClock.uptimeMillis() + 60L);
            seedViewLocalRoots(s, liveView, coverView);
            runObjectWalk(s, MAX_OBJECT_NODES);
            if (s.foundBytesInMemory != null) {
                Mp4Source res = new Mp4Source(null, s.foundBytesInMemory, "memory", coverUrlHint);
                logFound(res, livePhotoVersion, walkStartUptime, "bytes");
                return res;
            }
        }

        // Phase 2: broader roots (ancestor custom fields, Activity & Fragment model fields).
        if (SystemClock.uptimeMillis() < overallWalkDeadline
                && System.currentTimeMillis() < effectiveDeadline) {
            s.clearQueues();
            s.phaseDeadlineUptime = overallWalkDeadline;
            seedBroadRoots(s, liveView, coverView, activity);
            runObjectWalk(s, MAX_OBJECT_NODES);
            if (s.foundBytesInMemory != null) {
                Mp4Source res = new Mp4Source(null, s.foundBytesInMemory, "memory", coverUrlHint);
                logFound(res, livePhotoVersion, walkStartUptime, "bytes");
                return res;
            }
        }

        // Pass 2 (local disk): ftyp magic probes on remaining local File / path candidates.
        int probes = 0;
        for (File f : s.localFiles) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                Mp4Source res = new Mp4Source(fromFile.file, fromFile.bytes, fromFile.desc, coverUrlHint);
                logFound(res, livePhotoVersion, walkStartUptime, "file");
                return res;
            }
        }
        for (String path : s.localPaths) {
            if (System.currentTimeMillis() > effectiveDeadline || probes >= MAX_LOCAL_FILE_PROBES) break;
            probes++;
            File f = fileFromPathString(path);
            Mp4Source fromFile = tryLocalFile(f);
            if (fromFile != null) {
                Mp4Source res = new Mp4Source(fromFile.file, fromFile.bytes, fromFile.desc, coverUrlHint);
                logFound(res, livePhotoVersion, walkStartUptime, "path");
                return res;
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
                if (isHostCoolingDown(uc.url)) continue;
                tried++;
                Mp4Source dl = downloadMp4(uc.url, Math.min(effectiveDeadline, now + PER_DOWNLOAD_TIMEOUT_MS));
                if (dl != null) {
                    Mp4Source res = new Mp4Source(dl.file, dl.bytes,
                            "url#" + tried + " score=" + uc.score, coverUrlHint);
                    logFound(res, livePhotoVersion, walkStartUptime, "url");
                    return res;
                } else {
                    PortalLog.i(TAG, "screenrec-live dl fail score=" + uc.score
                            + " url=" + shortUrl(uc.url));
                }
            }
        }

        StringBuilder diag = new StringBuilder();
        int shown = 0;
        for (String u : s.diagRejectedUrls) {
            if (shown++ >= 4) break;
            diag.append(" [").append(shortUrl(u)).append("]");
        }
        PortalLog.i(TAG, "screenrec-live mp4 miss liveView="
                + (liveView != null ? liveView.getClass().getSimpleName() : "null")
                + " act=" + (activity != null ? activity.getClass().getSimpleName() : "null")
                + " v=" + livePhotoVersion + " models=" + s.modelHits.size()
                + " objNodes=" + s.objectNodes
                + " strings=" + s.stringsScanned + " urls=" + s.urls.size()
                + " localFiles=" + s.localFiles.size() + " localPaths=" + s.localPaths.size()
                + " walkMs=" + (SystemClock.uptimeMillis() - walkStartUptime)
                + " totalMs=" + (System.currentTimeMillis() - overallStartMs)
                + (diag.length() > 0 ? " rejectedUrls=" + diag : ""));
        return null;
    }

    // ---------------------------------------------------------------------
    // Phase 0: card-scoped exact model pairing helpers
    // ---------------------------------------------------------------------

    private static View findCardRoot(View v) {
        if (v == null) return null;
        View best = v;
        ViewParent p = v.getParent();
        for (int level = 1; p instanceof ViewGroup && level <= 8; level++) {
            ViewGroup g = (ViewGroup) p;
            String simple = g.getClass().getSimpleName();
            String full = g.getClass().getName();
            if (simple.contains("RecyclerView") || simple.contains("ViewPager")
                    || simple.contains("ListView") || simple.contains("GridView")
                    || full.contains("androidx.recyclerview") || full.contains("androidx.viewpager")) {
                break;
            }
            best = g;
            p = g.getParent();
        }
        return best;
    }

    private static void seedCardScopedRoots(WalkState s, View liveView, View coverView, View cardRoot) {
        if (liveView != null) {
            enqueueViewTagsAndFields(s, liveView, "lv", 0);
        }
        if (coverView != null && coverView != liveView) {
            enqueueViewTags(s, coverView, "cv", 0);
            scanCustomFieldsOf(s, coverView, View.class.getName(), "cvf", 0, 20);
        }
        if (cardRoot != null && cardRoot != liveView && cardRoot != coverView) {
            enqueueViewTagsAndFields(s, cardRoot, "card", 0);
        }
        // Ancestor tags + intermediate custom ViewGroup fields up to cardRoot (e.g. XHS CommentSinglePictureView).
        View start = liveView != null ? liveView : coverView;
        if (start != null) {
            boolean reachedCard = (cardRoot == null || start == cardRoot);
            ViewParent p = start.getParent();
            for (int level = 1; p instanceof ViewGroup && level <= 4; level++) {
                ViewGroup g = (ViewGroup) p;
                enqueueViewTags(s, g, "pt" + level, 1);
                if (!reachedCard) {
                    scanCustomFieldsOf(s, g, ViewGroup.class.getName(), "pif" + level, 0, 16);
                    if (g == cardRoot) reachedCard = true;
                }
                p = g.getParent();
            }
        }
        // Xiaobu-aligned RecyclerView ViewHolder / adapter lookup on cardRoot.
        boolean inRecyclerView = false;
        if (cardRoot != null) {
            ViewParent cp = cardRoot.getParent();
            if (cp instanceof ViewGroup && isRecyclerViewClass(cp.getClass())) {
                inRecyclerView = true;
                seedFromRecyclerView(s, (ViewGroup) cp, cardRoot);
            }
        }
        // Ancestor ViewPager / HorizonViewPager / ViewPager2 adapter + current item lookup.
        // Skip when already inside a RecyclerView item so comment-list thumbnails never
        // pull in an outer page ViewPager (e.g. Douyin FlowPageActivity HorizonViewPager).
        if (start != null && !inRecyclerView) {
            seedFromAncestorViewPagers(s, start, 6);
        }
    }

    private static boolean isRecyclerViewClass(Class<?> cls) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            String n = c.getName();
            if ("androidx.recyclerview.widget.RecyclerView".equals(n)
                    || "android.support.v7.widget.RecyclerView".equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static void seedFromRecyclerView(WalkState s, ViewGroup rv, View itemView) {
        Object vh = null;
        try {
            Method m = rv.getClass().getMethod("getChildViewHolder", View.class);
            vh = m.invoke(rv, itemView);
        } catch (Throwable ignored) {
        }
        if (vh == null) {
            try {
                ViewGroup.LayoutParams lp = itemView.getLayoutParams();
                if (lp != null) vh = readFieldDirect(lp, "mViewHolder");
            } catch (Throwable ignored) {
            }
        }
        if (vh != null) {
            scanCustomFieldsOf(s, vh, "androidx.recyclerview.widget.RecyclerView$ViewHolder", "vh", 0, 24);
        }
        try {
            int pos = -1;
            if (vh != null) {
                pos = invokeIntMethod(vh, "getBindingAdapterPosition", -1);
                if (pos < 0) pos = invokeIntMethod(vh, "getAdapterPosition", -1);
            }
            Method ga = rv.getClass().getMethod("getAdapter");
            Object adapter = ga.invoke(rv);
            if (adapter != null && pos >= 0) {
                scanAdapterListAt(s, adapter, pos, "rvad");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void seedFromAncestorViewPagers(WalkState s, View start, int maxLevels) {
        ViewParent p = start.getParent();
        for (int level = 1; p instanceof ViewGroup && level <= maxLevels; level++) {
            ViewGroup g = (ViewGroup) p;
            String cn = g.getClass().getName();
            if (cn.contains("ViewPager2")) {
                int cur = invokeIntMethod(g, "getCurrentItem", -1);
                if (cur >= 0) {
                    for (int i = 0; i < g.getChildCount(); i++) {
                        View child = g.getChildAt(i);
                        if (child instanceof ViewGroup && isRecyclerViewClass(child.getClass())) {
                            try {
                                Method fv = child.getClass().getMethod("findViewHolderForAdapterPosition", int.class);
                                Object vh = fv.invoke(child, cur);
                                if (vh != null) {
                                    scanCustomFieldsOf(s, vh, "androidx.recyclerview.widget.RecyclerView$ViewHolder", "vp2vh", 0, 24);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                try {
                    Object adapter = g.getClass().getMethod("getAdapter").invoke(g);
                    if (adapter != null && cur >= 0) scanAdapterListAt(s, adapter, cur, "vp2ad");
                } catch (Throwable ignored) {
                }
            } else if (cn.contains("ViewPager") || cn.contains("HorizonViewPager")) {
                int cur = invokeIntMethod(g, "getCurrentItem", -1);
                try {
                    Object cv = g.getClass().getMethod("getCurrentView").invoke(g);
                    if (cv instanceof View) {
                        enqueueViewTags(s, (View) cv, "vpcv", 0);
                        scanCustomFieldsOf(s, cv, ViewGroup.class.getName(), "vpcvf", 0, 16);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object adapter = g.getClass().getMethod("getAdapter").invoke(g);
                    if (adapter != null && cur >= 0) scanAdapterListAt(s, adapter, cur, "vpad");
                } catch (Throwable ignored) {
                }
            }
            p = g.getParent();
        }
    }

    private static int invokeIntMethod(Object target, String name, int fallback) {
        try {
            Object r = target.getClass().getMethod(name).invoke(target);
            if (r instanceof Integer) return ((Integer) r).intValue();
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static void scanAdapterListAt(WalkState s, Object adapter, int pos, String prefix) {
        try {
            FieldPlan plan = getFieldPlan(adapter.getClass(), "androidx.recyclerview.widget.RecyclerView$Adapter");
            for (int i = 0; i < Math.min(plan.fields.length, 24); i++) {
                Field f = plan.fields[i];
                if (!java.util.List.class.isAssignableFrom(f.getType())) continue;
                try {
                    Object listObj = f.get(adapter);
                    if (listObj instanceof List) {
                        List<?> list = (List<?>) listObj;
                        if (pos >= 0 && pos < list.size()) {
                            Object item = list.get(pos);
                            if (item != null) {
                                scanValue(item, 0, prefix + "." + f.getName() + "[" + pos + "]", s);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (s.timeExpired()) return;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addModelTokenUrl(Set<String> tokens, String raw) {
        if (raw == null) return;
        String s = raw.trim();
        if (s.isEmpty()) return;
        // Direct hex stream / content IDs (>=24 hex chars) anywhere in URL or URI string.
        java.util.regex.Matcher hm = HEX_ID_PATTERN.matcher(s);
        while (hm.find()) {
            tokens.add(hm.group().toLowerCase(Locale.US));
        }
        int q = s.indexOf('?');
        String path = q >= 0 ? s.substring(0, q) : s;
        String[] segs = path.split("/");
        for (String seg : segs) {
            if (seg == null) continue;
            int tilde = seg.indexOf('~');
            if (tilde > 0) seg = seg.substring(0, tilde);
            int dot = seg.lastIndexOf('.');
            String stem = dot > 6 ? seg.substring(0, dot) : seg;
            if (stem.length() >= 16 && stem.length() <= 96 && isAlnumToken(stem)) {
                tokens.add(stem.toLowerCase(Locale.US));
            }
        }
    }

    private static final java.util.regex.Pattern HEX_ID_PATTERN =
            java.util.regex.Pattern.compile("[0-9a-fA-F]{24,40}");

    private static boolean isAlnumToken(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= 'a' && c <= 'z') && !(c >= 'A' && c <= 'Z') && !(c >= '0' && c <= '9')
                    && c != '_' && c != '-') {
                return false;
            }
        }
        return true;
    }

    private static Set<String> buildViewTokens(View liveView, View coverView) {
        return buildViewTokens(liveView, coverView, null);
    }

    private static Set<String> buildViewTokens(View liveView, View coverView, List<String> seedUrls) {
        Set<String> tokens = new HashSet<>();
        if (seedUrls != null) {
            for (String u : seedUrls) {
                if (u != null) addModelTokenUrl(tokens, u);
            }
        }
        List<View> targets = new ArrayList<>(4);
        if (liveView != null) targets.add(liveView);
        if (coverView != null && coverView != liveView) targets.add(coverView);
        if (liveView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) liveView;
            for (int i = 0; i < Math.min(vg.getChildCount(), 6); i++) {
                View ch = vg.getChildAt(i);
                if (ch instanceof android.widget.ImageView && !targets.contains(ch)) {
                    targets.add(ch);
                }
            }
        }
        for (View v : targets) {
            if (v == null) continue;
            try {
                String u = Bridge.findRemoteImageUrl(v);
                if (u != null) addModelTokenUrl(tokens, u);
            } catch (Throwable ignored) {
            }
            // Also shallow Uri/String fields on the view and its superclasses up to View.class.
            for (Class<?> c = v.getClass(); c != null && c != Object.class && c != View.class && c != ViewGroup.class; c = c.getSuperclass()) {
                try {
                    Field[] fs = c.getDeclaredFields();
                    for (Field f : fs) {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (f.getType() != Uri.class && f.getType() != String.class) continue;
                        try {
                            f.setAccessible(true);
                            Object val = f.get(v);
                            if (val != null) addModelTokenUrl(tokens, val.toString());
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return tokens;
    }

    private static boolean hitMatchesTokens(ModelHit mh, Set<String> viewTokens) {
        if (mh == null || viewTokens == null || viewTokens.isEmpty()) return false;
        Set<String> modelTokens = new HashSet<>();
        if (mh.identity != null) addModelTokenUrl(modelTokens, mh.identity);
        for (String cu : mh.coverUrls) addModelTokenUrl(modelTokens, cu);
        for (String mt : modelTokens) {
            if (viewTokens.contains(mt)) return true;
        }
        return false;
    }

    /** Merge ModelHits that point to overlapping mirror URLs of the SAME underlying video. */
    private static void mergeOverlappingModelHits(List<ModelHit> hits) {
        if (hits == null || hits.size() <= 1) return;
        boolean changed = true;
        while (changed) {
            changed = false;
            outer:
            for (int i = 0; i < hits.size(); i++) {
                ModelHit a = hits.get(i);
                for (int j = i + 1; j < hits.size(); j++) {
                    ModelHit b = hits.get(j);
                    boolean share = false;
                    for (String u : b.mp4Urls) {
                        if (a.mp4Urls.contains(u)) { share = true; break; }
                    }
                    if (!share && !b.localPaths.isEmpty()) {
                        for (String lp : b.localPaths) {
                            if (a.localPaths.contains(lp)) { share = true; break; }
                        }
                    }
                    if (!share && a.identity != null && !a.identity.isEmpty()
                            && b.identity != null && a.identity.equalsIgnoreCase(b.identity)) {
                        share = true;
                    }
                    if (share) {
                        for (String u : b.mp4Urls) if (!a.mp4Urls.contains(u)) a.mp4Urls.add(u);
                        for (String u : b.coverUrls) if (!a.coverUrls.contains(u)) a.coverUrls.add(u);
                        for (String u : b.localPaths) if (!a.localPaths.contains(u)) a.localPaths.add(u);
                        for (String u : b.contentUris) if (!a.contentUris.contains(u)) a.contentUris.add(u);
                        a.minObjDepth = Math.min(a.minObjDepth, b.minObjDepth);
                        if (a.identity == null) a.identity = b.identity;
                        if (a.listIndex < 0) a.listIndex = b.listIndex;
                        if (a.noteIndex < 0) a.noteIndex = b.noteIndex;
                        hits.remove(j);
                        changed = true;
                        break outer;
                    }
                }
            }
        }
    }

    private static ModelHit selectModelHit(List<ModelHit> hits, Set<String> viewTokens,
                                          int adapterPos, int currentPageIndex) {
        if (hits == null || hits.isEmpty()) return null;
        ModelHit best = null;
        int bestScore = Integer.MIN_VALUE;
        for (ModelHit mh : hits) {
            boolean tokMatch = hitMatchesTokens(mh, viewTokens);
            boolean posMatch = false;
            mh.identityMatched = tokMatch;
            int score = 0;
            if (tokMatch) score += 120;
            if (adapterPos >= 0 && (mh.listIndex == adapterPos || mh.noteIndex == adapterPos)) {
                posMatch = true;
                score += 90;
            }
            if (!posMatch && currentPageIndex >= 0
                    && (mh.noteIndex == currentPageIndex || mh.listIndex == currentPageIndex)) {
                posMatch = true;
                score += 45;
            }
            mh.positionMatched = posMatch;
            if (mh.minObjDepth <= 1) score += 20;
            score -= Math.min(15, mh.minObjDepth);
            if (score > bestScore) {
                bestScore = score;
                best = mh;
            }
        }
        return best;
    }

    private static String firstNonEmpty(List<String> urls) {
        for (String u : urls) {
            if (u != null && (u.startsWith("http://") || u.startsWith("https://"))) return u;
        }
        return null;
    }

    private static List<String> pickBestModelMp4Urls(ModelHit mh, int livePhotoVersion, int maxUrls) {
        List<String> sorted = new ArrayList<>(mh.mp4Urls);
        Collections.sort(sorted, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(
                        scoreVideoUrl(b, "livePhoto.mp4.url", livePhotoVersion),
                        scoreVideoUrl(a, "livePhoto.mp4.url", livePhotoVersion));
            }
        });
        List<String> out = new ArrayList<>();
        for (String u : sorted) {
            if (out.size() >= maxUrls) break;
            if (isHostCoolingDown(u)) continue;
            out.add(u);
        }
        return out;
    }

    private static boolean looksLikeImageUrl(String lowerUrl) {
        if (lowerUrl == null) return true;
        int q = lowerUrl.indexOf('?');
        String path = q >= 0 ? lowerUrl.substring(0, q) : lowerUrl;
        for (String ext : IMAGE_EXTENSIONS) {
            if (path.endsWith(ext)) return true;
        }
        if (path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac")
                || path.endsWith(".ogg") || path.endsWith(".wav")) {
            return true;
        }
        if (lowerUrl.contains("-music.douyinstatic.com") || lowerUrl.contains("music.douyin")
                || lowerUrl.contains("/play/music/") || lowerUrl.contains("aweme/v1/play/music")
                || lowerUrl.contains("douyinpic.com") || lowerUrl.contains("~tplv-")
                || lowerUrl.contains("imageview2") || lowerUrl.contains(".image")
                || lowerUrl.contains("sns-webpic") || lowerUrl.contains("sns-note-")
                || lowerUrl.contains("sns-avatar") || lowerUrl.contains("/avatar/")
                || lowerUrl.contains("watermark_image")) {
            return true;
        }
        return false;
    }

    private static void addModelMp4(List<String> sink, String raw, int livePhotoVersion) {
        if (raw == null || sink.size() >= 12) return;
        String u = raw.trim();
        // Preserve original scheme; HTTPS conversion is done per-request only if needed.
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return;
        if (u.startsWith("@FAIL:")) return;
        String lower = u.toLowerCase(Locale.US);
        if (looksLikeImageUrl(lower)) return;
        if (livePhotoVersion <= 1 && !lower.contains(".mp4")) return;
        if (!sink.contains(u)) sink.add(u);
    }

    private static boolean tryCollectModelHit(Object v, int objDepth, int listIndex,
                                              String hint, WalkState s) {
        Class<?> cls = v.getClass();
        // 0. XHS CommentPictureInfo (comment thumbnail live photo).
        // Chain: CommentPictureInfo.localBaseMediaBean.livePhotoData
        //        -> {localVideoPath, localContentUri, videoUrl, livePhotoSwitch}
        //    Cover: originalPicUrl -> BaseMediaBean.originalUrl/url -> picUrl.
        if ("com.xingin.entities.CommentPictureInfo".equals(cls.getName())) {
            if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
            ModelHit mh = new ModelHit(objDepth);
            mh.listIndex = listIndex;
            try {
                addHttpStringsFromFields(v, new String[]{"originalPicUrl", "original", "picUrl", "url"}, mh.coverUrls);
                Field fidF = findFieldFast(cls, "fileId");
                Object fid = fidF != null ? fidF.get(v) : null;
                if (fid instanceof String) mh.identity = (String) fid;

                boolean hasLiveVideo = false;
                Field bmbF = findFieldFast(cls, "localBaseMediaBean");
                Object bmb = bmbF != null ? bmbF.get(v) : null;
                if (bmb != null) {
                    addHttpStringsFromFields(bmb, new String[]{"originalUrl", "url"}, mh.coverUrls);
                    Field lpdF = findFieldFast(bmb.getClass(), "livePhotoData");
                    Object lpd = lpdF != null ? lpdF.get(bmb) : null;
                    if (lpd != null) {
                        Field swF = findFieldFast(lpd.getClass(), "livePhotoSwitch");
                        boolean sw = true;
                        if (swF != null && swF.getType() == boolean.class) sw = swF.getBoolean(lpd);
                        Field vuF = findFieldFast(lpd.getClass(), "videoUrl");
                        Object vu = vuF != null ? vuF.get(lpd) : null;
                        if (vu instanceof String && !((String) vu).isEmpty()) {
                            addModelMp4(mh.mp4Urls, (String) vu, 2); // explicit livePhotoData: ftyp verified on read
                            hasLiveVideo = true;
                        }
                        Field lpdViF = findFieldFast(lpd.getClass(), "videoInfo");
                        Object lpdVi = lpdViF != null ? lpdViF.get(lpd) : null;
                        if (lpdVi instanceof String && ((String) lpdVi).length() > 16) {
                            extractJsonVideoUrls((String) lpdVi, mh.mp4Urls, s.livePhotoVersion);
                            if (!mh.mp4Urls.isEmpty()) hasLiveVideo = true;
                        }
                        if (sw || hasLiveVideo) {
                            for (String fName : new String[]{"localVideoPath", "localPath"}) {
                                Field lf = findFieldFast(lpd.getClass(), fName);
                                Object lv = lf != null ? lf.get(lpd) : null;
                                if (lv instanceof String && ((String) lv).startsWith("/")) {
                                    mh.localPaths.add((String) lv);
                                    hasLiveVideo = true;
                                }
                            }
                            Field cuF = findFieldFast(lpd.getClass(), "localContentUri");
                            Object cu = cuF != null ? cuF.get(lpd) : null;
                            if (cu instanceof String && ((String) cu).startsWith("content://")) {
                                mh.contentUris.add((String) cu);
                                hasLiveVideo = true;
                            }
                        }
                    }
                }

                // Always include videoInfo stream URLs when available (livePhotoData videoUrl
                // is frequently empty while videoInfo JSON holds stream.h265[].backup_urls).
                Field viF = findFieldFast(cls, "videoInfo");
                Object vi = viF != null ? viF.get(v) : null;
                boolean viNonBlank = vi instanceof String && ((String) vi).trim().length() > 0;
                boolean isLiveEnum = false;
                Field ltF = findFieldFast(cls, "localMediaTypePart2");
                Object lt = ltF != null ? ltF.get(v) : null;
                if (lt instanceof Enum) isLiveEnum = "LIVE_PHOTO".equals(((Enum<?>) lt).name());
                if (!hasLiveVideo && (viNonBlank || isLiveEnum)) {
                    if (viNonBlank) extractJsonVideoUrls((String) vi, mh.mp4Urls, s.livePhotoVersion);
                    Field auF = findFieldFast(cls, "animatedUrl");
                    Object au = auF != null ? auF.get(v) : null;
                    if (au instanceof String) addModelMp4(mh.mp4Urls, (String) au, 1);
                } else if (viNonBlank && mh.mp4Urls.size() < 3) {
                    extractJsonVideoUrls((String) vi, mh.mp4Urls, s.livePhotoVersion);
                }
            } catch (Throwable ignored) {
            }
            if (!mh.mp4Urls.isEmpty() || !mh.localPaths.isEmpty() || !mh.contentUris.isEmpty()) {
                s.modelHits.add(mh);
            }
            return true;
        }

        // A. XHS NoteImage (field 'livePhoto') / LivePhotoInfo (field 'media' of VideoMedia).
        Field lpField = findFieldFast(cls, "livePhoto");
        boolean isLiveInfo = hasVideoMediaField(cls);
        if (lpField != null || isLiveInfo) {
            if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
            ModelHit mh = new ModelHit(objDepth);
            mh.listIndex = listIndex;
            try {
                Object lp = lpField != null ? lpField.get(v) : v;
                collectXhsMp4Urls(lp, mh.mp4Urls, s.livePhotoVersion);
                collectXhsCoverUrls(lp, mh.coverUrls);
                addHttpStringsFromFields(v, new String[]{"livePhotoUrl"}, mh.mp4Urls);
                if (lp != null && lp != v) {
                    addHttpStringsFromFields(lp, new String[]{"livePhotoUrl", "url"}, mh.mp4Urls);
                }
                if (lpField != null) {
                    addHttpStringsFromFields(v, new String[]{"url_size_large", "urlSizeLarge", "url_size_small", "original", "url", "image"}, mh.coverUrls);
                    Field mlF = findFieldFast(cls, "urlMultiLevel");
                    Object ml = mlF != null ? mlF.get(v) : null;
                    if (ml != null) {
                        addHttpStringsFromFields(ml, new String[]{"high", "medium"}, mh.coverUrls);
                    }
                    for (String idName : new String[]{"fileId", "fileid", "largeImageFileId", "livePhotoVideoFileId"}) {
                        Field fidF = findFieldFast(cls, idName);
                        Object fid = fidF != null ? fidF.get(v) : null;
                        if (fid instanceof String && !((String) fid).isEmpty()) {
                            mh.identity = (String) fid;
                            break;
                        }
                    }
                    Field idxF = findFieldFast(cls, "index");
                    if (idxF != null && idxF.getType() == int.class) {
                        mh.noteIndex = idxF.getInt(v);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!mh.mp4Urls.isEmpty()) {
                s.modelHits.add(mh);
            }
            return true;
        }

        // B0. Douyin obfuscated CommentImageStruct (40.6.0: g = CommentImageLiveVideoStruct, a/b/d/e/f/i/localUrl = UrlModel).
        boolean isCommentImageStruct = "com.ss.android.ugc.aweme.comment.model.CommentImageStruct".equals(cls.getName())
                || (!(v instanceof View) && hasCommentLiveVideoField(cls));
        if (isCommentImageStruct) {
            if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
            ModelHit mh = new ModelHit(objDepth);
            mh.listIndex = listIndex;
            try {
                FieldPlan plan = getFieldPlan(cls, null);
                for (Field f : plan.fields) {
                    Object val;
                    try {
                        val = f.get(v);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (val == null) continue;
                    String vcn = val.getClass().getName();
                    if (vcn.contains("CommentImageLiveVideoStruct")) {
                        collectCommentLiveVideoUrls(val, mh.mp4Urls);
                    } else if (vcn.endsWith("UrlModel") || findFieldFast(val.getClass(), "urlList") != null) {
                        addListStringsFromField(val, "urlList", mh.coverUrls, true);
                        if (mh.identity == null) {
                            Field uUriF = findFieldFast(val.getClass(), "uri");
                            Object uUri = uUriF != null ? uUriF.get(val) : null;
                            if (uUri instanceof String && !((String) uUri).isEmpty()) {
                                mh.identity = (String) uUri;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!mh.mp4Urls.isEmpty()) s.modelHits.add(mh);
            return true;
        }

        // B. Douyin ImageUrlStruct / CommentImageStruct (has 'video'/'liveVideo' + urlList/uri/originUrl/mediumUrl).
        Field videoF = findFieldFast(cls, "video");
        Field liveVideoF = findFieldFast(cls, "liveVideo");
        boolean hasDouyinVideo = (videoF != null && videoF.getType() != String.class)
                || (liveVideoF != null && liveVideoF.getType() != String.class);
        boolean hasDouyinCover = findFieldFast(cls, "urlList") != null
                || findFieldFast(cls, "uri") != null
                || findFieldFast(cls, "originUrl") != null
                || findFieldFast(cls, "mediumUrl") != null
                || findFieldFast(cls, "cropUrl") != null;
        if (hasDouyinVideo && hasDouyinCover) {
            if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
            ModelHit mh = new ModelHit(objDepth);
            mh.listIndex = listIndex;
            try {
                if (videoF != null && videoF.getType() != String.class) {
                    collectVideoMp4Urls(videoF.get(v), mh.mp4Urls, s.livePhotoVersion);
                }
                if (liveVideoF != null && liveVideoF.getType() != String.class) {
                    Object lvObj = liveVideoF.get(v);
                    if (lvObj != null) {
                        collectVideoMp4Urls(lvObj, mh.mp4Urls, s.livePhotoVersion);
                        addListStringsFromField(lvObj, "urlList", mh.mp4Urls, false);
                    }
                }
                addListStringsFromField(v, "urlList", mh.coverUrls, true);
                addListStringsFromField(v, "watermarkFreeDownloadUrlList", mh.coverUrls, true);
                addListStringsFromField(v, "downloadUrlList", mh.coverUrls, true);
                for (String umField : new String[]{"originUrl", "mediumUrl", "cropUrl", "thumbUrl", "compressedUrlList"}) {
                    Field umF = findFieldFast(cls, umField);
                    Object umObj = umF != null ? umF.get(v) : null;
                    if (umObj != null) {
                        addListStringsFromField(umObj, "urlList", mh.coverUrls, true);
                        if (mh.identity == null) {
                            Field uUriF = findFieldFast(umObj.getClass(), "uri");
                            Object uUri = uUriF != null ? uUriF.get(umObj) : null;
                            if (uUri instanceof String && !((String) uUri).isEmpty()) mh.identity = (String) uUri;
                        }
                    }
                }
                Field uriF = findFieldFast(cls, "uri");
                Object uri = uriF != null ? uriF.get(v) : null;
                if (uri instanceof String && !((String) uri).isEmpty()) mh.identity = (String) uri;
                Field idxF = findFieldFast(cls, "index");
                if (idxF != null && idxF.getType() == int.class) {
                    mh.noteIndex = idxF.getInt(v);
                }
            } catch (Throwable ignored) {
            }
            if (!mh.mp4Urls.isEmpty()) s.modelHits.add(mh);
            return true;
        }

        // C. Bare Video model (strictly gated to real player surfaces via allowBareVideo;
        //    prevents Douyin background BGM Video models from attaching to comment thumbnails).
        if (s.allowBareVideo && !(v instanceof View) && findVideoUrlModelFields(cls).length > 0) {
            if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
            ModelHit mh = new ModelHit(objDepth);
            mh.listIndex = listIndex;
            collectVideoMp4Urls(v, mh.mp4Urls, s.livePhotoVersion);
            if (!mh.mp4Urls.isEmpty()) s.modelHits.add(mh);
            return true;
        }

        // D. Field-signature fallback for obfuscated / custom media models (e.g. XHS big-image
        // item model holding String videoInfo JSON + original/url cover fields).
        if (!(v instanceof View) && !isSkippedObjectClass(cls.getName())
                && !v.getClass().getName().startsWith("com.facebook.")) {
            Field viF = findFieldFast(cls, "videoInfo");
            boolean hasVideoInfo = viF != null && (viF.getType() == String.class);
            Field lpF = findFieldFast(cls, "livePhoto");
            if (hasVideoInfo || lpF != null) {
                if (s.modelSeen.put(v, Boolean.TRUE) != null) return true;
                ModelHit mh = new ModelHit(objDepth);
                mh.listIndex = listIndex;
                try {
                    if (hasVideoInfo) {
                        Object vi = viF.get(v);
                        if (vi instanceof String && ((String) vi).length() > 16) {
                            extractJsonVideoUrls((String) vi, mh.mp4Urls, s.livePhotoVersion);
                        }
                    }
                    if (mh.mp4Urls.isEmpty() && lpF != null) {
                        Object lp = lpF.get(v);
                        if (lp != null) collectXhsMp4Urls(lp, mh.mp4Urls, s.livePhotoVersion);
                    }
                    addHttpStringsFromFields(v, new String[]{
                            "original", "urlSizeLarge", "originalPicUrl", "picUrl", "originImg", "url"}, mh.coverUrls);
                    Field mlF = findFieldFast(cls, "urlMultiLevel");
                    Object ml = mlF != null ? mlF.get(v) : null;
                    if (ml != null) {
                        addHttpStringsFromFields(ml, new String[]{"high", "medium"}, mh.coverUrls);
                    }
                    Field idF = findFieldFast(cls, "fileId");
                    if (idF == null) idF = findFieldFast(cls, "uri");
                    Object idv = idF != null ? idF.get(v) : null;
                    if (idv instanceof String) mh.identity = (String) idv;
                } catch (Throwable ignored) {
                }
                if (!mh.mp4Urls.isEmpty() && !mh.coverUrls.isEmpty()) {
                    s.modelHits.add(mh);
                }
            }
        }
        return false;
    }

    private static final java.util.regex.Pattern JSON_URL_PATTERN =
            java.util.regex.Pattern.compile("https?://[^\\s\"'<>\\]\\[}]{10,1800}");

    private static void extractJsonVideoUrls(String json, List<String> out, int livePhotoVersion) {
        if (json == null || json.isEmpty()) return;
        String clean = json.indexOf("\\/") >= 0 ? json.replace("\\/", "/") : json;
        java.util.regex.Matcher m = JSON_URL_PATTERN.matcher(clean);
        while (m.find() && out.size() < 12) {
            String u = m.group();
            // Trim trailing JSON punctuation if present (e.g. commas handled by regex exclusion? comma can be in query)
            while (u.endsWith(",") || u.endsWith(";")) u = u.substring(0, u.length() - 1);
            addModelMp4(out, u, livePhotoVersion);
        }
        if (out.isEmpty()) {
            try {
                Object root = clean.trim().startsWith("[")
                        ? new org.json.JSONArray(clean) : new org.json.JSONObject(clean);
                collectJsonUrlsRecursive(root, "", out, livePhotoVersion, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void collectJsonUrlsRecursive(Object node, String key, List<String> out,
                                                 int livePhotoVersion, int depth) {
        if (node == null || depth > 6 || out.size() >= 12) return;
        if (node instanceof org.json.JSONObject) {
            org.json.JSONObject obj = (org.json.JSONObject) node;
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext() && out.size() < 12) {
                String k = it.next();
                collectJsonUrlsRecursive(obj.opt(k), k, out, livePhotoVersion, depth + 1);
            }
        } else if (node instanceof org.json.JSONArray) {
            org.json.JSONArray arr = (org.json.JSONArray) node;
            for (int i = 0; i < arr.length() && out.size() < 12; i++) {
                collectJsonUrlsRecursive(arr.opt(i), key, out, livePhotoVersion, depth + 1);
            }
        } else if (node instanceof String) {
            String k = key != null ? key.toLowerCase(Locale.US) : "";
            if (k.contains("url") || k.contains("play") || k.contains("mp4") || k.contains("stream")) {
                addModelMp4(out, (String) node, livePhotoVersion);
            }
        }
    }

    private static Mp4Source readContentUriMp4(final android.content.Context ctx,
                                               final String uriStr, long budgetMs) {
        if (ctx == null) return null;
        byte[] bytes = runHardTimeout(budgetMs, new java.util.concurrent.Callable<byte[]>() {
            @Override
            public byte[] call() throws Exception {
                InputStream in = null;
                try {
                    in = ctx.getContentResolver().openInputStream(Uri.parse(uriStr));
                    if (in == null) return null;
                    return readStreamMax(in, MAX_VIDEO_BYTES);
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                }
            }
        });
        if (bytes != null && bytes.length >= MIN_VIDEO_BYTES && isCompleteMp4(bytes, bytes.length)) {
            return new Mp4Source(null, bytes, "content-uri");
        }
        return null;
    }

    private static byte[] readStreamMax(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
        byte[] buf = new byte[65536];
        long total = 0L;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void addHttpStringsFromFields(Object target, String[] names, List<String> out) {
        if (target == null) return;
        for (String n : names) {
            try {
                Field f = findFieldFast(target.getClass(), n);
                Object val = f != null ? f.get(target) : null;
                if (val instanceof String) {
                    String s = (String) val;
                    if (s.startsWith("http://") || s.startsWith("https://")) {
                        boolean dup = false;
                        for (String ex : out) if (ex.equals(s)) { dup = true; break; }
                        if (!dup && out.size() < 8) out.add(s);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void addListStringsFromField(Object target, String fieldName,
                                               List<String> out, boolean excludeMp4) {
        try {
            Field f = findFieldFast(target.getClass(), fieldName);
            Object val = f != null ? f.get(target) : null;
            if (!(val instanceof List)) return;
            List<?> list = (List<?>) val;
            for (int i = 0; i < Math.min(list.size(), 4) && out.size() < 8; i++) {
                Object o = list.get(i);
                if (o instanceof String) {
                    String s = ((String) o).trim();
                    if (!s.startsWith("http://") && !s.startsWith("https://")) continue;
                    if (excludeMp4 && s.toLowerCase(Locale.US).contains(".mp4")) continue;
                    boolean dup = false;
                    for (String ex : out) if (ex.equals(s)) { dup = true; break; }
                    if (!dup) out.add(s);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectXhsMp4Urls(Object livePhotoInfo, List<String> out, int livePhotoVersion) {
        if (livePhotoInfo == null) return;
        try {
            Field mf = findFieldFast(livePhotoInfo.getClass(), "media");
            Object media = mf != null ? mf.get(livePhotoInfo) : null;
            if (media == null) {
                addHttpStringsFromFields(livePhotoInfo, new String[]{"url", "livePhotoUrl"}, out);
                return;
            }
            String mcn = media.getClass().getName();
            Field sf = findFieldFast(media.getClass(), "stream");
            Object stream = sf != null ? sf.get(media) : null;
            if (stream == null) {
                if (mcn.contains("JsonObject") || "com.google.gson.l".equals(mcn) || mcn.contains("Map")) {
                    String raw = media.toString();
                    if (raw != null && raw.length() > 16) {
                        extractJsonVideoUrls(raw, out, livePhotoVersion);
                    }
                }
                Object mapObj = readFieldDirect(media, "d");
                if (mapObj instanceof Map) {
                    String raw = mapObj.toString();
                    if (raw != null && raw.length() > 16) {
                        extractJsonVideoUrls(raw, out, livePhotoVersion);
                    }
                }
                return;
            }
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
                    if (url instanceof String) addModelMp4(out, (String) url, livePhotoVersion);
                    Field buF = findFieldFast(item.getClass(), "backupUrls");
                    Object bu = buF != null ? buF.get(item) : null;
                    if (bu instanceof List) {
                        List<?> buList = (List<?>) bu;
                        for (int j = 0; j < Math.min(buList.size(), 4); j++) {
                            Object u2 = buList.get(j);
                            if (u2 instanceof String) addModelMp4(out, (String) u2, livePhotoVersion);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectXhsCoverUrls(Object livePhotoInfo, List<String> out) {
        if (livePhotoInfo == null) return;
        try {
            Field imgF = findFieldFast(livePhotoInfo.getClass(), "image");
            Object img = imgF != null ? imgF.get(livePhotoInfo) : null;
            if (img != null) {
                addHttpStringsFromFields(img, new String[]{"firstFrame", "thumbnail", "originGifUrl"}, out);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasCommentLiveVideoField(Class<?> cls) {
        if (cls == null || isSkippedObjectClass(cls.getName())) return false;
        try {
            FieldPlan plan = getFieldPlan(cls, null);
            for (Field f : plan.fields) {
                if (f.getType().getName().contains("CommentImageLiveVideoStruct")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void collectCommentLiveVideoUrls(Object liveVideoObj, List<String> out) {
        if (liveVideoObj == null) return;
        try {
            FieldPlan plan = getFieldPlan(liveVideoObj.getClass(), null);
            for (Field f : plan.fields) {
                Object fv;
                try {
                    fv = f.get(liveVideoObj);
                } catch (Throwable ignored) {
                    continue;
                }
                if (fv == null) continue;
                if (fv instanceof List) {
                    List<?> list = (List<?>) fv;
                    for (int i = 0; i < Math.min(list.size(), 12); i++) {
                        Object elem = list.get(i);
                        if (elem instanceof String) {
                            addModelMp4(out, (String) elem, 2);
                        } else if (elem != null) {
                            addUrlListVideoUrls(elem, out);
                            collectVideoMp4Urls(elem, out, 2);
                        }
                    }
                } else if (fv instanceof String) {
                    String sv = ((String) fv).trim();
                    if (sv.startsWith("http://") || sv.startsWith("https://")) {
                        addModelMp4(out, sv, 2);
                    }
                } else {
                    addUrlListVideoUrls(fv, out);
                    collectVideoMp4Urls(fv, out, 2);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addUrlListVideoUrls(Object target, List<String> out) {
        if (target == null) return;
        try {
            Field f = findFieldFast(target.getClass(), "urlList");
            Object val = f != null ? f.get(target) : null;
            if (!(val instanceof List)) return;
            List<?> list = (List<?>) val;
            for (int i = 0; i < Math.min(list.size(), 8); i++) {
                Object o = list.get(i);
                if (o instanceof String) {
                    addModelMp4(out, (String) o, 2);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectVideoMp4Urls(Object videoObj, List<String> out, int livePhotoVersion) {
        if (videoObj == null) return;
        try {
            Field[] urlModelFields = findVideoUrlModelFields(videoObj.getClass());
            for (Field uf : urlModelFields) {
                String fn = uf.getName().toLowerCase(Locale.US);
                if (fn.contains("cover") || fn.contains("background")) continue;
                Object um = uf.get(videoObj);
                if (um == null) continue;
                Field ul = findFieldFast(um.getClass(), "urlList");
                Object listObj = ul != null ? ul.get(um) : null;
                if (listObj instanceof List) {
                    List<?> urls = (List<?>) listObj;
                    for (int i = 0; i < Math.min(urls.size(), 8); i++) {
                        Object o = urls.get(i);
                        if (o instanceof String) addModelMp4(out, (String) o, livePhotoVersion);
                    }
                }
                Field uriF = findFieldFast(um.getClass(), "uri");
                Object uriObj = uriF != null ? uriF.get(um) : null;
                if (uriObj instanceof String) addModelMp4(out, (String) uriObj, livePhotoVersion);
                Field dashF = findFieldFast(um.getClass(), "mDashVideoModelString");
                Object dash = dashF != null ? dashF.get(um) : null;
                if (dash instanceof String && ((String) dash).length() > 16) {
                    extractJsonVideoUrls((String) dash, out, livePhotoVersion);
                }
                Field umBrF = findFieldFast(um.getClass(), "bitRate");
                Object umBrObj = umBrF != null ? umBrF.get(um) : null;
                if (umBrObj instanceof List) {
                    List<?> rates = (List<?>) umBrObj;
                    for (int i = 0; i < Math.min(rates.size(), 8); i++) {
                        Object br = rates.get(i);
                        if (br == null) continue;
                        for (String key : new String[]{"playAddr", "playAddr265", "playAddrBytevc1", "downloadAddr"}) {
                            Field pf = findFieldFast(br.getClass(), key);
                            Object pa = pf != null ? pf.get(br) : null;
                            if (pa == null) continue;
                            Field paUl = findFieldFast(pa.getClass(), "urlList");
                            Object paList = paUl != null ? paUl.get(pa) : null;
                            if (paList instanceof List) {
                                List<?> pUrls = (List<?>) paList;
                                for (int j = 0; j < Math.min(pUrls.size(), 6); j++) {
                                    Object o = pUrls.get(j);
                                    if (o instanceof String) addModelMp4(out, (String) o, livePhotoVersion);
                                }
                            }
                        }
                    }
                }
            }
            // bitRate list -> playAddr UrlModel
            Field bf = findFieldFast(videoObj.getClass(), "bitRate");
            Object bObj = bf != null ? bf.get(videoObj) : null;
            if (bObj instanceof List) {
                List<?> rates = (List<?>) bObj;
                for (int i = 0; i < Math.min(rates.size(), 8); i++) {
                    Object br = rates.get(i);
                    if (br == null) continue;
                    for (String key : new String[]{"playAddr", "downloadAddr"}) {
                        Field pf = findFieldFast(br.getClass(), key);
                        Object pa = pf != null ? pf.get(br) : null;
                        if (pa == null) continue;
                        Field ul = findFieldFast(pa.getClass(), "urlList");
                        Object listObj = ul != null ? ul.get(pa) : null;
                        if (listObj instanceof List) {
                            List<?> urls = (List<?>) listObj;
                            for (int j = 0; j < Math.min(urls.size(), 6); j++) {
                                Object o = urls.get(j);
                                if (o instanceof String) addModelMp4(out, (String) o, livePhotoVersion);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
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
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            collectFragmentsRecursive(s, fm, 0, visited, new int[]{0});
        } catch (Throwable ignored) {
        }
    }

    private static void collectFragmentsRecursive(WalkState s, Object fm, int depth,
                                                  Set<Object> visited, int[] count) {
        if (fm == null || depth > 3 || count[0] >= 24 || s.timeExpired()) return;
        if (!visited.add(fm)) return;
        try {
            Method getF = fm.getClass().getMethod("getFragments");
            Object listObj = getF.invoke(fm);
            if (!(listObj instanceof List)) return;
            List<?> frags = (List<?>) listObj;
            for (int i = 0; i < frags.size() && count[0] < 24 && !s.timeExpired(); i++) {
                Object frag = frags.get(i);
                if (frag == null || !visited.add(frag)) continue;
                int idx = count[0]++;
                scanCustomFieldsOf(s, frag, "androidx.fragment.app.Fragment", "f" + idx, 1, 48);
                try {
                    Object cfm = frag.getClass().getMethod("getChildFragmentManager").invoke(frag);
                    if (cfm != null) collectFragmentsRecursive(s, cfm, depth + 1, visited, count);
                } catch (Throwable ignored) {
                }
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

    private static void runObjectWalk(WalkState s, int maxNodes) {
        int nodes = 0;
        while (nodes < maxNodes) {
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
        scanValue(v, objDepth, hint, s, -1);
    }

    private static void scanValue(Object v, int objDepth, String hint, WalkState s, int listIndex) {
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
                int idx = i++;
                if (idx >= 32 || s.expired()) break;
                scanValue(elem, objDepth, hint + "[" + idx + "]", s, idx);
            }
            return;
        }
        if (cls.isArray()) {
            if (v instanceof Object[]) {
                Object[] arr = (Object[]) v;
                int n = Math.min(arr.length, 16);
                for (int i = 0; i < n && !s.expired(); i++) {
                    scanValue(arr[i], objDepth, hint + "[" + i + "]", s, i);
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

        if (s.collectModels && tryCollectModelHit(v, objDepth, listIndex, hint, s)) {
            if (s.foundBytesInMemory != null || s.timeExpired()) return;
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

    /** Only VideoUrlModel (Douyin's play address model), NOT base UrlModel (cover/still images). */
    private static Field[] findVideoUrlModelFields(Class<?> cls) {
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
                if (!isVideoUrlModelClass(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    out.add(f);
                } catch (Throwable ignored) {
                }
            }
        }
        return out.toArray(new Field[0]);
    }

    private static boolean isVideoUrlModelClass(Class<?> t) {
        if (t == null || t.isPrimitive()) return false;
        for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
            String sn = c.getSimpleName();
            if ("VideoUrlModel".equals(sn) || sn.equals("PlayAddrModel")) return true;
        }
        return false;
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
        if (looksLikeImageUrl(lower)) return 0;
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
        // Xiaobu AnimationUtils n()/o(): livePhotoVersion <= 1 requires ".mp4" in URL;
        // livePhotoVersion >= 2 accepts non-@FAIL stream URLs (excluding obvious still images).
        if (livePhotoVersion <= 1 && !explicitMp4) return 0;
        // Pure static image URL (extension or known image-only host / image CDN transform query).
        for (String ext : IMAGE_EXTENSIONS) {
            if (path.endsWith(ext) && !explicitMp4) return 0;
        }
        if (host.contains("douyinpic") || host.contains("sns-img")
                || host.contains("sns-webpic") || host.contains("sns-note-i")
                || host.contains("qpic.cn") || query.contains("imageview2")) {
            return 0;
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

        if (livePhotoVersion >= 2 && score >= 30) {
            // Douyin v2 scheme: accept non-image video/model stream URLs broadly
            // (video CDN /api/play etc.), never plain object-storage image-like URLs.
            score = Math.max(score, 55);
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
            byte[] bytes = readFileSlice(f, 0L, (int) len);
            if (!isCompleteMp4(bytes, bytes != null ? bytes.length : 0)) return null;
            return new Mp4Source(null, bytes, f.getAbsolutePath());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readFileSlice(File f, long offset, int count) {
        java.io.RandomAccessFile raf = null;
        try {
            raf = new java.io.RandomAccessFile(f, "r");
            raf.seek(offset);
            byte[] out = new byte[count];
            int off = 0;
            while (off < count) {
                int n = raf.read(out, off, count - off);
                if (n < 0) break;
                off += n;
            }
            return off == count ? out : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (raf != null) try { raf.close(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Structural MP4 completeness check (ISO BMFF): top-level box chain must tile
     * [0, length) exactly with ftyp + moov + mdat present. Rejects partial 1MB
     * pre-allocated slices and truncated network downloads without needing moov parse.
     */
    static boolean isCompleteMp4(byte[] data, int length) {
        if (!isMp4(data, length)) return false;
        int len = Math.min(length, data.length);
        long pos = 0;
        boolean hasMoov = false;
        boolean hasMdat = false;
        int boxCount = 0;
        while (pos + 8 <= len && boxCount < 64) {
            int idx = (int) pos;
            long size = ((long) (data[idx] & 0xFF) << 24) | ((long) (data[idx + 1] & 0xFF) << 16)
                    | ((long) (data[idx + 2] & 0xFF) << 8) | (data[idx + 3] & 0xFFL);
            byte t0 = data[idx + 4], t1 = data[idx + 5], t2 = data[idx + 6], t3 = data[idx + 7];
            long hdr = 8;
            if (size == 1) {
                if (pos + 16 > len) return false;
                size = ((long) (data[idx + 8] & 0xFF) << 56) | ((long) (data[idx + 9] & 0xFF) << 48)
                        | ((long) (data[idx + 10] & 0xFF) << 40) | ((long) (data[idx + 11] & 0xFF) << 32)
                        | ((long) (data[idx + 12] & 0xFF) << 24) | ((long) (data[idx + 13] & 0xFF) << 16)
                        | ((long) (data[idx + 14] & 0xFF) << 8) | (data[idx + 15] & 0xFFL);
                hdr = 16;
            } else if (size == 0) {
                size = len - pos;
            }
            if (size < hdr || pos + size > len) return false;
            if (t0 == 'm' && t1 == 'o' && t2 == 'o' && t3 == 'v') hasMoov = true;
            if (t0 == 'm' && t1 == 'd' && t2 == 'a' && t3 == 't') hasMdat = true;
            pos += size;
            boxCount++;
            if (pos == len) break;
        }
        return pos == len && hasMoov && hasMdat;
    }

    private static void pruneEmptyModelHits(List<ModelHit> hits) {
        if (hits == null || hits.isEmpty()) return;
        for (int i = hits.size() - 1; i >= 0; i--) {
            ModelHit mh = hits.get(i);
            if (mh.mp4Urls.isEmpty() && mh.localPaths.isEmpty() && mh.contentUris.isEmpty()) {
                hits.remove(i);
            }
        }
    }

    private static Map<String, Long> parseMapKeyValues(byte[] raw) {
        Map<String, Long> out = new HashMap<>();
        if (raw == null) return out;
        String s = new String(raw, StandardCharsets.UTF_8);
        String[] lines = s.split("\\n");
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String k = line.substring(0, colon).trim();
            String v = line.substring(colon + 1).trim();
            try {
                out.put(k, Long.parseLong(v));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    /**
     * Reads XHS's own Live Photo preload cache stored in the app's external files dir
     * (rescache/live_photo_netcache/preload) — readable directly inside XHS's process
     * without root and without network. Uses the '-map' sidecar metadata to slice exact
     * MP4 bytes out of pre-allocated 1MB cache files, verifying complete box tiling.
     */
    private static Mp4Source tryXhsPreloadCache(android.content.Context ctx, List<String> urls) {
        long start = System.currentTimeMillis();
        try {
            File extFiles = ctx.getExternalFilesDir(null);
            List<File> dirs = new ArrayList<>();
            if (extFiles != null) {
                dirs.add(new File(extFiles, "rescache/live_photo_netcache/preload"));
            }
            dirs.add(new File(ctx.getCacheDir(), "live_photo_netcache/preload"));

            Set<String> cacheNames = new HashSet<>();
            Set<String> hexIds = new HashSet<>();
            for (String u : urls) {
                if (u == null || u.toLowerCase(Locale.US).indexOf("xhscdn") < 0) continue;
                String path;
                try {
                    path = Uri.parse(u).getPath();
                } catch (Throwable t) {
                    path = null;
                }
                if (path == null || path.isEmpty()) continue;
                String clean = path.startsWith("/") ? path.substring(1) : path;
                if (clean.endsWith(".mp4")) clean = clean.substring(0, clean.length() - 4);
                String cacheName = clean.replace('/', '_');
                if (!cacheName.isEmpty() && cacheName.length() < 200) cacheNames.add(cacheName);
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9a-fA-F]{24,40}").matcher(cacheName);
                while (m.find()) hexIds.add(m.group().toLowerCase(Locale.US));
            }
            if (cacheNames.isEmpty() && hexIds.isEmpty()) return null;

            for (File dir : dirs) {
                if (System.currentTimeMillis() - start > 80L) break;
                if (!dir.isDirectory()) continue;
                Set<File> candidates = new java.util.LinkedHashSet<>();
                for (String cn : cacheNames) {
                    File f = new File(dir, cn);
                    if (f.isFile()) candidates.add(f);
                }
                if (candidates.isEmpty() && !hexIds.isEmpty()) {
                    File[] listed = dir.listFiles();
                    if (listed != null) {
                        for (File f : listed) {
                            String name = f.getName().toLowerCase(Locale.US);
                            if (name.endsWith("-map") || !f.isFile()) continue;
                            for (String hex : hexIds) {
                                if (name.contains(hex)) { candidates.add(f); break; }
                            }
                            if (candidates.size() >= 6) break;
                        }
                    }
                }
                for (File dataFile : candidates) {
                    if (System.currentTimeMillis() - start > 80L) break;
                    Mp4Source hit = readMappedCacheSlice(dataFile);
                    if (hit != null) return hit;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Mp4Source readMappedCacheSlice(File dataFile) {
        try {
            if (dataFile == null || !dataFile.isFile() || !dataFile.canRead()) return null;
            File mapFile = new File(dataFile.getParentFile(), dataFile.getName() + "-map");
            if (!mapFile.isFile() || mapFile.length() > 4096) return null;
            Map<String, Long> kv = parseMapKeyValues(readFileHead(mapFile, 2048));
            Long totalL = kv.get("total_file_size");
            Long cachedL = kv.get("cache_file_size");
            Long logicalL = kv.get("entry_logical_pos");
            Long amountL = kv.get("entry_data_amount");
            Long physL = kv.get("entry_physical_pos");
            if (totalL == null || cachedL == null) return null;
            long total = totalL;
            long cached = cachedL;
            long logical = logicalL != null ? logicalL : 0L;
            long amount = amountL != null ? amountL : total;
            long phys = physL != null ? physL : 0L;
            if (total < MIN_VIDEO_BYTES || total > MAX_VIDEO_BYTES) return null;
            if (cached < total) return null; // partial preload — never return truncated video
            if (logical != 0L || amount < total) return null;
            if (phys < 0L || phys + total > dataFile.length()) return null;
            byte[] bytes = readFileSlice(dataFile, phys, (int) total);
            if (!isCompleteMp4(bytes, bytes != null ? bytes.length : 0)) return null;
            return new Mp4Source(null, bytes, "xhs-preload");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Races up to 3 mirror URLs concurrently and returns the FIRST structurally complete
     * MP4. Critical on TUN proxy / VPN links where TLS handshake is ~0.7s, TTFB ~1-1.5s
     * and 300KB download takes 2.5-4s: parallel mirrors finish in max(best latency) instead
     * of sum(serial latencies), and generous connect/read timeouts avoid aborting at TTFB.
     */
    private static Mp4Source raceDownloadMp4(List<String> urls, long budgetMs) {
        if (urls == null || urls.isEmpty() || budgetMs < 300L) return null;
        List<String> candidates = new ArrayList<>();
        for (String u : urls) {
            if (u == null) continue;
            if (isHostCoolingDown(u)) continue;
            boolean dup = false;
            for (String c : candidates) if (c.equals(u)) { dup = true; break; }
            if (!dup) candidates.add(u);
            if (candidates.size() >= 3) break;
        }
        if (candidates.isEmpty()) return null;

        final long start = System.currentTimeMillis();
        final long deadline = start + budgetMs;
        final java.util.concurrent.ExecutorCompletionService<Mp4Source> ecs =
                new java.util.concurrent.ExecutorCompletionService<>(sRacePool);
        final List<java.util.concurrent.Future<Mp4Source>> futures = new ArrayList<>();
        final List<java.util.concurrent.atomic.AtomicReference<HttpURLConnection>> conns = new ArrayList<>();

        try {
            for (final String u : candidates) {
                final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> ref =
                        new java.util.concurrent.atomic.AtomicReference<>();
                conns.add(ref);
                final long perUrlDeadline = deadline;
                try {
                    futures.add(ecs.submit(new java.util.concurrent.Callable<Mp4Source>() {
                        @Override
                        public Mp4Source call() {
                            return downloadMp4Connected(u, perUrlDeadline, ref);
                        }
                    }));
                } catch (Throwable ignored) {
                    break; // pool saturated -> run with what was submitted
                }
            }
            if (futures.isEmpty()) return null;
            int remainingResults = futures.size();
            while (remainingResults > 0) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0L) break;
                java.util.concurrent.Future<Mp4Source> done;
                try {
                    done = ecs.poll(left, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (done == null) break; // timeout
                remainingResults--;
                try {
                    Mp4Source r = done.get();
                    if (r != null) {
                        r = new Mp4Source(r.file, r.bytes,
                                "race(urls=" + candidates.size() + ",costMs="
                                        + (System.currentTimeMillis() - start) + ")");
                        return r;
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        } finally {
            for (java.util.concurrent.Future<Mp4Source> f : futures) {
                try { f.cancel(true); } catch (Throwable ignored) {}
            }
            for (java.util.concurrent.atomic.AtomicReference<HttpURLConnection> ref : conns) {
                HttpURLConnection c = ref.get();
                if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static Mp4Source downloadMp4Connected(String targetUrl, long deadlineWallMs,
                                                  java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef) {
        HttpURLConnection conn = null;
        try {
            long budget = deadlineWallMs - System.currentTimeMillis();
            if (budget < 250L) return null;
            URL url = new URL(targetUrl);
            conn = (HttpURLConnection) url.openConnection();
            if (connRef != null) connRef.set(conn);
            // Sized for TUN proxy links: TLS ~0.7s, TTFB ~1.1-2.5s -> connect 3s, read 6s.
            int connectTimeout = (int) Math.min(3000L, Math.max(800L, budget));
            int readTimeout = (int) Math.min(6000L, Math.max(1500L, budget));
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                if (code == 403 || code == 404 || code == 410) markHostHttpRejected(targetUrl);
                PortalLog.i(TAG, "screenrec-live http code=" + code + " url=" + shortUrl(targetUrl));
                return null;
            }
            long contentLen = conn.getContentLengthLong();
            if (contentLen > MAX_VIDEO_BYTES) return null;
            InputStream in = null;
            try {
                in = conn.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream(
                        contentLen > 0 && contentLen < MAX_VIDEO_BYTES ? (int) contentLen : 256 * 1024);
                byte[] buf = new byte[65536];
                long total = 0L;
                int n;
                int headBytes = 0;
                byte[] headProbe = new byte[16];
                while ((n = in.read(buf)) > 0) {
                    if (Thread.currentThread().isInterrupted()) return null;
                    total += n;
                    if (total > MAX_VIDEO_BYTES) return null;
                    if (headBytes < 16) {
                        int copy = Math.min(16 - headBytes, n);
                        System.arraycopy(buf, 0, headProbe, headBytes, copy);
                        headBytes += copy;
                        if (headBytes >= 12 && !isMp4(headProbe, headBytes)) {
                            PortalLog.i(TAG, "screenrec-live dl not ftyp url=" + shortUrl(targetUrl));
                            return null;
                        }
                    }
                    out.write(buf, 0, n);
                }
                byte[] data = out.toByteArray();
                if (data.length < MIN_VIDEO_BYTES || !isCompleteMp4(data, data.length)) {
                    PortalLog.i(TAG, "screenrec-live dl incomplete-mp4 size=" + data.length
                            + " url=" + shortUrl(targetUrl));
                    return null;
                }
                return new Mp4Source(null, data, "download");
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            PortalLog.i(TAG, "screenrec-live dl err " + t.getClass().getSimpleName()
                    + " url=" + shortUrl(targetUrl));
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static Mp4Source downloadMp4(String urlStr, long deadlineWallMs) {
        if (urlStr == null) return null;
        if (isHostCoolingDown(urlStr)) return null;
        List<String> one = new ArrayList<>();
        one.add(urlStr);
        long budget = Math.min(5600L, deadlineWallMs - System.currentTimeMillis());
        return raceDownloadMp4(one, budget);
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

// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Picture;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.graphics.RenderNode;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.NinePatchDrawable;
import android.graphics.drawable.PictureDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.VectorDrawable;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.Layout;
import android.util.DisplayMetrics;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import com.github.leaf.hyperportal.util.PortalLog;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight Flyme-style View-tree collector for full-screen recognition (Stage 1).
 *
 * <p>Completely isolated from single-finger drag extraction in {@link Bridge} (Rule 2):
 * it runs only when system_server explicitly broadcasts {@code ACTION_COLLECT_VIEW_SNAPSHOT}
 * in response to a user-initiated full-screen recognition trigger.
 *
 * <p>Combines strict OPPO ({@code VisibleImageProcessRule}/{@code BitmapCaptureCanvas})
 * and Flyme ({@code FindContentCanvas}/{@code EmptyRules}) image filtering rules:
 * whitelist media views, blacklist chrome/avatars/icons/wallpapers/blur/nine-patch
 * drawables, reject input bars & toolbars, and enforce minimum physical size + aspect ratio.
 */
final class ScreenRecViewCollector {
    private static final String TAG = "HyperPortal/ViewCol";
    private static final String PROVIDER_URI = "content://com.github.leaf.hyperportal.files";
    private static final String METHOD_DELIVER = "deliverViewSnapshot";
    private static final String METHOD_DELIVER_IMAGE = "deliverViewImage";
    private static final String METHOD_DELIVER_LIVE_META = "deliverViewLiveMeta";
    private static final long MAX_ORIGINALS_DEADLINE_MS = 36000L;

    private static final int MAX_LIVE_ANCHORS = 16;
    private static final int MAX_ASSIST_COVERS = 32;
    private static final int MAX_OCCLUDERS = 220;
    private static final float OCCLUSION_DROP_RATIO = 0.45f;
    private static final int MAX_VISITED_VIEWS = 1400;
    private static final int MAX_TEXT_LINES = 220;
    private static final int MAX_IMAGE_CANDIDATES = 64;
    private static final int MAX_OUTPUT_IMAGES = 16;
    private static final int MIN_IMAGE_SIZE_PX = 130;
    private static final int SMALL_ICON_THRESHOLD_PX = 220;
    private static final int MAX_SKIP_LOGS = 40;
    private static final long MAX_SCAN_DURATION_MS = 140L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService DELIVER_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HyperPortal-ViewSnap");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService ORIGINAL_WORKER_POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "HyperPortal-ViewOrig");
        t.setDaemon(true);
        return t;
    });

    /** Chrome keywords that always mark non-content panels regardless of size. */
    private static final String[] CHROME_ALWAYS_KEYWORDS = {
            "floatingactionbutton", "emoji_panel", "emojipanel", "keyboard",
            "fragmentcontext", "pinned", "chatactivityenter", "avatarcontainer",
            "blurview", "blurred"
    };

    /** Keywords on leaf custom views that must skip text Canvas probing. */
    private static final String[] TEXT_PROBE_SKIP_KEYWORDS = {
            "blur", "scrim", "shadow", "divider", "spacer", "ripple",
            "lottie", "pag", "svga", "webview", "surface", "texture"
    };

    /** Bar-like chrome containers; only matched when bar-sized so full-screen wrappers aren't poisoned. */
    private static final String[] CHROME_BAR_KEYWORDS = {
            "toolbar", "actionbar", "action_bar", "titlebar", "title_bar",
            "headerbar", "header_bar", "tablayout", "tab_bar", "tabbar",
            "bottomnavigation", "bottom_bar", "bottombar", "navigationbar",
            "input", "composer", "statusbar", "status_bar", "navbar", "nav_bar"
    };

    /** Hard image class / view-id blacklist inspired by OPPO & Flyme rules. */
    private static final String[] IMAGE_HARD_BLACKLIST = {
            "avatar", "portrait", "head_img", "headimg", "user_head", "userhead",
            "wallpaper", "chat_bg", "chatbg", "status_bar", "nav_bar",
            "lottie", "pagview", "svga",
            "pendantanim", "sgcover", "hotcover", "flowavatar", "danmaku"
    };

    /** Small-icon blacklist applied only when the view is smaller than SMALL_ICON_THRESHOLD_PX. */
    private static final String[] IMAGE_SMALL_BLACKLIST = {
            "icon", "ic_", "logo", "badge", "indicator", "divider",
            "btn_", "button", "close", "back", "more", "menu", "send"
    };

    /** Known real-media view classes that bypass aggressive chrome heuristics. */
    private static final String[] IMAGE_WHITELIST_CLASSES = {
            "ChatMessageCell", "BackupImageView", "URLImageView", "ChattingEmojiView",
            "SimpleDraweeView", "PhotoView", "SubsamplingScaleImageView", "BigImageView",
            "ScaleImageView", "TouchImageView", "GifImageView", "PhotoImageView",
            "AIOImageView", "BubbleImageView", "RoundImageView", "RoundedImageView",
            "AsyncImageView", "NetworkImageView", "GlideImageView", "CoolapkImageView",
            "MatrixImageView", "ShapeableImageView",
            // From ColorOS 17 DirectService.db liveExtraction / extractImageRuleV4
            "NoteXYImageView", "CommentSinglePictureView", "SmartImageView",
            "CoverImageView", "RemoteImageView", "ImEmojiImageView",
            "KwaiImageView", "XYImageView", "FeedItemPicView", "RoundCornerGifView"
    };

    private static final String[] VIEWER_CLASSES = {
            "PhotoView", "SubsamplingScaleImageView", "PhotoViewer", "Gallery", "BigImageView"
    };

    private ScreenRecViewCollector() {
    }

    static void handleBroadcast(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        final String token = intent.getStringExtra("session_token");
        if (token == null || token.isEmpty()) {
            return;
        }
        String targetPkg = intent.getStringExtra("target_package");
        final String myPkg = context.getPackageName();
        if (targetPkg != null && !targetPkg.isEmpty() && !targetPkg.equals(myPkg)) {
            return;
        }
        final Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        MAIN.post(() -> collectOnMain(appCtx, token, myPkg));
    }

    private static void collectOnMain(Context ctx, String token, String pkg) {
        long start = System.currentTimeMillis();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        Activity activity = ScreenRecLivePhoto.findForegroundActivity(null, pkg);
        View root = findBestRootForActivity(pkg, activity, screenW, screenH);
        if (root == null) {
            root = findTopVisibleRoot(pkg);
        }
        if (root == null) {
            return;
        }
        float density = dm.density > 0f ? dm.density : 2.75f;
        int safeTop = resolveBarHeight(ctx, "status_bar_height", Math.round(32f * density));
        int safeBottom = screenH - resolveBarHeight(ctx, "navigation_bar_height", Math.round(20f * density));

        CollectorState state = new CollectorState(screenW, screenH, density, safeTop, safeBottom, start);
        state.activityRef = activity != null ? new WeakReference<>(activity) : null;
        String activityName = activity != null ? activity.getClass().getName() : null;
        if (activityName != null) {
            state.liveRules = LivePhotoRules.matchRules(pkg, activityName);
        } else {
            // Never apply cross-page viewClassName rules when activity is unknown;
            // only allow pure behaviorClassName (player surface) rules as a safe fallback.
            List<LivePhotoRules.Rule> fallback = new ArrayList<>();
            for (LivePhotoRules.Rule r : LivePhotoRules.rulesForPackage(pkg)) {
                if (r.behaviorClassNames != null && r.behaviorClassNames.length > 0) fallback.add(r);
            }
            state.liveRules = fallback;
        }
        int[] loc = new int[2];
        walk(root, false, loc, state);
        if (!state.liveRules.isEmpty()) {
            mergeLiveCandidates(state);
        }
        int rawImgs = state.images.size();
        filterOccludedCandidates(state.images, state);
        filterOccludedTexts(state.texts, state);
        int afterOcc = state.images.size();

        final List<TextEntry> texts = new ArrayList<>(state.texts);
        final List<ImageCandidate> dedupedCandidates = filterAndDedupeImages(state.images, state);
        final List<Rect> images = new ArrayList<>(dedupedCandidates.size());
        final List<ImageSourceRecord> sourceRecords = new ArrayList<>(dedupedCandidates.size());
        int liveCandCount = 0;
        int currentPageIndex = extractCurrentPageIndex(state.texts, state.liveRules);
        StringBuilder boxesDiag = new StringBuilder();
        for (int i = 0; i < dedupedCandidates.size(); i++) {
            ImageCandidate c = dedupedCandidates.get(i);
            if (c.liveCandidate) liveCandCount++;
            images.add(c.rect);
            View coverView = c.coverView != null ? c.coverView : c.sourceView;
            Object probeSeed = Bridge.captureScreenRecProbeSeed(coverView);
            Bitmap fastBmp = Bridge.captureScreenRecFastBitmap(coverView);
            View liveProbe = c.liveView != null ? c.liveView : (c.liveCandidate ? c.sourceView : null);
            int adPos = c.liveCandidate
                    ? findAdapterPosition(liveProbe != null ? liveProbe : c.sourceView) : -1;
            sourceRecords.add(new ImageSourceRecord(
                    i, new Rect(c.rect), new WeakReference<>(coverView), probeSeed, fastBmp,
                    c.liveCandidate && liveProbe != null ? new WeakReference<>(liveProbe) : null,
                    c.coverView != null ? new WeakReference<>(c.coverView) : null,
                    c.livePhotoVersion,
                    state.activityRef,
                    adPos,
                    currentPageIndex,
                    c.allowBroadSearch));
            if (i < 16) {
                if (boxesDiag.length() > 0) boxesDiag.append(' ');
                View sv = c.sourceView != null ? c.sourceView : c.liveView;
                String cls = sv != null ? sv.getClass().getSimpleName() : "?";
                boxesDiag.append(i).append(':').append(cls)
                        .append('(').append(c.rect.left).append(',').append(c.rect.top)
                        .append(',').append(c.rect.right).append(',').append(c.rect.bottom).append(')')
                        .append(c.liveCandidate ? (c.allowBroadSearch ? "#SB" : "#S") : "")
                        .append(adPos >= 0 ? "@" + adPos : "");
            }
        }
        // Deliver Live Photo candidates FIRST so static original downloads never eat
        // the session's time budget before live items get resolved. Keep rec.index as
        // the original snapshot slot index (bridge maps by index).
        Collections.sort(sourceRecords, new java.util.Comparator<ImageSourceRecord>() {
            @Override
            public int compare(ImageSourceRecord a, ImageSourceRecord b) {
                return Boolean.compare(b.liveViewRef != null, a.liveViewRef != null);
            }
        });

        PortalLog.i(TAG, "view snapshot pkg=" + pkg + " act=" + activityName
                + " actPidMatch=" + (activity != null)
                + " root=" + root.getClass().getSimpleName()
                + " visited=" + state.visited
                + " texts=" + texts.size() + " images=" + images.size()
                + " rawImgs=" + rawImgs + " afterOcc=" + afterOcc
                + " liveRules=" + state.liveRules.size() + " liveCand=" + liveCandCount
                + " pageIdx=" + currentPageIndex
                + " elapsed_ms=" + (System.currentTimeMillis() - start));
        if (boxesDiag.length() > 0) {
            PortalLog.i(TAG, "boxes " + boxesDiag + " wins=" + describeWindows(pkg));
        }
        if (!state.skipLogs.isEmpty()) {
            int limit = Math.min(state.skipLogs.size(), 12);
            PortalLog.i(TAG, "skipImg pkg=" + pkg + " count=" + state.skipLogs.size()
                    + " " + state.skipLogs.subList(0, limit));
        }

        if (texts.isEmpty() && images.isEmpty()) {
            return;
        }

        DELIVER_EXECUTOR.execute(() -> {
            // Stage 1 snapshot MUST be delivered immediately before resolving originals.
            deliver(ctx, token, pkg, texts, images);
            if (!sourceRecords.isEmpty()) {
                deliverOriginalImages(ctx, token, sourceRecords);
            }
        });
    }

    private static void deliverOriginalImages(
            Context ctx, String token, List<ImageSourceRecord> records) {
        final long deadline = System.currentTimeMillis() + MAX_ORIGINALS_DEADLINE_MS;
        final java.util.Map<String, ScreenRecLivePhoto.PageModelIndex> pageIndexMap =
                new java.util.HashMap<>();
        for (ImageSourceRecord rec : records) {
            if (rec.liveViewRef == null || rec.activityRef == null) continue;
            Activity act = rec.activityRef.get();
            if (act == null) continue;
            String key = System.identityHashCode(act) + ":" + rec.livePhotoVersion;
            if (!pageIndexMap.containsKey(key)) {
                try {
                    pageIndexMap.put(key,
                            ScreenRecLivePhoto.buildPageModelIndex(act, rec.livePhotoVersion));
                } catch (Throwable t) {
                    PortalLog.w(TAG, "buildPageModelIndex failed", t);
                    pageIndexMap.put(key, null);
                }
            }
        }

        // Step A: Fast zero-network Live Meta pass. Lights up "实况" badges in HyperPortal
        // within milliseconds before any static/network downloads run.
        final java.util.Map<Integer, ScreenRecLivePhoto.ProbeResult> probeResults =
                new java.util.HashMap<>();
        for (ImageSourceRecord rec : records) {
            if (rec.liveViewRef == null) continue;
            View liveView = rec.liveViewRef.get();
            if (liveView == null) continue;
            View coverView = rec.coverViewRef != null ? rec.coverViewRef.get() : null;
            Activity act = rec.activityRef != null ? rec.activityRef.get() : null;
            ScreenRecLivePhoto.PageModelIndex sharedIndex = act != null
                    ? pageIndexMap.get(System.identityHashCode(act) + ":" + rec.livePhotoVersion)
                    : null;
            List<String> seedUrls = Bridge.extractScreenRecSeedUrls(rec.probeSeed);
            try {
                ScreenRecLivePhoto.ProbeResult probe = ScreenRecLivePhoto.probeLiveMeta(
                        ctx, liveView, coverView != null ? coverView : rec.viewRef.get(),
                        act, rec.livePhotoVersion, rec.adapterPosition, rec.currentPageIndex,
                        rec.allowBroadSearch, sharedIndex, seedUrls);
                if (probe != null && (probe.localMp4 != null || !probe.mp4Urls.isEmpty())) {
                    probeResults.put(rec.index, probe);
                    deliverLiveMeta(ctx, token, rec.index, probe, rec.livePhotoVersion);
                }
            } catch (Throwable t) {
                PortalLog.w(TAG, "probeLiveMeta failed idx=" + rec.index, t);
            }
        }

        // Step B: Deliver local-cache Live Photos first, then static/animated originals.
        // Remote-only Live MP4 downloads are owned by HyperPortal's LivePhotoDownloadManager.
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(records.size());
        for (final ImageSourceRecord rec : records) {
            final ScreenRecLivePhoto.ProbeResult probe = probeResults.get(rec.index);
            ORIGINAL_WORKER_POOL.execute(() -> {
                try {
                    deliverSingleOriginalImage(ctx, token, rec, deadline, probe);
                } finally {
                    latch.countDown();
                }
            });
        }
        try {
            long waitMs = Math.max(1000L, deadline - System.currentTimeMillis() + 500L);
            latch.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void deliverLiveMeta(
            Context ctx, String token, int index,
            ScreenRecLivePhoto.ProbeResult probe, int livePhotoVersion) {
        try {
            Bundle bundle = new Bundle();
            bundle.putInt("view_image_index", index);
            bundle.putStringArrayList("view_image_mp4_urls", new ArrayList<>(probe.mp4Urls));
            bundle.putStringArrayList("view_image_cover_urls", new ArrayList<>(probe.coverUrls));
            bundle.putInt("view_image_live_version", livePhotoVersion);
            bundle.putBoolean("view_image_has_local_mp4", probe.localMp4 != null);
            ctx.getContentResolver().call(
                    Uri.parse(PROVIDER_URI), METHOD_DELIVER_LIVE_META, token, bundle);
        } catch (Throwable t) {
            PortalLog.w(TAG, "deliverLiveMeta failed idx=" + index, t);
        }
    }

    private static void deliverSingleOriginalImage(
            Context ctx, String token, ImageSourceRecord rec, long deadline,
            ScreenRecLivePhoto.ProbeResult probe) {
        long remaining = deadline - System.currentTimeMillis();
        boolean isLocalLive = probe != null && probe.localMp4 != null;
        if (remaining < (isLocalLive ? 3500L : 2000L)) {
            PortalLog.i(TAG, "deliverOriginalImages budget exhausted at idx=" + rec.index
                    + " localLive=" + isLocalLive + " remainingMs=" + remaining);
            return;
        }
        Bridge.ScreenRecImagePayload payload = null;
        ParcelFileDescriptor pfd = null;
        ParcelFileDescriptor videoPfd = null;
        try {
            View liveView = rec.liveViewRef != null ? rec.liveViewRef.get() : null;
            View coverView = rec.coverViewRef != null ? rec.coverViewRef.get() : null;
            if (isLocalLive) {
                payload = Bridge.resolveScreenRecLocalLivePayloadOnBg(
                        ctx, rec.viewRef.get(), liveView, coverView,
                        rec.fastBitmap, probe.localMp4, probe.coverUrls,
                        Math.min(System.currentTimeMillis() + 6000L, deadline));
            } else {
                // Non-live or remote-only Live Photo (MP4 download is handled in HyperPortal).
                payload = Bridge.resolveScreenRecImageOnBg(
                        ctx, rec.viewRef.get(), rec.probeSeed, rec.fastBitmap,
                        rec.rect.width(), rec.rect.height());
            }
            if (payload == null) {
                return;
            }
            pfd = openPayloadPfd(ctx, payload);
            if (pfd == null) {
                return;
            }
            Bundle bundle = new Bundle();
            bundle.putInt("view_image_index", rec.index);
            bundle.putParcelable("view_image_pfd", pfd);
            bundle.putString("view_image_mime", payload.mime != null ? payload.mime : "image/png");
            bundle.putBoolean("view_image_animated", payload.isAnimated);
            bundle.putInt("view_image_width", payload.width);
            bundle.putInt("view_image_height", payload.height);
            bundle.putString("view_image_source", payload.source != null ? payload.source : "");
            if (payload.mp4File != null || (payload.mp4Bytes != null && payload.mp4Bytes.length > 0)) {
                videoPfd = openMp4Pfd(ctx, payload);
                if (videoPfd != null) {
                    bundle.putParcelable("view_image_video_pfd", videoPfd);
                    bundle.putBoolean("view_image_is_live", true);
                    bundle.putString("view_image_mime", "image/jpeg");
                    bundle.putBoolean("view_image_animated", false);
                    PortalLog.i(TAG, "deliverOriginalImages live candidate idx=" + rec.index
                            + " mp4Pfd ready");
                }
            }
            Bundle resp = ctx.getContentResolver().call(
                    Uri.parse(PROVIDER_URI), METHOD_DELIVER_IMAGE, token, bundle);
            if (resp == null || !resp.getBoolean("accepted", false)) {
                PortalLog.w(TAG, "deliverOriginalImages rejected idx=" + rec.index
                        + " mime=" + payload.mime + " src=" + payload.source
                        + " live=" + (videoPfd != null) + " respNull=" + (resp == null));
                return;
            }
        } catch (Throwable t) {
            PortalLog.w(TAG, "deliverOriginalImages failed idx=" + rec.index, t);
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
            }
            if (videoPfd != null) {
                try {
                    videoPfd.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static ParcelFileDescriptor openMp4Pfd(Context ctx, Bridge.ScreenRecImagePayload payload) {
        try {
            if (payload.mp4File != null && payload.mp4File.isFile() && payload.mp4File.canRead()) {
                return ParcelFileDescriptor.open(payload.mp4File, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            if (payload.mp4Bytes != null && payload.mp4Bytes.length > 0) {
                File tmp = File.createTempFile("hp_sr_mp4_", ".mp4", ctx.getCacheDir());
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(payload.mp4Bytes);
                    out.flush();
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return pfd;
            }
        } catch (Throwable t) {
            PortalLog.w(TAG, "openMp4Pfd failed", t);
        }
        return null;
    }


    private static ParcelFileDescriptor openPayloadPfd(Context ctx, Bridge.ScreenRecImagePayload payload) {
        try {
            if (payload.file != null && payload.file.isFile() && payload.file.canRead()) {
                return ParcelFileDescriptor.open(payload.file, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            if (payload.bytes != null && payload.bytes.length > 0) {
                File tmp = File.createTempFile("hp_sr_", ".tmp", ctx.getCacheDir());
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(payload.bytes);
                    out.flush();
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                // Unlink while open so zero temp files ever leak.
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return pfd;
            }
            if (payload.bitmap != null && !payload.bitmap.isRecycled()) {
                Bitmap bmp = payload.bitmap;
                boolean recycleScaled = false;
                int maxEdge = Math.max(bmp.getWidth(), bmp.getHeight());
                if (maxEdge > 4096) {
                    float scale = 4096f / (float) maxEdge;
                    int nw = Math.max(1, Math.round(bmp.getWidth() * scale));
                    int nh = Math.max(1, Math.round(bmp.getHeight() * scale));
                    bmp = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                    recycleScaled = (bmp != payload.bitmap);
                }
                File tmp = File.createTempFile("hp_sr_", ".tmp", ctx.getCacheDir());
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    boolean usePng = Math.max(bmp.getWidth(), bmp.getHeight()) <= 1600 || bmp.hasAlpha();
                    Bitmap.CompressFormat fmt = usePng
                            ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
                    int quality = usePng ? 100 : 95;
                    if (!bmp.compress(fmt, quality, out)) {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                        return null;
                    }
                    out.flush();
                } finally {
                    if (recycleScaled && !bmp.isRecycled()) {
                        bmp.recycle();
                    }
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return pfd;
            }
        } catch (Throwable t) {
            PortalLog.w(TAG, "openPayloadPfd failed", t);
        }
        return null;
    }

    private static void deliver(Context ctx, String token, String pkg,
                                List<TextEntry> texts, List<Rect> images) {
        try {
            Bundle bundle = new Bundle();
            bundle.putString("view_source_pkg", pkg);
            if (!texts.isEmpty()) {
                ArrayList<String> lines = new ArrayList<>(texts.size());
                float[] rects = new float[texts.size() * 4];
                int[] paras = new int[texts.size()];
                boolean hasAnyCharXs = false;
                int totalEdges = 0;
                for (TextEntry e : texts) {
                    if (e.charXs != null && e.charXs.length == e.text.length() + 1) {
                        hasAnyCharXs = true;
                        totalEdges += e.charXs.length;
                    }
                }
                int[] charCounts = hasAnyCharXs ? new int[texts.size()] : null;
                float[] charXsFlat = hasAnyCharXs ? new float[totalEdges] : null;
                int xsCursor = 0;
                for (int i = 0; i < texts.size(); i++) {
                    TextEntry e = texts.get(i);
                    lines.add(e.text);
                    rects[i * 4] = e.rect.left;
                    rects[i * 4 + 1] = e.rect.top;
                    rects[i * 4 + 2] = e.rect.right;
                    rects[i * 4 + 3] = e.rect.bottom;
                    paras[i] = e.paraIndex;
                    if (hasAnyCharXs) {
                        if (e.charXs != null && e.charXs.length == e.text.length() + 1) {
                            charCounts[i] = e.text.length();
                            System.arraycopy(e.charXs, 0, charXsFlat, xsCursor, e.charXs.length);
                            xsCursor += e.charXs.length;
                        } else {
                            charCounts[i] = 0;
                        }
                    }
                }
                bundle.putStringArrayList("view_text_lines", lines);
                bundle.putFloatArray("view_text_rects", rects);
                bundle.putIntArray("view_text_paras", paras);
                if (hasAnyCharXs) {
                    bundle.putIntArray("view_text_char_counts", charCounts);
                    bundle.putFloatArray("view_text_char_xs", charXsFlat);
                }
            }
            if (!images.isEmpty()) {
                int[] imgRects = new int[images.size() * 4];
                for (int i = 0; i < images.size(); i++) {
                    Rect r = images.get(i);
                    imgRects[i * 4] = r.left;
                    imgRects[i * 4 + 1] = r.top;
                    imgRects[i * 4 + 2] = r.right;
                    imgRects[i * 4 + 3] = r.bottom;
                }
                bundle.putIntArray("view_image_rects", imgRects);
            }
            ctx.getContentResolver().call(Uri.parse(PROVIDER_URI), METHOD_DELIVER, token, bundle);
        } catch (Throwable t) {
            PortalLog.w(TAG, "deliverViewSnapshot failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static View findTopVisibleRoot(String myPkg) {
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            if (wmg == null) {
                return null;
            }
            Field f = wmgCls.getDeclaredField("mViews");
            f.setAccessible(true);
            Object raw = f.get(wmg);
            if (!(raw instanceof List)) {
                return null;
            }
            List<View> views = (List<View>) raw;
            View focusedCandidate = null;
            View bestFallback = null;
            for (int i = views.size() - 1; i >= 0; i--) {
                View v = views.get(i);
                if (v == null || !v.isAttachedToWindow() || v.getVisibility() != View.VISIBLE) {
                    continue;
                }
                if (v.getWidth() < 200 || v.getHeight() < 200) {
                    continue;
                }
                String vPkg = v.getContext() != null ? v.getContext().getPackageName() : "";
                if ("com.github.leaf.hyperportal".equals(vPkg)) {
                    continue;
                }
                if (v.hasWindowFocus()) {
                    focusedCandidate = v;
                    break;
                }
                if (bestFallback == null || (long) v.getWidth() * v.getHeight()
                        > (long) bestFallback.getWidth() * bestFallback.getHeight()) {
                    bestFallback = v;
                }
            }
            return focusedCandidate != null ? focusedCandidate : bestFallback;
        } catch (Throwable t) {
            PortalLog.w(TAG, "findTopVisibleRoot failed", t);
            return null;
        }
    }

    private static View findBestRootForActivity(String myPkg, Activity activity, int screenW, int screenH) {
        // Prefer a full-screen focused window of this package (e.g. photo viewer Dialog
        // or expanded comment sheet) over an obscured background Activity decor view.
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            Field f = wmgCls.getDeclaredField("mViews");
            f.setAccessible(true);
            Object raw = f.get(wmg);
            if (raw instanceof List) {
                List<?> all = (List<?>) raw;
                for (int i = all.size() - 1; i >= 0; i--) {
                    Object item = all.get(i);
                    if (!(item instanceof View)) continue;
                    View v = (View) item;
                    if (!v.isAttachedToWindow() || v.getVisibility() != View.VISIBLE
                            || !v.hasWindowFocus()) continue;
                    String vPkg = v.getContext() != null ? v.getContext().getPackageName() : "";
                    if ("com.github.leaf.hyperportal".equals(vPkg)) continue;
                    if (myPkg != null && !myPkg.isEmpty() && !vPkg.isEmpty() && !myPkg.equals(vPkg)) continue;
                    if (v.getWidth() >= screenW * 0.85f && v.getHeight() >= screenH * 0.55f) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (activity != null) {
            try {
                if (activity.getWindow() != null) {
                    View mainDecor = activity.getWindow().getDecorView();
                    if (mainDecor != null && mainDecor.isAttachedToWindow()
                            && mainDecor.getVisibility() == View.VISIBLE
                            && mainDecor.getWidth() >= 200 && mainDecor.getHeight() >= 200) {
                        return mainDecor;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            Field f = wmgCls.getDeclaredField("mViews");
            f.setAccessible(true);
            Object raw = f.get(wmg);
            if (!(raw instanceof List) || activity == null) return null;
            List<View> ownWins = new ArrayList<>();
            for (Object item : (List<?>) raw) {
                if (!(item instanceof View)) continue;
                View v = (View) item;
                if (!v.isAttachedToWindow() || v.getVisibility() != View.VISIBLE
                        || v.getWidth() < 200 || v.getHeight() < 200) continue;
                String vPkg = v.getContext() != null ? v.getContext().getPackageName() : "";
                if ("com.github.leaf.hyperportal".equals(vPkg)) continue;
                if (isWindowOwnedByActivity(v, activity)) {
                    ownWins.add(v);
                }
            }
            View focused = null;
            for (int i = ownWins.size() - 1; i >= 0; i--) {
                if (ownWins.get(i).hasWindowFocus()) {
                    focused = ownWins.get(i);
                    break;
                }
            }
            if (focused != null) return focused;
            if (!ownWins.isEmpty()) {
                return ownWins.get(ownWins.size() - 1);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isWindowOwnedByActivity(View v, Activity act) {
        try {
            if (act.getWindow() != null) {
                View decor = act.getWindow().getDecorView();
                if (v == decor) return true;
                if (v.getWindowToken() != null && v.getWindowToken() == decor.getWindowToken()) return true;
            }
            Activity ctxAct = contextActivityOf(v.getContext());
            return ctxAct == act;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Activity contextActivityOf(Context ctx) {
        try {
            Context cur = ctx;
            for (int i = 0; i < 6 && cur != null; i++) {
                if (cur instanceof Activity) return (Activity) cur;
                if (cur instanceof android.content.ContextWrapper) {
                    Context base = ((android.content.ContextWrapper) cur).getBaseContext();
                    if (base == cur) break;
                    cur = base;
                } else {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void walk(View view, boolean insideChrome, int[] loc, CollectorState state) {
        if (view == null || state.visited >= MAX_VISITED_VIEWS) {
            return;
        }
        if (System.currentTimeMillis() - state.startMs > MAX_SCAN_DURATION_MS) {
            return;
        }
        if (view.getVisibility() != View.VISIBLE) {
            return;
        }
        int vw = view.getWidth();
        int vh = view.getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }
        state.drawSeq++;
        state.currentOrder = state.drawSeq;
        int myOrder = state.currentOrder;
        // Live Photo pre-checks for alpha=0 cover/player layers (during playback the cover
        // ImageView often stays VISIBLE with alpha=0). Recorded ONLY for pairing into visible
        // image boxes; never creates a box of its own unless paired with a visible anchor.
        if (!state.liveRules.isEmpty() && vw >= MIN_IMAGE_SIZE_PX && vh >= MIN_IMAGE_SIZE_PX) {
            String rawCls = view.getClass().getName();
            if (view instanceof ImageView && state.assistCovers.size() < MAX_ASSIST_COVERS) {
                LivePhotoRules.Rule assistRule = findAssistCoverRule(state.liveRules, rawCls);
                if (assistRule != null) {
                    view.getLocationOnScreen(loc);
                    AssistCoverRef ref = new AssistCoverRef(
                            view,
                            new Rect(loc[0], loc[1], loc[0] + vw, loc[1] + vh),
                            assistRule);
                    ref.drawOrder = myOrder;
                    state.assistCovers.add(ref);
                }
            } else if (view.getAlpha() < 0.05f
                    && (view instanceof TextureView || view instanceof SurfaceView)
                    && state.liveAnchors.size() < MAX_LIVE_ANCHORS
                    && !isBlacklistedImageName(rawCls, "", vw, vh)) {
                LivePhotoRules.Rule lr = findLiveAnchorRule(state.liveRules, view, rawCls, vw, vh);
                if (lr != null) {
                    view.getLocationOnScreen(loc);
                    Rect r = clipToSafe(new Rect(loc[0], loc[1], loc[0] + vw, loc[1] + vh), state);
                    if (r != null && r.width() >= MIN_IMAGE_SIZE_PX && r.height() >= MIN_IMAGE_SIZE_PX) {
                        state.liveAnchors.add(new LiveAnchor(view, r, lr, true, false, myOrder));
                    }
                }
            }
        }
        if (view.getAlpha() < 0.05f) {
            return;
        }
        // Skip input boxes and standard toggle/progress widgets completely.
        if (view instanceof EditText || view instanceof ProgressBar || view instanceof SeekBar
                || view instanceof Switch || view instanceof CheckBox || view instanceof RadioButton) {
            return;
        }

        state.visited++;
        view.getLocationOnScreen(loc);
        int left = loc[0];
        int top = loc[1];
        int right = left + vw;
        int bottom = top + vh;
        if (right <= 0 || left >= state.screenW || bottom <= state.safeTop || top >= state.safeBottom) {
            return;
        }

        String clsName = view.getClass().getName();
        String simpleName = view.getClass().getSimpleName();
        String idName = safeResourceName(view);
        boolean chromeHere = insideChrome || isChromeContainer(clsName, idName, vw, vh, state.screenW, state.screenH);
        recordOccluderIfAny(view, left, top, vw, vh, myOrder, state);

        // 1. Telegram ChatMessageCell / BackupImageView direct extraction (exact ImageReceiver rect!)
        if (simpleName.contains("ChatMessageCell")) {
            if (!chromeHere) {
                extractTelegramCell(view, left, top, true, state);
            }
            return;
        }
        if (simpleName.contains("BackupImageView")) {
            if (!chromeHere) {
                extractTelegramCell(view, left, top, false, state);
            }
            return;
        }

        // 2. TextView line-level extraction (Flyme Stage 1)
        if (view instanceof TextView) {
            if (state.texts.size() < MAX_TEXT_LINES) {
                extractTextViewLines((TextView) view, left, top, state);
            }
            return;
        }

        // 3. ImageView with strict OPPO/Flyme blacklist + drawable validation.
        // Live Photo rule applies directly to ImageViews whose class is listed in
        // viewClassName (e.g. NoteXYImageView, CoverImageView, RemoteImageView) — this
        // is what lets Xiaobu extract Live Photos from thumbnails without opening them.
        if (view instanceof ImageView) {
            if (!chromeHere && state.images.size() < MAX_IMAGE_CANDIDATES) {
                LivePhotoRules.Rule liveRule = findLiveImageRule(state.liveRules, view, clsName, vw, vh);
                extractImageView((ImageView) view, clsName, simpleName, idName,
                        left, top, vw, vh, state, liveRule);
            } else if (chromeHere && vw >= 120 && vh >= 120) {
                ImageView iv = (ImageView) view;
                state.recordSkip(simpleName, idName, iv.getDrawable(), vw, vh, "chrome");
            }
            return;
        }

        // 3b. Live Photo player surface / container anchor (TextureView, SurfaceView, containers).
        // Surfaces and explicit player containers may create a standalone box if nothing overlaps;
        // generic ViewGroup containers in viewClassName (e.g. CommentSinglePictureView) only merge
        // into an existing image box so we never draw two overlapping boxes.
        if (!chromeHere && !state.liveRules.isEmpty()
                && state.liveAnchors.size() < MAX_LIVE_ANCHORS
                && vw >= MIN_IMAGE_SIZE_PX && vh >= MIN_IMAGE_SIZE_PX
                && !isBlacklistedImageName(clsName, idName, vw, vh)) {
            LivePhotoRules.Rule liveRule = findLiveAnchorRule(state.liveRules, view, clsName, vw, vh);
            if (liveRule != null) {
                Rect r = clipToSafe(new Rect(left, top, right, bottom), state);
                if (r != null && r.width() >= MIN_IMAGE_SIZE_PX && r.height() >= MIN_IMAGE_SIZE_PX) {
                    boolean isSurface = view instanceof TextureView || view instanceof SurfaceView;
                    boolean playerContainer = ScreenRecLivePhoto.isLivePlayerContainerName(clsName);
                    state.liveAnchors.add(new LiveAnchor(view, r, liveRule, isSurface,
                            isSurface || playerContainer, myOrder));
                }
            }
        }

        // 4. ViewGroup recursion (also penetrates Compose AndroidViewsHandler)
        if (view instanceof ViewGroup) {
            if (clsName.contains("AndroidComposeView") && state.texts.size() < MAX_TEXT_LINES) {
                try {
                    probeCanvasTextOnly(view, left, top, state);
                } catch (Throwable ignored) {
                }
            }
            ViewGroup vg = (ViewGroup) view;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                walk(vg.getChildAt(i), chromeHere, loc, state);
                if (state.visited >= MAX_VISITED_VIEWS) {
                    return;
                }
            }
            return;
        }

        // 5. Leaf custom-drawn view: unified Flyme-style Canvas probe for text + images
        if (view instanceof TextureView || view instanceof SurfaceView
                || clsName.contains("WebView") || isBackgroundBlurDrawable(view.getBackground())) {
            return;
        }
        int bandMarginPx = Math.round(76f * state.density);
        boolean inBarBand = bottom <= state.safeTop + bandMarginPx || top >= state.safeBottom - bandMarginPx;
        boolean wantImages = !chromeHere && !inBarBand && vw >= MIN_IMAGE_SIZE_PX && vh >= MIN_IMAGE_SIZE_PX
                && state.images.size() < MAX_IMAGE_CANDIDATES
                && !isBlacklistedImageName(clsName, idName, vw, vh)
                && !isProbeSkippedName(clsName, idName);
        boolean wantText = state.texts.size() < MAX_TEXT_LINES
                && vw >= 16 && vh >= 12
                && !isTextProbeSkippedName(clsName, idName);
        if (wantImages || wantText) {
            probeLeafViewCanvas(view, clsName, left, top, wantText, wantImages, state);
        }
    }

    private static void extractTextViewLines(TextView tv, int viewLeft, int viewTop, CollectorState state) {
        CharSequence raw = tv.getText();
        if (raw == null) {
            return;
        }
        String full = raw.toString();
        if (full.trim().isEmpty()) {
            return;
        }
        int padL = tv.getTotalPaddingLeft();
        int padT = tv.getTotalPaddingTop();
        int scrollX = tv.getScrollX();
        int scrollY = tv.getScrollY();
        Layout layout = tv.getLayout();
        Rect visibleBounds = new Rect();
        if (!tv.getGlobalVisibleRect(visibleBounds) || visibleBounds.width() < 8 || visibleBounds.height() < 8) {
            return;
        }
        if (layout == null || layout.getLineCount() == 0) {
            String trimmed = full.trim();
            Rect rawRect = new Rect(viewLeft, viewTop, viewLeft + tv.getWidth(), viewTop + tv.getHeight());
            int origH = rawRect.height();
            if (!rawRect.intersect(visibleBounds) || rawRect.height() < origH * 0.45f) {
                return;
            }
            Rect r = clipToSafe(rawRect, state);
            if (r != null && state.dedupText(trimmed, r)) {
                float[] charXs = computeCharXs(trimmed, tv.getPaint(), r.left, r.right);
                state.texts.add(new TextEntry(trimmed, new RectF(r), state.nextPara++, state.currentOrder, tv, charXs));
            }
            return;
        }
        Rect lineRect = new Rect();
        int basePara = state.nextPara++;
        int lineCount = layout.getLineCount();
        Paint.FontMetricsInt fm = tv.getPaint() != null ? tv.getPaint().getFontMetricsInt() : null;
        for (int i = 0; i < lineCount && state.texts.size() < MAX_TEXT_LINES; i++) {
            int s = layout.getLineStart(i);
            int e = layout.getLineEnd(i);
            if (e <= s || s < 0 || e > full.length()) {
                continue;
            }
            String lineStr = full.substring(s, e).replace('\n', ' ').trim();
            if (lineStr.isEmpty()) {
                continue;
            }
            layout.getLineBounds(i, lineRect);
            int lineTop = lineRect.top;
            int lineBottom = lineRect.bottom;
            if (fm != null) {
                int baseline = layout.getLineBaseline(i);
                int tightTop = Math.max(lineRect.top, baseline + fm.ascent);
                int tightBottom = Math.min(lineRect.bottom, baseline + fm.descent);
                if (tightBottom - tightTop >= 8) {
                    lineTop = tightTop;
                    lineBottom = tightBottom;
                }
            }
            float lx = layout.getLineLeft(i);
            float rx = layout.getLineRight(i);
            if (rx <= lx) {
                lx = lineRect.left;
                rx = lineRect.right;
            }
            int sl = Math.round(viewLeft + padL - scrollX + lx);
            int st = Math.round(viewTop + padT - scrollY + lineTop);
            int sr = Math.round(viewLeft + padL - scrollX + rx);
            int sb = Math.round(viewTop + padT - scrollY + lineBottom);
            Rect rawLine = new Rect(sl, st, sr, sb);
            int origH = rawLine.height();
            if (!rawLine.intersect(visibleBounds) || rawLine.height() < origH * 0.45f) {
                continue;
            }
            Rect clipped = clipToSafe(rawLine, state);
            if (clipped != null && clipped.width() >= 8 && clipped.height() >= 8
                    && state.dedupText(lineStr, clipped)) {
                int paraId = (e < full.length() && full.charAt(Math.max(0, e - 1)) == '\n')
                        ? state.nextPara++ : basePara;
                float[] charXs = computeCharXs(lineStr, tv.getPaint(), clipped.left, clipped.right);
                state.texts.add(new TextEntry(lineStr, new RectF(clipped), paraId, state.currentOrder, tv, charXs));
            }
        }
    }

    private static void extractTelegramCell(View cell, int viewLeft, int viewTop,
                                            boolean whitelisted, CollectorState state) {
        // 1. Exact photo/sticker ImageReceiver bounds (never matches bubbles or wallpapers)
        try {
            Object receiver = findTelegramImageReceiver(cell);
            if (receiver != null) {
                float x = floatFieldOf(receiver, "imageX");
                float y = floatFieldOf(receiver, "imageY");
                float w = floatFieldOf(receiver, "imageW");
                float h = floatFieldOf(receiver, "imageH");
                boolean hasBitmap = hasTelegramDrawable(receiver);
                if (hasBitmap && w >= MIN_IMAGE_SIZE_PX && h >= MIN_IMAGE_SIZE_PX) {
                    Rect r = new Rect(
                            Math.round(viewLeft + x),
                            Math.round(viewTop + y),
                            Math.round(viewLeft + x + w),
                            Math.round(viewTop + y + h));
                    Rect visible = intersectVisibleRect(cell, r);
                    if (visible != null) {
                        addImageCandidate(visible, cell.getClass().getName(),
                                cell.getClass().getSimpleName(), safeResourceName(cell),
                                null, whitelisted, cell, state);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Telegram message text: Canvas drawText/drawTextRun probe captures multi-line
        //    StaticLayout & timestamps cleanly; fall back to currentMessageObject if empty.
        int beforeTexts = state.texts.size();
        if (state.texts.size() < MAX_TEXT_LINES) {
            probeCanvasTextOnly(cell, viewLeft, viewTop, state);
        }
        if (state.texts.size() == beforeTexts) {
            try {
                if (state.texts.size() < MAX_TEXT_LINES) {
                    CharSequence msgText = findTelegramMessageText(cell);
                    if (msgText != null && msgText.length() > 0) {
                        float tx = floatFieldOf(cell, "textX");
                        float ty = floatFieldOf(cell, "textY");
                        float tw = floatFieldOf(cell, "textLayoutWidth");
                        float th = floatFieldOf(cell, "textLayoutHeight");
                        if (tw > 8f && th > 8f) {
                            Rect cellVis = new Rect();
                            if (cell.getGlobalVisibleRect(cellVis)) {
                                Rect rawText = new Rect(
                                        Math.round(viewLeft + tx),
                                        Math.round(viewTop + ty),
                                        Math.round(viewLeft + tx + tw),
                                        Math.round(viewTop + ty + th));
                                if (rawText.intersect(cellVis)) {
                                    Rect r = clipToSafe(rawText, state);
                                    String s = msgText.toString().trim();
                                    if (r != null && !s.isEmpty() && state.dedupText(s, r)) {
                                        state.texts.add(new TextEntry(s, new RectF(r), state.nextPara++, state.currentOrder, cell, null));
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void extractImageView(ImageView iv, String clsName, String simpleName, String idName,
                                         int left, int top, int vw, int vh, CollectorState state,
                                         LivePhotoRules.Rule liveRule) {
        boolean whitelisted = isWhitelistedImageClass(simpleName) || isWhitelistedImageClass(clsName);
        Drawable drawable = iv.getDrawable();
        if (!whitelisted && isBlacklistedImageName(clsName, idName, vw, vh)) {
            state.recordSkip(simpleName, idName, drawable, vw, vh, "blacklist");
            return;
        }
        if (!isValidImageDrawable(drawable)) {
            state.recordSkip(simpleName, idName, drawable, vw, vh, "drawable");
            return;
        }
        Rect rect = computeDrawnImageRect(iv, drawable, left, top, vw, vh);
        Rect visible = intersectVisibleRect(iv, rect);
        if (visible == null) {
            state.recordSkip(simpleName, idName, drawable, rect.width(), rect.height(), "invisible");
            return;
        }
        ImageCandidate cand = addImageCandidate(visible, clsName, simpleName, idName,
                drawable, whitelisted, iv, state, liveRule != null);
        if (cand != null && liveRule != null) {
            cand.liveCandidate = true;
            cand.allowBroadSearch = false; // ImageView thumbnails only use card-local MP4 scope
            cand.liveView = iv;
            cand.coverView = iv;
            cand.livePhotoVersion = liveRule.livePhotoVersion;
        }
    }

    private static void recordOccluderIfAny(View view, int left, int top, int vw, int vh,
                                            int drawOrder, CollectorState state) {
        if (state.occluders.size() >= MAX_OCCLUDERS) return;
        boolean isWideBarSize = vw >= state.screenW * 0.5f && vh >= 60;
        boolean isGeneralSize = vw >= 120 && vh >= 120;
        if (!isGeneralSize && !isWideBarSize) return;
        if (Math.abs(view.getScaleX()) < 0.1f || Math.abs(view.getScaleY()) < 0.1f) return;
        Rect vis = new Rect();
        if (!view.getGlobalVisibleRect(vis)) return;
        boolean visOk = (vis.width() >= 120 && vis.height() >= 120)
                || (vis.width() >= state.screenW * 0.5f && vis.height() >= 60);
        if (!visOk) return;
        boolean isSurface = isGeneralSize && (view instanceof TextureView || view instanceof SurfaceView);
        boolean isImage = false;
        if (isGeneralSize && view instanceof ImageView && view.getAlpha() >= 0.85f) {
            String clsName = view.getClass().getName();
            String idName = safeResourceName(view);
            Drawable d = ((ImageView) view).getDrawable();
            String dName = d != null ? d.getClass().getName() : "";
            boolean isAnimDrawable = dName.contains("Lottie") || dName.contains("Pag")
                    || dName.contains("Svga") || dName.contains("Anim");
            if (d != null && !isAnimDrawable && !isBlacklistedImageName(clsName, idName, vw, vh)
                    && !(d instanceof GradientDrawable) && !(d instanceof VectorDrawable)) {
                if (d instanceof BitmapDrawable) {
                    Bitmap b = ((BitmapDrawable) d).getBitmap();
                    if (b != null && !b.isRecycled() && b.getWidth() >= 64 && b.getHeight() >= 64
                            && (!b.hasAlpha()
                            || (vw >= state.screenW * 0.55f && vh >= state.screenH * 0.35f))) {
                        isImage = true;
                    }
                } else if (d.getOpacity() == android.graphics.PixelFormat.OPAQUE
                        || (isValidImageDrawable(d)
                        && vw >= state.screenW * 0.65f && vh >= state.screenH * 0.45f)) {
                    isImage = true;
                }
            }
        }
        boolean isOpaquePanel = false;
        if (!isSurface && !isImage && view.getAlpha() >= 0.95f) {
            isOpaquePanel = isOpaqueBackground(view.getBackground(), 0);
        }
        if (!isSurface && !isImage && !isOpaquePanel) return;
        // Occluders are clipped to SCREEN bounds (not safeTop/safeBottom) and visible clip
        // so opaque top/bottom bars count accurately without offscreen overflow.
        Rect r = clipToScreenBounds(new Rect(left, top, left + vw, top + vh), state);
        if (r == null || !r.intersect(vis)) return;
        boolean finalOk = (r.width() >= 120 && r.height() >= 120)
                || (r.width() >= state.screenW * 0.5f && r.height() >= 60);
        if (!finalOk) return;
        state.occluders.add(new OccluderRef(drawOrder, r, view));
    }

    private static boolean isOpaqueBackground(Drawable bg, int depth) {
        if (bg == null || depth > 4) return false;
        if (isBackgroundBlurDrawable(bg)) return true;
        if (bg instanceof DrawableWrapper) {
            return isOpaqueBackground(((DrawableWrapper) bg).getDrawable(), depth + 1);
        }
        if (bg instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) bg;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                if (isOpaqueBackground(ld.getDrawable(i), depth + 1)) return true;
            }
            return false;
        }
        if (bg instanceof ColorDrawable) {
            return ((ColorDrawable) bg).getAlpha() >= 235;
        }
        if (bg instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) bg;
            if (gd.getAlpha() >= 235) {
                if (gd.getOpacity() == android.graphics.PixelFormat.OPAQUE) return true;
                try {
                    android.content.res.ColorStateList csl = gd.getColor();
                    if (csl != null && android.graphics.Color.alpha(csl.getDefaultColor()) >= 235) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
        if (bg instanceof ShapeDrawable) {
            ShapeDrawable sd = (ShapeDrawable) bg;
            return sd.getOpacity() == android.graphics.PixelFormat.OPAQUE
                    && sd.getPaint().getAlpha() >= 235;
        }
        return false;
    }

    /** Drops View-tree text lines covered (>45%) by higher z-order opaque panels/bars. */
    private static void filterOccludedTexts(List<TextEntry> texts, CollectorState state) {
        if (texts.isEmpty() || state.occluders.isEmpty()) return;
        List<TextEntry> kept = new ArrayList<>(texts.size());
        Rect base = new Rect();
        Rect tmp = new Rect();
        Rect iterRect = new Rect();
        for (TextEntry t : texts) {
            base.set(
                    Math.round(t.rect.left),
                    Math.round(t.rect.top),
                    Math.round(t.rect.right),
                    Math.round(t.rect.bottom));
            float textArea = (float) base.width() * base.height();
            if (textArea <= 0f) continue;
            Region covered = new Region();
            boolean anyIntersect = false;
            for (OccluderRef o : state.occluders) {
                if (o.drawOrder <= t.drawOrder) continue;
                if (o.view == t.sourceView) continue;
                tmp.set(o.rect);
                if (!tmp.intersect(base)) continue;
                covered.op(tmp, Region.Op.UNION);
                anyIntersect = true;
            }
            int covArea = 0;
            if (anyIntersect) {
                RegionIterator it = new RegionIterator(covered);
                while (it.next(iterRect)) {
                    covArea += iterRect.width() * iterRect.height();
                }
            }
            if (covArea > OCCLUSION_DROP_RATIO * textArea) {
                continue;
            }
            kept.add(t);
        }
        texts.clear();
        texts.addAll(kept);
    }

    /**
     * Drops candidates mostly covered (>45%) by later-drawn (higher z-order) views.
     * Uses pre-order drawSeq so ancestors and earlier siblings can never occlude a node.
     */
    private static void filterOccludedCandidates(List<ImageCandidate> images, CollectorState state) {
        if (images.isEmpty() || state.occluders.isEmpty()) return;
        List<ImageCandidate> kept = new ArrayList<>();
        for (ImageCandidate c : images) {
            Rect base = c.rawRect != null ? c.rawRect : c.rect;
            float rawArea = (float) base.width() * base.height();
            float visArea = (float) c.rect.width() * c.rect.height();
            if (rawArea <= 0f || visArea <= 0f) continue;
            // Reject slivers severely clipped down by top/bottom bars without dropping
            // legitimate 130..159px stickers/thumbnails.
            if (visArea < 0.35f * rawArea) {
                state.recordSkip(c.sourceView.getClass().getSimpleName(), "", null,
                        c.rect.width(), c.rect.height(), "sliverOrBarCropped");
                continue;
            }
            Region covered = new Region();
            boolean anyIntersect = false;
            String topOccCls = null;
            Rect topOccRect = null;
            int topOccArea = 0;
            for (OccluderRef o : state.occluders) {
                if (o.drawOrder <= c.drawOrder) continue;
                if (o.view == c.sourceView || o.view == c.coverView || o.view == c.liveView) continue;
                if (o.rect == base || o.rect.equals(base)) continue;
                Rect tmp = new Rect(o.rect);
                if (!tmp.intersect(base)) continue;
                int oArea = tmp.width() * tmp.height();
                if (oArea > topOccArea && tmp.width() >= base.width() * 0.5f) {
                    topOccArea = oArea;
                    topOccCls = o.view.getClass().getSimpleName();
                    topOccRect = o.rect;
                }
                covered.op(tmp, Region.Op.UNION);
                anyIntersect = true;
            }
            int covArea = 0;
            if (anyIntersect) {
                RegionIterator it = new RegionIterator(covered);
                Rect r = new Rect();
                while (it.next(r)) {
                    covArea += r.width() * r.height();
                }
            }
            if (covArea > OCCLUSION_DROP_RATIO * rawArea) {
                String occInfo = topOccCls != null
                        ? "occludedBy:" + topOccCls + (topOccRect != null
                        ? "(" + topOccRect.left + "," + topOccRect.top + ","
                        + topOccRect.right + "," + topOccRect.bottom + ")" : "")
                        : "occluded";
                state.recordSkip(c.sourceView.getClass().getSimpleName(), "", null,
                        c.rect.width(), c.rect.height(),
                        occInfo + "@" + c.rect.left + "," + c.rect.top);
                continue;
            }
            kept.add(c);
        }
        images.clear();
        images.addAll(kept);
    }

    private static Rect computeDrawnImageRect(ImageView iv, Drawable d, int left, int top, int vw, int vh) {
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) {
            return new Rect(left, top, left + vw, top + vh);
        }
        try {
            Matrix m = iv.getImageMatrix();
            if (m != null && !m.isIdentity()) {
                RectF src = new RectF(0f, 0f, iw, ih);
                m.mapRect(src);
                int pl = iv.getPaddingLeft();
                int pt = iv.getPaddingTop();
                Rect mapped = new Rect(
                        Math.round(left + pl + src.left),
                        Math.round(top + pt + src.top),
                        Math.round(left + pl + src.right),
                        Math.round(top + pt + src.bottom));
                if (mapped.intersect(left, top, left + vw, top + vh)
                        && mapped.width() > 0 && mapped.height() > 0) {
                    return mapped;
                }
            }
        } catch (Throwable ignored) {
        }
        return new Rect(left, top, left + vw, top + vh);
    }

    private static void probeCanvasTextOnly(View view, int left, int top, CollectorState state) {
        if (view == null || state.texts.size() >= MAX_TEXT_LINES) return;
        CaptureContentCanvas probe = new CaptureContentCanvas(view.getWidth(), view.getHeight(), true, false);
        try {
            view.draw(probe);
        } catch (Throwable ignored) {
            return;
        }
        if (!probe.textRuns.isEmpty()) {
            emitCapturedTextLines(view, left, top, probe.textRuns, state);
        }
    }

    private static void probeLeafViewCanvas(View view, String clsName, int left, int top,
                                            boolean wantText, boolean wantImages, CollectorState state) {
        CaptureContentCanvas probe = new CaptureContentCanvas(view.getWidth(), view.getHeight(), wantText, wantImages);
        try {
            view.draw(probe);
        } catch (Throwable ignored) {
            return;
        }
        if (wantText && !probe.textRuns.isEmpty()) {
            emitCapturedTextLines(view, left, top, probe.textRuns, state);
        }
        if (wantImages) {
            for (Rect localRect : probe.rects) {
                Rect screenRect = new Rect(
                        left + localRect.left,
                        top + localRect.top,
                        left + localRect.right,
                        top + localRect.bottom);
                Rect visible = intersectVisibleRect(view, screenRect);
                if (visible != null) {
                    addImageCandidate(visible, clsName, clsName, "", null, false, view, state);
                }
            }
        }
    }

    private static float[] computeCharXs(String text, Paint paint, float left, float right) {
        if (paint == null || text == null || text.isEmpty() || right <= left) {
            return null;
        }
        int len = text.length();
        float[] adv = new float[len];
        try {
            paint.getTextWidths(text, adv);
        } catch (Throwable ignored) {
            return null;
        }
        float total = 0f;
        for (int i = 0; i < len; i++) {
            float w = adv[i];
            if (w > 0f && !Float.isNaN(w) && !Float.isInfinite(w)) {
                total += w;
            }
        }
        if (total <= 0.5f) {
            return null;
        }
        float scale = (right - left) / total;
        float[] edges = new float[len + 1];
        edges[0] = left;
        float acc = 0f;
        for (int i = 0; i < len; i++) {
            float w = adv[i];
            if (w > 0f && !Float.isNaN(w) && !Float.isInfinite(w)) {
                acc += w;
            }
            edges[i + 1] = left + acc * scale;
        }
        edges[len] = right;
        return edges;
    }

    private static boolean isCjkChar(char ch) {
        return (ch >= '\u4E00' && ch <= '\u9FFF')
                || (ch >= '\u3400' && ch <= '\u4DBF')
                || (ch >= '\u3040' && ch <= '\u30FF')
                || (ch >= '\uAC00' && ch <= '\uD7AF');
    }

    private static void emitCapturedTextLines(View view, int viewLeft, int viewTop,
                                              List<CapturedRun> rawRuns, CollectorState state) {
        if (rawRuns == null || rawRuns.isEmpty() || state.texts.size() >= MAX_TEXT_LINES) {
            return;
        }
        Rect vis = new Rect();
        if (!view.getGlobalVisibleRect(vis) || vis.width() < 8 || vis.height() < 8) {
            return;
        }

        // 1. Deduplicate shadow/outline double-draws (same text at nearly identical position).
        List<CapturedRun> deduped = new ArrayList<>(rawRuns.size());
        for (CapturedRun r : rawRuns) {
            boolean dup = false;
            for (CapturedRun prev : deduped) {
                if (prev.text.equals(r.text)
                        && Math.abs(prev.rect.left - r.rect.left) < 6f
                        && Math.abs(prev.rect.top - r.rect.top) < 6f) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                deduped.add(r);
            }
        }
        if (deduped.isEmpty()) {
            return;
        }

        // 2. Group runs into baseline clusters and sort each cluster left-to-right.
        Collections.sort(deduped, (a, b) -> {
            int cmp = Float.compare(a.baselineY, b.baselineY);
            return cmp != 0 ? cmp : Float.compare(a.rect.left, b.rect.left);
        });
        List<List<CapturedRun>> rows = new ArrayList<>();
        for (CapturedRun r : deduped) {
            float rh = Math.max(1f, r.rect.height());
            List<CapturedRun> targetRow = null;
            for (int i = rows.size() - 1; i >= 0; i--) {
                List<CapturedRun> row = rows.get(i);
                CapturedRun rep = row.get(0);
                float minH = Math.min(rh, Math.max(1f, rep.rect.height()));
                if (Math.abs(r.baselineY - rep.baselineY) <= minH * 0.35f) {
                    targetRow = row;
                    break;
                }
                if (r.baselineY - rep.baselineY > Math.max(rh, rep.rect.height())) {
                    break;
                }
            }
            if (targetRow == null) {
                targetRow = new ArrayList<>();
                rows.add(targetRow);
            }
            targetRow.add(r);
        }

        // 3. Coalesce horizontally adjacent runs on the same baseline into lines.
        List<CapturedRun> mergedLines = new ArrayList<>();
        for (List<CapturedRun> row : rows) {
            Collections.sort(row, (a, b) -> Float.compare(a.rect.left, b.rect.left));
            CapturedRun cur = row.get(0);
            for (int i = 1; i < row.size(); i++) {
                CapturedRun next = row.get(i);
                float hA = Math.max(1f, cur.rect.height());
                float hB = Math.max(1f, next.rect.height());
                float minH = Math.min(hA, hB);
                float maxH = Math.max(hA, hB);
                float gap = next.rect.left - cur.rect.right;
                if (gap >= -minH * 0.45f && gap <= maxH * 1.35f) {
                    boolean insertSpace = gap > minH * 0.22f
                            && !cur.text.endsWith(" ")
                            && !next.text.startsWith(" ")
                            && !(isCjkChar(cur.text.charAt(cur.text.length() - 1))
                            && isCjkChar(next.text.charAt(0)));
                    String joinedText = insertSpace ? (cur.text + " " + next.text) : (cur.text + next.text);
                    RectF joinedRect = new RectF(
                            Math.min(cur.rect.left, next.rect.left),
                            Math.min(cur.rect.top, next.rect.top),
                            Math.max(cur.rect.right, next.rect.right),
                            Math.max(cur.rect.bottom, next.rect.bottom));
                    float[] joinedXs = mergeCharXs(cur, next, insertSpace);
                    cur = new CapturedRun(joinedText, joinedRect, (cur.baselineY + next.baselineY) * 0.5f, joinedXs);
                } else {
                    mergedLines.add(cur);
                    cur = next;
                }
            }
            mergedLines.add(cur);
        }

        // 4. Trim, clip to visible/safe screen bounds, group paragraphs, and emit.
        int basePara = state.nextPara++;
        float prevBottom = Float.NaN;
        float prevHeight = 0f;
        for (CapturedRun line : mergedLines) {
            if (state.texts.size() >= MAX_TEXT_LINES) {
                break;
            }
            String raw = line.text;
            int start = 0;
            int end = raw.length();
            while (start < end && Character.isWhitespace(raw.charAt(start))) start++;
            while (end > start && Character.isWhitespace(raw.charAt(end - 1))) end--;
            if (end <= start) continue;
            String trimmed = raw.substring(start, end);

            float[] lineXs = null;
            if (line.charXs != null && line.charXs.length == raw.length() + 1) {
                lineXs = new float[trimmed.length() + 1];
                for (int k = 0; k < lineXs.length; k++) {
                    lineXs[k] = line.charXs[start + k] + viewLeft;
                }
            }
            float localL = (line.charXs != null && line.charXs.length == raw.length() + 1)
                    ? line.charXs[start] : line.rect.left;
            float localR = (line.charXs != null && line.charXs.length == raw.length() + 1)
                    ? line.charXs[end] : line.rect.right;
            Rect screenRect = new Rect(
                    Math.round(viewLeft + localL),
                    Math.round(viewTop + line.rect.top),
                    Math.round(viewLeft + localR),
                    Math.round(viewTop + line.rect.bottom));
            int origH = screenRect.height();
            if (origH < 8 || screenRect.width() < 6) continue;
            if (!screenRect.intersect(vis) || screenRect.height() < origH * 0.45f) continue;
            Rect clipped = clipToSafe(screenRect, state);
            if (clipped == null || clipped.width() < 8 || clipped.height() < 8) continue;

            if (!Float.isNaN(prevBottom)) {
                float gapY = clipped.top - prevBottom;
                if (gapY > prevHeight * 0.85f || gapY < -prevHeight * 0.6f) {
                    basePara = state.nextPara++;
                }
            }
            prevBottom = clipped.bottom;
            prevHeight = clipped.height();

            if (state.dedupText(trimmed, clipped)) {
                state.texts.add(new TextEntry(trimmed, new RectF(clipped), basePara, state.currentOrder, view, lineXs));
            }
        }
    }

    private static float[] mergeCharXs(CapturedRun a, CapturedRun b, boolean insertSpace) {
        if (a.charXs == null || b.charXs == null
                || a.charXs.length != a.text.length() + 1
                || b.charXs.length != b.text.length() + 1) {
            return null;
        }
        int lenA = a.text.length();
        int lenB = b.text.length();
        int totalLen = lenA + lenB + (insertSpace ? 1 : 0);
        float[] out = new float[totalLen + 1];
        System.arraycopy(a.charXs, 0, out, 0, lenA + 1);
        int dst = lenA + 1;
        if (insertSpace) {
            out[dst] = b.charXs[0];
            System.arraycopy(b.charXs, 1, out, dst + 1, lenB);
        } else {
            System.arraycopy(b.charXs, 1, out, dst, lenB);
        }
        return out;
    }

    private static ImageCandidate addImageCandidate(Rect raw, String clsName, String simpleName, String idName,
                                                    Drawable drawable, boolean whitelisted, View sourceView,
                                                    CollectorState state) {
        return addImageCandidate(raw, clsName, simpleName, idName, drawable, whitelisted, sourceView, state, false);
    }

    private static ImageCandidate addImageCandidate(Rect raw, String clsName, String simpleName, String idName,
                                                    Drawable drawable, boolean whitelisted, View sourceView,
                                                    CollectorState state, boolean liveMatched) {
        Rect r = clipToSafe(raw, state);
        if (r == null) {
            state.recordSkip(simpleName, idName, drawable, raw.width(), raw.height(), "clipped");
            return null;
        }
        int w = r.width();
        int h = r.height();
        if (w < MIN_IMAGE_SIZE_PX || h < MIN_IMAGE_SIZE_PX) {
            state.recordSkip(simpleName, idName, drawable, w, h, "minSize");
            return null;
        }
        float aspect = (float) w / (float) h;
        if (aspect < 0.18f || aspect > 4.8f) {
            state.recordSkip(simpleName, idName, drawable, w, h, "aspect");
            return null;
        }
        // Filter small square chat avatars near the left/right screen margin or top bar.
        if (!whitelisted) {
            int maxAvatarPx = Math.round(64f * state.density);
            int marginPx = Math.round(76f * state.density);
            boolean nearSide = r.left < marginPx || r.right > state.screenW - marginPx;
            boolean squareish = aspect >= 0.78f && aspect <= 1.28f;
            if (nearSide && squareish && w <= maxAvatarPx && h <= maxAvatarPx) {
                state.recordSkip(simpleName, idName, drawable, w, h, "avatar");
                return null;
            }
            if (r.top < state.safeTop + Math.round(76f * state.density)
                    && h <= Math.round(68f * state.density)) {
                state.recordSkip(simpleName, idName, drawable, w, h, "topAvatar");
                return null;
            }
        }
        // Reject full-screen wallpapers / chat backgrounds unless inside a known image viewer
        // or the view itself matched a Live Photo rule (never exempt the entire page).
        boolean isViewer = isViewerClass(clsName) || liveMatched;
        float areaRatio = ((float) w * h) / (float) Math.max(1, state.screenW * (state.safeBottom - state.safeTop));
        if (!isViewer && (areaRatio >= 0.82f || (w >= state.screenW * 0.94f && h >= state.screenH * 0.78f))) {
            state.recordSkip(simpleName, idName, drawable, w, h, "wallpaper");
            return null;
        }
        ImageCandidate cand = new ImageCandidate(r, whitelisted, sourceView);
        Rect rawScreen = new Rect(raw);
        rawScreen.intersect(0, 0, state.screenW, state.screenH);
        cand.rawRect = rawScreen.width() > 0 && rawScreen.height() > 0 ? rawScreen : new Rect(r);
        cand.drawOrder = state.currentOrder;
        state.images.add(cand);
        return cand;
    }

    private static Rect clipToScreenBounds(Rect raw, CollectorState state) {
        Rect out = new Rect(raw);
        return out.intersect(0, 0, state.screenW, state.screenH) ? out : null;
    }

    private static List<ImageCandidate> filterAndDedupeImages(List<ImageCandidate> raw, CollectorState state) {
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }
        // Sort innermost/whitelisted/tighter rects first so nested outer wrappers are dropped.
        List<ImageCandidate> result = new ArrayList<>();
        for (int i = raw.size() - 1; i >= 0; i--) {
            ImageCandidate c = raw.get(i);
            boolean duplicateOrOuter = false;
            for (int j = 0; j < result.size(); j++) {
                ImageCandidate existingCand = result.get(j);
                Rect existing = existingCand.rect;
                Rect inter = new Rect(existing);
                if (!inter.intersect(c.rect)) {
                    continue;
                }
                float interArea = (float) inter.width() * inter.height();
                float cArea = Math.max(1f, (float) c.rect.width() * c.rect.height());
                float eArea = Math.max(1f, (float) existing.width() * existing.height());
                if (interArea / Math.min(cArea, eArea) > 0.6f) {
                    // Keep the LARGER photo (the real image viewer surface), never replace a
                    // large photo with a smaller overlapping thumbnail/icon/banner. Carry the
                    // Live anchor over to the surviving larger candidate.
                    if (cArea > eArea) {
                        c.mergeLiveFrom(existingCand);
                        result.set(j, c);
                    } else {
                        existingCand.mergeLiveFrom(c);
                    }
                    duplicateOrOuter = true;
                    break;
                }
            }
            if (!duplicateOrOuter) {
                result.add(c);
            }
            if (result.size() >= MAX_OUTPUT_IMAGES) {
                break;
            }
        }
        // Present top-to-bottom, left-to-right so idx=0 is the first visible image on screen.
        Collections.sort(result, (a, b) -> {
            if (Math.abs(a.rect.top - b.rect.top) < 48) {
                return Integer.compare(a.rect.left, b.rect.left);
            }
            return Integer.compare(a.rect.top, b.rect.top);
        });
        return result;
    }

    private static Rect intersectVisibleRect(View view, Rect candidate) {
        Rect vis = new Rect();
        if (!view.getGlobalVisibleRect(vis) || vis.width() <= 0 || vis.height() <= 0) {
            return null;
        }
        Rect out = new Rect(candidate);
        return out.intersect(vis) && out.width() > 0 && out.height() > 0 ? out : null;
    }

    private static final String[] PROBE_SKIP_KEYWORDS = {
            "blur", "header", "bar", "pinned", "context", "enter", "avatar",
            "title", "tab", "nav", "panel", "decor", "background", "shadow",
            "scrim", "frame", "container"
    };

    private static boolean isProbeSkippedName(String clsName, String idName) {
        String lowerCls = clsName.toLowerCase(Locale.US);
        String lowerId = idName.toLowerCase(Locale.US);
        for (String kw : PROBE_SKIP_KEYWORDS) {
            if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTextProbeSkippedName(String clsName, String idName) {
        String lowerCls = clsName.toLowerCase(Locale.US);
        String lowerId = idName.toLowerCase(Locale.US);
        for (String kw : TEXT_PROBE_SKIP_KEYWORDS) {
            if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static Rect clipToSafe(Rect r, CollectorState state) {
        Rect clipped = new Rect(r);
        if (!clipped.intersect(0, state.safeTop, state.screenW, state.safeBottom)) {
            return null;
        }
        return clipped.width() > 0 && clipped.height() > 0 ? clipped : null;
    }

    private static boolean isValidImageDrawable(Drawable d) {
        return isValidImageDrawable(d, 0);
    }

    private static boolean isValidImageDrawable(Drawable d, int depth) {
        if (d == null || depth > 4) {
            return false;
        }
        if (d instanceof DrawableWrapper) {
            return isValidImageDrawable(((DrawableWrapper) d).getDrawable(), depth + 1);
        }
        if (d instanceof DrawableContainer) {
            Drawable current = d.getCurrent();
            if (current != null && current != d) {
                return isValidImageDrawable(current, depth + 1);
            }
        }
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                if (isValidImageDrawable(ld.getDrawable(i), depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (d instanceof ColorDrawable || d instanceof GradientDrawable || d instanceof ShapeDrawable
                || d instanceof NinePatchDrawable || d instanceof RippleDrawable
                || d instanceof VectorDrawable || d instanceof AnimatedVectorDrawable) {
            return false;
        }
        if (isBackgroundBlurDrawable(d)) {
            return false;
        }
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            return b != null && !b.isRecycled() && b.getWidth() >= 64 && b.getHeight() >= 64;
        }
        if (d instanceof AnimatedImageDrawable || d instanceof PictureDrawable) {
            return true;
        }
        // Blacklist-based acceptance for Fresco, Glide, Coil, QQ URLDrawable, and custom media drawables.
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        return (iw <= 0 || iw >= 48) && (ih <= 0 || ih >= 48);
    }

    private static boolean isBackgroundBlurDrawable(Drawable d) {
        return d != null && d.getClass().getName().contains("BackgroundBlurDrawable");
    }

    private static boolean isChromeContainer(String clsName, String idName, int vw, int vh,
                                             int screenW, int screenH) {
        String lowerCls = clsName.toLowerCase(Locale.US);
        String lowerId = idName.toLowerCase(Locale.US);
        for (String kw : CHROME_ALWAYS_KEYWORDS) {
            if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                return true;
            }
        }
        boolean barSized = vh < screenH * 0.16f || vw < screenW * 0.22f;
        if (!barSized) {
            return false;
        }
        for (String kw : CHROME_BAR_KEYWORDS) {
            if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlacklistedImageName(String clsName, String idName, int vw, int vh) {
        String lowerCls = clsName.toLowerCase(Locale.US);
        String lowerId = idName.toLowerCase(Locale.US);
        for (String kw : IMAGE_HARD_BLACKLIST) {
            if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                return true;
            }
        }
        if (vw < SMALL_ICON_THRESHOLD_PX || vh < SMALL_ICON_THRESHOLD_PX) {
            for (String kw : IMAGE_SMALL_BLACKLIST) {
                if (lowerCls.contains(kw) || lowerId.contains(kw)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isWhitelistedImageClass(String name) {
        for (String w : IMAGE_WHITELIST_CLASSES) {
            if (name.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isViewerClass(String name) {
        for (String v : VIEWER_CLASSES) {
            if (name.contains(v)) {
                return true;
            }
        }
        return false;
    }

    private static String safeResourceName(View view) {
        int id = view.getId();
        if (id == View.NO_ID || id <= 0) {
            return "";
        }
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int resolveBarHeight(Context ctx, String name, int fallback) {
        try {
            int id = ctx.getResources().getIdentifier(name, "dimen", "android");
            if (id > 0) {
                return ctx.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static Object findTelegramImageReceiver(View view) {
        try {
            for (Method m : view.getClass().getMethods()) {
                if (m.getParameterCount() != 0) continue;
                String mName = m.getName().toLowerCase(Locale.US);
                if (mName.equals("getimagereceiver") || mName.equals("getphotoimage")) {
                    m.setAccessible(true);
                    Object receiver = m.invoke(view);
                    if (receiver != null) return receiver;
                }
            }
            for (Class<?> c = view.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    String fName = f.getName().toLowerCase(Locale.US);
                    if (fName.equals("photoimage") || fName.equals("imagereceiver")) {
                        f.setAccessible(true);
                        Object receiver = f.get(view);
                        if (receiver != null) return receiver;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean hasTelegramDrawable(Object receiver) {
        try {
            Method m = receiver.getClass().getMethod("getBitmap");
            if (m.invoke(receiver) instanceof Bitmap) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = receiver.getClass().getMethod("hasBitmapImage");
            Object res = m.invoke(receiver);
            if (Boolean.TRUE.equals(res)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = receiver.getClass().getMethod("getDrawable");
            return isValidImageDrawable((Drawable) m.invoke(receiver));
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static CharSequence findTelegramMessageText(View cell) {
        try {
            Field f = findField(cell.getClass(), "currentMessageObject");
            if (f != null) {
                Object msgObj = f.get(cell);
                if (msgObj != null) {
                    Field tf = findField(msgObj.getClass(), "messageText");
                    if (tf != null) {
                        Object val = tf.get(msgObj);
                        if (val instanceof CharSequence) {
                            return (CharSequence) val;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static float floatFieldOf(Object target, String name) {
        Field f = findField(target.getClass(), name);
        if (f == null) {
            return 0f;
        }
        try {
            Class<?> t = f.getType();
            if (t == float.class) return f.getFloat(target);
            if (t == int.class) return f.getInt(target);
            if (t == double.class) return (float) f.getDouble(target);
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private static final class TextEntry {
        final String text;
        final RectF rect;
        final int paraIndex;
        final int drawOrder;
        final View sourceView;
        final float[] charXs;

        TextEntry(String text, RectF rect, int paraIndex, int drawOrder, View sourceView, float[] charXs) {
            this.text = text;
            this.rect = rect;
            this.paraIndex = paraIndex;
            this.drawOrder = drawOrder;
            this.sourceView = sourceView;
            this.charXs = charXs;
        }
    }

    private static final class CapturedRun {
        final String text;
        final RectF rect;
        final float baselineY;
        final float[] charXs;

        CapturedRun(String text, RectF rect, float baselineY, float[] charXs) {
            this.text = text;
            this.rect = rect;
            this.baselineY = baselineY;
            this.charXs = charXs;
        }
    }

    private static final class ImageCandidate {
        final Rect rect;
        final boolean whitelisted;
        final View sourceView;
        Rect rawRect;
        boolean liveCandidate;
        boolean allowBroadSearch;
        View liveView;
        View coverView;
        int livePhotoVersion;
        int drawOrder;

        ImageCandidate(Rect rect, boolean whitelisted, View sourceView) {
            this.rect = rect;
            this.rawRect = new Rect(rect);
            this.whitelisted = whitelisted;
            this.sourceView = sourceView;
        }

        void mergeLiveFrom(ImageCandidate other) {
            if (other == null) return;
            if (other.liveCandidate) {
                liveCandidate = true;
                if (livePhotoVersion <= 0) livePhotoVersion = other.livePhotoVersion;
            }
            if (liveView == null && other.liveView != null) {
                liveView = other.liveView;
            }
            if (coverView == null && other.coverView != null) {
                coverView = other.coverView;
            }
        }
    }

    private static final class LiveAnchor {
        final View view;
        final Rect rect;
        final LivePhotoRules.Rule rule;
        final boolean isSurface;
        final boolean standaloneAllowed;
        final int drawOrder;

        LiveAnchor(View view, Rect rect, LivePhotoRules.Rule rule,
                   boolean isSurface, boolean standaloneAllowed, int drawOrder) {
            this.view = view;
            this.rect = rect;
            this.rule = rule;
            this.isSurface = isSurface;
            this.standaloneAllowed = standaloneAllowed;
            this.drawOrder = drawOrder;
        }
    }

    private static final class OccluderRef {
        final int drawOrder;
        final Rect rect;
        final View view;

        OccluderRef(int drawOrder, Rect rect, View view) {
            this.drawOrder = drawOrder;
            this.rect = rect;
            this.view = view;
        }
    }

    private static final class AssistCoverRef {
        final View view;
        final Rect rect;
        final LivePhotoRules.Rule rule;
        int drawOrder;

        AssistCoverRef(View view, Rect rect, LivePhotoRules.Rule rule) {
            this.view = view;
            this.rect = rect;
            this.rule = rule;
            this.drawOrder = 0;
        }
    }

    private static LivePhotoRules.Rule findAssistCoverRule(List<LivePhotoRules.Rule> rules, String clsName) {
        for (LivePhotoRules.Rule r : rules) {
            if (r.hasAssistCoverClass(clsName)) return r;
        }
        return null;
    }

    /** Xiaobu checkAnimation rule for ImageView candidates: viewClass OR behaviorClass OR size pair. */
    private static LivePhotoRules.Rule findLiveImageRule(
            List<LivePhotoRules.Rule> rules, View view, String clsName, int vw, int vh) {
        if (rules == null || rules.isEmpty()) return null;
        // 1. Exact runtime className in viewClassNames (not contains — avoids subclass overreach).
        for (LivePhotoRules.Rule r : rules) {
            if (r.hasViewClass(clsName)) return r;
        }
        // 2. Accessibility behavior class (android.view.TextureView / SurfaceView).
        LivePhotoRules.Rule beh = matchBehaviorRule(rules, view, clsName);
        if (beh != null) return beh;
        // 3. widthList / heightList pair (either orientation).
        for (LivePhotoRules.Rule r : rules) {
            if (r.matchesWidthHeight(vw, vh)) return r;
        }
        return null;
    }

    private static LivePhotoRules.Rule findLiveAnchorRule(
            List<LivePhotoRules.Rule> rules, View view, String clsName, int vw, int vh) {
        if (rules == null || rules.isEmpty()) return null;
        boolean isSurface = view instanceof TextureView || view instanceof SurfaceView;
        boolean playerContainer = ScreenRecLivePhoto.isLivePlayerContainerName(clsName);
        for (LivePhotoRules.Rule r : rules) {
            if (isSurface || playerContainer) {
                if (r.hasViewClass(clsName)) return r;
            } else {
                // Generic ViewGroup containers only match explicit viewClassName;
                // merged into an existing image box (standaloneAllowed=false).
                if (r.hasViewClass(clsName)) return r;
            }
        }
        LivePhotoRules.Rule beh = matchBehaviorRule(rules, view, clsName);
        if (beh != null) return beh;
        if (isSurface) {
            for (LivePhotoRules.Rule r : rules) {
                if (r.matchesWidthHeight(vw, vh)) return r;
            }
        }
        return null;
    }

    private static LivePhotoRules.Rule matchBehaviorRule(
            List<LivePhotoRules.Rule> rules, View view, String clsName) {
        CharSequence acc = null;
        try {
            acc = view.getAccessibilityClassName();
        } catch (Throwable ignored) {
        }
        String accName = acc != null ? acc.toString() : "";
        for (LivePhotoRules.Rule r : rules) {
            if (r.hasBehaviorClass(clsName) || r.hasBehaviorClass(accName)) return r;
            if (view instanceof TextureView && r.hasBehaviorClass("android.view.TextureView")) return r;
            if (view instanceof SurfaceView && r.hasBehaviorClass("android.view.SurfaceView")) return r;
        }
        return null;
    }

    private static void mergeLiveCandidates(CollectorState state) {
        // Merge player surfaces first (pass 0), then container anchors (pass 1) into
        // existing visible image candidates; never tag bare ImageViews on class name alone.
        for (int pass = 0; pass < 2; pass++) {
            for (LiveAnchor a : state.liveAnchors) {
                if ((pass == 0) != a.isSurface) continue;
                // Best overlapping existing candidate (merged so no second box is drawn).
                ImageCandidate bestTarget = null;
                float bestTargetOverlap = 0f;
                for (ImageCandidate c : state.images) {
                    float ov = overlapMinRatio(a.rect, c.rect);
                    if (ov > 0.6f && ov > bestTargetOverlap) {
                        bestTarget = c;
                        bestTargetOverlap = ov;
                    }
                }
                AssistCoverRef bestCover = findBestAssistCover(a.rect, a.rule, state.assistCovers, 0.6f);

                if (bestTarget != null) {
                    bestTarget.liveCandidate = true;
                    if (bestTarget.livePhotoVersion <= 0) {
                        bestTarget.livePhotoVersion = a.rule.livePhotoVersion;
                    }
                    // Only a real player surface grants broad-search permission;
                    // container anchors remain strictly card-local to avoid cross-photo MP4 mixing.
                    if (a.isSurface) bestTarget.allowBroadSearch = true;
                    if (a.isSurface || bestTarget.liveView == null || bestTarget.liveView == bestTarget.sourceView) {
                        bestTarget.liveView = a.view;
                    }
                    if (bestTarget.coverView == null
                            || bestTarget.coverView == bestTarget.sourceView && bestCover != null) {
                        if (bestCover != null) {
                            bestTarget.coverView = bestCover.view;
                        } else if (bestTarget.sourceView instanceof ImageView) {
                            bestTarget.coverView = bestTarget.sourceView;
                        }
                    }
                    continue;
                }

                if (!a.isSurface || !a.standaloneAllowed) {
                    // Never create boxes for container anchors or merely from assistCover views.
                    continue;
                }

                if (state.images.size() < MAX_IMAGE_CANDIDATES) {
                    Rect r = clipToSafe(a.rect, state);
                    if (isValidLiveBounds(r) && !isWallpaperBounds(r, state)) {
                        ImageCandidate nc = new ImageCandidate(new Rect(r), false, a.view);
                        nc.liveCandidate = true;
                        nc.allowBroadSearch = true;
                        nc.liveView = a.view;
                        nc.livePhotoVersion = a.rule.livePhotoVersion;
                        nc.drawOrder = a.drawOrder;
                        AssistCoverRef loose = findBestAssistCover(a.rect, null, state.assistCovers, 0.35f);
                        if (loose != null) {
                            nc.coverView = loose.view;
                        } else {
                            for (ImageCandidate c : state.images) {
                                if (c.sourceView instanceof ImageView
                                        && ioU(a.rect, c.rect) > 0.35f) {
                                    nc.coverView = c.sourceView;
                                    break;
                                }
                            }
                        }
                        state.images.add(nc);
                    }
                }
            }
        }
    }

    private static AssistCoverRef findBestAssistCover(
            Rect target, LivePhotoRules.Rule preferredRule,
            List<AssistCoverRef> covers, float minIoU) {
        AssistCoverRef best = null;
        float bestScore = -1f;
        for (int pass = 0; pass < (preferredRule != null ? 2 : 1); pass++) {
            for (AssistCoverRef ac : covers) {
                boolean sameRule = preferredRule == null || ac.rule == preferredRule;
                if (pass == 0 && !sameRule) continue;
                if (pass == 1 && sameRule) continue;
                float iou = ioU(target, ac.rect);
                if (iou < minIoU) continue;
                float score = iou + (isViewVisibleForCover(ac.view) ? 0.05f : 0f);
                if (score > bestScore) {
                    bestScore = score;
                    best = ac;
                }
            }
            if (best != null) return best;
        }
        return best;
    }

    private static boolean isViewVisibleForCover(View v) {
        try {
            return v != null && v.getVisibility() == View.VISIBLE && v.getAlpha() >= 0.05f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isValidLiveBounds(Rect r) {
        if (r == null) return false;
        int w = r.width();
        int h = r.height();
        if (w < MIN_IMAGE_SIZE_PX || h < MIN_IMAGE_SIZE_PX) return false;
        float aspect = (float) w / (float) h;
        return aspect >= 0.18f && aspect <= 4.8f;
    }

    private static boolean isWallpaperBounds(Rect r, CollectorState state) {
        float areaRatio = ((float) r.width() * r.height())
                / (float) Math.max(1, state.screenW * (state.safeBottom - state.safeTop));
        return areaRatio >= 0.82f
                || (r.width() >= state.screenW * 0.94f && r.height() >= state.screenH * 0.78f);
    }

    private static float ioU(Rect a, Rect b) {
        if (a == null || b == null) return 0f;
        Rect inter = new Rect(a);
        if (!inter.intersect(b)) return 0f;
        float interArea = (float) inter.width() * inter.height();
        float union = (float) a.width() * a.height() + (float) b.width() * b.height() - interArea;
        return union > 0f ? interArea / union : 0f;
    }

    private static float overlapMinRatio(Rect a, Rect b) {
        if (a == null || b == null) return 0f;
        Rect inter = new Rect(a);
        if (!inter.intersect(b)) return 0f;
        float interArea = (float) inter.width() * inter.height();
        float minArea = Math.min((float) a.width() * a.height(), (float) b.width() * b.height());
        return minArea > 0f ? interArea / Math.max(1f, minArea) : 0f;
    }

    private static final class ImageSourceRecord {
        final int index;
        final Rect rect;
        final WeakReference<View> viewRef;
        final Object probeSeed;
        final Bitmap fastBitmap;
        final WeakReference<View> liveViewRef;
        final WeakReference<View> coverViewRef;
        final int livePhotoVersion;
        final WeakReference<Activity> activityRef;
        final int adapterPosition;
        final int currentPageIndex;
        final boolean allowBroadSearch;

        ImageSourceRecord(int index, Rect rect, WeakReference<View> viewRef,
                          Object probeSeed, Bitmap fastBitmap,
                          WeakReference<View> liveViewRef, WeakReference<View> coverViewRef,
                          int livePhotoVersion, WeakReference<Activity> activityRef,
                          int adapterPosition, int currentPageIndex, boolean allowBroadSearch) {
            this.index = index;
            this.rect = rect;
            this.viewRef = viewRef;
            this.probeSeed = probeSeed;
            this.fastBitmap = fastBitmap;
            this.liveViewRef = liveViewRef;
            this.coverViewRef = coverViewRef;
            this.livePhotoVersion = livePhotoVersion;
            this.activityRef = activityRef;
            this.adapterPosition = adapterPosition;
            this.currentPageIndex = currentPageIndex;
            this.allowBroadSearch = allowBroadSearch;
        }
    }

    private static Class<?> sRecyclerViewClass;
    private static boolean sRecyclerClassTried;
    private static Method sGetChildAdapterPosMethod;

    @SuppressWarnings("unchecked")
    private static String describeWindows(String pkg) {
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            Field f = wmgCls.getDeclaredField("mViews");
            f.setAccessible(true);
            Object raw = f.get(wmg);
            if (!(raw instanceof List)) return "none";
            StringBuilder sb = new StringBuilder();
            for (Object item : (List<Object>) raw) {
                if (!(item instanceof View)) continue;
                View v = (View) item;
                if (!v.isAttachedToWindow()) continue;
                String cls = v.getClass().getSimpleName();
                Activity a = contextActivityOf(v.getContext());
                String actSimple = a != null ? a.getClass().getSimpleName() : "-";
                if (sb.length() > 0) sb.append(',');
                sb.append(cls).append('[').append(v.getWidth()).append('x').append(v.getHeight())
                        .append(v.hasWindowFocus() ? ",F" : "").append(',').append(actSimple).append(']');
                if (sb.length() > 300) break;
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static int findAdapterPosition(View v) {
        if (v == null) return -1;
        try {
            if (!sRecyclerClassTried) {
                sRecyclerClassTried = true;
                try {
                    sRecyclerViewClass = Class.forName("androidx.recyclerview.widget.RecyclerView");
                    sGetChildAdapterPosMethod = sRecyclerViewClass.getMethod("getChildAdapterPosition", View.class);
                } catch (Throwable ignored) {
                }
            }
            if (sRecyclerViewClass == null || sGetChildAdapterPosMethod == null) return -1;
            View child = v;
            ViewParent p = v.getParent();
            for (int i = 0; i < 12 && p instanceof ViewGroup; i++) {
                if (sRecyclerViewClass.isInstance(p)) {
                    int pos = (Integer) sGetChildAdapterPosMethod.invoke(p, child);
                    return pos >= 0 && pos != -1 ? pos : -1;
                }
                child = (View) p;
                p = p.getParent();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static final java.util.Map<String, java.util.regex.Pattern> sPatternCache =
            new java.util.HashMap<>();

    private static int extractCurrentPageIndex(List<TextEntry> texts,
                                               List<LivePhotoRules.Rule> rules) {
        if (texts == null || texts.isEmpty() || rules == null || rules.isEmpty()) return -1;
        List<java.util.regex.Pattern> pats = new ArrayList<>();
        for (LivePhotoRules.Rule r : rules) {
            if (r.idRegular == null) continue;
            for (String rx : r.idRegular) {
                if (rx == null || rx.isEmpty()) continue;
                try {
                    synchronized (sPatternCache) {
                        java.util.regex.Pattern p = sPatternCache.get(rx);
                        if (p == null) {
                            p = java.util.regex.Pattern.compile(rx);
                            sPatternCache.put(rx, p);
                        }
                        pats.add(p);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (pats.isEmpty()) return -1;
        for (TextEntry te : texts) {
            String s = te.text != null ? te.text.trim() : "";
            if (s.isEmpty() || s.length() > 60) continue;
            for (java.util.regex.Pattern p : pats) {
                try {
                    java.util.regex.Matcher m = p.matcher(s);
                    if (m.find() && m.groupCount() >= 1) {
                        String g1 = m.group(1).replaceAll("\\D", "");
                        if (g1.isEmpty()) continue;
                        int cur = Integer.parseInt(g1);
                        int total = 100;
                        if (m.groupCount() >= 2) {
                            String g2 = m.group(2).replaceAll("\\D", "");
                            if (!g2.isEmpty()) total = Integer.parseInt(g2);
                        } else {
                            // Patterns like "图片,第(\\d+)张.*" carry no total -> still accept.
                        }
                        int idx = cur - 1;
                        if (idx >= 0 && idx < Math.min(100, total)) return idx;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return -1;
    }

    private static final class CollectorState {
        final int screenW;
        final int screenH;
        final float density;
        final int safeTop;
        final int safeBottom;
        final long startMs;
        int visited;
        int nextPara;
        int drawSeq;
        int currentOrder;
        List<LivePhotoRules.Rule> liveRules = Collections.emptyList();
        WeakReference<Activity> activityRef = null;
        final List<LiveAnchor> liveAnchors = new ArrayList<>();
        final List<AssistCoverRef> assistCovers = new ArrayList<>();
        final List<OccluderRef> occluders = new ArrayList<>();
        final List<TextEntry> texts = new ArrayList<>();
        final List<ImageCandidate> images = new ArrayList<>();
        final List<String> skipLogs = new ArrayList<>();
        private final Set<String> seenTextKeys = new HashSet<>();

        CollectorState(int screenW, int screenH, float density, int safeTop, int safeBottom, long startMs) {
            this.screenW = screenW;
            this.screenH = screenH;
            this.density = density;
            this.safeTop = safeTop;
            this.safeBottom = safeBottom;
            this.startMs = startMs;
        }

        boolean dedupText(String text, Rect r) {
            String key = text + "@" + (r.left / 16) + "," + (r.top / 16);
            if (!seenTextKeys.add(key)) {
                return false;
            }
            float rArea = Math.max(1f, (float) r.width() * r.height());
            for (TextEntry prev : texts) {
                if (!prev.text.equals(text)) continue;
                float l = Math.max(r.left, prev.rect.left);
                float t = Math.max(r.top, prev.rect.top);
                float rr = Math.min(r.right, prev.rect.right);
                float b = Math.min(r.bottom, prev.rect.bottom);
                if (rr > l && b > t) {
                    float inter = (rr - l) * (b - t);
                    float prevArea = Math.max(1f, prev.rect.width() * prev.rect.height());
                    if (inter / Math.min(rArea, prevArea) >= 0.5f) {
                        return false;
                    }
                }
            }
            return true;
        }

        void recordSkip(String simpleCls, String idName, Drawable drawable, int w, int h, String reason) {
            if (skipLogs.size() >= MAX_SKIP_LOGS || w < 120 || h < 120) {
                return;
            }
            String dName = drawable != null ? drawable.getClass().getSimpleName() : "null";
            String idPart = (idName != null && !idName.isEmpty()) ? idName : "-";
            skipLogs.add(simpleCls + "/" + idPart + "/" + dName + "/" + w + "x" + h + "/" + reason);
        }
    }

    /**
     * Unified Flyme/OPPO-style Canvas probe recording drawn text runs (`drawText` /
     * `drawTextRun`) and/or Bitmap/BitmapShader rects in a single `view.draw(canvas)` pass.
     * Never calls `super.drawText*` or `super.drawBitmap*` to avoid double capture or crashes.
     */
    private static final class CaptureContentCanvas extends Canvas {
        private static final int MAX_TEXT_RUNS = 160;
        final int maxW;
        final int maxH;
        final boolean collectText;
        final boolean collectImages;
        final List<Rect> rects = new ArrayList<>();
        final List<CapturedRun> textRuns = new ArrayList<>();
        private final Matrix tmpMatrix = new Matrix();
        private final Matrix invMatrix = new Matrix();
        private final float[] mVals = new float[9];
        private final float[] tmpPt = new float[2];

        CaptureContentCanvas(int maxW, int maxH, boolean collectText, boolean collectImages) {
            this.maxW = maxW;
            this.maxH = maxH;
            this.collectText = collectText;
            this.collectImages = collectImages;
        }

        @Override
        public int getWidth() {
            return maxW;
        }

        @Override
        public int getHeight() {
            return maxH;
        }

        @Override
        public boolean getClipBounds(Rect bounds) {
            if (bounds == null) {
                return false;
            }
            getMatrix(tmpMatrix);
            if (!tmpMatrix.isIdentity() && tmpMatrix.invert(invMatrix)) {
                RectF r = new RectF(0f, 0f, maxW, maxH);
                invMatrix.mapRect(r);
                bounds.set(
                        (int) Math.floor(r.left),
                        (int) Math.floor(r.top),
                        (int) Math.ceil(r.right),
                        (int) Math.ceil(r.bottom));
            } else {
                bounds.set(0, 0, maxW, maxH);
            }
            return true;
        }

        @Override
        public boolean quickReject(float left, float top, float right, float bottom) {
            return false;
        }

        @Override
        public boolean quickReject(RectF rect) {
            return false;
        }

        @Override
        public boolean quickReject(Path path) {
            return false;
        }

        private void recordTextRun(String raw, float x, float y, Paint paint) {
            if (!collectText || textRuns.size() >= MAX_TEXT_RUNS || raw == null || paint == null) {
                return;
            }
            if (paint.getAlpha() < 20 || paint.getTextSize() < 8f) {
                return;
            }
            String cleaned = stripInvisibleChars(raw);
            if (cleaned.trim().isEmpty()) {
                return;
            }
            float w;
            Paint.FontMetrics fm;
            try {
                w = paint.measureText(cleaned);
                fm = paint.getFontMetrics();
            } catch (Throwable ignored) {
                return;
            }
            if (w <= 1f || fm == null) {
                return;
            }
            float localL = x;
            Paint.Align align = paint.getTextAlign();
            if (align == Paint.Align.CENTER) {
                localL = x - w * 0.5f;
            } else if (align == Paint.Align.RIGHT) {
                localL = x - w;
            }
            float localR = localL + w;
            float localT = y + fm.ascent;
            float localB = y + fm.descent;

            getMatrix(tmpMatrix);
            tmpMatrix.getValues(mVals);
            if (Math.abs(mVals[Matrix.MSKEW_X]) > 0.05f || Math.abs(mVals[Matrix.MSKEW_Y]) > 0.05f) {
                return;
            }
            RectF mapped = new RectF(localL, localT, localR, localB);
            tmpMatrix.mapRect(mapped);
            if (mapped.right <= 0f || mapped.left >= maxW || mapped.bottom <= 0f || mapped.top >= maxH) {
                return;
            }
            if (mapped.width() < 6f || mapped.height() < 8f) {
                return;
            }
            tmpPt[0] = localL;
            tmpPt[1] = y;
            tmpMatrix.mapPoints(tmpPt);
            float[] charXs = computeCharXs(cleaned, paint, mapped.left, mapped.right);
            textRuns.add(new CapturedRun(cleaned, mapped, tmpPt[1], charXs));
        }

        private static String stripInvisibleChars(String raw) {
            int n = raw.length();
            boolean hasInvisible = false;
            for (int i = 0; i < n; i++) {
                char c = raw.charAt(i);
                if (c == '\u200B' || c == '\uFEFF' || c == '\uFFFC') {
                    hasInvisible = true;
                    break;
                }
            }
            if (!hasInvisible) {
                return raw;
            }
            StringBuilder sb = new StringBuilder(n);
            for (int i = 0; i < n; i++) {
                char c = raw.charAt(i);
                if (c != '\u200B' && c != '\uFEFF' && c != '\uFFFC') {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private void record(Bitmap bmp, float l, float t, float r, float b, Matrix extra) {
            if (!collectImages || bmp == null || bmp.isRecycled() || bmp.getWidth() < 64 || bmp.getHeight() < 64) {
                return;
            }
            if (rects.size() >= 8) {
                return;
            }
            RectF dst = new RectF(l, t, r, b);
            if (extra != null) {
                extra.mapRect(dst);
            }
            getMatrix(tmpMatrix);
            tmpMatrix.mapRect(dst);
            int rl = Math.max(0, Math.round(dst.left));
            int rt = Math.max(0, Math.round(dst.top));
            int rr = Math.min(maxW, Math.round(dst.right));
            int rb = Math.min(maxH, Math.round(dst.bottom));
            int dstW = rr - rl;
            int dstH = rb - rt;
            // Reject heavily upscaled blur snapshots (e.g. Telegram 1/8x-1/16x bar blur buffers).
            if (bmp.getWidth() * 3 < dstW || bmp.getHeight() * 3 < dstH) {
                return;
            }
            if (dstW >= MIN_IMAGE_SIZE_PX && dstH >= MIN_IMAGE_SIZE_PX) {
                rects.add(new Rect(rl, rt, rr, rb));
            }
        }

        private void checkShader(Paint paint, float l, float t, float r, float b) {
            if (!collectImages || paint == null || !(paint.getShader() instanceof BitmapShader)) {
                return;
            }
            if (rects.size() >= 8) {
                return;
            }
            RectF dst = new RectF(l, t, r, b);
            getMatrix(tmpMatrix);
            tmpMatrix.mapRect(dst);
            int rl = Math.max(0, Math.round(dst.left));
            int rt = Math.max(0, Math.round(dst.top));
            int rr = Math.min(maxW, Math.round(dst.right));
            int rb = Math.min(maxH, Math.round(dst.bottom));
            int dstW = rr - rl;
            int dstH = rb - rt;
            if (dstW >= MIN_IMAGE_SIZE_PX && dstH >= MIN_IMAGE_SIZE_PX) {
                rects.add(new Rect(rl, rt, rr, rb));
            }
        }

        @Override
        public void drawText(String text, float x, float y, Paint paint) {
            recordTextRun(text, x, y, paint);
        }

        @Override
        public void drawText(String text, int start, int end, float x, float y, Paint paint) {
            if (text != null && start >= 0 && end <= text.length() && end > start) {
                recordTextRun(text.substring(start, end), x, y, paint);
            }
        }

        @Override
        public void drawText(CharSequence text, int start, int end, float x, float y, Paint paint) {
            if (text != null && start >= 0 && end <= text.length() && end > start) {
                recordTextRun(text.subSequence(start, end).toString(), x, y, paint);
            }
        }

        @Override
        public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
            if (text != null && index >= 0 && count > 0 && index + count <= text.length) {
                recordTextRun(new String(text, index, count), x, y, paint);
            }
        }

        @Override
        public void drawTextRun(CharSequence text, int start, int end, int contextStart, int contextEnd,
                                float x, float y, boolean isRtl, Paint paint) {
            if (text != null && start >= 0 && end <= text.length() && end > start) {
                recordTextRun(text.subSequence(start, end).toString(), x, y, paint);
            }
        }

        @Override
        public void drawTextRun(char[] text, int index, int count, int contextIndex, int contextCount,
                                float x, float y, boolean isRtl, Paint paint) {
            if (text != null && index >= 0 && count > 0 && index + count <= text.length) {
                recordTextRun(new String(text, index, count), x, y, paint);
            }
        }

        @Override
        public void drawBitmap(Bitmap bitmap, float left, float top, Paint paint) {
            record(bitmap, left, top, left + bitmap.getWidth(), top + bitmap.getHeight(), null);
        }

        @Override
        public void drawBitmap(Bitmap bitmap, Matrix matrix, Paint paint) {
            record(bitmap, 0f, 0f, bitmap.getWidth(), bitmap.getHeight(), matrix);
        }

        @Override
        public void drawBitmap(Bitmap bitmap, Rect src, Rect dst, Paint paint) {
            if (dst != null) {
                record(bitmap, dst.left, dst.top, dst.right, dst.bottom, null);
            }
        }

        @Override
        public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) {
            if (dst != null) {
                record(bitmap, dst.left, dst.top, dst.right, dst.bottom, null);
            }
        }

        @Override
        public void drawRect(float left, float top, float right, float bottom, Paint paint) {
            checkShader(paint, left, top, right, bottom);
        }

        @Override
        public void drawRoundRect(float left, float top, float right, float bottom,
                                  float rx, float ry, Paint paint) {
            checkShader(paint, left, top, right, bottom);
        }

        @Override
        public void drawCircle(float cx, float cy, float radius, Paint paint) {
            checkShader(paint, cx - radius, cy - radius, cx + radius, cy + radius);
        }

        @Override
        public void drawPatch(android.graphics.NinePatch patch, Rect dst, Paint paint) {
        }

        @Override
        public void drawPatch(android.graphics.NinePatch patch, RectF dst, Paint paint) {
        }

        @Override
        public void drawColor(int color) {
        }

        @Override
        public void drawColor(int color, android.graphics.PorterDuff.Mode mode) {
        }

        @Override
        public void drawColor(int color, android.graphics.BlendMode mode) {
        }

        @Override
        public void drawColor(long color, android.graphics.BlendMode mode) {
        }

        @Override
        public void drawPaint(Paint paint) {
        }

        @Override
        public void drawPath(Path path, Paint paint) {
        }

        @Override
        public void drawLine(float startX, float startY, float stopX, float stopY, Paint paint) {
        }

        @Override
        public void drawLines(float[] pts, int offset, int count, Paint paint) {
        }

        @Override
        public void drawLines(float[] pts, Paint paint) {
        }

        @Override
        public void drawOval(RectF oval, Paint paint) {
        }

        @Override
        public void drawOval(float left, float top, float right, float bottom, Paint paint) {
        }

        @Override
        public void drawArc(RectF oval, float startAngle, float sweepAngle, boolean useCenter, Paint paint) {
        }

        @Override
        public void drawArc(float left, float top, float right, float bottom,
                            float startAngle, float sweepAngle, boolean useCenter, Paint paint) {
        }

        @Override
        public void drawPoints(float[] pts, int offset, int count, Paint paint) {
        }

        @Override
        public void drawPoints(float[] pts, Paint paint) {
        }

        @Override
        public void drawVertices(VertexMode mode, int vertexCount, float[] verts, int vertOffset,
                                 float[] texs, int texOffset, int[] colors, int colorOffset,
                                 short[] indices, int indexOffset, int indexCount, Paint paint) {
        }

        @Override
        public void drawPicture(Picture picture) {
        }

        @Override
        public void drawPicture(Picture picture, RectF dst) {
        }

        @Override
        public void drawPicture(Picture picture, Rect dst) {
        }

        @Override
        public void drawRenderNode(RenderNode renderNode) {
        }
    }
}

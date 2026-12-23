// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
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
import android.view.View;
import android.view.ViewGroup;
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
    private static final long MAX_ORIGINALS_DEADLINE_MS = 6000L;

    private static final int MAX_VISITED_VIEWS = 650;
    private static final int MAX_TEXT_LINES = 180;
    private static final int MAX_IMAGE_CANDIDATES = 24;
    private static final int MAX_OUTPUT_IMAGES = 8;
    private static final int MIN_IMAGE_SIZE_PX = 130;
    private static final int SMALL_ICON_THRESHOLD_PX = 220;
    private static final int MAX_SKIP_LOGS = 5;
    private static final long MAX_SCAN_DURATION_MS = 35L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService DELIVER_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HyperPortal-ViewSnap");
        t.setDaemon(true);
        return t;
    });

    /** Chrome keywords that always mark non-content panels regardless of size. */
    private static final String[] CHROME_ALWAYS_KEYWORDS = {
            "floatingactionbutton", "emoji_panel", "emojipanel", "keyboard",
            "fragmentcontext", "pinned", "chatactivityenter", "avatarcontainer",
            "blurview", "blurred"
    };

    /** Keywords on leaf custom views that must skip the bitmap Canvas probe. */
    private static final String[] PROBE_SKIP_KEYWORDS = {
            "blur", "header", "bar", "pinned", "context", "enter", "avatar",
            "title", "tab", "nav", "panel", "decor", "background", "shadow",
            "scrim", "frame", "container"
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
        View root = findTopVisibleRoot(pkg);
        if (root == null) {
            return;
        }
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        float density = dm.density > 0f ? dm.density : 2.75f;
        int safeTop = resolveBarHeight(ctx, "status_bar_height", Math.round(32f * density));
        int safeBottom = screenH - resolveBarHeight(ctx, "navigation_bar_height", Math.round(20f * density));

        CollectorState state = new CollectorState(screenW, screenH, density, safeTop, safeBottom, start);
        int[] loc = new int[2];
        walk(root, false, loc, state);

        final List<TextEntry> texts = new ArrayList<>(state.texts);
        final List<ImageCandidate> dedupedCandidates = filterAndDedupeImages(state.images, state);
        final List<Rect> images = new ArrayList<>(dedupedCandidates.size());
        final List<ImageSourceRecord> sourceRecords = new ArrayList<>(dedupedCandidates.size());
        for (int i = 0; i < dedupedCandidates.size(); i++) {
            ImageCandidate c = dedupedCandidates.get(i);
            images.add(c.rect);
            Object probeSeed = Bridge.captureScreenRecProbeSeed(c.sourceView);
            Bitmap fastBmp = Bridge.captureScreenRecFastBitmap(c.sourceView);
            sourceRecords.add(new ImageSourceRecord(
                    i, new Rect(c.rect), new WeakReference<>(c.sourceView), probeSeed, fastBmp));
        }

        PortalLog.i(TAG, "view snapshot pkg=" + pkg + " visited=" + state.visited
                + " texts=" + texts.size() + " images=" + images.size()
                + " elapsed_ms=" + (System.currentTimeMillis() - start));
        if (images.isEmpty() && !state.skipLogs.isEmpty()) {
            PortalLog.i(TAG, "skipImg pkg=" + pkg + " " + state.skipLogs);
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
        long deadline = System.currentTimeMillis() + MAX_ORIGINALS_DEADLINE_MS;
        for (ImageSourceRecord rec : records) {
            if (System.currentTimeMillis() >= deadline) {
                PortalLog.i(TAG, "deliverOriginalImages deadline reached at idx=" + rec.index);
                break;
            }
            Bridge.ScreenRecImagePayload payload = null;
            ParcelFileDescriptor pfd = null;
            try {
                payload = Bridge.resolveScreenRecImageOnBg(
                        ctx,
                        rec.viewRef.get(),
                        rec.probeSeed,
                        rec.fastBitmap,
                        rec.rect.width(),
                        rec.rect.height());
                if (payload == null) {
                    continue;
                }
                pfd = openPayloadPfd(ctx, payload);
                if (pfd == null) {
                    continue;
                }
                Bundle bundle = new Bundle();
                bundle.putInt("view_image_index", rec.index);
                bundle.putParcelable("view_image_pfd", pfd);
                bundle.putString("view_image_mime", payload.mime != null ? payload.mime : "image/png");
                bundle.putBoolean("view_image_animated", payload.isAnimated);
                bundle.putInt("view_image_width", payload.width);
                bundle.putInt("view_image_height", payload.height);
                bundle.putString("view_image_source", payload.source != null ? payload.source : "");
                Bundle resp = ctx.getContentResolver().call(
                        Uri.parse(PROVIDER_URI), METHOD_DELIVER_IMAGE, token, bundle);
                if (resp == null || !resp.getBoolean("accepted", false)) {
                    PortalLog.i(TAG, "deliverOriginalImages stopped (session closed) at idx=" + rec.index);
                    break;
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
            }
        }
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
                for (int i = 0; i < texts.size(); i++) {
                    TextEntry e = texts.get(i);
                    lines.add(e.text);
                    rects[i * 4] = e.rect.left;
                    rects[i * 4 + 1] = e.rect.top;
                    rects[i * 4 + 2] = e.rect.right;
                    rects[i * 4 + 3] = e.rect.bottom;
                    paras[i] = e.paraIndex;
                }
                bundle.putStringArrayList("view_text_lines", lines);
                bundle.putFloatArray("view_text_rects", rects);
                bundle.putIntArray("view_text_paras", paras);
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

    private static void walk(View view, boolean insideChrome, int[] loc, CollectorState state) {
        if (view == null || state.visited >= MAX_VISITED_VIEWS) {
            return;
        }
        if (System.currentTimeMillis() - state.startMs > MAX_SCAN_DURATION_MS) {
            return;
        }
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() < 0.05f) {
            return;
        }
        int vw = view.getWidth();
        int vh = view.getHeight();
        if (vw <= 0 || vh <= 0) {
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

        // 3. ImageView with strict OPPO/Flyme blacklist + drawable validation
        if (view instanceof ImageView) {
            if (!chromeHere && state.images.size() < MAX_IMAGE_CANDIDATES) {
                extractImageView((ImageView) view, clsName, simpleName, idName, left, top, vw, vh, state);
            } else if (chromeHere && vw >= 120 && vh >= 120) {
                ImageView iv = (ImageView) view;
                state.recordSkip(simpleName, idName, iv.getDrawable(), vw, vh, "chrome");
            }
            return;
        }

        // 4. ViewGroup recursion (also penetrates Compose AndroidViewsHandler)
        if (view instanceof ViewGroup) {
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

        // 5. Leaf custom-drawn view: lightweight Flyme FindContentCanvas bitmap probe
        int bandMarginPx = Math.round(76f * state.density);
        boolean inBarBand = bottom <= state.safeTop + bandMarginPx || top >= state.safeBottom - bandMarginPx;
        if (!chromeHere && !inBarBand && vw >= MIN_IMAGE_SIZE_PX && vh >= MIN_IMAGE_SIZE_PX
                && state.images.size() < MAX_IMAGE_CANDIDATES
                && !isBlacklistedImageName(clsName, idName, vw, vh)
                && !isProbeSkippedName(clsName, idName)
                && !isBackgroundBlurDrawable(view.getBackground())) {
            tryCanvasBitmapProbe(view, clsName, left, top, state);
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
        if (layout == null || layout.getLineCount() == 0) {
            String trimmed = full.trim();
            Rect r = clipToSafe(new Rect(viewLeft, viewTop, viewLeft + tv.getWidth(), viewTop + tv.getHeight()), state);
            if (r != null && state.dedupText(trimmed, r)) {
                state.texts.add(new TextEntry(trimmed, new RectF(r), state.nextPara++));
            }
            return;
        }
        Rect lineRect = new Rect();
        int basePara = state.nextPara++;
        int lineCount = layout.getLineCount();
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
            float lx = layout.getLineLeft(i);
            float rx = layout.getLineRight(i);
            if (rx <= lx) {
                lx = lineRect.left;
                rx = lineRect.right;
            }
            int sl = Math.round(viewLeft + padL - scrollX + lx);
            int st = Math.round(viewTop + padT - scrollY + lineRect.top);
            int sr = Math.round(viewLeft + padL - scrollX + rx);
            int sb = Math.round(viewTop + padT - scrollY + lineRect.bottom);
            Rect clipped = clipToSafe(new Rect(sl, st, sr, sb), state);
            if (clipped != null && clipped.width() >= 8 && clipped.height() >= 8
                    && state.dedupText(lineStr, clipped)) {
                int paraId = (e < full.length() && full.charAt(Math.max(0, e - 1)) == '\n')
                        ? state.nextPara++ : basePara;
                state.texts.add(new TextEntry(lineStr, new RectF(clipped), paraId));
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

        // 2. Telegram message text layout (skip caption if empty)
        try {
            if (state.texts.size() < MAX_TEXT_LINES) {
                CharSequence msgText = findTelegramMessageText(cell);
                if (msgText != null && msgText.length() > 0) {
                    float tx = floatFieldOf(cell, "textX");
                    float ty = floatFieldOf(cell, "textY");
                    float tw = floatFieldOf(cell, "textLayoutWidth");
                    float th = floatFieldOf(cell, "textLayoutHeight");
                    if (tw > 8f && th > 8f) {
                        Rect r = clipToSafe(new Rect(
                                Math.round(viewLeft + tx),
                                Math.round(viewTop + ty),
                                Math.round(viewLeft + tx + tw),
                                Math.round(viewTop + ty + th)), state);
                        String s = msgText.toString().trim();
                        if (r != null && !s.isEmpty() && !s.contains("\n") && state.dedupText(s, r)) {
                            state.texts.add(new TextEntry(s, new RectF(r), state.nextPara++));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void extractImageView(ImageView iv, String clsName, String simpleName, String idName,
                                         int left, int top, int vw, int vh, CollectorState state) {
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
        addImageCandidate(visible, clsName, simpleName, idName, drawable, whitelisted, iv, state);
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

    private static void tryCanvasBitmapProbe(View view, String clsName, int left, int top, CollectorState state) {
        CaptureImageCanvas probe = new CaptureImageCanvas(view.getWidth(), view.getHeight());
        try {
            view.draw(probe);
        } catch (Throwable ignored) {
            return;
        }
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

    private static void addImageCandidate(Rect raw, String clsName, String simpleName, String idName,
                                          Drawable drawable, boolean whitelisted, View sourceView,
                                          CollectorState state) {
        Rect r = clipToSafe(raw, state);
        if (r == null) {
            state.recordSkip(simpleName, idName, drawable, raw.width(), raw.height(), "clipped");
            return;
        }
        int w = r.width();
        int h = r.height();
        if (w < MIN_IMAGE_SIZE_PX || h < MIN_IMAGE_SIZE_PX) {
            state.recordSkip(simpleName, idName, drawable, w, h, "minSize");
            return;
        }
        float aspect = (float) w / (float) h;
        if (aspect < 0.18f || aspect > 4.8f) {
            state.recordSkip(simpleName, idName, drawable, w, h, "aspect");
            return;
        }
        // Filter small square chat avatars near the left/right screen margin or top bar.
        if (!whitelisted) {
            int maxAvatarPx = Math.round(64f * state.density);
            int marginPx = Math.round(76f * state.density);
            boolean nearSide = r.left < marginPx || r.right > state.screenW - marginPx;
            boolean squareish = aspect >= 0.78f && aspect <= 1.28f;
            if (nearSide && squareish && w <= maxAvatarPx && h <= maxAvatarPx) {
                state.recordSkip(simpleName, idName, drawable, w, h, "avatar");
                return;
            }
            if (r.top < state.safeTop + Math.round(76f * state.density)
                    && h <= Math.round(68f * state.density)) {
                state.recordSkip(simpleName, idName, drawable, w, h, "topAvatar");
                return;
            }
        }
        // Reject full-screen wallpapers / chat backgrounds unless inside a known image viewer.
        boolean isViewer = isViewerClass(clsName);
        float areaRatio = ((float) w * h) / (float) Math.max(1, state.screenW * (state.safeBottom - state.safeTop));
        if (!isViewer && (areaRatio >= 0.82f || (w >= state.screenW * 0.94f && h >= state.screenH * 0.78f))) {
            state.recordSkip(simpleName, idName, drawable, w, h, "wallpaper");
            return;
        }
        state.images.add(new ImageCandidate(r, whitelisted, sourceView));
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
                Rect existing = result.get(j).rect;
                Rect inter = new Rect(existing);
                if (!inter.intersect(c.rect)) {
                    continue;
                }
                float interArea = (float) inter.width() * inter.height();
                float cArea = Math.max(1f, (float) c.rect.width() * c.rect.height());
                float eArea = Math.max(1f, (float) existing.width() * existing.height());
                if (interArea / Math.min(cArea, eArea) > 0.6f) {
                    if (cArea < eArea) {
                        result.set(j, c);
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

        TextEntry(String text, RectF rect, int paraIndex) {
            this.text = text;
            this.rect = rect;
            this.paraIndex = paraIndex;
        }
    }

    private static final class ImageCandidate {
        final Rect rect;
        final boolean whitelisted;
        final View sourceView;

        ImageCandidate(Rect rect, boolean whitelisted, View sourceView) {
            this.rect = rect;
            this.whitelisted = whitelisted;
            this.sourceView = sourceView;
        }
    }

    private static final class ImageSourceRecord {
        final int index;
        final Rect rect;
        final WeakReference<View> viewRef;
        final Object probeSeed;
        final Bitmap fastBitmap;

        ImageSourceRecord(int index, Rect rect, WeakReference<View> viewRef,
                          Object probeSeed, Bitmap fastBitmap) {
            this.index = index;
            this.rect = rect;
            this.viewRef = viewRef;
            this.probeSeed = probeSeed;
            this.fastBitmap = fastBitmap;
        }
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
            return seenTextKeys.add(key);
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

    /** Lightweight Flyme/OPPO-style Canvas probe recording drawn Bitmap / BitmapShader rects. */
    private static final class CaptureImageCanvas extends Canvas {
        final int maxW;
        final int maxH;
        final List<Rect> rects = new ArrayList<>();
        private final Matrix tmpMatrix = new Matrix();

        CaptureImageCanvas(int maxW, int maxH) {
            this.maxW = maxW;
            this.maxH = maxH;
        }

        private void record(Bitmap bmp, float l, float t, float r, float b, Matrix extra) {
            if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 64 || bmp.getHeight() < 64) {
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
            if (paint == null || !(paint.getShader() instanceof BitmapShader)) {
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
            // Explicitly ignore nine-patch chat bubbles and backgrounds.
        }

        @Override
        public void drawPatch(android.graphics.NinePatch patch, RectF dst, Paint paint) {
            // Explicitly ignore nine-patch chat bubbles and backgrounds.
        }
    }
}

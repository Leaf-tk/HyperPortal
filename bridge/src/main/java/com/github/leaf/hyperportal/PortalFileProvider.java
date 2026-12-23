// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.widget.Toast;

import com.github.leaf.hyperportal.data.HyperPortalPreferences;
import com.github.leaf.hyperportal.data.PortalStatusStore;
import com.github.leaf.hyperportal.screenrec.FRect;
import com.github.leaf.hyperportal.screenrec.ScreenCaptureSessionStore;
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionContract;
import com.github.leaf.hyperportal.util.PortalLog;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.List;

/**
 * Cross-process configuration bootstrap provider.
 *
 * Drag payload staging lives in SystemUI's FileProvider now; this provider is
 * kept only so SystemUI / system_server / the AES bridge can recover the
 * authoritative preferences before SystemUI's cache has been populated (for
 * example on the very first boot after install).
 *
 * It also doubles as the AES handshake: a third-party app's
 * {@code Bridge.ensureConfig()} reaches {@code getConfig()} here when it
 * cannot read SystemUI's {@code __config__} endpoint, and the caller uid is
 * recorded for the home page.
 */
public class PortalFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.github.leaf.hyperportal.files";
    private static final String TAG = "PortalFileProvider";

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_CAPTURE.equals(method)) {
            return handleDeliverScreenCapture(arg, extras);
        }
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_VIEW_SNAPSHOT.equals(method)) {
            return handleDeliverViewSnapshot(arg, extras);
        }
        if ("getLogConfig".equals(method)) {
            Context ctx = getContext();
            if (ctx == null) return null;
            // The AICR host reads diagnostics only; it must not count as an AES handshake.
            Bundle bundle = new Bundle();
            bundle.putInt(PortalLog.KEY_LOG_LEVEL, PortalLog.normalizeLevel(
                    HyperPortalPreferences.INSTANCE.getPrefs(ctx).getInt(
                            PortalLog.KEY_LOG_LEVEL, PortalLog.DEFAULT_LEVEL)));
            return bundle;
        }
        if ("getConfig".equals(method)) {
            Context ctx = getContext();
            if (ctx == null) return null;
            int callerUid = android.os.Binder.getCallingUid();
            if (callerUid != android.os.Process.myUid()) {
                PortalStatusStore.INSTANCE.recordAesHandshake(ctx, callerUid);
            }
            HyperPortalPreferences.Config cfg = HyperPortalPreferences.INSTANCE.getConfig(ctx);
            Bundle bundle = new Bundle();
            bundle.putBoolean("master_switch", cfg.getMasterSwitch());
            bundle.putInt(PortalLog.KEY_LOG_LEVEL, cfg.getLogLevel());
            bundle.putBoolean(HyperPortalPreferences.KEY_DRAG_GLOW_ENABLED, cfg.getDragGlowEnabled());
            bundle.putBoolean("landscape_trigger", cfg.getLandscapeTrigger());
            bundle.putInt("edge_scroll_margin", cfg.getEdgeScrollMargin());
            bundle.putInt("long_press_duration", cfg.getLongPressDuration());
            bundle.putBoolean("transfer_dock_island", cfg.getTransferDockIsland());
            bundle.putInt("touch_slop", cfg.getTouchSlop());
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_IMMEDIATE_DRAG_SHADOW,
                    cfg.getImmediateDragShadow()
            );
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_LONG_PRESS_HAPTIC,
                    cfg.getLongPressHaptic()
            );
            bundle.putBoolean("same_window_guard", cfg.getSameWindowGuard());
            bundle.putBoolean("coloros_consume_anim", cfg.getColorosConsumeAnim());
            bundle.putInt("trigger_threshold", cfg.getTriggerThreshold());
            bundle.putString("trigger_position", cfg.getTriggerPosition());
            bundle.putInt(HyperPortalPreferences.KEY_ISLAND_HOVER_DURATION, cfg.getIslandHoverDuration());
            bundle.putStringArrayList("gesture_blacklist", new ArrayList<>(cfg.getBlacklist()));
            bundle.putBoolean(HyperPortalPreferences.KEY_TARGET_FREEFORM, cfg.getTargetFreeform());
            bundle.putInt("target_limit", cfg.getTargetLimit());
            bundle.putStringArrayList("target_pinned", new ArrayList<>(cfg.getPinnedTargetKeys()));
            bundle.putStringArrayList("target_order", new ArrayList<>(cfg.getPinnedTargetOrder()));
            bundle.putStringArrayList("target_hidden", new ArrayList<>(cfg.getHiddenTargetKeys()));
            bundle.putBoolean("deduplicate_app_targets", cfg.getDeduplicateAppTargets());
            bundle.putBoolean("enable_qr_scan", cfg.getEnableQrScan());
            bundle.putBoolean("enable_smart_recognize", cfg.getEnableSmartRecognize());
            StringBuilder usage = new StringBuilder();
            for (java.util.Map.Entry<String, Integer> entry : cfg.getTargetUsage().entrySet()) {
                if (usage.length() > 0) usage.append('\n');
                usage.append(entry.getKey()).append('=').append(entry.getValue());
            }
            bundle.putString("target_usage", usage.toString());
            return bundle;
        }
        return super.call(method, arg, extras);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (Binder.getCallingUid() == Process.SYSTEM_UID && uri != null
                && mode != null && mode.contains("w")) {
            List<String> segments = uri.getPathSegments();
            if (segments != null && segments.size() == 2
                    && ScreenRecognitionContract.CAPTURE_FALLBACK_PATH_SEGMENT.equals(segments.get(0))) {
                String safeToken = segments.get(1);
                if (isSafeToken(safeToken)) {
                    Context ctx = getContext();
                    if (ctx != null) {
                        File dir = new File(ctx.getCacheDir(),
                                ScreenRecognitionContract.CAPTURE_FALLBACK_PATH_SEGMENT);
                        //noinspection ResultOfMethodCallIgnored
                        dir.mkdirs();
                        File target = new File(dir, safeToken + ".png");
                        return ParcelFileDescriptor.open(target,
                                ParcelFileDescriptor.MODE_CREATE
                                        | ParcelFileDescriptor.MODE_TRUNCATE
                                        | ParcelFileDescriptor.MODE_WRITE_ONLY);
                    }
                }
            }
        }
        throw new FileNotFoundException("PortalFileProvider no longer hosts files");
    }

    private Bundle handleDeliverViewSnapshot(String token, Bundle extras) {
        Bundle result = new Bundle();
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, false);
        // Only accept snapshots for an active user-initiated session token; never record as AES handshake.
        if (extras == null || !ScreenCaptureSessionStore.isValidSessionToken(token)) {
            return result;
        }
        String srcPkg = extras.getString(ScreenRecognitionContract.EXTRA_VIEW_SOURCE_PKG, "");
        ArrayList<String> rawLines = extras.getStringArrayList(ScreenRecognitionContract.EXTRA_VIEW_TEXT_LINES);
        float[] rawTextRects = extras.getFloatArray(ScreenRecognitionContract.EXTRA_VIEW_TEXT_RECTS);
        int[] rawParas = extras.getIntArray(ScreenRecognitionContract.EXTRA_VIEW_TEXT_PARAS);
        ArrayList<ScreenCaptureSessionStore.ViewTextLine> textLines = new ArrayList<>();
        if (rawLines != null && rawTextRects != null) {
            int n = Math.min(rawLines.size(), rawTextRects.length / 4);
            for (int i = 0; i < n; i++) {
                String line = rawLines.get(i);
                if (line == null || line.isEmpty()) continue;
                float l = rawTextRects[i * 4];
                float t = rawTextRects[i * 4 + 1];
                float r = rawTextRects[i * 4 + 2];
                float b = rawTextRects[i * 4 + 3];
                if (r > l && b > t) {
                    int para = (rawParas != null && i < rawParas.length) ? rawParas[i] : i;
                    textLines.add(new ScreenCaptureSessionStore.ViewTextLine(line, new FRect(l, t, r, b), para));
                }
            }
        }
        int[] rawImgRects = extras.getIntArray(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_RECTS);
        ArrayList<FRect> imageRects = new ArrayList<>();
        if (rawImgRects != null) {
            int m = rawImgRects.length / 4;
            for (int i = 0; i < m; i++) {
                float l = rawImgRects[i * 4];
                float t = rawImgRects[i * 4 + 1];
                float r = rawImgRects[i * 4 + 2];
                float b = rawImgRects[i * 4 + 3];
                if (r > l && b > t) {
                    imageRects.add(new FRect(l, t, r, b));
                }
            }
        }
        ScreenCaptureSessionStore.putViewSnapshot(
                token,
                new ScreenCaptureSessionStore.ViewSnapshot(srcPkg, textLines, imageRects));
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, true);
        return result;
    }

    private Bundle handleDeliverScreenCapture(String token, Bundle extras) {
        if (Binder.getCallingUid() != Process.SYSTEM_UID) {
            throw new SecurityException("only system_server may deliver screen captures");
        }
        Context ctx = getContext();
        Bundle result = new Bundle();
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, false);
        if (ctx == null || extras == null || token == null || token.isEmpty()) {
            return result;
        }
        ScreenCaptureSessionStore.completePending(token);
        String status = extras.getString(ScreenRecognitionContract.EXTRA_CAPTURE_STATUS,
                ScreenRecognitionContract.STATUS_ERROR);
        if (ScreenRecognitionContract.STATUS_SECURE_BLOCKED.equals(status)) {
            showToast(ctx, "当前页面受安全保护，不支持全屏识别");
            return result;
        }
        if (!ScreenRecognitionContract.STATUS_OK.equals(status)) {
            String msg = extras.getString(ScreenRecognitionContract.EXTRA_CAPTURE_ERROR_MSG);
            showToast(ctx, (msg == null || msg.isEmpty()) ? "全屏截图失败，请重试" : msg);
            return result;
        }

        Bitmap softBitmap = null;
        HardwareBuffer hb = extras.getParcelable(
                ScreenRecognitionContract.EXTRA_HARDWARE_BUFFER, HardwareBuffer.class);
        if (hb != null) {
            Bitmap hwBmp = null;
            try {
                int csId = extras.getInt(ScreenRecognitionContract.EXTRA_COLOR_SPACE_ID, -1);
                ColorSpace colorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
                ColorSpace.Named[] named = ColorSpace.Named.values();
                if (csId >= 0 && csId < named.length) {
                    try {
                        colorSpace = ColorSpace.get(named[csId]);
                    } catch (Throwable ignored) {
                    }
                }
                hwBmp = Bitmap.wrapHardwareBuffer(hb, colorSpace);
                if (hwBmp != null) {
                    softBitmap = hwBmp.copy(Bitmap.Config.ARGB_8888, false);
                }
            } catch (Throwable t) {
                PortalLog.w(TAG, "wrapHardwareBuffer failed, will try file fallback", t);
            } finally {
                if (hwBmp != null && !hwBmp.isRecycled()) {
                    hwBmp.recycle();
                }
                try {
                    hb.close();
                } catch (Throwable ignored) {
                }
            }
        }

        if (softBitmap == null) {
            String fallbackName = extras.getString(ScreenRecognitionContract.EXTRA_FILE_FALLBACK_PATH);
            if (fallbackName != null && isSafeToken(fallbackName)) {
                File dir = new File(ctx.getCacheDir(),
                        ScreenRecognitionContract.CAPTURE_FALLBACK_PATH_SEGMENT);
                File file = new File(dir, fallbackName + ".png");
                try {
                    if (file.isFile()) {
                        softBitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
                    }
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            } else {
                result.putBoolean(ScreenRecognitionContract.RESULT_NEED_FILE_FALLBACK, true);
                return result;
            }
        }

        if (softBitmap == null) {
            showToast(ctx, "无法解码全屏截图");
            return result;
        }
        ScreenCaptureSessionStore.put(token, softBitmap);
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, true);
        return result;
    }

    private static boolean isSafeToken(String token) {
        if (token == null || token.isEmpty() || token.length() > 96) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void showToast(Context ctx, String message) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                Toast.makeText(ctx.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }
}

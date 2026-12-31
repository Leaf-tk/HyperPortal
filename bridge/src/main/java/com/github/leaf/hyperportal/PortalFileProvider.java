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
import com.github.leaf.hyperportal.screenrec.MotionPhotoMuxer;
import com.github.leaf.hyperportal.screenrec.ScreenCaptureSessionStore;
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionContract;
import com.github.leaf.hyperportal.util.PortalLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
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
    private static final String ORIGINALS_DIR_NAME = "screenrec_originals";
    private static final long MAX_ORIGINAL_BYTES = 25L * 1024L * 1024L;
    private static final long MAX_VIDEO_BYTES = 20L * 1024L * 1024L;
    private static final long ORIGINAL_RETENTION_MS = 5L * 60L * 1000L;

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (ScreenRecognitionContract.PROVIDER_METHOD_PREPARE_CAPTURE.equals(method)) {
            if (Binder.getCallingUid() != Process.SYSTEM_UID) {
                throw new SecurityException("only system_server may prepare screen capture");
            }
            Bundle reply = new Bundle();
            boolean accepted = false;
            if (isSafeToken(arg)) {
                ScreenCaptureSessionStore.markSessionActive(arg);
                accepted = true;
            }
            reply.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, accepted);
            return reply;
        }
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_CAPTURE.equals(method)) {
            return handleDeliverScreenCapture(arg, extras);
        }
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_VIEW_SNAPSHOT.equals(method)) {
            return handleDeliverViewSnapshot(arg, extras);
        }
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_VIEW_IMAGE.equals(method)) {
            return handleDeliverViewImage(arg, extras);
        }
        if (ScreenRecognitionContract.PROVIDER_METHOD_DELIVER_LIVE_META.equals(method)) {
            return handleDeliverLiveMeta(arg, extras);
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
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_SCREENREC_NAV_LONG_PRESS,
                    cfg.getScreenRecNavLongPress()
            );
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_SCREENREC_NAV_DOUBLE_CLICK,
                    cfg.getScreenRecNavDoubleClick()
            );
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_SCREENREC_BACK_DOUBLE_TAP,
                    cfg.getScreenRecBackDoubleTap()
            );
            bundle.putBoolean(
                    HyperPortalPreferences.KEY_SCREENREC_BACK_TRIPLE_TAP,
                    cfg.getScreenRecBackTripleTap()
            );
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
        int[] rawCharCounts = extras.getIntArray(ScreenRecognitionContract.EXTRA_VIEW_TEXT_CHAR_COUNTS);
        float[] rawCharXs = extras.getFloatArray(ScreenRecognitionContract.EXTRA_VIEW_TEXT_CHAR_XS);
        ArrayList<ScreenCaptureSessionStore.ViewTextLine> textLines = new ArrayList<>();
        if (rawLines != null && rawTextRects != null) {
            int n = Math.min(rawLines.size(), rawTextRects.length / 4);
            int xsOffset = 0;
            for (int i = 0; i < n; i++) {
                float[] charXs = null;
                if (rawCharCounts != null && i < rawCharCounts.length && rawCharCounts[i] > 0) {
                    int edgesLen = rawCharCounts[i] + 1;
                    if (rawCharXs != null && xsOffset + edgesLen <= rawCharXs.length) {
                        charXs = Arrays.copyOfRange(rawCharXs, xsOffset, xsOffset + edgesLen);
                    }
                    xsOffset += edgesLen;
                }
                String line = rawLines.get(i);
                if (line == null || line.isEmpty()) continue;
                float l = rawTextRects[i * 4];
                float t = rawTextRects[i * 4 + 1];
                float r = rawTextRects[i * 4 + 2];
                float b = rawTextRects[i * 4 + 3];
                if (r > l && b > t) {
                    int para = (rawParas != null && i < rawParas.length) ? rawParas[i] : i;
                    textLines.add(new ScreenCaptureSessionStore.ViewTextLine(line, new FRect(l, t, r, b), para, charXs));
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

    private Bundle handleDeliverLiveMeta(String token, Bundle extras) {
        Bundle result = new Bundle();
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, false);
        if (extras == null || !isSafeToken(token)
                || !ScreenCaptureSessionStore.isValidSessionToken(token)) {
            return result;
        }
        int index = extras.getInt(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_INDEX, -1);
        if (index < 0 || index >= 32) {
            return result;
        }
        ArrayList<String> mp4Urls = extras.getStringArrayList(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_MP4_URLS);
        ArrayList<String> coverUrls = extras.getStringArrayList(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_COVER_URLS);
        int liveVersion = extras.getInt(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_LIVE_VERSION, 1);
        boolean hasLocalMp4 = extras.getBoolean(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_HAS_LOCAL_MP4, false);
        if (!hasLocalMp4 && (mp4Urls == null || mp4Urls.isEmpty())) {
            return result;
        }
        ScreenCaptureSessionStore.putLivePhotoMeta(
                token,
                new ScreenCaptureSessionStore.LivePhotoMeta(
                        index,
                        mp4Urls != null ? new ArrayList<>(mp4Urls) : new ArrayList<>(),
                        coverUrls != null ? new ArrayList<>(coverUrls) : new ArrayList<>(),
                        liveVersion,
                        hasLocalMp4,
                        ScreenCaptureSessionStore.LiveStatus.PENDING));
        PortalLog.i(TAG, "deliverViewLiveMeta ok token=" + token + " idx=" + index
                + " local=" + hasLocalMp4 + " urls=" + (mp4Urls != null ? mp4Urls.size() : 0)
                + " covers=" + (coverUrls != null ? coverUrls.size() : 0));
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, true);
        return result;
    }

    private Bundle handleDeliverViewImage(String token, Bundle extras) {
        Bundle result = new Bundle();
        result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, false);
        Context ctx = getContext();
        if (ctx == null || extras == null || !isSafeToken(token)
                || !ScreenCaptureSessionStore.isValidSessionToken(token)) {
            PortalLog.w(TAG, "deliverViewImage rejected: invalid session token=" + token);
            return result;
        }
        ParcelFileDescriptor pfd = extras.getParcelable(
                ScreenRecognitionContract.EXTRA_VIEW_IMAGE_PFD, ParcelFileDescriptor.class);
        int index = extras.getInt(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_INDEX, -1);
        String mime = extras.getString(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_MIME, "");
        boolean isAnimated = extras.getBoolean(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_ANIMATED, false);
        int width = extras.getInt(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_WIDTH, 0);
        int height = extras.getInt(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_HEIGHT, 0);
        String source = extras.getString(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_SOURCE, "");
        ParcelFileDescriptor videoPfd = extras.getParcelable(
                ScreenRecognitionContract.EXTRA_VIEW_IMAGE_VIDEO_PFD, ParcelFileDescriptor.class);
        boolean wantLive = extras.getBoolean(ScreenRecognitionContract.EXTRA_VIEW_IMAGE_IS_LIVE, false)
                && videoPfd != null;
        if (pfd == null || index < 0 || index >= 32) {
            PortalLog.w(TAG, "deliverViewImage rejected: bad pfd/index idx=" + index);
            closeQuietly(pfd);
            closeQuietly(videoPfd);
            return result;
        }
        File tempFile = null;
        try {
            pruneOldOriginalDirs(ctx);
            File rootDir = new File(ctx.getCacheDir(), ORIGINALS_DIR_NAME);
            File sessionDir = new File(rootDir, token);
            //noinspection ResultOfMethodCallIgnored
            sessionDir.mkdirs();
            tempFile = new File(sessionDir, "img_" + index + ".part");
            String resolvedMime = (mime == null || mime.isEmpty()) ? "image/png" : mime;
            boolean resolvedAnim = isAnimated;
            long total = 0L;
            byte[] buf = new byte[65536];
            boolean firstChunk = true;
            try (FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
                 FileOutputStream out = new FileOutputStream(tempFile)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (firstChunk) {
                        firstChunk = false;
                        if (isMangledGifHead(buf, n)) {
                            buf[1] = 0x49;
                            buf[3] = (byte) (buf[3] ^ 0x01);
                            buf[5] = 0x61;
                            resolvedMime = "image/gif";
                            resolvedAnim = true;
                        } else {
                            String sniffed = sniffImageMimeFromHead(buf, n);
                            if (sniffed != null) {
                                resolvedMime = sniffed;
                            }
                            if ("image/gif".equals(resolvedMime) || isAnimatedWebpHead(buf, n)
                                    || isAnimatedHeifSequenceHead(buf, n)) {
                                resolvedAnim = true;
                            }
                        }
                    }
                    total += n;
                    if (total > MAX_ORIGINAL_BYTES) {
                        PortalLog.w(TAG, "deliverViewImage exceeded size cap idx=" + index);
                        return result;
                    }
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            if (total <= 32L) {
                PortalLog.w(TAG, "deliverViewImage rejected: total too small=" + total + " idx=" + index);
                return result;
            }
            boolean isLivePhoto = false;
            File outFile = null;
            if (wantLive) {
                // Runs on a Binder thread (never main). If muxing fails or MP4 is invalid,
                // fall through to the unchanged static original path below.
                File liveFile = tryMuxLivePhotoFile(sessionDir, index, tempFile, videoPfd);
                if (liveFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                    tempFile = null;
                    outFile = liveFile;
                    resolvedMime = "image/jpeg";
                    resolvedAnim = false;
                    isLivePhoto = true;
                } else {
                    PortalLog.w(TAG, "deliverViewImage live mux unavailable, fallback static idx=" + index);
                }
            }
            if (!isLivePhoto) {
                String ext = extensionForMime(resolvedMime);
                outFile = new File(sessionDir, "img_" + index + ext);
                if (!tempFile.renameTo(outFile)) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                    if (!tempFile.renameTo(outFile)) {
                        return result;
                    }
                }
                tempFile = null;
            }
            if (width <= 0 || height <= 0) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(outFile.getAbsolutePath(), opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    width = opts.outWidth;
                    height = opts.outHeight;
                }
            }
            final long outBytes = outFile.length();
            ScreenCaptureSessionStore.putOriginalImage(
                    token,
                    new ScreenCaptureSessionStore.OriginalImage(
                            index, outFile, resolvedMime, resolvedAnim, width, height, source, isLivePhoto));
            PortalLog.i(TAG, "deliverViewImage ok token=" + token + " idx=" + index
                    + " mime=" + resolvedMime + " anim=" + resolvedAnim + " live=" + isLivePhoto
                    + " " + width + "x" + height + " bytes=" + outBytes + " src=" + source);
            result.putBoolean(ScreenRecognitionContract.RESULT_ACCEPTED, true);
            return result;
        } catch (Throwable t) {
            PortalLog.w(TAG, "deliverViewImage failed idx=" + index, t);
            return result;
        } finally {
            closeQuietly(pfd);
            closeQuietly(videoPfd);
            if (tempFile != null && tempFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }

    /** Builds {@code MVIMG_<index>.jpg} (cover JPEG + XMP + MP4 tail), or returns null. */
    private static File tryMuxLivePhotoFile(File sessionDir, int index, File coverPartFile,
                                            ParcelFileDescriptor videoPfd) {
        if (videoPfd == null || coverPartFile == null || !coverPartFile.isFile()) return null;
        byte[] mp4Bytes = null;
        try {
            FileInputStream vin = new FileInputStream(videoPfd.getFileDescriptor());
            java.io.ByteArrayOutputStream vout = new java.io.ByteArrayOutputStream(512 * 1024);
            byte[] vbuf = new byte[65536];
            long vtotal = 0L;
            int vn;
            while ((vn = vin.read(vbuf)) > 0) {
                vtotal += vn;
                if (vtotal > MAX_VIDEO_BYTES) return null;
                vout.write(vbuf, 0, vn);
            }
            mp4Bytes = vout.toByteArray();
        } catch (Throwable t) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile mp4 read failed idx=" + index, t);
            return null;
        }
        if (mp4Bytes == null || mp4Bytes.length < 16 * 1024
                || !MotionPhotoMuxer.isCompleteMp4(mp4Bytes, mp4Bytes.length)) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile invalid mp4 idx=" + index
                    + " len=" + (mp4Bytes != null ? mp4Bytes.length : -1));
            return null;
        }

        byte[] coverBytes = null;
        try {
            long clen = coverPartFile.length();
            if (clen <= 32L || clen > MAX_ORIGINAL_BYTES) return null;
            coverBytes = new byte[(int) clen];
            FileInputStream cin = new FileInputStream(coverPartFile);
            int off = 0;
            int n;
            while (off < coverBytes.length && (n = cin.read(coverBytes, off, coverBytes.length - off)) > 0) {
                off += n;
            }
            cin.close();
            if (off != coverBytes.length) return null;
        } catch (Throwable t) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile cover read failed idx=" + index, t);
            return null;
        }

        byte[] coverJpeg = MotionPhotoMuxer.coverToJpegBytes(coverBytes);
        if (coverJpeg == null || coverJpeg.length < 32) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile cover->jpeg failed idx=" + index);
            return null;
        }
        byte[] muxed;
        try {
            muxed = MotionPhotoMuxer.mux(coverJpeg, mp4Bytes, 0L);
        } catch (Throwable t) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile mux failed idx=" + index, t);
            return null;
        }
        File outFile = new File(sessionDir, "MVIMG_" + index + ".jpg");
        File livePart = new File(sessionDir, "MVIMG_" + index + ".jpg.part");
        //noinspection ResultOfMethodCallIgnored
        livePart.delete();
        try (FileOutputStream out = new FileOutputStream(livePart)) {
            out.write(muxed);
            out.flush();
        } catch (Throwable t) {
            PortalLog.w(TAG, "tryMuxLivePhotoFile write failed idx=" + index, t);
            //noinspection ResultOfMethodCallIgnored
            livePart.delete();
            return null;
        }
        if (!livePart.renameTo(outFile)) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            if (!livePart.renameTo(outFile)) {
                //noinspection ResultOfMethodCallIgnored
                livePart.delete();
                return null;
            }
        }
        return outFile;
    }


    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void pruneOldOriginalDirs(Context ctx) {
        try {
            File rootDir = new File(ctx.getCacheDir(), ORIGINALS_DIR_NAME);
            if (!rootDir.isDirectory()) return;
            File[] children = rootDir.listFiles();
            if (children == null) return;
            long cutoff = System.currentTimeMillis() - ORIGINAL_RETENTION_MS;
            for (File child : children) {
                if (child.lastModified() < cutoff) {
                    deleteRecursive(child);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static boolean isMangledGifHead(byte[] head, int len) {
        return len >= 6
                && head[0] == 0x47
                && head[1] == 0x48
                && head[2] == 0x46
                && (head[3] == 0x38 || head[3] == 0x39)
                && head[5] == 0x60;
    }

    private static boolean isAnimatedWebpHead(byte[] head, int len) {
        if (len >= 21
                && head[0] == 0x52 && head[1] == 0x49 && head[2] == 0x46 && head[3] == 0x46
                && head[8] == 0x57 && head[9] == 0x45 && head[10] == 0x42 && head[11] == 0x50
                && head[12] == 0x56 && head[13] == 0x50 && head[14] == 0x38 && head[15] == 0x58
                && (head[20] & 0x02) != 0) {
            return true;
        }
        int limit = Math.min(len - 4, 64);
        for (int i = 12; i <= limit; i++) {
            if (head[i] == 'A' && head[i + 1] == 'N' && head[i + 2] == 'I' && head[i + 3] == 'M') {
                return true;
            }
        }
        return false;
    }

    private static boolean isAnimatedHeifSequenceHead(byte[] head, int len) {
        if (len < 12 || head[4] != 'f' || head[5] != 't' || head[6] != 'y' || head[7] != 'p') {
            return false;
        }
        return head[8] == 'm' && head[9] == 's' && head[10] == 'f' && head[11] == '1';
    }

    private static String sniffImageMimeFromHead(byte[] head, int len) {
        if (len >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F') {
            return "image/gif";
        }
        if (len >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return "image/webp";
        }
        if (len >= 8 && (head[0] & 0xFF) == 0x89 && head[1] == 0x50 && head[2] == 0x4E && head[3] == 0x47) {
            return "image/png";
        }
        if (len >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (len >= 12 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
            String brand = new String(head, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if ("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                    || "mif1".equals(brand) || "msf1".equals(brand)) {
                return "image/heif";
            }
        }
        return null;
    }

    private static String extensionForMime(String mime) {
        if ("image/gif".equalsIgnoreCase(mime)) return ".gif";
        if ("image/webp".equalsIgnoreCase(mime)) return ".webp";
        if ("image/jpeg".equalsIgnoreCase(mime) || "image/jpg".equalsIgnoreCase(mime)) return ".jpg";
        if ("image/heif".equalsIgnoreCase(mime) || "image/heic".equalsIgnoreCase(mime)) return ".heif";
        return ".png";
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
        byte[] wpBytes = extras.getByteArray(ScreenRecognitionContract.EXTRA_BLUR_WALLPAPER_BYTES);
        if (wpBytes != null && wpBytes.length > 0) {
            try {
                Bitmap wpBmp = BitmapFactory.decodeByteArray(wpBytes, 0, wpBytes.length);
                if (wpBmp != null && !wpBmp.isRecycled()) {
                    ScreenCaptureSessionStore.setBlurredWallpaper(wpBmp);
                }
            } catch (Throwable ignored) {
            }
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

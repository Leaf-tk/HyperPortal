// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.ResultPoint;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Fast, offline QR code decoder using ZXing.
 * Optimizes performance by downsampling images before decoding.
 */
public final class QrCodeScanner {

    private static final String TAG = "HyperPortal/QrScanner";
    private static final int MAX_DECODE_DIMENSION = 500;
    private static final int MAX_FULLSCREEN_DIMENSION = 1000;

    private QrCodeScanner() {
    }

    /** QR decode hit mapped back into the caller bitmap's coordinate space. */
    public static final class QrHit {
        public final String text;
        public final RectF bounds;
        public final float[] points;

        public QrHit(String text, RectF bounds, float[] points) {
            this.text = text;
            this.bounds = bounds;
            this.points = points;
        }
    }

    @Nullable
    public static String scan(@Nullable Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return null;
        }
        long startTime = System.currentTimeMillis();
        try {
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            if (width <= 0 || height <= 0) {
                return null;
            }

            Bitmap target = bitmap;
            boolean needRecycle = false;
            if (width > MAX_DECODE_DIMENSION || height > MAX_DECODE_DIMENSION) {
                float scale = Math.min(
                        (float) MAX_DECODE_DIMENSION / width,
                        (float) MAX_DECODE_DIMENSION / height);
                int dstW = Math.max(1, Math.round(width * scale));
                int dstH = Math.max(1, Math.round(height * scale));
                target = Bitmap.createScaledBitmap(bitmap, dstW, dstH, false);
                needRecycle = (target != bitmap);
            }

            int w = target.getWidth();
            int h = target.getHeight();
            int[] pixels = new int[w * h];
            target.getPixels(pixels, 0, w, 0, 0, w, h);
            if (needRecycle) {
                target.recycle();
            }

            RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));

            Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
            hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
            hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

            Result result = new MultiFormatReader().decode(binaryBitmap, hints);
            long elapsed = System.currentTimeMillis() - startTime;
            if (result != null && result.getText() != null && !result.getText().isEmpty()) {
                PortalLog.i(TAG, "QR code recognized in " + elapsed + "ms: " + result.getText());
                return result.getText();
            }
        } catch (Throwable ignored) {
            // No barcode found or decoding failed
        }
        return null;
    }

    /**
     * Scans a full-screen screenshot for one or more QR codes and returns hits
     * with bounding boxes and corner points mapped back to {@code bitmap} pixels.
     */
    public static List<QrHit> scanWithBounds(@Nullable Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return Collections.emptyList();
        }
        long startTime = System.currentTimeMillis();
        try {
            int origW = bitmap.getWidth();
            int origH = bitmap.getHeight();
            if (origW <= 0 || origH <= 0) {
                return Collections.emptyList();
            }

            Bitmap target = bitmap;
            boolean needRecycle = false;
            if (origW > MAX_FULLSCREEN_DIMENSION || origH > MAX_FULLSCREEN_DIMENSION) {
                float scale = Math.min(
                        (float) MAX_FULLSCREEN_DIMENSION / origW,
                        (float) MAX_FULLSCREEN_DIMENSION / origH);
                int dstW = Math.max(1, Math.round(origW * scale));
                int dstH = Math.max(1, Math.round(origH * scale));
                target = Bitmap.createScaledBitmap(bitmap, dstW, dstH, true);
                needRecycle = (target != bitmap);
            }

            int w = target.getWidth();
            int h = target.getHeight();
            float invX = (float) origW / w;
            float invY = (float) origH / h;
            int[] pixels = new int[w * h];
            target.getPixels(pixels, 0, w, 0, 0, w, h);
            if (needRecycle) {
                target.recycle();
            }

            RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));

            Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
            hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
            hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

            Result[] results = null;
            try {
                results = new QRCodeMultiReader().decodeMultiple(binaryBitmap, hints);
            } catch (Throwable ignored) {
            }
            if (results == null || results.length == 0) {
                try {
                    Result single = new MultiFormatReader().decode(binaryBitmap, hints);
                    if (single != null) {
                        results = new Result[]{single};
                    }
                } catch (Throwable ignored) {
                }
            }
            if (results == null || results.length == 0) {
                return Collections.emptyList();
            }

            List<QrHit> hits = new ArrayList<>();
            Set<String> seenKeys = new HashSet<>();
            for (Result r : results) {
                if (r == null || r.getText() == null || r.getText().isEmpty()) {
                    continue;
                }
                ResultPoint[] pts = r.getResultPoints();
                float[] mappedPts;
                RectF bounds;
                if (pts != null && pts.length > 0) {
                    mappedPts = new float[pts.length * 2];
                    float minX = Float.MAX_VALUE;
                    float minY = Float.MAX_VALUE;
                    float maxX = -Float.MAX_VALUE;
                    float maxY = -Float.MAX_VALUE;
                    int validCount = 0;
                    for (int i = 0; i < pts.length; i++) {
                        ResultPoint p = pts[i];
                        if (p == null) continue;
                        float mx = p.getX() * invX;
                        float my = p.getY() * invY;
                        mappedPts[validCount * 2] = mx;
                        mappedPts[validCount * 2 + 1] = my;
                        validCount++;
                        if (mx < minX) minX = mx;
                        if (my < minY) minY = my;
                        if (mx > maxX) maxX = mx;
                        if (my > maxY) maxY = my;
                    }
                    if (validCount == 0) {
                        continue;
                    }
                    if (validCount * 2 != mappedPts.length) {
                        float[] trimmed = new float[validCount * 2];
                        System.arraycopy(mappedPts, 0, trimmed, 0, validCount * 2);
                        mappedPts = trimmed;
                    }
                    float span = Math.max(maxX - minX, maxY - minY);
                    float pad = Math.max(12f, span * 0.14f);
                    bounds = new RectF(
                            Math.max(0f, minX - pad),
                            Math.max(0f, minY - pad),
                            Math.min(origW, maxX + pad),
                            Math.min(origH, maxY + pad));
                } else {
                    mappedPts = new float[0];
                    bounds = new RectF(origW * 0.25f, origH * 0.25f, origW * 0.75f, origH * 0.75f);
                }
                String dedupKey = r.getText() + "@" + Math.round(bounds.centerX() / 24f)
                        + "," + Math.round(bounds.centerY() / 24f);
                if (seenKeys.add(dedupKey)) {
                    hits.add(new QrHit(r.getText(), bounds, mappedPts));
                }
            }
            long elapsed = System.currentTimeMillis() - startTime;
            PortalLog.i(TAG, "QR multi-scan found " + hits.size() + " hit(s) in " + elapsed + "ms");
            return hits;
        } catch (Throwable t) {
            PortalLog.w(TAG, "scanWithBounds failed", t);
            return Collections.emptyList();
        }
    }

    @Nullable
    public static String scan(Context context, @Nullable Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        try {
            // First decode bounds only
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, opts);
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                return null;
            }

            // Calculate sample size for ~500px max dimension
            int sampleSize = 1;
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            while (maxDim / (sampleSize * 2) >= MAX_DECODE_DIMENSION) {
                sampleSize *= 2;
            }

            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sampleSize;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                bmp = BitmapFactory.decodeStream(is, null, opts);
            }
            if (bmp == null) {
                return null;
            }
            String result = scan(bmp);
            bmp.recycle();
            return result;
        } catch (Throwable t) {
            PortalLog.w(TAG, "scan uri failed: " + uri, t);
            return null;
        }
    }
}

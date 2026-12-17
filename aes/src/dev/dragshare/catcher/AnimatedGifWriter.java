package dev.dragshare.catcher;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;

/**
 * Pure-Java animated GIF89a writer used by the HEIF-sequence fallback.
 *
 * <p>Colour quantisation follows HyperHalo's Gif89Encoder: an RGB555 histogram over all
 * frames, an exact palette when there are at most 255 opaque colours, otherwise a
 * weighted median-cut palette. The old fixed 6x6x6 (216-colour) cube caused visible
 * banding on Douyin stickers; this adaptive palette is the quality fix.</p>
 *
 * <p>No android.* dependency: the colour quantiser and the LZW writer can be tested on
 * the host (see tests/test_gif_writer.py and tests/java/.../GifWriterQualityTest.java).</p>
 */
public final class AnimatedGifWriter {

    private static final int TRANSPARENT_INDEX = 255;
    private static final int MAX_OPAQUE_COLORS = 255;
    private static final int PALETTE_ENTRIES = 256;
    private static final int RGB555_TABLE_SIZE = 32768;

    private AnimatedGifWriter() {
    }

    public static byte[] encode(int[][] frames, int width, int height, int delayCs) {
        if (frames == null || frames.length == 0 || width <= 0 || height <= 0) return null;
        if (width > 65535 || height > 65535) return null;
        int delay = Math.max(2, Math.min(65535, delayCs));

        int[] histogram = new int[RGB555_TABLE_SIZE];
        boolean hasTransparency = false;
        for (int[] frame : frames) {
            if (frame == null || frame.length != width * height) return null;
            for (int p : frame) {
                if (((p >>> 24) & 0xFF) < 128) hasTransparency = true;
                else histogram[toRgb555(p)]++;
            }
        }
        Palette palette = buildPalette(histogram);

        ByteArrayOutputStream out = new ByteArrayOutputStream(65536 + frames.length * width * height / 2);
        writeAscii(out, "GIF89a");
        writeLe16(out, width);
        writeLe16(out, height);
        out.write(0xF7); // global color table, 8-bit, 256 entries
        out.write(hasTransparency ? TRANSPARENT_INDEX : 0);
        out.write(0);
        out.write(palette.rgbBytes, 0, palette.rgbBytes.length);
        // NETSCAPE2.0 looping extension: loop forever.
        out.write(0x21); out.write(0xFF); out.write(0x0B);
        writeAscii(out, "NETSCAPE2.0");
        out.write(0x03); out.write(0x01); out.write(0); out.write(0); out.write(0);

        for (int[] frame : frames) {
            byte[] indices = mapFramePixels(frame, palette);
            out.write(0x21); out.write(0xF9); out.write(0x04);
            out.write(hasTransparency ? 0x09 : 0x04); // disposal + transparent flag
            writeLe16(out, delay);
            out.write(hasTransparency ? TRANSPARENT_INDEX : 0);
            out.write(0);
            out.write(0x2C);
            writeLe16(out, 0); writeLe16(out, 0);
            writeLe16(out, width); writeLe16(out, height);
            out.write(0);
            writeLzw(out, indices);
        }
        out.write(0x3B);
        return out.toByteArray();
    }

    private static final class Palette {
        final byte[] rgbBytes = new byte[PALETTE_ENTRIES * 3];
        final int[] r = new int[PALETTE_ENTRIES];
        final int[] g = new int[PALETTE_ENTRIES];
        final int[] b = new int[PALETTE_ENTRIES];
        final int[] rgb555Cache = new int[RGB555_TABLE_SIZE];
        int activeCount;
    }

    private static Palette buildPalette(int[] histogram) {
        Palette p = new Palette();
        java.util.Arrays.fill(p.rgb555Cache, -1);
        int uniqueCount = 0;
        for (int i = 0; i < RGB555_TABLE_SIZE; i++) if (histogram[i] > 0) uniqueCount++;
        if (uniqueCount == 0) {
            p.activeCount = 0;
        } else if (uniqueCount <= MAX_OPAQUE_COLORS) {
            int idx = 0;
            for (int key = 0; key < RGB555_TABLE_SIZE; key++) {
                if (histogram[key] > 0) {
                    p.r[idx] = expand5To8((key >>> 10) & 0x1F);
                    p.g[idx] = expand5To8((key >>> 5) & 0x1F);
                    p.b[idx] = expand5To8(key & 0x1F);
                    p.rgb555Cache[key] = idx;
                    idx++;
                }
            }
            p.activeCount = idx;
        } else {
            int[] colors = new int[uniqueCount];
            int pos = 0;
            for (int key = 0; key < RGB555_TABLE_SIZE; key++) if (histogram[key] > 0) colors[pos++] = key;
            p.activeCount = medianCut(colors, histogram, p.r, p.g, p.b);
        }
        fillFallbackSlots(p, p.activeCount);
        p.r[TRANSPARENT_INDEX] = 0;
        p.g[TRANSPARENT_INDEX] = 0;
        p.b[TRANSPARENT_INDEX] = 0;
        for (int i = 0; i < PALETTE_ENTRIES; i++) {
            p.rgbBytes[i * 3] = (byte) p.r[i];
            p.rgbBytes[i * 3 + 1] = (byte) p.g[i];
            p.rgbBytes[i * 3 + 2] = (byte) p.b[i];
        }
        return p;
    }

    /** Adaptive median-cut over the RGB555 histogram (HyperHalo Gif89Encoder semantics). */
    private static int medianCut(int[] colors, int[] histogram, int[] palR, int[] palG, int[] palB) {
        int n = colors.length;
        int[] boxStart = new int[MAX_OPAQUE_COLORS];
        int[] boxEnd = new int[MAX_OPAQUE_COLORS];
        int[] boxAxis = new int[MAX_OPAQUE_COLORS];
        int[] boxMinV = new int[MAX_OPAQUE_COLORS];
        int[] boxMaxV = new int[MAX_OPAQUE_COLORS];
        long[] boxPixels = new long[MAX_OPAQUE_COLORS];
        long[] boxScore = new long[MAX_OPAQUE_COLORS];
        computeBox(0, 0, n, colors, histogram, boxStart, boxEnd, boxAxis, boxMinV, boxMaxV, boxPixels, boxScore);
        int boxCount = 1;
        int[] binColorCounts = new int[32];
        long[] binPixelCounts = new long[32];
        int[] binOffsets = new int[32];
        int[] scratch = new int[n];
        while (boxCount < MAX_OPAQUE_COLORS) {
            int bestBox = -1;
            long bestScore = 0;
            for (int i = 0; i < boxCount; i++) if (boxScore[i] > bestScore) { bestScore = boxScore[i]; bestBox = i; }
            if (bestBox < 0) break;
            int start = boxStart[bestBox], end = boxEnd[bestBox];
            int shift = boxAxis[bestBox] == 0 ? 10 : (boxAxis[bestBox] == 1 ? 5 : 0);
            int minV = boxMinV[bestBox], maxV = boxMaxV[bestBox];
            java.util.Arrays.fill(binColorCounts, 0);
            java.util.Arrays.fill(binPixelCounts, 0L);
            for (int i = start; i < end; i++) {
                int v = (colors[i] >>> shift) & 0x1F;
                binColorCounts[v]++; binPixelCounts[v] += histogram[colors[i]];
            }
            int acc = 0;
            for (int v = minV; v <= maxV; v++) { binOffsets[v] = acc; acc += binColorCounts[v]; }
            for (int i = start; i < end; i++) {
                int c = colors[i]; int v = (c >>> shift) & 0x1F;
                scratch[binOffsets[v]++] = c;
            }
            System.arraycopy(scratch, 0, colors, start, end - start);
            long halfPixels = boxPixels[bestBox] >>> 1;
            long accPixels = 0; int accColors = 0; int v = minV;
            while (v < maxV) {
                accPixels += binPixelCounts[v]; accColors += binColorCounts[v];
                if (accPixels >= halfPixels) break;
                v++;
            }
            int mid = Math.max(start + 1, Math.min(end - 1, start + accColors));
            computeBox(bestBox, start, mid, colors, histogram, boxStart, boxEnd, boxAxis, boxMinV, boxMaxV, boxPixels, boxScore);
            computeBox(boxCount, mid, end, colors, histogram, boxStart, boxEnd, boxAxis, boxMinV, boxMaxV, boxPixels, boxScore);
            boxCount++;
        }
        for (int b = 0; b < boxCount; b++) {
            long sumR = 0, sumG = 0, sumB = 0, sumW = 0;
            for (int i = boxStart[b]; i < boxEnd[b]; i++) {
                int c = colors[i]; long w = histogram[c];
                sumR += (long) expand5To8((c >>> 10) & 0x1F) * w;
                sumG += (long) expand5To8((c >>> 5) & 0x1F) * w;
                sumB += (long) expand5To8(c & 0x1F) * w;
                sumW += w;
            }
            if (sumW > 0) {
                long half = sumW >>> 1;
                palR[b] = (int) Math.max(0, Math.min(255, (sumR + half) / sumW));
                palG[b] = (int) Math.max(0, Math.min(255, (sumG + half) / sumW));
                palB[b] = (int) Math.max(0, Math.min(255, (sumB + half) / sumW));
            }
        }
        return boxCount;
    }

    private static void computeBox(int b, int start, int end, int[] colors, int[] histogram,
            int[] boxStart, int[] boxEnd, int[] boxAxis, int[] boxMinV, int[] boxMaxV,
            long[] boxPixels, long[] boxScore) {
        boxStart[b] = start; boxEnd[b] = end;
        int minR = 31, maxR = 0, minG = 31, maxG = 0, minB = 31, maxB = 0;
        long total = 0;
        for (int i = start; i < end; i++) {
            int c = colors[i]; int r = (c >>> 10) & 0x1F, g = (c >>> 5) & 0x1F, bl = c & 0x1F;
            if (r < minR) minR = r; if (r > maxR) maxR = r;
            if (g < minG) minG = g; if (g > maxG) maxG = g;
            if (bl < minB) minB = bl; if (bl > maxB) maxB = bl;
            total += histogram[c];
        }
        boxPixels[b] = total;
        int rangeR = maxR - minR, rangeG = maxG - minG, rangeB = maxB - minB;
        int axis, maxRange;
        if (rangeG >= rangeR && rangeG >= rangeB) { axis = 1; maxRange = rangeG; boxMinV[b] = minG; boxMaxV[b] = maxG; }
        else if (rangeR >= rangeB) { axis = 0; maxRange = rangeR; boxMinV[b] = minR; boxMaxV[b] = maxR; }
        else { axis = 2; maxRange = rangeB; boxMinV[b] = minB; boxMaxV[b] = maxB; }
        boxAxis[b] = axis;
        boxScore[b] = (end - start <= 1 || maxRange == 0) ? 0L : total * (long) maxRange;
    }

    private static void fillFallbackSlots(Palette p, int startIndex) {
        int idx = startIndex;
        if (idx >= MAX_OPAQUE_COLORS) return;
        for (int r = 0; r < 6 && idx < MAX_OPAQUE_COLORS; r++)
            for (int g = 0; g < 6 && idx < MAX_OPAQUE_COLORS; g++)
                for (int b = 0; b < 6 && idx < MAX_OPAQUE_COLORS; b++) {
                    p.r[idx] = r * 51; p.g[idx] = g * 51; p.b[idx] = b * 51; idx++;
                }
        int remaining = MAX_OPAQUE_COLORS - idx;
        if (remaining > 0) for (int step = 0; step < remaining; step++) {
            int v = (step * 255) / Math.max(1, remaining - 1);
            p.r[idx] = v; p.g[idx] = v; p.b[idx] = v; idx++;
        }
    }

    private static byte[] mapFramePixels(int[] argbPixels, Palette palette) {
        byte[] out = new byte[argbPixels.length];
        int limit = palette.activeCount > 0 ? palette.activeCount : MAX_OPAQUE_COLORS;
        for (int i = 0; i < argbPixels.length; i++) {
            int p = argbPixels[i];
            if (((p >>> 24) & 0xFF) < 128) { out[i] = (byte) TRANSPARENT_INDEX; continue; }
            int key = toRgb555(p);
            int idx = palette.rgb555Cache[key];
            if (idx < 0) {
                int r = expand5To8((key >>> 10) & 0x1F), g = expand5To8((key >>> 5) & 0x1F), b = expand5To8(key & 0x1F);
                idx = findNearestColor(r, g, b, palette, limit);
                palette.rgb555Cache[key] = idx;
            }
            out[i] = (byte) idx;
        }
        return out;
    }

    private static int findNearestColor(int r, int g, int b, Palette palette, int limit) {
        int bestIdx = 0, bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < limit; i++) {
            int dr = r - palette.r[i], dg = g - palette.g[i], db = b - palette.b[i];
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) { bestDist = dist; bestIdx = i; if (dist == 0) break; }
        }
        return bestIdx;
    }

    private static int toRgb555(int argb) {
        return ((argb >>> 9) & 0x7C00) | ((argb >>> 6) & 0x03E0) | ((argb >>> 3) & 0x001F);
    }

    private static int expand5To8(int v5) {
        return (v5 << 3) | (v5 >>> 2);
    }

    private static void writeLzw(ByteArrayOutputStream out, byte[] indices) {
        out.write(8); // LZW minimum code size for a 256-color table
        ByteArrayOutputStream bits = new ByteArrayOutputStream(indices.length / 2 + 64);
        BitWriter bw = new BitWriter(bits);
        int clear = 256, eoi = 257, next = 258, codeSize = 9;
        bw.write(clear, codeSize);
        HashMap<Integer, Integer> dict = new HashMap<>(1024);
        int prefix = indices[0] & 0xFF;
        for (int i = 1; i < indices.length; i++) {
            int ch = indices[i] & 0xFF;
            int key = (prefix << 8) | ch;
            Integer hit = dict.get(key);
            if (hit != null) prefix = hit;
            else {
                bw.write(prefix, codeSize);
                if (next < 4096) {
                    dict.put(key, next);
                    // Reference GIF encoder width timing: grow after the entry that fills it.
                    if (next > (1 << codeSize) - 1 && codeSize < 12) codeSize++;
                    next++;
                } else {
                    bw.write(clear, codeSize);
                    dict.clear(); next = 258; codeSize = 9;
                }
                prefix = ch;
            }
        }
        bw.write(prefix, codeSize);
        bw.write(eoi, codeSize);
        bw.finish();
        byte[] data = bits.toByteArray();
        for (int off = 0; off < data.length; off += 255) {
            int n = Math.min(255, data.length - off);
            out.write(n); out.write(data, off, n);
        }
        out.write(0);
    }

    private static final class BitWriter {
        final ByteArrayOutputStream out;
        int buf, bits;
        BitWriter(ByteArrayOutputStream out) { this.out = out; }
        void write(int code, int size) {
            buf |= code << bits; bits += size;
            while (bits >= 8) { out.write(buf & 0xFF); buf >>>= 8; bits -= 8; }
        }
        void finish() { if (bits > 0) { out.write(buf & 0xFF); buf = 0; bits = 0; } }
    }

    private static void writeLe16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >>> 8) & 0xFF);
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }
}

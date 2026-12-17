package dev.dragshare.catcher;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;

/**
 * Minimal pure-Java animated GIF writer for the HEIF-image-sequence fallback.
 *
 * <p>ColorOS/小米相册 both display GIF, but the Xiaomi Gallery does not animate HEIF
 * image-sequence files (even though Android's ImageDecoder reports animated=true for
 * them). Douyin's sticker_heif URLs are HEVC image sequences; this class turns the
 * decoded frames into a normal GIF89a with a fixed 6x6x6 palette and one transparent
 * index. It is deliberately dependency-free (no android.*), so the LZW writer can be
 * unit-tested on the host.</p>
 */
public final class AnimatedGifWriter {

    private AnimatedGifWriter() {
    }

    public static byte[] encode(int[][] frames, int width, int height, int delayCs) {
        if (frames == null || frames.length == 0 || width <= 0 || height <= 0) return null;
        if (width > 65535 || height > 65535) return null;
        int delay = Math.max(2, Math.min(65535, delayCs));
        ByteArrayOutputStream out = new ByteArrayOutputStream(65536 + frames.length * width * height / 2);
        writeAscii(out, "GIF89a");
        writeLe16(out, width);
        writeLe16(out, height);
        out.write(0xF7); // global color table, 8-bit, 256 entries
        out.write(0);    // background color index
        out.write(0);    // aspect ratio
        byte[] palette = buildPalette();
        out.write(palette, 0, palette.length);
        // NETSCAPE2.0 looping extension: loop forever.
        out.write(0x21); out.write(0xFF); out.write(0x0B);
        writeAscii(out, "NETSCAPE2.0");
        out.write(0x03); out.write(0x01); out.write(0); out.write(0); out.write(0);
        for (int[] frame : frames) {
            if (frame == null || frame.length != width * height) return null;
            // Graphic Control Extension: disposal 2 (restore background), transparent 255.
            out.write(0x21); out.write(0xF9); out.write(0x04);
            out.write(0x09); // disposal=2 (bits 2-4), transparent flag=1
            writeLe16(out, delay);
            out.write(0xFF); // transparent color index
            out.write(0);
            // Image descriptor: full screen, no local color table, not interlaced.
            out.write(0x2C);
            writeLe16(out, 0); writeLe16(out, 0);
            writeLe16(out, width); writeLe16(out, height);
            out.write(0);
            byte[] indices = new byte[width * height];
            for (int i = 0; i < indices.length; i++) indices[i] = (byte) paletteIndex(frame[i]);
            writeLzw(out, indices);
        }
        out.write(0x3B);
        return out.toByteArray();
    }

    private static byte[] buildPalette() {
        byte[] p = new byte[256 * 3];
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    int i = (r * 36 + g * 6 + b) * 3;
                    p[i] = (byte) (r * 51);
                    p[i + 1] = (byte) (g * 51);
                    p[i + 2] = (byte) (b * 51);
                }
            }
        }
        return p;
    }

    private static int paletteIndex(int argb) {
        if (((argb >>> 24) & 0xFF) < 128) return 255;
        int r = ((argb >>> 16) & 0xFF) * 5 + 127; r /= 255;
        int g = ((argb >>> 8) & 0xFF) * 5 + 127; g /= 255;
        int b = (argb & 0xFF) * 5 + 127; b /= 255;
        return r * 36 + g * 6 + b;
    }

    private static void writeLzw(ByteArrayOutputStream out, byte[] indices) {
        out.write(8); // LZW minimum code size for a 256-color table
        ByteArrayOutputStream bits = new ByteArrayOutputStream(indices.length / 2 + 64);
        BitWriter bw = new BitWriter(bits);
        int clear = 256;
        int eoi = 257;
        int next = 258;
        int codeSize = 9;
        bw.write(clear, codeSize);
        HashMap<Integer, Integer> dict = new HashMap<>(1024);
        int prefix = indices[0] & 0xFF;
        for (int i = 1; i < indices.length; i++) {
            int ch = indices[i] & 0xFF;
            int key = (prefix << 8) | ch;
            Integer hit = dict.get(key);
            if (hit != null) {
                prefix = hit;
            } else {
                bw.write(prefix, codeSize);
                if (next < 4096) {
                    dict.put(key, next);
                    // Match the reference GIF encoder's off-by-one: the width grows
                    // after the entry that fills the current code width has been added.
                    if (next > (1 << codeSize) - 1 && codeSize < 12) codeSize++;
                    next++;
                } else {
                    bw.write(clear, codeSize);
                    dict.clear();
                    next = 258;
                    codeSize = 9;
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
            out.write(n);
            out.write(data, off, n);
        }
        out.write(0);
    }

    private static final class BitWriter {
        final ByteArrayOutputStream out;
        int buf;
        int bits;

        BitWriter(ByteArrayOutputStream out) {
            this.out = out;
        }

        void write(int code, int size) {
            buf |= code << bits;
            bits += size;
            while (bits >= 8) {
                out.write(buf & 0xFF);
                buf >>>= 8;
                bits -= 8;
            }
        }

        void finish() {
            if (bits > 0) {
                out.write(buf & 0xFF);
                buf = 0;
                bits = 0;
            }
        }
    }

    private static void writeLe16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }
}

package dev.dragshare.catcher;

public final class AnimatedGifWriterTest {
    public static void main(String[] args) {
        int w = 4, h = 4;
        int[][] frames = new int[2][w * h];
        for (int i = 0; i < w * h; i++) {
            frames[0][i] = 0xFFFF0000;
            frames[1][i] = 0xFF00FF00;
        }
        byte[] gif = AnimatedGifWriter.encode(frames, w, h, 8);
        if (gif == null || gif.length < 50) throw new AssertionError("no gif");
        if (gif[0] != 'G' || gif[1] != 'I' || gif[2] != 'F' || gif[3] != '8' || gif[4] != '9' || gif[5] != 'a')
            throw new AssertionError("not GIF89a");
        if (gif[gif.length - 1] != 0x3B) throw new AssertionError("no trailer");
        int gce = 0;
        for (int i = 0; i + 2 < gif.length; i++) {
            if ((gif[i] & 0xFF) == 0x21 && (gif[i + 1] & 0xFF) == 0xF9 && gif[i + 2] == 0x04) gce++;
        }
        if (gce != 2) throw new AssertionError("gce=" + gce);
        String s = new String(gif, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (!s.contains("NETSCAPE2.0")) throw new AssertionError("no loop extension");
        System.out.println("AnimatedGifWriterTest PASSED");
    }
}

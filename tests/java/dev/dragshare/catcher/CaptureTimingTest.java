package dev.dragshare.catcher;

public final class CaptureTimingTest {

    public static void main(String[] args) {
        testAnchorDelayTiming();
        testViewDriftCheck();
        testAnchorModeDecisions();
        testParseRuleRowForPackage();
        testImmediateShadowAndDimPolicy();
        testImageMagicSniffing();
        testAnimatedSourceLookup();
        testAnimationUrlScoring();
        testAnimatedHeifSequenceHead();
        testStickerMetadata();
        testEncodedImageSelection();
        System.out.println("CaptureTimingTest PASSED");
    }

    private static void testAnchorDelayTiming() {
        assertEquals(260, CaptureTiming.computeAnchorDelayMs(400, 400), "default 400/400 delay");
        assertEquals(260, CaptureTiming.computeAnchorDelayMs(400, 700), "long user duration caps below app 400ms");
        assertEquals(280, CaptureTiming.computeAnchorDelayMs(500, 600), "500/600 delay");
        assertEquals(163, CaptureTiming.computeAnchorDelayMs(400, 250), "short 250ms user duration");
        assertTrue(CaptureTiming.computeAnchorDelayMs(400, 250) < 250, "must fire before 250ms");
        assertTrue(CaptureTiming.computeAnchorDelayMs(400, 150) < 150, "must fire before 150ms");
        assertEquals(25, CaptureTiming.computeAnchorDelayMs(50, 400), "tiny timeout fallback");
        assertEquals(260, CaptureTiming.computeAnchorDelayMs(0, 0), "non-positive defaults to 400/400");
    }

    private static void testViewDriftCheck() {
        assertTrue(!CaptureTiming.hasViewDrifted(100, 200, 104, 196, 8), "within drift budget");
        assertTrue(CaptureTiming.hasViewDrifted(100, 200, 100, 240, 8), "vertical auto-scroll drift");
        assertTrue(CaptureTiming.hasViewDrifted(100, 200, 120, 200, 8), "horizontal drift");
    }

    private static void testAnchorModeDecisions() {
        assertEquals(
                CaptureTiming.AnchorMode.USE_LIVE,
                CaptureTiming.decideAnchorMode(false, true, true, true, true, true, true),
                "no anchor -> USE_LIVE");
        assertEquals(
                CaptureTiming.AnchorMode.USE_LIVE,
                CaptureTiming.decideAnchorMode(true, false, false, false, true, false, true),
                "no anomaly -> USE_LIVE");
        assertEquals(
                CaptureTiming.AnchorMode.USE_REDIRECTED_ANCHOR,
                CaptureTiming.decideAnchorMode(true, false, true, false, true, false, true),
                "same-window menu overlay with intact view -> redirect");
        assertEquals(
                CaptureTiming.AnchorMode.USE_REDIRECTED_ANCHOR,
                CaptureTiming.decideAnchorMode(true, true, false, false, true, false, true),
                "popup/dialog window opened over intact view -> redirect");
        assertEquals(
                CaptureTiming.AnchorMode.USE_REDIRECTED_ANCHOR,
                CaptureTiming.decideAnchorMode(true, false, false, true, true, false, true),
                "list auto-scrolled but anchored view still usable -> redirect");
        assertEquals(
                CaptureTiming.AnchorMode.USE_SNAPSHOT_VALUE,
                CaptureTiming.decideAnchorMode(true, true, true, false, false, false, true),
                "anchored view detached/covered unconditionally -> snapshot");
        assertEquals(
                CaptureTiming.AnchorMode.USE_SNAPSHOT_VALUE,
                CaptureTiming.decideAnchorMode(true, false, false, false, true, true, true),
                "in-place text mutation / WebView 400ms select -> snapshot");
        assertEquals(
                CaptureTiming.AnchorMode.USE_REDIRECTED_ANCHOR,
                CaptureTiming.decideAnchorMode(true, false, false, false, true, true, false),
                "mutated without usable snapshot -> redirect if view usable");
    }

    private static void testParseRuleRowForPackage() {
        String prefix = "com.tencent.mm|";
        assertNull(CaptureTiming.parseRuleRowForPackage("com.sina.weibo|a|text|b", prefix), "wrong package skipped");
        assertNull(CaptureTiming.parseRuleRowForPackage("com.tencent.mm.plugin|a|text|b", prefix), "prefix boundary enforced");

        String[] shortRow = CaptureTiming.parseRuleRowForPackage("com.tencent.mm|ChattingUI|text|MMNeat7extView", prefix);
        assertTrue(shortRow != null && shortRow.length == 10, "exact 10 columns padded");
        assertEquals("com.tencent.mm", shortRow[0], "col 0 pkg");
        assertEquals("ChattingUI", shortRow[1], "col 1 activity");
        assertEquals("text", shortRow[2], "col 2 type");
        assertEquals("MMNeat7extView", shortRow[3], "col 3 name");
        assertEquals("", shortRow[4], "col 4 padded");
        assertEquals("", shortRow[9], "col 9 padded");

        String[] fullRow = CaptureTiming.parseRuleRowForPackage(
                "com.tencent.mm|ChattingUI|image|ImageView|FrameLayout|||EllipsizeLayout||t", prefix);
        assertTrue(fullRow != null, "full row parsed");
        assertEquals("", fullRow[5], "empty middle col 5");
        assertEquals("EllipsizeLayout", fullRow[7], "col 7 uncle");
        assertEquals("", fullRow[8], "empty col 8");
        assertEquals("t", fullRow[9], "col 9 flags");
    }

    private static void testImmediateShadowAndDimPolicy() {
        assertTrue(!CaptureTiming.shouldStartDragImmediately(false, false),
                "default mode waits for drag circle exit");
        assertTrue(CaptureTiming.shouldStartDragImmediately(false, true),
                "default mode starts when moved outside circle");
        assertTrue(CaptureTiming.shouldStartDragImmediately(true, false),
                "immediate mode starts drag without movement");
        assertTrue(CaptureTiming.shouldStartDragImmediately(true, true),
                "immediate mode also starts when already moved");

        assertTrue(CaptureTiming.shouldDimShadow(false, false, true),
                "default mode dims whenever inside circle");
        assertTrue(!CaptureTiming.shouldDimShadow(false, true, false),
                "default mode vivid outside circle");
        assertTrue(!CaptureTiming.shouldDimShadow(true, false, true),
                "immediate mode starts vivid while still inside initial circle");
        assertTrue(!CaptureTiming.shouldDimShadow(true, true, false),
                "immediate mode vivid outside circle");
        assertTrue(CaptureTiming.shouldDimShadow(true, true, true),
                "immediate mode dims on re-entry after leaving circle");
    }

    private static void testImageMagicSniffing() {
        byte[] weiboHeic = new byte[]{
                0x00, 0x00, 0x00, 0x18,
                'f', 't', 'y', 'p', 'h', 'e', 'i', 'c',
                0x00, 0x00, 0x00, 0x00,
                'm', 'i', 'f', '1', 'h', 'e', 'i', 'c'
        };
        assertEquals("image/heic", CaptureTiming.detectImageMimeFromMagic(weiboHeic, weiboHeic.length),
                "Weibo HEIC header");

        byte[] mifHeic = new byte[]{
                0x00, 0x00, 0x00, 0x18,
                'f', 't', 'y', 'p', 'm', 'i', 'f', '1',
                0x00, 0x00, 0x00, 0x00,
                'm', 'i', 'f', '1', 'h', 'e', 'i', 'c'
        };
        assertEquals("image/heic", CaptureTiming.detectImageMimeFromMagic(mifHeic, mifHeic.length),
                "mif1 + compatible heic");

        byte[] mifAvif = new byte[]{
                0x00, 0x00, 0x00, 0x18,
                'f', 't', 'y', 'p', 'm', 'i', 'f', '1',
                0x00, 0x00, 0x00, 0x00,
                'm', 'i', 'f', '1', 'a', 'v', 'i', 'f'
        };
        assertEquals("image/avif", CaptureTiming.detectImageMimeFromMagic(mifAvif, mifAvif.length),
                "mif1 + compatible avif");

        byte[] plainHeif = new byte[]{
                0x00, 0x00, 0x00, 0x14,
                'f', 't', 'y', 'p', 'm', 'i', 'f', '1',
                0x00, 0x00, 0x00, 0x00,
                'm', 'i', 'f', '1'
        };
        assertEquals("image/heif", CaptureTiming.detectImageMimeFromMagic(plainHeif, plainHeif.length),
                "plain mif1 heif");

        byte[] avif = new byte[]{
                0x00, 0x00, 0x00, 0x10,
                'f', 't', 'y', 'p', 'a', 'v', 'i', 'f',
                0x00, 0x00, 0x00, 0x00
        };
        assertEquals("image/avif", CaptureTiming.detectImageMimeFromMagic(avif, avif.length),
                "avif major brand");

        byte[] mp4 = new byte[]{
                0x00, 0x00, 0x00, 0x14,
                'f', 't', 'y', 'p', 'i', 's', 'o', 'm',
                0x00, 0x00, 0x02, 0x00,
                'i', 's', 'o', 'm'
        };
        assertNull(CaptureTiming.detectImageMimeFromMagic(mp4, mp4.length),
                "non-image mp4 ftyp must stay null");

        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00};
        assertEquals("image/jpeg", CaptureTiming.detectImageMimeFromMagic(jpeg, jpeg.length), "JPEG");

        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00};
        assertEquals("image/png", CaptureTiming.detectImageMimeFromMagic(png, png.length), "PNG");

        byte[] gif87a = new byte[]{'G', 'I', 'F', '8', '7', 'a', 0x01, 0x00};
        byte[] gif89a = new byte[]{'G', 'I', 'F', '8', '9', 'a', 0x01, 0x00};
        byte[] mangledGif = new byte[]{0x47, 0x48, 0x46, 0x39, 0x39, 0x60, 0x01, 0x00};
        assertEquals("image/gif", CaptureTiming.detectImageMimeFromMagic(gif87a, gif87a.length), "GIF87a");
        assertEquals("image/gif", CaptureTiming.detectImageMimeFromMagic(gif89a, gif89a.length), "GIF89a");
        assertEquals("image/gif", CaptureTiming.detectImageMimeFromMagic(mangledGif, mangledGif.length), "QQ mangled GIF");

        byte[] webp = new byte[]{'R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P'};
        assertEquals("image/webp", CaptureTiming.detectImageMimeFromMagic(webp, webp.length), "WebP");

        byte[] bmp = new byte[]{'B', 'M', 0x36, 0x00, 0x00, 0x00, 0, 0, 0, 0, 0x36, 0, 0, 0};
        byte[] bmText = new byte[]{'B', 'M', 'W', ' ', 'c', 'a', 'r', 's', ' ', 'l', 'o', 'g', '!', '\n'};
        assertEquals("image/bmp", CaptureTiming.detectImageMimeFromMagic(bmp, bmp.length), "BMP");
        assertNull(CaptureTiming.detectImageMimeFromMagic(bmText, bmText.length), "plain text BM... rejected");

        assertNull(CaptureTiming.detectImageMimeFromMagic(null, 0), "null buffer");
        assertNull(CaptureTiming.detectImageMimeFromMagic(new byte[]{0x01, 0x02}, 2), "short buffer");

        assertTrue(CaptureTiming.shouldAppendSniffedSuffix("abc123", null, "image/heic"),
                "extensionless name gets suffix");
        assertTrue(CaptureTiming.shouldAppendSniffedSuffix("abc.0", null, "image/jpeg"),
                "unknown-extension name gets image suffix");
        assertTrue(CaptureTiming.shouldAppendSniffedSuffix("abc.tmp", "application/octet-stream", "image/png"),
                "octet-stream extension gets image suffix");
        assertTrue(!CaptureTiming.shouldAppendSniffedSuffix("abc.jpg", "image/jpeg", "image/jpeg"),
                "real image extension kept");
        assertTrue(!CaptureTiming.shouldAppendSniffedSuffix("doc.pdf", "application/pdf", "application/pdf"),
                "non-image extension kept");
    }

    private static void testAnimatedSourceLookup() {
        assertTrue(CaptureTiming.shouldProbeEncodedSource(true, false, false, false),
                "static thumbnail descriptor still needs an animated original lookup");
        assertTrue(!CaptureTiming.shouldProbeEncodedSource(true, false, false, true),
                "verified animated descriptor is already the original");
        assertTrue(!CaptureTiming.shouldProbeEncodedSource(true, true, false, false),
                "do not collect a second hint for the same extraction");
        assertTrue(!CaptureTiming.shouldProbeEncodedSource(true, false, true, false),
                "explicit animated source path needs no second lookup");
        assertTrue(!CaptureTiming.shouldProbeEncodedSource(false, false, false, false),
                "text and unrelated views must not trigger source probing");
        String md5 = "0123456789abcdef0123456789abcdef";
        assertEquals(md5, CaptureTiming.imageSourceHash(md5.toUpperCase()),
                "getter-returned uppercase MD5 is normalized");
        assertEquals(md5, CaptureTiming.imageSourceHash("file:/emoji/" + md5 + ".gif"),
                "hash-named GIF path provides a lookup key");
        assertEquals(md5, CaptureTiming.imageSourceHash("content://emoji/" + md5 + ".webp?v=1"),
                "provider source supports hashed leaf names");
        assertNull(CaptureTiming.imageSourceHash("prefix" + md5), "reject embedded hashes");
        assertNull(CaptureTiming.imageSourceHash(md5 + ".png"), "do not derive animation from thumbnails");
        assertNull(CaptureTiming.imageSourceHash("0123456789abcdef0123456789abcdeg"), "reject non-hex");
        assertNull(CaptureTiming.imageSourceHash(null), "null source");
    }

    private static void testStickerMetadata() {
        String hash = "0123456789abcdef0123456789abcdef";
        assertEquals(hash, CaptureTiming.weChatEmojiHash(
                "<msg><emoji md5=\"" + hash.toUpperCase() + "\" type=\"2\"/></msg>"),
                "message XML emoji hash reaches source lookup");
        assertEquals(hash, CaptureTiming.weChatEmojiHash("<emoji\n md5 = '" + hash + "' />"),
                "single quotes and XML whitespace");
        assertNull(CaptureTiming.weChatEmojiHash("<msg md5=\"" + hash + "\"/>"),
                "other message hashes must not select a sticker");
        assertNull(CaptureTiming.weChatEmojiHash("<emoji thumbmd5=\"" + hash + "\"/>"),
                "thumbnail hash must not replace the animation hash");
        assertNull(CaptureTiming.weChatEmojiHash("<emojilist md5=\"" + hash + "\"/>"),
                "only the emoji element is accepted");
        byte[] digest = new byte[]{1,35,69,103,(byte)137,(byte)171,(byte)205,(byte)239,
                1,35,69,103,(byte)137,(byte)171,(byte)205,(byte)239};
        assertEquals(hash, CaptureTiming.binaryImageHash(digest), "binary MD5 including signed bytes");
        assertNull(CaptureTiming.binaryImageHash(new byte[15]), "truncated MD5 rejected");
        Object payload = new Object();
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("emoji", payload);
        Object[] mapped = CaptureTiming.imageMetadataValues(map, 16);
        assertTrue(mapped.length == 1 && mapped[0] == payload, "map yields payload values");
        Object[] listed = CaptureTiming.imageMetadataValues(java.util.Arrays.asList(payload), 16);
        assertTrue(listed.length == 1 && listed[0] == payload, "element list yields message payload");
        assertEquals(1, CaptureTiming.imageMetadataValues(new Object[]{payload, null}, 1).length,
                "array traversal respects its bound");
        assertEquals(0, CaptureTiming.imageMetadataValues(map, 0).length, "zero traversal budget");
        assertEquals(0, CaptureTiming.imageMetadataValues(payload, 16).length, "no arbitrary objects");
        Object[] many = new Object[30];
        assertEquals(16, CaptureTiming.imageMetadataValues(many, 100).length, "hard traversal cap");
    }

    private static void testAnimationUrlScoring() {
        assertEquals(80, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a.gif"),
                "gif extension and keyword both score");
        assertEquals(45, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a.webp"),
                "animated webp extension");
        assertEquals(45, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a.heic"),
                "heic extension");
        assertEquals(30, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a?from=live"),
                "live substring anywhere in URL");
        assertEquals(30, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/motion"),
                "motion keyword");
        assertEquals(10, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a"),
                "plain URL gets only base");
        assertEquals(5, CaptureTiming.scoreAnimationUrl("https://cdn.example.com/a.png"),
                "static png receives the penalty");
        assertEquals(0, CaptureTiming.scoreAnimationUrl(null), "null URL scores zero");
        assertEquals(0, CaptureTiming.scoreAnimationUrl(""), "empty URL scores zero");

        assertEquals("https://cdn.example.com/a.gif",
                CaptureTiming.normalizeAnimationUrlCandidate("  https://cdn.example.com/a.gif "),
                "normalize trims a valid https URL");
        assertEquals("https://cdn.example.com/a.gif",
                CaptureTiming.normalizeAnimationUrlCandidate("//cdn.example.com/a.gif"),
                "protocol-relative URL gets https:");
        assertNull(CaptureTiming.normalizeAnimationUrlCandidate(null), "null candidate");
        assertNull(CaptureTiming.normalizeAnimationUrlCandidate("not-a-url"), "no scheme rejected");
        assertNull(CaptureTiming.normalizeAnimationUrlCandidate("https://nodot"), "dotted host required");
        assertNull(CaptureTiming.normalizeAnimationUrlCandidate("http://"), "too short rejected");
        assertTrue(CaptureTiming.URL_SCORE_GIF_EXTENSION == 50, "OPPO scoring constant");
        assertTrue(CaptureTiming.URL_SCORE_SOURCE_URI_METHOD == 110, "OPPO source bonus constant");
        assertTrue(CaptureTiming.MAX_URL_CANDIDATES == 8, "OPPO candidate cap");
    }

    private static void testAnimatedHeifSequenceHead() {
        byte[] douyin = new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p',
                'm', 's', 'f', '1', 0, 0, 0, 0, 'm', 's', 'f', '1', 'h', 'e', 'v', 'c'};
        assertTrue(CaptureTiming.isAnimatedHeifSequenceHead(douyin),
                "Douyin sticker_heif ftyp msf1 is an image sequence");
        byte[] still = new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p',
                'm', 'i', 'f', '1', 0, 0, 0, 0, 'm', 'i', 'f', '1', 'h', 'e', 'i', 'c'};
        assertTrue(!CaptureTiming.isAnimatedHeifSequenceHead(still), "still HEIC is not a sequence");
        assertTrue(!CaptureTiming.isAnimatedHeifSequenceHead(null), "null header");
        assertTrue(!CaptureTiming.isAnimatedHeifSequenceHead(new byte[]{1, 2, 3}), "short header");
    }

    private static void testEncodedImageSelection() {
        assertTrue(CaptureTiming.preferEncodedImage(4000, 3000, 400000, 360L * 270, 80000),
                "full image beats larger-byte thumbnail");
        assertTrue(!CaptureTiming.preferEncodedImage(360, 270, 900000, 4000L * 3000, 400000),
                "file bytes alone must not select a thumbnail");
        assertTrue(CaptureTiming.preferEncodedImage(4000, 3000, 900000, 4000L * 3000, 400000),
                "prefer more encoded data at equal resolution");
        assertTrue(!CaptureTiming.preferEncodedImage(-1, -1, 900000, 0, 0),
                "unreadable bounds rejected");
        assertTrue(!CaptureTiming.preferEncodedImage(4000, 3000, 0, 0, 0),
                "empty source rejected");
        assertTrue(CaptureTiming.preferEncodedImage(70000, 70000, 1, 0, 0),
                "pixel count must not overflow an int");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void assertNull(Object actual, String msg) {
        if (actual != null) {
            throw new AssertionError(msg + ": expected null but got " + actual);
        }
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertEquals(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }
}

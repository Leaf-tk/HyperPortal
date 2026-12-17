package dev.dragshare.catcher;

/**
 * Pure-Java timing, drift decision, and single-package rule parsing helpers
 * for Stage-1 pre-long-press anchor capture and Stage-2 anomaly handling.
 */
public final class CaptureTiming {

    public enum AnchorMode {
        /** No menu/drift/mutation anomaly detected; extract live at Stage 2. */
        USE_LIVE,
        /** An overlay or scroll shifted hit testing, but anchored view is intact; extract at redirected coords. */
        USE_REDIRECTED_ANCHOR,
        /** Anchored view disappeared or mutated in place; use Stage-1 snapshot value. */
        USE_SNAPSHOT_VALUE
    }

    public static final int RULE_COLUMN_COUNT = 10;

    private CaptureTiming() {
    }

    /**
     * Computes when Stage-1 lightweight anchor capture should fire relative to ACTION_DOWN.
     * Fires well after the initial touch dispatch settles {@code mFirstTouchTarget} and
     * strictly before either the app's stock long-press menu or HyperPortal's long press triggers.
     */
    public static int computeAnchorDelayMs(int appLongPressTimeoutMs, int userLongPressDurationMs) {
        int appMs = appLongPressTimeoutMs > 0 ? appLongPressTimeoutMs : 400;
        int userMs = userLongPressDurationMs > 0 ? userLongPressDurationMs : 400;
        int deadline = Math.min(appMs, userMs);
        if (deadline <= 60) {
            return Math.max(20, deadline / 2);
        }
        int target = Math.round(deadline * 0.65f);
        int minDelay = Math.min(120, Math.max(40, deadline / 3));
        int maxDelay = Math.max(minDelay, Math.min(280, deadline - 60));
        return Math.max(minDelay, Math.min(maxDelay, target));
    }

    /**
     * Returns true when the anchored view's screen top-left moved farther than {@code maxDriftPx}
     * between Stage-1 capture and Stage-2 long-press firing (e.g., list auto-scroll).
     */
    public static boolean hasViewDrifted(
            int anchorLeft, int anchorTop, int nowLeft, int nowTop, int maxDriftPx) {
        int limit = Math.max(0, maxDriftPx);
        return Math.abs(nowLeft - anchorLeft) > limit
                || Math.abs(nowTop - anchorTop) > limit;
    }

    /**
     * Decides whether Stage-2 extraction can run normally at the live pointer, must redirect to the
     * Stage-1 anchored view's current screen coordinates, or must fall back to the Stage-1 snapshot.
     */
    public static AnchorMode decideAnchorMode(
            boolean hasAnchor,
            boolean windowChanged,
            boolean hitReplaced,
            boolean viewDrifted,
            boolean anchorUsable,
            boolean anchorContentMutated,
            boolean hasSnapshotValue) {
        if (!hasAnchor) {
            return AnchorMode.USE_LIVE;
        }
        if (!windowChanged && !hitReplaced && !viewDrifted && !anchorContentMutated) {
            return AnchorMode.USE_LIVE;
        }
        if (anchorContentMutated) {
            if (hasSnapshotValue) {
                return AnchorMode.USE_SNAPSHOT_VALUE;
            }
            return anchorUsable ? AnchorMode.USE_REDIRECTED_ANCHOR : AnchorMode.USE_LIVE;
        }
        if (anchorUsable) {
            return AnchorMode.USE_REDIRECTED_ANCHOR;
        }
        return hasSnapshotValue ? AnchorMode.USE_SNAPSHOT_VALUE : AnchorMode.USE_LIVE;
    }

    /**
     * Returns true when a recognized long press should start system drag (and show the drag shadow)
     * immediately without waiting for the pointer to leave the drag circle.
     */
    public static boolean shouldStartDragImmediately(
            boolean immediateDragShadow, boolean movedSinceDown) {
        return immediateDragShadow || movedSinceDown;
    }

    /**
     * Determines whether the drag shadow should appear dimmed while inside the drag circle.
     * When {@code immediateDragShadow} is enabled, the shadow starts vivid in place and only dims
     * if the user leaves the circle and later brings it back inside to cancel.
     */
    public static boolean shouldDimShadow(
            boolean immediateDragShadow, boolean leftDragCircle, boolean insideDragCircle) {
        return insideDragCircle && (!immediateDragShadow || leftDragCircle);
    }

    /**
     * Zero-regex parser for {@link DragRules} rows matching a single {@code "<pkg>|"} prefix.
     * Returns a 10-element column array or {@code null} if {@code row} belongs to another package.
     */
    public static String[] parseRuleRowForPackage(String row, String pkgPrefix) {
        if (row == null || pkgPrefix == null || pkgPrefix.isEmpty() || !row.startsWith(pkgPrefix)) {
            return null;
        }
        String[] parts = new String[RULE_COLUMN_COUNT];
        int start = 0;
        int len = row.length();
        for (int col = 0; col < RULE_COLUMN_COUNT - 1; col++) {
            int sep = row.indexOf('|', start);
            if (sep < 0) {
                parts[col] = row.substring(start);
                for (int rem = col + 1; rem < RULE_COLUMN_COUNT; rem++) {
                    parts[rem] = "";
                }
                return parts;
            }
            parts[col] = row.substring(start, sep);
            start = sep + 1;
        }
        if (start <= len) {
            int extraSep = row.indexOf('|', start);
            parts[RULE_COLUMN_COUNT - 1] =
                    extraSep >= 0 ? row.substring(start, extraSep) : row.substring(start);
        } else {
            parts[RULE_COLUMN_COUNT - 1] = "";
        }
        return parts;
    }

    /**
     * Detects common image MIME types from raw magic header bytes without Android framework decoding.
     * Supports GIF87a/89a, QQ mangled GIF, PNG, JPEG, WebP, BMP, and ISO BMFF HEIC/HEIF/AVIF.
     */
    public static String detectImageMimeFromMagic(byte[] data, int len) {
        if (data == null || len <= 0) {
            return null;
        }
        int n = Math.min(len, data.length);
        if (n >= 6
                && data[0] == 'G' && data[1] == 'I' && data[2] == 'F'
                && data[3] == '8' && (data[4] == '7' || data[4] == '9') && data[5] == 'a') {
            return "image/gif";
        }
        if (n >= 6
                && data[0] == 0x47 && data[1] == 0x48 && data[2] == 0x46
                && (data[3] == 0x38 || data[3] == 0x39) && data[5] == 0x60) {
            return "image/gif";
        }
        if (n >= 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G'
                && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A) {
            return "image/png";
        }
        if (n >= 3
                && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (n >= 12
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        if (n >= 14
                && data[0] == 'B' && data[1] == 'M'
                && data[6] == 0 && data[7] == 0 && data[8] == 0 && data[9] == 0) {
            return "image/bmp";
        }
        if (n >= 12
                && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p') {
            if (isHeicBrand(data, 8)) {
                return "image/heic";
            }
            if (isAvifBrand(data, 8)) {
                return "image/avif";
            }
            if (isMifBrand(data, 8)) {
                long boxSize = ((data[0] & 0xFFL) << 24)
                        | ((data[1] & 0xFFL) << 16)
                        | ((data[2] & 0xFFL) << 8)
                        | (data[3] & 0xFFL);
                int limit = (boxSize >= 16L && boxSize < n) ? (int) boxSize : n;
                for (int off = 16; off + 4 <= limit; off += 4) {
                    if (isHeicBrand(data, off)) {
                        return "image/heic";
                    }
                    if (isAvifBrand(data, off)) {
                        return "image/avif";
                    }
                }
                return "image/heif";
            }
        }
        return null;
    }

    /**
     * Returns true when async staging should append a sniffed extension suffix to {@code name}.
     */
    public static boolean shouldAppendSniffedSuffix(
            String name, String existingNameMime, String tentativeMime) {
        if (name == null || name.lastIndexOf('.') <= 0) {
            return true;
        }
        return tentativeMime != null
                && tentativeMime.startsWith("image/")
                && (existingNameMime == null
                || existingNameMime.isEmpty()
                || "application/octet-stream".equals(existingNameMime));
    }

    /** Static descriptors and filenames may point to GIF thumbnails, not originals. */
    public static boolean shouldProbeEncodedSource(boolean imageView, boolean hasHint,
            boolean hasSourcePath, boolean animatedDescriptor) {
        return imageView && !hasHint && !hasSourcePath && !animatedDescriptor;
    }

    // ---- OPPO 17.5.8 ComposeVisibleImageExtractHelper.scoreAnimationUrl mirror ----
    // These numbers are a URL STRING heuristic only: they rank candidate URLs, they do
    // not prove an animated image. Callers must still download and verify the bytes.
    public static final int URL_SCORE_BASE = 10;
    public static final int URL_SCORE_GIF_EXTENSION = 50;
    public static final int URL_SCORE_WEBP_HEIF_EXTENSION = 35;
    public static final int URL_SCORE_ANIM_KEYWORD = 20;
    public static final int URL_SCORE_STATIC_IMAGE_PENALTY = 5;
    public static final int URL_SCORE_ANIMATION_URL_FIELD = 90;
    public static final int URL_SCORE_IMAGE_REQUEST_COLLECTION = 120;
    public static final int URL_SCORE_SOURCE_URI_METHOD = 110;
    public static final int URL_SCORE_FIRST_INDEX_BONUS = 40;
    public static final int URL_SCORE_FIRST_VARIANT_EXTRA = 30;
    public static final int URL_SCORE_MIN_ACCEPT = 10;
    public static final int MAX_URL_CANDIDATES = 8;
    public static final int MAX_URL_STRING_LENGTH = 2048;

    /** Mirrors ComposeVisibleImageExtractHelper.scoreAnimationUrl exactly. */
    public static int scoreAnimationUrl(String url) {
        if (url == null || url.isEmpty()) return 0;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        int score = URL_SCORE_BASE;
        if (lower.contains(".gif")) score += URL_SCORE_GIF_EXTENSION;
        if (lower.contains(".webp") || lower.contains(".heif") || lower.contains(".heic")) {
            score += URL_SCORE_WEBP_HEIF_EXTENSION;
        }
        if (lower.contains("live") || lower.contains("anim") || lower.contains("gif")
                || lower.contains("video") || lower.contains("motion")) {
            score += URL_SCORE_ANIM_KEYWORD;
        }
        if (lower.contains("jpeg") || lower.contains(".jpg") || lower.contains(".png")) {
            score -= URL_SCORE_STATIC_IMAGE_PENALTY;
        }
        return score;
    }

    /**
     * Mirrors ComposeVisibleImageExtractHelper.normalizeHttpUrl. Returns the string to
     * use as a candidate, or null when the value is not URL-shaped. Protocol-relative
     * values gain a https: prefix; http/https require a dotted host after the colon.
     */
    public static String normalizeAnimationUrlCandidate(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.length() < 8 || value.length() > MAX_URL_STRING_LENGTH) return null;
        if (value.contains(" ") && !value.startsWith("http")) return null;
        if (value.startsWith("//")) {
            return value.length() > 4 ? "https:" + value : null;
        }
        int sep = value.indexOf("://");
        if (sep < 0) return null;
        String rest = value.substring(sep + 3);
        if (rest.isEmpty() || rest.startsWith("/") || rest.indexOf('.') < 0) return null;
        return value;
    }

    /**
     * HEIF image sequence ("animated HEIF"): the ftyp major brand is msf1 (or avis
     * for AVIF sequences), or msf1 appears in its compatible-brand list. Douyin's
     * sticker_heif URLs serve exactly this (ftyp msf1, hevc, ~44 frames).
     */
    public static boolean isAnimatedHeifSequenceHead(byte[] data) {
        if (data == null || data.length < 16) return false;
        if (data[4] != 'f' || data[5] != 't' || data[6] != 'y' || data[7] != 'p') return false;
        int boxSize = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        int limit = Math.min(data.length, boxSize > 0 ? boxSize : data.length);
        if (brandAt(data, 8, "msf1") || brandAt(data, 8, "avis")) return true;
        for (int off = 16; off + 4 <= limit; off += 4) {
            if (brandAt(data, off, "msf1") || brandAt(data, off, "avis")) return true;
        }
        return false;
    }

    private static boolean brandAt(byte[] data, int off, String brand) {
        if (off < 0 || off + 4 > data.length) return false;
        return data[off] == brand.charAt(0) && data[off + 1] == brand.charAt(1)
                && data[off + 2] == brand.charAt(2) && data[off + 3] == brand.charAt(3);
    }

    /** Extract an exact content hash from a getter value or a source's leaf filename. */
    public static String imageSourceHash(String source) {
        if (source == null || source.length() > 512) return null;
        int query = source.indexOf('?');
        String name = query < 0 ? source : source.substring(0, query);
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".gif") || lower.endsWith(".webp")) {
            name = name.substring(0, name.lastIndexOf('.'));
        }
        if (name.length() != 32) return null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F'))) return null;
        }
        return name.toLowerCase(java.util.Locale.ROOT);
    }

    /** WeChat message content stores the sticker MD5 as an emoji XML attribute. */
    public static String weChatEmojiHash(String content) {
        if (content == null || content.length() > 65536) return null;
        int start = content.indexOf("<emoji");
        if (start < 0 || start + 6 >= content.length()
                || !Character.isWhitespace(content.charAt(start + 6))) return null;
        int end = content.indexOf('>', start);
        if (end < 0) return null;
        java.util.regex.Matcher match = java.util.regex.Pattern.compile(
                "(?:^|\\s)md5\\s*=\\s*['\"]([0-9a-fA-F]{32})['\"]")
                .matcher(content.substring(start + 6, end));
        return match.find() ? imageSourceHash(match.group(1)) : null;
    }

    /** Decode only fields/getters explicitly named MD5; arbitrary 16-byte data is not a hash. */
    public static String binaryImageHash(byte[] value) {
        if (value == null || value.length != 16) return null;
        char[] out = new char[32];
        char[] hex = "0123456789abcdef".toCharArray();
        for (int i = 0; i < value.length; i++) {
            out[i * 2] = hex[(value[i] & 255) >>> 4];
            out[i * 2 + 1] = hex[value[i] & 15];
        }
        return new String(out);
    }

    /** Bounded values from metadata containers; never follows arbitrary Java implementation fields. */
    public static Object[] imageMetadataValues(Object node, int limit) {
        java.util.ArrayList<Object> result = new java.util.ArrayList<>();
        int max = Math.max(0, Math.min(16, limit));
        if (max == 0) return result.toArray();
        if (node instanceof java.util.Map) {
            for (Object value : ((java.util.Map<?, ?>) node).values()) {
                result.add(value);
                if (result.size() >= max) break;
            }
        } else if (node instanceof Iterable) {
            for (Object value : (Iterable<?>) node) {
                result.add(value);
                if (result.size() >= max) break;
            }
        } else if (node instanceof Object[]) {
            Object[] values = (Object[]) node;
            for (int i = 0; i < values.length && i < max; i++) result.add(values[i]);
        }
        return result.toArray();
    }

    /** Rank encoded sources of the same touched image without decoding their pixels. */
    public static boolean preferEncodedImage(int width, int height, long bytes,
            long bestPixels, long bestBytes) {
        if (width <= 0 || height <= 0 || bytes <= 0) return false;
        long pixels = (long) width * height;
        return pixels > bestPixels || (pixels == bestPixels && bytes > bestBytes);
    }

    private static boolean brandEquals(byte[] data, int off, char a, char b, char c, char d) {
        return data[off] == a && data[off + 1] == b && data[off + 2] == c && data[off + 3] == d;
    }

    private static boolean isHeicBrand(byte[] data, int off) {
        return brandEquals(data, off, 'h', 'e', 'i', 'c')
                || brandEquals(data, off, 'h', 'e', 'i', 'x')
                || brandEquals(data, off, 'h', 'e', 'v', 'c')
                || brandEquals(data, off, 'h', 'e', 'v', 'x')
                || brandEquals(data, off, 'h', 'e', 'i', 'm')
                || brandEquals(data, off, 'h', 'e', 'i', 's')
                || brandEquals(data, off, 'h', 'e', 'v', 'm')
                || brandEquals(data, off, 'h', 'e', 'v', 's');
    }

    private static boolean isAvifBrand(byte[] data, int off) {
        return brandEquals(data, off, 'a', 'v', 'i', 'f')
                || brandEquals(data, off, 'a', 'v', 'i', 's');
    }

    private static boolean isMifBrand(byte[] data, int off) {
        return brandEquals(data, off, 'm', 'i', 'f', '1')
                || brandEquals(data, off, 'm', 's', 'f', '1');
    }
}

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

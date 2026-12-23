package com.skyphone.overlay.marks;

/** Pure geometry and timing used by the overlay and JVM tests. */
final class BoardMetrics {
    private BoardMetrics() {}

    static final String REPLY_TRANSPARENCY = "reply_transparency";
    static final int MAX_TRANSPARENCY = 70;

    static float labelAlpha(float fade, int transparency) {
        return fade * (100 - Math.max(0, Math.min(MAX_TRANSPARENCY, transparency))) / 100f;
    }

    /** Android 12+ blocks touches passing through FLAG_NOT_TOUCHABLE overlays above maxObscuringOpacity.
     * Interactive windows stay NOT_TOUCHABLE + transparent until their panel touch region is applied,
     * then become fully opaque because touches outside that region no longer traverse a NOT_TOUCHABLE window. */
    static float windowAlpha(boolean interactive, boolean touchRegionReady, float maxObscuringOpacity) {
        if (interactive) return touchRegionReady ? 1f : 0f;
        if (!Float.isFinite(maxObscuringOpacity) || maxObscuringOpacity <= 0f) return 0f;
        return Math.min(0.79f, Math.min(1f, maxObscuringOpacity));
    }

    static float scale(float pixels, float wire) {
        return pixels / wire;
    }

    static boolean sameOrientation(float sx, float sy) {
        return sy > 0 && Math.abs(sx / sy - 1) <= 0.12f;
    }

    static float labelPosition(float wirePosition, float scale, float min, float max) {
        return Math.max(min, Math.min(max, wirePosition * scale));
    }

    static long expiresAt(long born, int seconds, boolean label, int length) {
        if (seconds > 0) return born + seconds * 1000L;
        return born + (label ? Math.min(45_000L, 12_000L + length * 180L) : 12_500L);
    }
}

package com.golda.patchertiktok;

/**
 * Pure geometry and clamping logic for double-tap edge seeking.
 */
final class DoubleTapSeekPolicy {
    static final float EDGE_FRACTION = 0.22f;
    static final int DEFAULT_STEP_SECONDS = 5;
    static final int[] STEP_CHOICES = {5, 10, 15, 30};
    static final long BURST_GAP_MS = 500L;

    private DoubleTapSeekPolicy() { }

    /**
     * Returns {@code -1} for the left edge, {@code 1} for the right edge, or {@code 0} for the
     * center area (or invalid dimensions).
     */
    static int edgeDirection(float x, int width) {
        if (width <= 0 || x < 0f || x > width) return 0;
        if (x < width * EDGE_FRACTION) return -1;
        if (x > width * (1f - EDGE_FRACTION)) return 1;
        return 0;
    }

    /** TikTok reports every further quick tap as another double tap; one burst seeks once. */
    static boolean startsNewSeek(long nowMs, long lastTapMs) {
        return lastTapMs <= 0L || nowMs - lastTapMs >= BURST_GAP_MS;
    }

    /** Normalizes the configured seek step in seconds to a positive value. */
    static int normalizeStepSeconds(long configured) {
        return configured > 0 && configured <= 120 ? (int) configured : DEFAULT_STEP_SECONDS;
    }

    /** Computes the clamped target position in milliseconds, or {@code -1} if not seekable. */
    static long targetPositionMs(long currentMs, long durationMs, int direction, int stepSeconds) {
        if (durationMs <= 0 || direction == 0 || stepSeconds <= 0) return -1L;
        long clampedCurrent = Math.max(0L, Math.min(durationMs, currentMs));
        long maxTarget = Math.max(0L, durationMs - 200L);
        long deltaMs = direction * (long) stepSeconds * 1_000L;
        return Math.max(0L, Math.min(maxTarget, clampedCurrent + deltaMs));
    }

    /** Converts a target position in milliseconds to the player's {@code 0..100} seek percentage. */
    static float targetPercent(long targetMs, long durationMs) {
        if (targetMs < 0L || durationMs <= 0L) return -1f;
        float percent = targetMs * 100f / durationMs;
        return Math.max(0f, Math.min(99.5f, percent));
    }
}


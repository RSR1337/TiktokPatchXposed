package com.golda.patchertiktok;

/** Uniform zoom for the rendered video, including an optional edge-to-edge viewport. */
final class SmartFillPolicy {
    private SmartFillPolicy() { }

    // Fade out the incoming page's remaining travel as it settles. Keep
    // the surface centered for the last tenth of the swipe in either direction.
    static float settleOffset(int remaining, int pageHeight) {
        if (pageHeight <= 0) return 0;
        float weight = 2f - Math.abs((float) remaining) * 10f / pageHeight;
        return remaining * Math.max(0f, Math.min(1f, weight));
    }

    static float scale(int width, int height, int viewportWidth, int viewportHeight) {
        return scale(width, height, viewportWidth, viewportHeight, 90);
    }

    static float fullScreen(int width, int height, int viewportWidth, int viewportHeight) {
        if (height <= width || viewportHeight <= viewportWidth) return 1f;
        return scale(width, height, viewportWidth, viewportHeight, 80);
    }

    // Some players already overscan vertically but still clip at the tabs.
    static boolean alreadyCovers(int w, int h, int width, int height) {
        return width > 0 && height > width && w >= width && h >= height && h > w
                && (double) width * height >= 0.8 * w * h;
    }

    private static float scale(int width, int height, int viewportWidth, int viewportHeight, int minVisiblePercent) {
        if (width <= 0 || height <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return 1f;
        // Compare aspect ratios before rounding the scale at the crop limit.
        double x = (double) viewportWidth * height;
        double y = (double) viewportHeight * width;
        if (Math.min(x, y) * 100 < Math.max(x, y) * minVisiblePercent) return 1f;
        return Math.max(1f, Math.max((float) viewportWidth / width, (float) viewportHeight / height));
    }
}

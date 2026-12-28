package com.aissistant.app.ui.model;

/**
 * Pure Java state and swipe-resolution helper for the fullscreen multi-image gallery viewer.
 * Zero Android imports so it can be unit-tested directly on the desktop JVM.
 */
public final class ImageGalleryModel {
    private static final float DRAG_PAGE_FRACTION = 0.28f;
    private static final float MIN_FLING_DRAG_PX = 12f;

    private ImageGalleryModel() { }

    /** Single image entry displayed inside the gallery pager. */
    public static final class Item {
        public final String path;
        public final String name;

        public Item(String path, String name) {
            this.path = path == null ? "" : path;
            this.name = name == null ? "" : name;
        }
    }

    public static int clampIndex(int index, int count) {
        if (count <= 0) return 0;
        if (index < 0) return 0;
        if (index >= count) return count - 1;
        return index;
    }

    /**
     * Resolves the target page after a horizontal drag/fling gesture.
     * Negative dragDx / negative velocityXPxPerSec means swiping left toward the next image.
     */
    public static int resolveSwipeTarget(int currentIndex,
                                         int count,
                                         float dragDxPx,
                                         int pageWidthPx,
                                         float velocityXPxPerSec,
                                         float flingThresholdPxPerSec) {
        if (count <= 1) return 0;
        int cur = clampIndex(currentIndex, count);
        float threshold = Math.max(1f, Math.max(1, pageWidthPx) * DRAG_PAGE_FRACTION);
        boolean flingLeft = flingThresholdPxPerSec > 0f
                && velocityXPxPerSec <= -flingThresholdPxPerSec
                && dragDxPx < -MIN_FLING_DRAG_PX;
        boolean flingRight = flingThresholdPxPerSec > 0f
                && velocityXPxPerSec >= flingThresholdPxPerSec
                && dragDxPx > MIN_FLING_DRAG_PX;
        if (dragDxPx <= -threshold || flingLeft) {
            return Math.min(count - 1, cur + 1);
        }
        if (dragDxPx >= threshold || flingRight) {
            return Math.max(0, cur - 1);
        }
        return cur;
    }

    /** Returns `"1 / 3"` for multi-image galleries, or `""` for single-image views. */
    public static String formatCounter(int index, int count) {
        if (count <= 1) return "";
        return (clampIndex(index, count) + 1) + " / " + count;
    }
}

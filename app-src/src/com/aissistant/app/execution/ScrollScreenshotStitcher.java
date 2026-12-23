package com.aissistant.app.execution;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Android Bitmap wrapper around {@link ScrollStitchPlanner} for memory-safe vertical stitching
 * of scrolling screenshots. Keeps at most two decoded full-resolution frames in RAM during
 * alignment and caps output height to prevent OOM on long/high-DPI devices.
 */
public final class ScrollScreenshotStitcher {
    public static final int DEFAULT_MAX_OUTPUT_HEIGHT = 9000;

    private ScrollScreenshotStitcher() { }

    /** Outcome of attempting to stitch a sequence of captured PNG frames. */
    public static final class StitchResult {
        public final boolean stitched;
        public final int framesUsed;
        public final int width;
        public final int height;
        public final boolean truncatedByHeightCap;
        public final String status;
        public final List<File> fallbackFrames;

        public StitchResult(boolean stitched, int framesUsed, int width, int height,
                            boolean truncatedByHeightCap, String status, List<File> fallbackFrames) {
            this.stitched = stitched;
            this.framesUsed = framesUsed;
            this.width = width;
            this.height = height;
            this.truncatedByHeightCap = truncatedByHeightCap;
            this.status = status == null ? "" : status;
            this.fallbackFrames = fallbackFrames == null
                    ? new ArrayList<File>() : new ArrayList<File>(fallbackFrames);
        }
    }

    /** Pure Java delegation helper for callers that already hold pixel buffers. */
    public static ScrollStitchPlanner.StitchPlan planStitch(int width, int height,
                                                            int[] prevPixels, int[] nextPixels) {
        return ScrollStitchPlanner.planStitch(width, height, prevPixels, nextPixels);
    }

    /** Returns true when two screenshot files look visually identical (end-of-list / no scroll). */
    public static boolean isSameFrame(File a, File b) {
        if (a == null || b == null || !a.isFile() || !b.isFile()) return false;
        Bitmap ba = null;
        Bitmap bb = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = 2;
            ba = BitmapFactory.decodeFile(a.getAbsolutePath(), opts);
            bb = BitmapFactory.decodeFile(b.getAbsolutePath(), opts);
            if (ba == null || bb == null) return false;
            if (ba.getWidth() != bb.getWidth() || ba.getHeight() != bb.getHeight()) return false;
            int w = ba.getWidth();
            int h = ba.getHeight();
            int[] pa = new int[w * h];
            int[] pb = new int[w * h];
            ba.getPixels(pa, 0, w, 0, 0, w, h);
            bb.getPixels(pb, 0, w, 0, 0, w, h);
            ScrollStitchPlanner.StitchPlan plan = ScrollStitchPlanner.planStitch(w, h, pa, pb);
            return plan.sameFrame;
        } catch (Throwable ignored) {
            return false;
        } finally {
            recycle(ba);
            recycle(bb);
        }
    }

    /**
     * Stitches consecutive vertically scrolled PNG frames into {@code outFile}.
     * Falls back cleanly with {@code stitched = false} and {@code fallbackFrames} if any pair
     * cannot be aligned reliably (so no fabricated or corrupted seam is ever returned).
     */
    public static StitchResult stitchFiles(List<File> frameFiles, File outFile, int maxOutputHeightPx) {
        List<File> valid = new ArrayList<File>();
        if (frameFiles != null) {
            for (File f : frameFiles) {
                if (f != null && f.isFile() && f.length() > 100) valid.add(f);
            }
        }
        if (valid.isEmpty()) {
            return new StitchResult(false, 0, 0, 0, false, "no_frames", valid);
        }
        if (valid.size() == 1) {
            int[] dims = probeDimensions(valid.get(0));
            return new StitchResult(false, 1, dims[0], dims[1], false, "single_frame", valid);
        }

        int capH = maxOutputHeightPx > 0 ? maxOutputHeightPx : DEFAULT_MAX_OUTPUT_HEIGHT;
        int[] firstDims = probeDimensions(valid.get(0));
        int width = firstDims[0];
        int height = firstDims[1];
        if (width < 32 || height < 64) {
            return new StitchResult(false, valid.size(), width, height, false, "invalid_first_frame", valid);
        }

        // Phase 1: align consecutive pairs while keeping at most 2 bitmaps in memory.
        List<File> accepted = new ArrayList<File>();
        List<ScrollStitchPlanner.StitchPlan> plans = new ArrayList<ScrollStitchPlanner.StitchPlan>();
        accepted.add(valid.get(0));

        Bitmap prevBmp = decodeArgb(valid.get(0));
        if (prevBmp == null) {
            return new StitchResult(false, valid.size(), width, height, false, "decode_failed", valid);
        }
        try {
            int[] prevPx = new int[width * height];
            prevBmp.getPixels(prevPx, 0, width, 0, 0, width, height);

            for (int i = 1; i < valid.size(); i++) {
                File nextFile = valid.get(i);
                Bitmap nextBmp = decodeArgb(nextFile);
                if (nextBmp == null) {
                    return new StitchResult(false, valid.size(), width, height, false,
                            "decode_failed_frame_" + i, valid);
                }
                int[] nextPx;
                try {
                    if (nextBmp.getWidth() != width || nextBmp.getHeight() != height) {
                        return new StitchResult(false, valid.size(), width, height, false,
                                "dimension_mismatch_frame_" + i, valid);
                    }
                    nextPx = new int[width * height];
                    nextBmp.getPixels(nextPx, 0, width, 0, 0, width, height);
                } finally {
                    recycle(nextBmp);
                }

                ScrollStitchPlanner.StitchPlan plan = ScrollStitchPlanner.planStitch(width, height, prevPx, nextPx);
                if (plan.sameFrame) {
                    // End of list or duplicate capture; stop consuming redundant frames cleanly.
                    break;
                }
                if (!plan.matched) {
                    return new StitchResult(false, valid.size(), width, height, false,
                            "align_failed:" + plan.reason, valid);
                }
                // Guard against backward or non-advancing cut overlap across 3+ frames.
                if (!plans.isEmpty()) {
                    ScrollStitchPlanner.StitchPlan prevPlan = plans.get(plans.size() - 1);
                    if (plan.prevCutY <= prevPlan.nextStartY) {
                        return new StitchResult(false, valid.size(), width, height, false,
                                "non_advancing_overlap", valid);
                    }
                }
                plans.add(plan);
                accepted.add(nextFile);
                prevPx = nextPx;
            }
        } catch (Throwable t) {
            return new StitchResult(false, valid.size(), width, height, false,
                    "plan_error:" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()),
                    valid);
        } finally {
            recycle(prevBmp);
        }

        if (accepted.size() == 1) {
            return new StitchResult(false, 1, width, height, false, "all_frames_identical", accepted);
        }

        // Phase 2: compute exact slice boundaries so the shared top header appears once at the
        // top and the final bottom footer appears once at the bottom.
        int n = accepted.size();
        int[] startY = new int[n];
        int[] endY = new int[n];
        int totalHeight = 0;
        boolean truncated = false;
        for (int i = 0; i < n; i++) {
            startY[i] = (i == 0) ? 0 : plans.get(i - 1).nextStartY;
            endY[i] = (i == n - 1) ? height : plans.get(i).prevCutY;
            int sliceH = endY[i] - startY[i];
            if (sliceH <= 0) {
                return new StitchResult(false, n, width, height, false, "empty_slice_" + i, valid);
            }
            if (totalHeight + sliceH > capH) {
                int remaining = capH - totalHeight;
                if (remaining > 0) {
                    endY[i] = startY[i] + remaining;
                    totalHeight += remaining;
                } else {
                    endY[i] = startY[i];
                }
                truncated = true;
                n = i + 1;
                break;
            }
            totalHeight += sliceH;
        }
        if (totalHeight <= height) {
            return new StitchResult(false, accepted.size(), width, height, false, "no_height_gain", valid);
        }

        // Phase 3: render output canvas one slice at a time to keep memory bounded.
        Bitmap outBmp = null;
        try {
            outBmp = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(outBmp);
            int dstY = 0;
            Rect srcRect = new Rect();
            Rect dstRect = new Rect();
            for (int i = 0; i < n; i++) {
                int sliceH = endY[i] - startY[i];
                if (sliceH <= 0) continue;
                Bitmap frameBmp = decodeArgb(accepted.get(i));
                if (frameBmp == null) {
                    return new StitchResult(false, n, width, height, false, "render_decode_failed_" + i, valid);
                }
                try {
                    srcRect.set(0, startY[i], width, endY[i]);
                    dstRect.set(0, dstY, width, dstY + sliceH);
                    canvas.drawBitmap(frameBmp, srcRect, dstRect, null);
                    dstY += sliceH;
                } finally {
                    recycle(frameBmp);
                }
            }
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                if (!outBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    return new StitchResult(false, n, width, totalHeight, truncated, "png_encode_failed", valid);
                }
                fos.flush();
            }
            try { outFile.setReadable(true, false); } catch (Throwable ignored) { }
            if (!outFile.isFile() || outFile.length() <= 100) {
                return new StitchResult(false, n, width, totalHeight, truncated, "output_empty", valid);
            }
            return new StitchResult(true, n, width, totalHeight, truncated,
                    truncated ? "stitched_capped" : "stitched", accepted);
        } catch (OutOfMemoryError oom) {
            return new StitchResult(false, n, width, height, false, "oom", valid);
        } catch (Throwable t) {
            return new StitchResult(false, n, width, height, false,
                    "render_error:" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()),
                    valid);
        } finally {
            recycle(outBmp);
        }
    }

    private static int[] probeDimensions(File file) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            return new int[] { Math.max(0, opts.outWidth), Math.max(0, opts.outHeight) };
        } catch (Throwable ignored) {
            return new int[] { 0, 0 };
        }
    }

    private static Bitmap decodeArgb(File file) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inScaled = false;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void recycle(Bitmap bmp) {
        try {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        } catch (Throwable ignored) { }
    }
}

package com.aissistant.app.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure Java vertical scrolling screenshot stitch planner.
 * Has zero Android imports so it can be unit-tested directly on the desktop JVM.
 *
 * Detects static top headers and bottom footers while masking the right edge (FABs/scrollbars),
 * identifies unchanged/end-of-list frames, and finds the exact vertical scroll shift using
 * textured anchor bands verified against the full overlapping content region.
 */
public final class ScrollStitchPlanner {
    private static final double SAME_FRAME_DIFF_THRESHOLD = 3.0;
    private static final double STATIC_ROW_DIFF_THRESHOLD = 4.5;
    private static final double MIN_ANCHOR_VARIANCE = 6.0;
    private static final double MAX_MATCH_SCORE = 11.0;
    private static final double MAX_SECOND_ANCHOR_SCORE = 13.0;
    private static final int MAX_STATIC_NOISE_RUN = 2;
    private static final int STATIC_CONFIRM_ROWS = 4;

    private ScrollStitchPlanner() { }

    /** Computed stitch alignment between two consecutive vertically scrolled frames. */
    public static final class StitchPlan {
        public final boolean matched;
        public final boolean sameFrame;
        public final int headerHeight;
        public final int footerHeight;
        public final int shiftPx;
        public final int prevCutY;
        public final int nextStartY;
        public final double score;
        public final String reason;

        public StitchPlan(boolean matched, boolean sameFrame, int headerHeight, int footerHeight,
                          int shiftPx, int prevCutY, int nextStartY, double score, String reason) {
            this.matched = matched;
            this.sameFrame = sameFrame;
            this.headerHeight = headerHeight;
            this.footerHeight = footerHeight;
            this.shiftPx = shiftPx;
            this.prevCutY = prevCutY;
            this.nextStartY = nextStartY;
            this.score = score;
            this.reason = reason == null ? "" : reason;
        }

        static StitchPlan unchanged(double score) {
            return new StitchPlan(false, true, 0, 0, 0, 0, 0, score, "same_frame");
        }

        static StitchPlan failed(int headerHeight, int footerHeight, double score, String reason) {
            return new StitchPlan(false, false, headerHeight, footerHeight, 0, 0, 0, score, reason);
        }

        static StitchPlan ok(int headerHeight, int footerHeight, int shiftPx,
                             int prevCutY, int nextStartY, double score) {
            return new StitchPlan(true, false, headerHeight, footerHeight, shiftPx,
                    prevCutY, nextStartY, score, "matched");
        }
    }

    /** Computes a vertical stitch plan from ARGB pixel arrays of equal dimensions. */
    public static StitchPlan planStitch(int width, int height, int[] prevPixels, int[] nextPixels) {
        if (width < 32 || height < 64 || prevPixels == null || nextPixels == null) {
            return StitchPlan.failed(0, 0, 999.0, "invalid_dimensions");
        }
        int needed = width * height;
        if (prevPixels.length < needed || nextPixels.length < needed) {
            return StitchPlan.failed(0, 0, 999.0, "truncated_pixels");
        }

        // Mask outer edges so floating action buttons (right edge) and scrollbars/edge gestures
        // do not corrupt header/footer detection or overlap scoring.
        int xStart = Math.max(0, width * 6 / 100);
        int xEnd = Math.min(width, width * 82 / 100);
        if (xEnd - xStart < 16) {
            xStart = 0;
            xEnd = width;
        }
        int stepX = Math.max(1, (xEnd - xStart) / 96);

        double overallDiff = sampleRegionDiff(width, height, prevPixels, nextPixels,
                height * 10 / 100, height * 90 / 100, xStart, xEnd, stepX, 120);
        if (overallDiff < SAME_FRAME_DIFF_THRESHOLD) {
            return StitchPlan.unchanged(overallDiff);
        }

        int headerHeight = detectStaticHeader(width, height, prevPixels, nextPixels, xStart, xEnd, stepX);
        int footerHeight = detectStaticFooter(width, height, prevPixels, nextPixels,
                headerHeight, xStart, xEnd, stepX);

        int contentBottom = height - footerHeight;
        int contentH = contentBottom - headerHeight;
        int minScroll = Math.max(32, contentH / 12);
        if (contentH < 64 || contentH <= minScroll + 24) {
            return StitchPlan.failed(headerHeight, footerHeight, 999.0, "insufficient_content_height");
        }

        int bandH = clamp(contentH / 5, 24, 100);
        if (bandH > contentH / 2) {
            bandH = Math.max(16, contentH / 3);
        }

        List<Integer> anchors = pickTexturedAnchors(width, prevPixels, headerHeight, contentBottom,
                bandH, xStart, xEnd, stepX);
        if (anchors.isEmpty()) {
            return StitchPlan.failed(headerHeight, footerHeight, 999.0, "no_textured_anchor");
        }

        int primaryAnchor = anchors.get(0);
        int secondaryAnchor = -1;
        for (int i = 1; i < anchors.size(); i++) {
            int candidate = anchors.get(i);
            if (Math.abs(candidate - primaryAnchor) >= Math.max(16, bandH / 2)) {
                secondaryAnchor = candidate;
                break;
            }
        }

        int maxShift = primaryAnchor - headerHeight;
        if (maxShift < minScroll) {
            return StitchPlan.failed(headerHeight, footerHeight, 999.0, "anchor_above_scroll_range");
        }

        int coarseRowStep = Math.max(2, bandH / 8);
        List<int[]> coarse = new ArrayList<int[]>();
        for (int shift = minScroll; shift <= maxShift; shift += 2) {
            int nextY = primaryAnchor - shift;
            double s = bandDiff(width, prevPixels, nextPixels, primaryAnchor, nextY, bandH,
                    coarseRowStep, xStart, xEnd, stepX);
            coarse.add(new int[] { shift, (int) Math.round(s * 1000.0) });
        }
        Collections.sort(coarse, new Comparator<int[]>() {
            @Override public int compare(int[] a, int[] b) {
                return Integer.compare(a[1], b[1]);
            }
        });

        int refineCount = Math.min(8, coarse.size());
        int bestShift = -1;
        double bestScore = Double.MAX_VALUE;
        int fineRowStep = Math.max(1, bandH / 24);
        for (int i = 0; i < refineCount; i++) {
            int baseShift = coarse.get(i)[0];
            for (int delta = -2; delta <= 2; delta++) {
                int shift = baseShift + delta;
                if (shift < minScroll || shift > maxShift) continue;
                int nextY = primaryAnchor - shift;
                double anchor1Score = bandDiff(width, prevPixels, nextPixels, primaryAnchor, nextY,
                        bandH, fineRowStep, xStart, xEnd, stepX);
                if (anchor1Score >= MAX_MATCH_SCORE) continue;

                // Verify a second distinct textured anchor when available so repeated row widgets
                // (e.g., identical buttons/stars/dividers) cannot produce a false alignment.
                double combined = anchor1Score;
                if (secondaryAnchor >= 0) {
                    int secNextY = secondaryAnchor - shift;
                    if (secNextY >= headerHeight && secNextY + bandH <= contentBottom) {
                        double anchor2Score = bandDiff(width, prevPixels, nextPixels,
                                secondaryAnchor, secNextY, bandH, fineRowStep, xStart, xEnd, stepX);
                        if (anchor2Score >= MAX_SECOND_ANCHOR_SCORE) continue;
                        combined = anchor1Score * 0.5 + anchor2Score * 0.5;
                    }
                }

                // Verify the entire overlapping region between prev and next at this shift.
                int overlapRows = contentBottom - shift - headerHeight;
                if (overlapRows >= 24) {
                    double fullScore = overlapDiff(width, prevPixels, nextPixels, headerHeight,
                            contentBottom, shift, xStart, xEnd, stepX, 32);
                    if (fullScore >= MAX_SECOND_ANCHOR_SCORE) continue;
                    combined = combined * 0.5 + fullScore * 0.5;
                }

                if (combined < bestScore) {
                    bestScore = combined;
                    bestShift = shift;
                }
            }
        }

        if (bestShift < minScroll || bestScore >= MAX_MATCH_SCORE) {
            return StitchPlan.failed(headerHeight, footerHeight,
                    bestScore == Double.MAX_VALUE ? 999.0 : bestScore, "no_overlap_match");
        }

        int prevCutY = Math.min(contentBottom, primaryAnchor + bandH);
        int nextStartY = (primaryAnchor - bestShift) + bandH;
        if (nextStartY < headerHeight || nextStartY >= contentBottom || prevCutY <= headerHeight) {
            return StitchPlan.failed(headerHeight, footerHeight, bestScore, "invalid_cut_bounds");
        }
        return StitchPlan.ok(headerHeight, footerHeight, bestShift, prevCutY, nextStartY, bestScore);
    }

    private static int detectStaticHeader(int width, int height, int[] prev, int[] next,
                                          int xStart, int xEnd, int stepX) {
        int maxHeader = height * 38 / 100;
        int noiseRun = 0;
        int confirmedStatic = 0;
        for (int y = 0; y < maxHeader; y++) {
            double diff = rowDiff(width, prev, next, y, y, xStart, xEnd, stepX);
            if (diff <= STATIC_ROW_DIFF_THRESHOLD) {
                confirmedStatic = y + 1;
                noiseRun = 0;
            } else {
                noiseRun++;
                if (noiseRun > MAX_STATIC_NOISE_RUN) break;
                // Only bridge small anti-aliased noise gaps if subsequent rows stay static.
                boolean resumesStatic = true;
                int checkEnd = Math.min(maxHeader, y + 1 + STATIC_CONFIRM_ROWS);
                if (checkEnd - (y + 1) < STATIC_CONFIRM_ROWS) {
                    resumesStatic = false;
                } else {
                    for (int k = y + 1; k < checkEnd; k++) {
                        if (rowDiff(width, prev, next, k, k, xStart, xEnd, stepX) > STATIC_ROW_DIFF_THRESHOLD) {
                            resumesStatic = false;
                            break;
                        }
                    }
                }
                if (!resumesStatic) break;
            }
        }
        return confirmedStatic;
    }

    private static int detectStaticFooter(int width, int height, int[] prev, int[] next,
                                          int headerHeight, int xStart, int xEnd, int stepX) {
        int minFooterY = Math.max(headerHeight + 48, height * 78 / 100);
        int noiseRun = 0;
        int confirmedFooter = 0;
        for (int y = height - 1; y >= minFooterY; y--) {
            double diff = rowDiff(width, prev, next, y, y, xStart, xEnd, stepX);
            if (diff <= STATIC_ROW_DIFF_THRESHOLD) {
                confirmedFooter = height - y;
                noiseRun = 0;
            } else {
                noiseRun++;
                if (noiseRun > MAX_STATIC_NOISE_RUN) break;
                boolean resumesStatic = true;
                int checkStart = Math.max(minFooterY, y - STATIC_CONFIRM_ROWS);
                if (y - checkStart < STATIC_CONFIRM_ROWS) {
                    resumesStatic = false;
                } else {
                    for (int k = y - 1; k >= checkStart; k--) {
                        if (rowDiff(width, prev, next, k, k, xStart, xEnd, stepX) > STATIC_ROW_DIFF_THRESHOLD) {
                            resumesStatic = false;
                            break;
                        }
                    }
                }
                if (!resumesStatic) break;
            }
        }
        return confirmedFooter;
    }

    private static List<Integer> pickTexturedAnchors(int width, int[] pixels, int headerHeight,
                                                     int contentBottom, int bandH,
                                                     int xStart, int xEnd, int stepX) {
        List<Integer> picked = new ArrayList<Integer>();
        int stride = Math.max(12, bandH / 2);
        int start = contentBottom - bandH;
        int minY = headerHeight + 8;
        for (int y = start; y >= minY && picked.size() < 6; y -= stride) {
            if (bandVariance(width, pixels, y, bandH, xStart, xEnd, stepX) >= MIN_ANCHOR_VARIANCE) {
                picked.add(Integer.valueOf(y));
            }
        }
        return picked;
    }

    private static double bandVariance(int width, int[] pixels, int startY, int bandH,
                                       int xStart, int xEnd, int stepX) {
        int rowStep = Math.max(1, bandH / 8);
        long sumR = 0L, sumG = 0L, sumB = 0L;
        int count = 0;
        for (int y = startY; y < startY + bandH; y += rowStep) {
            int rowOff = y * width;
            for (int x = xStart; x < xEnd; x += stepX) {
                int c = pixels[rowOff + x];
                sumR += (c >> 16) & 0xFF;
                sumG += (c >> 8) & 0xFF;
                sumB += c & 0xFF;
                count++;
            }
        }
        if (count == 0) return 0.0;
        double meanR = (double) sumR / count;
        double meanG = (double) sumG / count;
        double meanB = (double) sumB / count;
        double dev = 0.0;
        for (int y = startY; y < startY + bandH; y += rowStep) {
            int rowOff = y * width;
            for (int x = xStart; x < xEnd; x += stepX) {
                int c = pixels[rowOff + x];
                double dr = Math.abs(((c >> 16) & 0xFF) - meanR);
                double dg = Math.abs(((c >> 8) & 0xFF) - meanG);
                double db = Math.abs((c & 0xFF) - meanB);
                dev += (dr + dg + db) / 3.0;
            }
        }
        return dev / count;
    }

    private static double overlapDiff(int width, int[] prev, int[] next, int headerHeight,
                                      int contentBottom, int shift, int xStart, int xEnd,
                                      int stepX, int maxSamples) {
        int startNextY = headerHeight;
        int endNextY = contentBottom - shift;
        int span = endNextY - startNextY;
        if (span <= 0) return 0.0;
        int step = Math.max(1, span / Math.max(1, maxSamples));
        double total = 0.0;
        int count = 0;
        for (int ny = startNextY; ny < endNextY; ny += step) {
            total += rowDiff(width, prev, next, ny + shift, ny, xStart, xEnd, stepX);
            count++;
        }
        return count == 0 ? 999.0 : total / count;
    }

    private static double bandDiff(int width, int[] prev, int[] next, int prevY, int nextY,
                                   int bandH, int rowStep, int xStart, int xEnd, int stepX) {
        double total = 0.0;
        int count = 0;
        for (int dy = 0; dy < bandH; dy += rowStep) {
            total += rowDiff(width, prev, next, prevY + dy, nextY + dy, xStart, xEnd, stepX);
            count++;
        }
        return count == 0 ? 999.0 : total / count;
    }

    private static double sampleRegionDiff(int width, int height, int[] prev, int[] next,
                                           int yStart, int yEnd, int xStart, int xEnd,
                                           int stepX, int maxRows) {
        int ys = Math.max(0, yStart);
        int ye = Math.min(height, yEnd);
        int span = ye - ys;
        if (span <= 0) return 0.0;
        int rowStep = Math.max(1, span / Math.max(1, maxRows));
        double total = 0.0;
        int count = 0;
        for (int y = ys; y < ye; y += rowStep) {
            total += rowDiff(width, prev, next, y, y, xStart, xEnd, stepX);
            count++;
        }
        return count == 0 ? 0.0 : total / count;
    }

    private static double rowDiff(int width, int[] prev, int[] next, int py, int ny,
                                  int xStart, int xEnd, int stepX) {
        int pOff = py * width;
        int nOff = ny * width;
        long sum = 0L;
        int count = 0;
        for (int x = xStart; x < xEnd; x += stepX) {
            int c1 = prev[pOff + x];
            int c2 = next[nOff + x];
            int dr = ((c1 >> 16) & 0xFF) - ((c2 >> 16) & 0xFF);
            int dg = ((c1 >> 8) & 0xFF) - ((c2 >> 8) & 0xFF);
            int db = (c1 & 0xFF) - (c2 & 0xFF);
            sum += Math.abs(dr) + Math.abs(dg) + Math.abs(db);
            count++;
        }
        return count == 0 ? 0.0 : (double) sum / (count * 3.0);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

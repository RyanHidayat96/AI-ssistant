package com.aissistant.app.execution;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * Pure-Android visual grounding & verification helper:
 * 1) Extracts compact 9x8 grayscale luma grids for Rust dHash screen-delta checks.
 * 2) Renders downscaled JPEG copies with real-pixel coordinate grids so Vision LLMs
 *    can read exact tap coordinates on icons and non-accessibility screens.
 */
public final class ScreenVisualHelper {

    private static final int VISION_MAX_EDGE = 1280;

    private ScreenVisualHelper() { }

    /**
     * Extracts a 9x8 grayscale luma grid (72 bytes) encoded as 144 lowercase hex chars
     * for {@code NativeCore.callString("agent.ui_verify", "computeDhashHex", hex)}.
     */
    public static String extractLuma9x8Hex(File pngFile) {
        if (pngFile == null || !pngFile.isFile() || pngFile.length() < 32) return "";
        Bitmap decoded = null;
        Bitmap tiny = null;
        try {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(pngFile.getAbsolutePath(), probe);
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return "";

            int sample = 1;
            while (probe.outWidth / (sample * 2) >= 128 && probe.outHeight / (sample * 2) >= 128) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decoded = BitmapFactory.decodeFile(pngFile.getAbsolutePath(), opts);
            if (decoded == null) return "";

            tiny = Bitmap.createScaledBitmap(decoded, 9, 8, true);
            int[] pixels = new int[72];
            tiny.getPixels(pixels, 0, 9, 0, 0, 9, 8);
            StringBuilder hex = new StringBuilder(144);
            for (int px : pixels) {
                int r = (px >> 16) & 0xff;
                int g = (px >> 8) & 0xff;
                int b = px & 0xff;
                int luma = ((77 * r) + (150 * g) + (29 * b)) >> 8;
                hex.append(String.format(Locale.US, "%02x", luma & 0xff));
            }
            return hex.toString();
        } catch (Throwable ignored) {
            return "";
        } finally {
            try { if (tiny != null && tiny != decoded && !tiny.isRecycled()) tiny.recycle(); } catch (Throwable ignored) { }
            try { if (decoded != null && !decoded.isRecycled()) decoded.recycle(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Produces a downscaled JPEG visual copy of {@code rawPng} overlaid with a subtle
     * coordinate grid labeled in original real-screen pixel coordinates.
     */
    public static File renderCoordinateGridCopy(File rawPng, File outJpeg) {
        return renderCoordinateGridCopy(rawPng, outJpeg, -1, -1);
    }

    /**
     * Produces a downscaled JPEG visual copy of {@code rawPng} with a 5%/10% real-pixel
     * coordinate grid and optional marker showing where a non-advancing tap landed.
     */
    public static File renderCoordinateGridCopy(File rawPng, File outJpeg, int tapX, int tapY) {
        if (rawPng == null || !rawPng.isFile() || outJpeg == null) return null;
        Bitmap decoded = null;
        Bitmap canvasBmp = null;
        try {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(rawPng.getAbsolutePath(), probe);
            int origW = probe.outWidth;
            int origH = probe.outHeight;
            if (origW <= 0 || origH <= 0) return null;

            boolean tallStitch = origH > origW * 2.5f;
            int maxEdge = tallStitch ? Math.min(2800, Math.max(VISION_MAX_EDGE, origH * 540 / origW)) : VISION_MAX_EDGE;
            int sample = 1;
            while (Math.max(origW, origH) / (sample * 2) >= maxEdge) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decoded = BitmapFactory.decodeFile(rawPng.getAbsolutePath(), opts);
            if (decoded == null) return null;

            int curW = decoded.getWidth();
            int curH = decoded.getHeight();
            float scale = Math.min(1.0f, (float) maxEdge / (float) Math.max(curW, curH));
            int dstW = Math.max(1, Math.round(curW * scale));
            int dstH = Math.max(1, Math.round(curH * scale));

            if (!decoded.isMutable() || dstW != curW || dstH != curH) {
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, dstW, dstH, true);
                canvasBmp = scaled.copy(Bitmap.Config.ARGB_8888, true);
                if (scaled != decoded && !scaled.isRecycled()) scaled.recycle();
            } else {
                canvasBmp = decoded;
            }
            if (canvasBmp == null) return null;

            drawCoordinateGrid(canvasBmp, origW, origH, tapX, tapY);

            File parent = outJpeg.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(outJpeg)) {
                if (!canvasBmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)) return null;
                fos.flush();
            }
            try { outJpeg.setReadable(true, false); } catch (Throwable ignored) { }
            return outJpeg.isFile() && outJpeg.length() > 100 ? outJpeg : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (canvasBmp != null && canvasBmp != decoded && !canvasBmp.isRecycled()) canvasBmp.recycle(); } catch (Throwable ignored) { }
            try { if (decoded != null && !decoded.isRecycled()) decoded.recycle(); } catch (Throwable ignored) { }
        }
    }

    private static void drawCoordinateGrid(Bitmap bmp, int origW, int origH, int tapX, int tapY) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        Canvas c = new Canvas(bmp);

        Paint shadowLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowLine.setColor(Color.argb(72, 0, 0, 0));
        shadowLine.setStrokeWidth(2.2f);

        Paint gridLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        gridLine.setColor(Color.argb(120, 0, 229, 255));
        gridLine.setStrokeWidth(1.2f);

        Paint minorGridLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        minorGridLine.setColor(Color.argb(58, 0, 229, 255));
        minorGridLine.setStrokeWidth(0.9f);

        Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        pillBg.setColor(Color.argb(185, 12, 16, 22));

        Paint minorPillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        minorPillBg.setColor(Color.argb(150, 12, 16, 22));

        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.argb(242, 160, 250, 255));
        float textSize = Math.max(15f, Math.min(22f, w * 0.022f));
        textPaint.setTextSize(textSize);

        Paint minorTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        minorTextPaint.setColor(Color.argb(215, 130, 228, 245));
        float minorTextSize = Math.max(12f, textSize * 0.82f);
        minorTextPaint.setTextSize(minorTextSize);

        // 5% hairline columns & 10% labeled columns along X
        for (int i = 1; i < 20; i++) {
            float vx = (w * i) / 20.0f;
            if ((i & 1) == 1) {
                c.drawLine(vx, 0f, vx, h, minorGridLine);
                continue;
            }
            int realX = Math.round((origW * i) / 20.0f);
            c.drawLine(vx, 0f, vx, h, shadowLine);
            c.drawLine(vx, 0f, vx, h, gridLine);
            String label = String.valueOf(realX);
            float tw = textPaint.measureText(label);
            float bx = Math.max(4f, Math.min(w - tw - 8f, vx - tw / 2f));
            RectF rTop = new RectF(bx - 3f, 4f, bx + tw + 3f, textSize + 9f);
            c.drawRoundRect(rTop, 4f, 4f, pillBg);
            c.drawText(label, bx, textSize + 4f, textPaint);
        }

        // 5% labeled rows along Y (e.g. 134, 267, 401, 534...) so search/toolbars have exact guides
        int rows = h > w ? 20 : 12;
        for (int i = 1; i < rows; i++) {
            float vy = (h * i) / (float) rows;
            int realY = Math.round((origH * i) / (float) rows);
            boolean major = (i & 1) == 0 || rows <= 12;
            if (major) {
                c.drawLine(0f, vy, w, vy, shadowLine);
                c.drawLine(0f, vy, w, vy, gridLine);
            } else {
                c.drawLine(0f, vy, w, vy, minorGridLine);
            }
            Paint pTxt = major ? textPaint : minorTextPaint;
            Paint pBg = major ? pillBg : minorPillBg;
            float sz = major ? textSize : minorTextSize;
            String label = String.valueOf(realY);
            float tw = pTxt.measureText(label);
            float by = Math.max(sz + 8f, Math.min(h - 6f, vy + sz * 0.35f));
            RectF rLeft = new RectF(4f, by - sz + 1f, 10f + tw, by + 5f);
            c.drawRoundRect(rLeft, 4f, 4f, pBg);
            c.drawText(label, 7f, by, pTxt);
        }

        if (tapX >= 0 && tapY >= 0 && origW > 0 && origH > 0) {
            float mx = Math.max(2f, Math.min(w - 2f, (tapX * (float) w) / (float) origW));
            float my = Math.max(2f, Math.min(h - 2f, (tapY * (float) h) / (float) origH));
            Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(3.0f);
            ringPaint.setColor(Color.argb(240, 255, 64, 160));
            c.drawCircle(mx, my, 14f, ringPaint);
            c.drawLine(mx - 20f, my, mx + 20f, my, ringPaint);
            c.drawLine(mx, my - 20f, mx, my + 20f, ringPaint);
            String tag = "MISS " + tapX + "," + tapY;
            float tw = minorTextPaint.measureText(tag);
            float tx = mx + 18f + tw + 8f <= w ? mx + 18f : Math.max(6f, mx - tw - 22f);
            float ty = Math.max(minorTextSize + 10f, Math.min(h - 8f, my - 10f));
            RectF tagBox = new RectF(tx - 4f, ty - minorTextSize, tx + tw + 4f, ty + 5f);
            c.drawRoundRect(tagBox, 4f, 4f, pillBg);
            c.drawText(tag, tx, ty, minorTextPaint);
        }
    }
}

package com.aissistant.app.ui.render;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.style.ReplacementSpan;

/**
 * Antigravity-style inline slash command chip (`[icon] plan`, `[icon] compact`) rendered directly
 * inside the chat composer EditText and sent user message bubbles.
 */
public final class InlineCommandTokenSpan extends ReplacementSpan {
    private final String label;
    private final boolean isCompact;
    private final int iconColor;
    private final int textColor;
    private final int bgColor;
    private final float density;

    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path chevron = new Path();

    public InlineCommandTokenSpan(String label, boolean isCompact, int iconColor,
                                  int textColor, int bgColor, float density) {
        this.label = label == null ? "" : label;
        this.isCompact = isCompact;
        this.iconColor = iconColor;
        this.textColor = textColor;
        this.bgColor = bgColor;
        this.density = density > 0f ? density : 2.5f;
    }

    public String label() {
        return label;
    }

    public boolean isCompact() {
        return isCompact;
    }

    private float dp(float v) {
        return v * density;
    }

    private void syncLabelPaint(Paint source) {
        labelPaint.set(source);
        labelPaint.setColor(textColor);
        labelPaint.setStyle(Paint.Style.FILL);
        Typeface base = source.getTypeface();
        labelPaint.setTypeface(Typeface.create(base, Typeface.BOLD));
        labelPaint.setFakeBoldText(false);
    }

    @Override
    public int getSize(Paint paint, CharSequence text, int start, int end,
                       Paint.FontMetricsInt fm) {
        syncLabelPaint(paint);
        if (fm != null) {
            Paint.FontMetricsInt src = paint.getFontMetricsInt();
            fm.ascent = src.ascent;
            fm.descent = src.descent;
            fm.top = src.top;
            fm.bottom = src.bottom;
            fm.leading = src.leading;
        }
        float leftPad = bgColor != 0 ? dp(4.5f) : dp(1f);
        float rightPad = bgColor != 0 ? dp(5.5f) : dp(2f);
        float iconSize = Math.max(dp(12.5f), paint.getTextSize() * 0.84f);
        float iconGap = dp(4.5f);
        float textW = labelPaint.measureText(label);
        return Math.round(leftPad + iconSize + iconGap + textW + rightPad);
    }

    @Override
    public void draw(Canvas canvas, CharSequence text, int start, int end,
                     float x, int top, int y, int bottom, Paint paint) {
        syncLabelPaint(paint);
        Paint.FontMetrics srcFm = paint.getFontMetrics();
        float leftPad = bgColor != 0 ? dp(4.5f) : dp(1f);
        float rightPad = bgColor != 0 ? dp(5.5f) : dp(2f);
        float iconSize = Math.max(dp(12.5f), paint.getTextSize() * 0.84f);
        float iconGap = dp(4.5f);
        float textW = labelPaint.measureText(label);
        float totalW = leftPad + iconSize + iconGap + textW + rightPad;

        float capCenterY = y + (srcFm.ascent * 0.37f);
        if (bgColor != 0) {
            float bgTop = y + srcFm.ascent - dp(1.5f);
            float bgBottom = y + srcFm.descent * 0.55f + dp(1.5f);
            bgPaint.setColor(bgColor);
            bgPaint.setStyle(Paint.Style.FILL);
            rect.set(x, bgTop, x + totalW, bgBottom);
            float radius = dp(5f);
            canvas.drawRoundRect(rect, radius, radius, bgPaint);
        }

        // Draw crisp rounded-square vector mini icon matching the Antigravity inline token family.
        float iconLeft = x + leftPad;
        float iconTop = capCenterY - (iconSize * 0.5f);
        float stroke = Math.max(1.2f, dp(1.25f));
        rect.set(iconLeft + stroke * 0.5f, iconTop + stroke * 0.5f,
                iconLeft + iconSize - stroke * 0.5f, iconTop + iconSize - stroke * 0.5f);
        iconPaint.setColor(iconColor);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(stroke);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawRoundRect(rect, dp(2.8f), dp(2.8f), iconPaint);

        if (isCompact) {
            // Two inward bars/chevrons representing context compression.
            float cx = iconLeft + iconSize * 0.5f;
            float midY = capCenterY;
            float halfW = iconSize * 0.24f;
            canvas.drawLine(cx - halfW, midY - iconSize * 0.14f, cx + halfW, midY - iconSize * 0.14f, iconPaint);
            canvas.drawLine(cx - halfW, midY + iconSize * 0.14f, cx + halfW, midY + iconSize * 0.14f, iconPaint);
            chevron.reset();
            chevron.moveTo(cx - iconSize * 0.12f, midY - iconSize * 0.30f);
            chevron.lineTo(cx, midY - iconSize * 0.20f);
            chevron.lineTo(cx + iconSize * 0.12f, midY - iconSize * 0.30f);
            canvas.drawPath(chevron, iconPaint);
        } else {
            // List/plan mini icon: two dots + two horizontal lines inside the frame.
            float dotX = iconLeft + iconSize * 0.29f;
            float lineL = iconLeft + iconSize * 0.48f;
            float lineR = iconLeft + iconSize * 0.77f;
            float row1 = iconTop + iconSize * 0.36f;
            float row2 = iconTop + iconSize * 0.64f;
            iconPaint.setStyle(Paint.Style.FILL);
            float dotR = Math.max(1.1f, stroke * 0.62f);
            canvas.drawCircle(dotX, row1, dotR, iconPaint);
            canvas.drawCircle(dotX, row2, dotR, iconPaint);
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeWidth(Math.max(1.1f, stroke * 0.92f));
            canvas.drawLine(lineL, row1, lineR, row1, iconPaint);
            canvas.drawLine(lineL, row2, lineR, row2, iconPaint);
        }

        float textX = iconLeft + iconSize + iconGap;
        canvas.drawText(label, textX, y, labelPaint);
    }
}

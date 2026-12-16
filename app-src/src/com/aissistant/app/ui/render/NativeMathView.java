package com.aissistant.app.ui.render;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.aissistant.app.ui.theme.AppTheme;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure Android SDK native renderer for LaTeX math ASTs produced by {@code ui.markdown::parseMathAst}.
 * Lays out fractions, superscripts/subscripts, square roots, and serif math typography without WebView.
 */
public final class NativeMathView {

    private NativeMathView() { }

    public static View create(final Context context,
                              final String tex,
                              final AppTheme.ThemePalette palette,
                              final AndroidBubbleRenderer.CopyHandler copyHandler) {
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final String cleanTex = tex == null ? "" : tex.trim();

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pal.mathBg);
        bg.setStroke(Math.max(1, dp(context, 1)), pal.mathBorder);
        bg.setCornerRadius(dp(context, 14));
        card.setBackground(bg);
        card.setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 14));

        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);

        LinearLayout centerBox = new LinearLayout(context);
        centerBox.setOrientation(LinearLayout.HORIZONTAL);
        centerBox.setGravity(Gravity.CENTER);

        View equationView = null;
        try {
            String astJson = MarkdownBlockParser.parseMathAst(cleanTex);
            if (astJson != null && !astJson.isEmpty()) {
                JSONObject root = new JSONObject(astJson);
                equationView = buildNode(context, root, pal, 18f);
            }
        } catch (Throwable ignored) { }

        if (equationView == null) {
            String fallback = MarkdownBlockParser.formatInlineMath(cleanTex);
            TextView tv = new TextView(context);
            tv.setText(fallback.isEmpty() ? cleanTex : fallback);
            tv.setTextColor(pal.fgStrong);
            tv.setTextSize(17f);
            tv.setTypeface(Typeface.SERIF, Typeface.NORMAL);
            tv.setGravity(Gravity.CENTER);
            equationView = tv;
        }

        centerBox.addView(equationView, new LinearLayout.LayoutParams(-2, -2));
        HorizontalScrollView.LayoutParams clp = new HorizontalScrollView.LayoutParams(-2, -2);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        scroll.addView(centerBox, clp);
        card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        if (copyHandler != null && !cleanTex.isEmpty()) {
            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); } catch (Throwable ignored) { }
                    copyHandler.copy(cleanTex);
                }
            });
        }
        return card;
    }

    private static View buildNode(Context ctx, JSONObject node, AppTheme.ThemePalette pal, float sp) {
        if (node == null) return emptySpace(ctx);
        String kind = node.optString("kind", "text");
        switch (kind) {
            case "row": {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                JSONArray items = node.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject child = items.optJSONObject(i);
                        if (child != null) {
                            row.addView(buildNode(ctx, child, pal, sp));
                        }
                    }
                }
                return row;
            }
            case "frac": {
                float childSp = Math.max(12f, sp * 0.80f);
                LinearLayout frac = new LinearLayout(ctx);
                frac.setOrientation(LinearLayout.VERTICAL);
                frac.setGravity(Gravity.CENTER_HORIZONTAL);
                frac.setPadding(dp(ctx, 4), 0, dp(ctx, 4), 0);

                View numView = buildNode(ctx, node.optJSONObject("num"), pal, childSp);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
                nlp.bottomMargin = dp(ctx, 2);
                frac.addView(numView, nlp);

                View bar = new View(ctx);
                bar.setBackgroundColor(pal.fgStrong);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, Math.max(2, dp(ctx, 1)));
                blp.topMargin = dp(ctx, 1);
                blp.bottomMargin = dp(ctx, 2);
                frac.addView(bar, blp);

                View denView = buildNode(ctx, node.optJSONObject("den"), pal, childSp);
                frac.addView(denView, new LinearLayout.LayoutParams(-2, -2));
                return frac;
            }
            case "script": {
                LinearLayout wrap = new LinearLayout(ctx);
                wrap.setOrientation(LinearLayout.HORIZONTAL);
                wrap.setGravity(Gravity.CENTER_VERTICAL);

                View baseView = buildNode(ctx, node.optJSONObject("base"), pal, sp);
                wrap.addView(baseView, new LinearLayout.LayoutParams(-2, -2));

                JSONObject supObj = node.optJSONObject("sup");
                JSONObject subObj = node.optJSONObject("sub");
                float scriptSp = Math.max(10f, sp * 0.66f);

                LinearLayout scripts = new LinearLayout(ctx);
                scripts.setOrientation(LinearLayout.VERTICAL);
                scripts.setGravity(Gravity.START);

                if (supObj != null) {
                    View supView = buildNode(ctx, supObj, pal, scriptSp);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
                    slp.bottomMargin = subObj != null ? dp(ctx, 1) : dp(ctx, Math.round(sp * 0.45f));
                    scripts.addView(supView, slp);
                }
                if (subObj != null) {
                    View subView = buildNode(ctx, subObj, pal, scriptSp);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
                    if (supObj == null) {
                        blp.topMargin = dp(ctx, Math.round(sp * 0.45f));
                    }
                    scripts.addView(subView, blp);
                }
                if (scripts.getChildCount() > 0) {
                    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-2, -2);
                    sLp.leftMargin = dp(ctx, 1);
                    sLp.rightMargin = dp(ctx, 1);
                    wrap.addView(scripts, sLp);
                }
                return wrap;
            }
            case "sqrt": {
                LinearLayout wrap = new LinearLayout(ctx);
                wrap.setOrientation(LinearLayout.HORIZONTAL);
                wrap.setGravity(Gravity.CENTER_VERTICAL);

                TextView radical = new TextView(ctx);
                radical.setText("\u221A");
                radical.setTextColor(pal.fgStrong);
                radical.setTextSize(sp * 1.15f);
                radical.setTypeface(Typeface.SERIF, Typeface.NORMAL);
                radical.setIncludeFontPadding(false);
                wrap.addView(radical);

                LinearLayout overWrap = new LinearLayout(ctx);
                overWrap.setOrientation(LinearLayout.VERTICAL);
                View overline = new View(ctx);
                overline.setBackgroundColor(pal.fgStrong);
                overWrap.addView(overline, new LinearLayout.LayoutParams(-1, Math.max(2, dp(ctx, 1))));
                View inner = buildNode(ctx, node.optJSONObject("inner"), pal, Math.max(12f, sp * 0.90f));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-2, -2);
                ilp.topMargin = dp(ctx, 2);
                ilp.leftMargin = dp(ctx, 2);
                ilp.rightMargin = dp(ctx, 3);
                overWrap.addView(inner, ilp);
                wrap.addView(overWrap);
                return wrap;
            }
            case "text":
            default: {
                String value = node.optString("value", "");
                boolean italic = node.optBoolean("italic", false);
                TextView tv = new TextView(ctx);
                tv.setText(value);
                tv.setTextColor(pal.fgStrong);
                tv.setTextSize(sp);
                tv.setTypeface(Typeface.SERIF, italic ? Typeface.ITALIC : Typeface.NORMAL);
                tv.setIncludeFontPadding(false);
                return tv;
            }
        }
    }

    private static View emptySpace(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setText("");
        return tv;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}

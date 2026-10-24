package com.aissistant.app.ui.render;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;

/** Android-only renderer; BubbleViewFactory remains pure Java for host tests. */
public final class AndroidBubbleRenderer {
    public interface TextFormatter { CharSequence format(String text); }
    public interface CopyHandler { void copy(String text); }
    private AndroidBubbleRenderer() { }

    public static View create(Context context, UiMessageItem item, TextFormatter formatter, CopyHandler copyHandler) {
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(item);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP),
                dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP));
        if (spec.backgroundColor != Color.TRANSPARENT) content.setBackground(shape(spec.backgroundColor,
                AppTheme.COLOR_BORDER_SUBTLE, dp(context, spec.cornerRadiusTopLeft), dp(context, spec.cornerRadiusTopRight),
                dp(context, spec.cornerRadiusBottomRight), dp(context, spec.cornerRadiusBottomLeft)));
        if (spec.thinkingResult != null && spec.thinkingResult.hasThinking()) addThinking(context, content, spec.thinkingResult, formatter);
        String body = stripRichBlocks(spec.formattedText);
        if (!body.trim().isEmpty()) addBody(context, content, formatter.format(body), spec.textColor);
        if (spec.tableModel != null && spec.tableModel.columnCount() > 0) addTable(context, content, spec.tableModel);
        for (CodeBlockCardView.CodeBlock code : spec.codeBlocks) addCodeCard(context, content, code, copyHandler);
        if (content.getChildCount() == 0) addBody(context, content, "", spec.textColor);
        return content;
    }

    private static void addThinking(Context context, final LinearLayout parent, final CollapsibleThinkingView.ThinkingResult thinking, TextFormatter formatter) {
        final TextView header = text(context, "Thinking (" + thinking.wordCount() + " words)  ▸", AppTheme.COLOR_TEXT_MUTED, 12, Typeface.BOLD);
        header.setGravity(Gravity.CENTER_VERTICAL); header.setMinHeight(dp(context, AppTheme.MIN_TOUCH_TARGET_DP));
        header.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        header.setBackground(shape(AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_BORDER_SUBTLE,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));
        final TextView detail = text(context, formatter.format(thinking.thoughtText()), AppTheme.COLOR_TEXT_MUTED, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL);
        detail.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8)); detail.setVisibility(View.GONE);
        header.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) {
            boolean open = detail.getVisibility() != View.VISIBLE; detail.setVisibility(open ? View.VISIBLE : View.GONE);
            header.setText("Thinking (" + thinking.wordCount() + " words)  " + (open ? "▾" : "▸"));
        }});
        parent.addView(header, lp(-1, -2, 0, 0, 0, dp(context, 8))); parent.addView(detail, lp(-1, -2, 0, 0, 0, dp(context, 8)));
    }

    private static void addBody(Context context, LinearLayout parent, CharSequence body, int color) {
        TextView text = text(context, body, color, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
        text.setTextIsSelectable(true); text.setLineSpacing(dp(context, 2), 1f); parent.addView(text, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addTable(Context context, LinearLayout parent, TableScrollRenderer.TableModel table) {
        HorizontalScrollView scroll = new HorizontalScrollView(context); scroll.setHorizontalScrollBarEnabled(true);
        LinearLayout box = new LinearLayout(context); box.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        box.setBackground(shape(AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_BORDER_SUBTLE,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));
        TextView values = text(context, table.formatAligned(), AppTheme.COLOR_TEXT_PRIMARY, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL);
        values.setTypeface(Typeface.MONOSPACE);
        values.setTextIsSelectable(true); box.addView(values); scroll.addView(box); parent.addView(scroll, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 8)));
    }

    private static void addCodeCard(Context context, LinearLayout parent, final CodeBlockCardView.CodeBlock code, final CopyHandler copyHandler) {
        LinearLayout card = new LinearLayout(context); card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(shape(AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_BORDER_SUBTLE,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));
        LinearLayout header = new LinearLayout(context); header.setGravity(Gravity.CENTER_VERTICAL); header.setPadding(dp(context, 10), dp(context, 2), dp(context, 6), dp(context, 2));
        header.addView(text(context, code.headerLabel(), AppTheme.COLOR_TEXT_MUTED, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD), new LinearLayout.LayoutParams(0, dp(context, AppTheme.MIN_TOUCH_TARGET_DP), 1));
        TextView copy = text(context, "Copy", AppTheme.COLOR_ACCENT_CYAN, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD); copy.setGravity(Gravity.CENTER);
        copy.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { if (copyHandler != null) copyHandler.copy(code.code()); }});
        header.addView(copy, new LinearLayout.LayoutParams(dp(context, 60), dp(context, AppTheme.MIN_TOUCH_TARGET_DP))); card.addView(header);
        TextView source = text(context, code.code(), AppTheme.COLOR_TEXT_PRIMARY, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL); source.setTypeface(Typeface.MONOSPACE); source.setTextIsSelectable(true);
        source.setPadding(dp(context, 10), 0, dp(context, 10), dp(context, 10)); card.addView(source); parent.addView(card, lp(-1, -2, 0, dp(context, 8), 0, 0));
    }

    private static String stripRichBlocks(String raw) {
        if (raw == null) return "";
        String withoutCode = raw.replaceAll("(?s)```[a-zA-Z0-9_-]*\\r?\\n.*?(?:```|$)", ""); String[] lines = withoutCode.split("\\r?\\n");
        StringBuilder out = new StringBuilder(); boolean table = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i]; boolean start = i + 1 < lines.length && line.trim().startsWith("|") && lines[i + 1].trim().matches("^\\|[ \\t]*:?[-]+:?[ \\t]*(?:\\|[ \\t]*:?[-]+:?[ \\t]*)*\\|[ \\t]*$");
            if (start) table = true; if (table && line.trim().startsWith("|") && line.trim().endsWith("|")) continue; if (table) table = false;
            if (out.length() > 0) out.append('\n'); out.append(line);
        }
        return out.toString().trim();
    }

    private static TextView text(Context context, CharSequence value, int color, int sp, int style) {
        TextView view = new TextView(context); view.setText(value); view.setTextColor(color); view.setTextSize(sp); view.setTypeface(Typeface.DEFAULT, style); view.setIncludeFontPadding(false); return view;
    }
    private static LinearLayout.LayoutParams lp(int width, int height, int left, int top, int right, int bottom) { LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height); params.setMargins(left, top, right, bottom); return params; }
    private static GradientDrawable shape(int fill, int stroke, int tl, int tr, int br, int bl) { GradientDrawable drawable = new GradientDrawable(); drawable.setColor(fill); drawable.setStroke(1, stroke); drawable.setCornerRadii(new float[] {tl, tl, tr, tr, br, br, bl, bl}); return drawable; }
    private static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
}

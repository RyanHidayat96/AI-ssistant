package com.aissistant.app.ui.render;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;

/**
 * Canvas-style full-height artifact & long-response viewer sheet.
 * Displays code with deterministic Rust/Java syntax highlighting and line numbers,
 * or full formatted responses with Copy and Share actions.
 */
public final class CanvasArtifactSheet {

    private CanvasArtifactSheet() { }

    public static void show(final Context context,
                            final AppTheme.ThemePalette palette,
                            final String title,
                            final String content,
                            final String lang,
                            final boolean isCode,
                            final AndroidBubbleRenderer.TextFormatter markdownFormatter,
                            final AndroidBubbleRenderer.CopyHandler copyHandler) {
        if (context == null) return;
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final String raw = content == null ? "" : content;
        final String cleanTitle = (title == null || title.trim().isEmpty())
                ? context.getString(R.string.canvas_title_default)
                : title.trim();

        final Dialog dialog = new Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.setStatusBarColor(pal.bg);
            w.setNavigationBarColor(pal.bg);
        }

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pal.bg);

        // Header Bar
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(pal.drawer);
        header.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));

        TextView closeBtn = actionBtn(context, context.getString(R.string.canvas_close), pal.muted, pal.surfaceElevated);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        header.addView(closeBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));

        TextView titleView = new TextView(context);
        titleView.setText(cleanTitle);
        titleView.setTextColor(pal.fg);
        titleView.setTextSize(15);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.setMargins(dp(context, 10), 0, dp(context, 8), 0);
        header.addView(titleView, tlp);

        TextView shareBtn = actionBtn(context, context.getString(R.string.canvas_share), pal.fg, pal.surfaceElevated);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, cleanTitle);
                    send.putExtra(Intent.EXTRA_TEXT, raw);
                    context.startActivity(Intent.createChooser(send, cleanTitle));
                } catch (Throwable ignored) { }
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, dp(context, 40));
        slp.setMargins(0, 0, dp(context, 6), 0);
        header.addView(shareBtn, slp);

        TextView copyBtn = actionBtn(context, context.getString(R.string.code_copy), pal.onAccent, pal.accent);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (copyHandler != null) copyHandler.copy(raw);
            }
        });
        header.addView(copyBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));

        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(context);
        divider.setBackgroundColor(pal.divider);
        root.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 1))));

        ScrollView verticalScroll = new ScrollView(context);
        verticalScroll.setFillViewport(true);
        LinearLayout bodyContainer = new LinearLayout(context);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 28));

        if (isCode) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackground(box(pal.codeBg, pal.border, dp(context, 12)));
            row.setPadding(dp(context, 10), dp(context, 12), dp(context, 12), dp(context, 12));

            String[] lines = raw.split("\\r?\\n", -1);
            StringBuilder nums = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) nums.append('\n');
                nums.append(i + 1);
            }
            TextView gutter = new TextView(context);
            gutter.setText(nums.toString());
            gutter.setTextColor(pal.synComment);
            gutter.setTextSize(12);
            gutter.setTypeface(Typeface.MONOSPACE);
            gutter.setGravity(Gravity.END);
            gutter.setLineSpacing(dp(context, 2), 1f);
            gutter.setPadding(0, 0, dp(context, 10), 0);
            row.addView(gutter, new LinearLayout.LayoutParams(-2, -2));

            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            hScroll.setHorizontalScrollBarEnabled(true);
            TextView codeView = new TextView(context);
            SpannableString ss = new SpannableString(raw);
            List<MarkdownBlockParser.HighlightSpan> spans = MarkdownBlockParser.highlightCode(lang, raw);
            int maxLen = ss.length();
            for (MarkdownBlockParser.HighlightSpan sp : spans) {
                if (sp.start >= 0 && sp.end <= maxLen && sp.start < sp.end) {
                    ss.setSpan(new ForegroundColorSpan(pal.syntaxColor(sp.kind)),
                            sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            codeView.setText(ss);
            codeView.setTextColor(pal.codeFg);
            codeView.setTextSize(12);
            codeView.setTypeface(Typeface.MONOSPACE);
            codeView.setTextIsSelectable(true);
            codeView.setLineSpacing(dp(context, 2), 1f);
            hScroll.addView(codeView);
            row.addView(hScroll, new LinearLayout.LayoutParams(0, -2, 1f));
            bodyContainer.addView(row, new LinearLayout.LayoutParams(-1, -2));
        } else {
            List<MarkdownBlockParser.Block> blocks = MarkdownBlockParser.parseBlocks(raw);
            if (blocks.isEmpty()) {
                TextView tv = new TextView(context);
                tv.setText(markdownFormatter != null ? markdownFormatter.format(raw) : raw);
                tv.setTextColor(pal.fg);
                tv.setTextSize(15);
                tv.setTextIsSelectable(true);
                tv.setLineSpacing(dp(context, 3), 1f);
                bodyContainer.addView(tv, new LinearLayout.LayoutParams(-1, -2));
            } else {
                AndroidBubbleRenderer.renderBlocksInto(context, bodyContainer, blocks, pal,
                        markdownFormatter, copyHandler, null, null);
            }
        }

        verticalScroll.addView(bodyContainer, new ScrollView.LayoutParams(-1, -2));
        root.addView(verticalScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        dialog.setContentView(root);
        dialog.show();
    }

    private static TextView actionBtn(Context ctx, String label, int textColor, int bgColor) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(12);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0);
        btn.setBackground(box(bgColor, Color.TRANSPARENT, dp(ctx, 18)));
        return btn;
    }

    private static GradientDrawable box(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != Color.TRANSPARENT) d.setStroke(1, stroke);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

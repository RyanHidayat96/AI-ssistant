package com.aissistant.app.ui.render;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;
import java.util.Locale;

/**
 * Android-only interleaved Markdown + Bubble renderer.
 * BubbleViewFactory remains pure Java for host tests.
 */
public final class AndroidBubbleRenderer {
    public interface TextFormatter { CharSequence format(String text); }
    public interface CopyHandler { void copy(String text); }
    public interface ExpandHandler { void expand(String title, String content, String lang, boolean isCode); }
    public interface RunShellHandler { void runShell(String command); }

    private AndroidBubbleRenderer() { }

    public static View create(Context context, UiMessageItem item, TextFormatter formatter, CopyHandler copyHandler) {
        return create(context, item,
                AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id()),
                formatter, copyHandler, null, null);
    }

    public static View create(final Context context,
                              final UiMessageItem item,
                              final AppTheme.ThemePalette palette,
                              final TextFormatter formatter,
                              final CopyHandler copyHandler,
                              final ExpandHandler expandHandler,
                              final RunShellHandler runShellHandler) {
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(item);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);

        boolean isUser = item != null && item.isUser();
        boolean isToolCard = spec.isCardContainer;
        if (isUser) {
            content.setPadding(dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP),
                    dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP));
            content.setBackground(shape(pal.surfaceUser, Color.TRANSPARENT,
                    dp(context, spec.cornerRadiusTopLeft), dp(context, spec.cornerRadiusTopRight),
                    dp(context, spec.cornerRadiusBottomRight), dp(context, spec.cornerRadiusBottomLeft)));
            int maxUserWidth = Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.82f);
            TextView userTv = text(context, item.rawText(), pal.fg, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
            userTv.setTextIsSelectable(true);
            userTv.setLineSpacing(dp(context, 2), 1f);
            userTv.setMaxWidth(maxUserWidth - dp(context, AppTheme.PADDING_BUBBLE_H_DP * 2));
            content.addView(userTv, new LinearLayout.LayoutParams(-2, -2));
            return content;
        }

        if (isToolCard) {
            content.setPadding(dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP),
                    dp(context, AppTheme.PADDING_BUBBLE_H_DP), dp(context, AppTheme.PADDING_BUBBLE_V_DP));
            content.setBackground(shape(pal.surfaceCard, pal.border,
                    dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP),
                    dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));
        } else {
            // Assistant fluid full-width document layout
            content.setPadding(dp(context, 2), dp(context, 4), dp(context, 2), dp(context, 4));
        }

        if (spec.thinkingResult != null && spec.thinkingResult.hasThinking()) {
            long thinkingMs = item != null && item.metadata() != null
                    ? item.metadata().optLong("thinking_ms", 0L) : 0L;
            boolean active = item != null && item.isStreaming() && spec.formattedText.isEmpty();
            addThinking(context, content, spec.thinkingResult, thinkingMs, active, pal, formatter);
        }

        String visible = spec.formattedText;
        if (!visible.trim().isEmpty()) {
            List<MarkdownBlockParser.Block> blocks = MarkdownBlockParser.parseBlocks(visible);
            if (blocks.isEmpty()) {
                CharSequence formatted = formatter != null ? formatter.format(visible) : visible;
                addBody(context, content, formatted, pal.fg, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
            } else {
                renderBlocksInto(context, content, blocks, pal, formatter, copyHandler, expandHandler, runShellHandler);
            }
        }

        if (content.getChildCount() == 0) {
            addBody(context, content, "", pal.fg, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
        }
        return content;
    }

    public static void renderBlocksInto(Context context,
                                        LinearLayout parent,
                                        List<MarkdownBlockParser.Block> blocks,
                                        AppTheme.ThemePalette pal,
                                        TextFormatter formatter,
                                        CopyHandler copyHandler,
                                        ExpandHandler expandHandler,
                                        RunShellHandler runShellHandler) {
        for (int i = 0; i < blocks.size(); i++) {
            MarkdownBlockParser.Block b = blocks.get(i);
            switch (b.type) {
                case HEADING: {
                    int sp = b.level <= 1 ? 19 : (b.level == 2 ? 17 : 15);
                    CharSequence styled = formatter != null ? formatter.format(b.text) : b.text;
                    TextView hv = text(context, styled, pal.fg, sp, Typeface.BOLD);
                    hv.setTextIsSelectable(true);
                    hv.setLineSpacing(dp(context, 2), 1f);
                    parent.addView(hv, lp(-1, -2, 0, i == 0 ? 0 : dp(context, 8), 0, dp(context, 4)));
                    break;
                }
                case PROSE: {
                    CharSequence styled = formatter != null ? formatter.format(b.text) : b.text;
                    TextView pv = text(context, styled, pal.fg, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
                    pv.setTextIsSelectable(true);
                    pv.setLineSpacing(dp(context, 3), 1f);
                    parent.addView(pv, lp(-1, -2, 0, dp(context, 2), 0, dp(context, 4)));
                    break;
                }
                case CODE: {
                    addCodeCard(context, parent, b, pal, copyHandler, expandHandler, runShellHandler);
                    break;
                }
                case TABLE: {
                    addTable(context, parent, b, pal);
                    break;
                }
                case QUOTE: {
                    addQuote(context, parent, b.text, pal, formatter);
                    break;
                }
                case HR: {
                    View line = new View(context);
                    line.setBackgroundColor(pal.divider);
                    parent.addView(line, lp(-1, Math.max(1, dp(context, 1)), 0, dp(context, 8), 0, dp(context, 8)));
                    break;
                }
            }
        }
    }

    private static void addThinking(Context context,
                                    LinearLayout parent,
                                    CollapsibleThinkingView.ThinkingResult thinking,
                                    long thinkingMs,
                                    boolean active,
                                    AppTheme.ThemePalette pal,
                                    TextFormatter formatter) {
        final String baseLabel = MarkdownBlockParser.formatThinkingDuration(thinkingMs, active);

        LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);

        final TextView header = text(context, baseLabel + "  \u25B8", pal.muted, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinHeight(dp(context, 36));
        header.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        header.setBackground(shape(pal.surfaceCard, pal.border,
                dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18)));

        final LinearLayout detailWrap = new LinearLayout(context);
        detailWrap.setOrientation(LinearLayout.HORIZONTAL);
        detailWrap.setVisibility(View.GONE);
        detailWrap.setPadding(dp(context, 4), dp(context, 6), dp(context, 4), dp(context, 4));

        View bar = new View(context);
        bar.setBackgroundColor(pal.border);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(context, 2), -1);
        blp.setMargins(dp(context, 4), dp(context, 2), dp(context, 10), dp(context, 2));
        detailWrap.addView(bar, blp);

        CharSequence thoughtSeq = formatter != null ? formatter.format(thinking.thoughtText()) : thinking.thoughtText();
        TextView detail = text(context, thoughtSeq, pal.muted, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL);
        detail.setTextIsSelectable(true);
        detail.setLineSpacing(dp(context, 2), 1f);
        detailWrap.addView(detail, new LinearLayout.LayoutParams(0, -2, 1f));

        header.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                boolean open = detailWrap.getVisibility() != View.VISIBLE;
                detailWrap.setVisibility(open ? View.VISIBLE : View.GONE);
                header.setText(baseLabel + "  " + (open ? "\u25BE" : "\u25B8"));
            }
        });

        wrap.addView(header, new LinearLayout.LayoutParams(-2, -2));
        wrap.addView(detailWrap, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(wrap, lp(-1, -2, 0, 0, 0, dp(context, 8)));
    }

    private static void addBody(Context context, LinearLayout parent, CharSequence body, int color, int sp, int style) {
        TextView tv = text(context, body, color, sp, style);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(context, 3), 1f);
        parent.addView(tv, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addQuote(Context context, LinearLayout parent, String quoteText,
                                 AppTheme.ThemePalette pal, TextFormatter formatter) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(shape(pal.surfaceCard, Color.TRANSPARENT,
                dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8)));
        box.setPadding(dp(context, 8), dp(context, 8), dp(context, 12), dp(context, 8));

        View bar = new View(context);
        bar.setBackgroundColor(pal.accent);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(context, 3), -1);
        blp.setMargins(0, dp(context, 2), dp(context, 10), dp(context, 2));
        box.addView(bar, blp);

        CharSequence formatted = formatter != null ? formatter.format(quoteText) : quoteText;
        TextView qv = text(context, formatted, pal.muted, AppTheme.TEXT_SIZE_BODY_SP - 1, Typeface.ITALIC);
        qv.setTextIsSelectable(true);
        qv.setLineSpacing(dp(context, 2), 1f);
        box.addView(qv, new LinearLayout.LayoutParams(0, -2, 1f));
        parent.addView(box, lp(-1, -2, 0, dp(context, 6), 0, dp(context, 6)));
    }

    private static void addTable(Context context, LinearLayout parent, MarkdownBlockParser.Block block,
                                 AppTheme.ThemePalette pal) {
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(true);
        scroll.setBackground(shape(pal.surfaceCard, pal.tableBorder,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP),
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));

        TableLayout table = new TableLayout(context);
        table.setPadding(dp(context, 1), dp(context, 1), dp(context, 1), dp(context, 1));

        TableRow headerRow = new TableRow(context);
        headerRow.setBackgroundColor(pal.tableHeaderBg);
        for (int c = 0; c < block.headers.size(); c++) {
            TextView cell = text(context, block.headers.get(c), pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
            cell.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
            cell.setTextIsSelectable(true);
            headerRow.addView(cell);
        }
        table.addView(headerRow);

        for (int r = 0; r < block.rows.size(); r++) {
            View sep = new View(context);
            sep.setBackgroundColor(pal.tableBorder);
            table.addView(sep, new TableLayout.LayoutParams(-1, 1));

            TableRow dataRow = new TableRow(context);
            if (r % 2 == 1) dataRow.setBackgroundColor(pal.toolBg);
            List<String> rowCells = block.rows.get(r);
            for (int c = 0; c < block.headers.size(); c++) {
                String val = c < rowCells.size() ? rowCells.get(c) : "";
                TextView cell = text(context, val, pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.NORMAL);
                cell.setPadding(dp(context, 12), dp(context, 7), dp(context, 12), dp(context, 7));
                cell.setTextIsSelectable(true);
                dataRow.addView(cell);
            }
            table.addView(dataRow);
        }

        scroll.addView(table);
        parent.addView(scroll, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 8)));
    }

    private static void addCodeCard(final Context context,
                                    LinearLayout parent,
                                    final MarkdownBlockParser.Block code,
                                    final AppTheme.ThemePalette pal,
                                    final CopyHandler copyHandler,
                                    final ExpandHandler expandHandler,
                                    final RunShellHandler runShellHandler) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(shape(pal.codeBg, pal.border,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP),
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(shape(pal.codeHeaderBg, Color.TRANSPARENT,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), 0, 0));
        header.setPadding(dp(context, 12), dp(context, 2), dp(context, 6), dp(context, 2));

        TextView langTv = text(context, code.headerLabel(), pal.muted, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        header.addView(langTv, new LinearLayout.LayoutParams(0, dp(context, 40), 1f));

        if (code.shell && runShellHandler != null && !code.code.trim().isEmpty()) {
            TextView runBtn = headerAction(context, context.getString(R.string.code_run), pal.ok);
            runBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { runShellHandler.runShell(code.code); }
            });
            header.addView(runBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));
        }

        if (expandHandler != null) {
            TextView expBtn = headerAction(context, context.getString(R.string.code_expand), pal.muted);
            expBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    expandHandler.expand(code.lang.toUpperCase(Locale.ROOT), code.code, code.lang, true);
                }
            });
            header.addView(expBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));
        }

        TextView copyBtn = headerAction(context, context.getString(R.string.code_copy), pal.accent);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { if (copyHandler != null) copyHandler.copy(code.code); }
        });
        header.addView(copyBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));

        card.addView(header);

        View sep = new View(context);
        sep.setBackgroundColor(pal.divider);
        card.addView(sep, new LinearLayout.LayoutParams(-1, 1));

        HorizontalScrollView hScroll = new HorizontalScrollView(context);
        hScroll.setHorizontalScrollBarEnabled(true);

        SpannableString ss = new SpannableString(code.code);
        List<MarkdownBlockParser.HighlightSpan> spans = MarkdownBlockParser.highlightCode(code.lang, code.code);
        int maxLen = ss.length();
        for (MarkdownBlockParser.HighlightSpan sp : spans) {
            if (sp.start >= 0 && sp.end <= maxLen && sp.start < sp.end) {
                ss.setSpan(new ForegroundColorSpan(pal.syntaxColor(sp.kind)),
                        sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        TextView source = text(context, ss, pal.codeFg, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL);
        source.setTypeface(Typeface.MONOSPACE);
        source.setTextIsSelectable(true);
        source.setLineSpacing(dp(context, 2), 1f);
        source.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 12));
        hScroll.addView(source);

        card.addView(hScroll, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(card, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 8)));
    }

    private static TextView headerAction(Context context, String label, int color) {
        TextView btn = text(context, label, color, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(context, 10), 0, dp(context, 10), 0);
        return btn;
    }

    private static TextView text(Context context, CharSequence value, int color, int sp, int style) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(sp);
        view.setTypeface(Typeface.DEFAULT, style);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static LinearLayout.LayoutParams lp(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.setMargins(left, top, right, bottom);
        return params;
    }

    private static GradientDrawable shape(int fill, int stroke, int tl, int tr, int br, int bl) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        if (stroke != Color.TRANSPARENT) drawable.setStroke(1, stroke);
        drawable.setCornerRadii(new float[] {tl, tl, tr, tr, br, br, bl, bl});
        return drawable;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

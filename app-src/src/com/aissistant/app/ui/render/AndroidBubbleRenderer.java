package com.aissistant.app.ui.render;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineBackgroundSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.ui.model.ToolPresentation;
import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;
import java.util.Locale;

/**
 * Android-only interleaved Markdown + Bubble + Unified Diff + Semantic Tool renderer.
 * BubbleViewFactory and ToolPresentation remain pure Java for host tests.
 */
public final class AndroidBubbleRenderer {
    public interface TextFormatter { CharSequence format(String text); }
    public interface CopyHandler { void copy(String text); }
    public interface ExpandHandler { void expand(String title, String content, String lang, boolean isCode); }
    public interface RunShellHandler { void runShell(String command); }

    private static final int CODE_COLLAPSE_THRESHOLD_LINES = 22;
    private static final int CODE_PREVIEW_LINES = 18;
    private static final int TOOL_PREVIEW_LINES = 16;
    private static final int TOOL_PREVIEW_CHARS = 1800;

    private static final class LineBgSpan implements LineBackgroundSpan {
        private final int bgColor;
        LineBgSpan(int bgColor) { this.bgColor = bgColor; }

        @Override
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int baseline,
                                   int bottom, CharSequence text, int start, int end, int lnum) {
            int oldColor = p.getColor();
            p.setColor(bgColor);
            c.drawRect(left, top, right, bottom, p);
            p.setColor(oldColor);
        }
    }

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
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpecLightweight(item);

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

    /** Semantic mobile card for expanded tool calls (coding diffs, shell debug, UI, REA, teamwork). */
    public static View createToolRow(final Context context,
                                     final ToolPresentation.Entry entry,
                                     final String rawText,
                                     final AppTheme.ThemePalette palette,
                                     final CopyHandler copyHandler,
                                     final ExpandHandler expandHandler) {
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final ToolPresentation.Entry info = entry != null ? entry
                : ToolPresentation.fromToolCall("", null, rawText, 0L);
        final String raw = rawText == null ? "" : rawText;

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(shape(pal.toolBg, info.ok ? pal.border : pal.danger,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP),
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP)));

        // Compact header bar
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(shape(pal.surfaceCard, Color.TRANSPARENT,
                dp(context, AppTheme.RADIUS_CARD_DP), dp(context, AppTheme.RADIUS_CARD_DP), 0, 0));
        header.setPadding(dp(context, 10), dp(context, 4), dp(context, 6), dp(context, 4));

        TextView statusBadge = text(context, info.ok ? "\u2713" : "\u2715",
                info.ok ? pal.ok : pal.danger, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        statusBadge.setPadding(0, 0, dp(context, 6), 0);
        header.addView(statusBadge);

        TextView headline = text(context, info.headline(), pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        headline.setSingleLine(true);
        headline.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(headline, new LinearLayout.LayoutParams(0, -2, 1f));

        if (info.hasDiff && (info.diffAdd > 0 || info.diffDel > 0)) {
            if (info.diffAdd > 0) {
                header.addView(pillBadge(context, "+" + info.diffAdd, pal.diffAddFg, pal.diffAddBg));
            }
            if (info.diffDel > 0) {
                header.addView(pillBadge(context, "-" + info.diffDel, pal.diffDelFg, pal.diffDelBg));
            }
        } else if (!info.detail.isEmpty()) {
            int fg = info.exitCode > 0 ? pal.danger : pal.muted;
            int bg = info.exitCode > 0 ? pal.diffDelBg : pal.surfaceElevated;
            header.addView(pillBadge(context, info.detail, fg, bg));
        }

        String dur = info.durationLabel();
        if (!dur.isEmpty()) {
            TextView durTv = text(context, dur, pal.stamp, AppTheme.TEXT_SIZE_TINY_SP, Typeface.NORMAL);
            durTv.setPadding(dp(context, 6), 0, dp(context, 2), 0);
            header.addView(durTv);
        }

        if (expandHandler != null && !raw.trim().isEmpty()) {
            TextView expBtn = headerAction(context, context.getString(R.string.code_expand), pal.muted);
            expBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String content = info.hasDiff ? ToolPresentation.extractDiffBody(raw) : raw;
                    String lang = info.hasDiff ? "diff" : (ToolPresentation.KIND_SHELL.equals(info.kind) ? "log" : "text");
                    boolean isCode = info.hasDiff || ToolPresentation.KIND_FILE.equals(info.kind)
                            || ToolPresentation.KIND_SHELL.equals(info.kind) || ToolPresentation.KIND_REA.equals(info.kind);
                    expandHandler.expand(info.headline(), content, lang, isCode);
                }
            });
            header.addView(expBtn, new LinearLayout.LayoutParams(-2, dp(context, 34)));
        }

        if (copyHandler != null && !raw.trim().isEmpty()) {
            final TextView copyBtn = headerAction(context, context.getString(R.string.code_copy), pal.accent);
            copyBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    copyHandler.copy(raw);
                    showCopiedFeedback(context, copyBtn, pal);
                }
            });
            header.addView(copyBtn, new LinearLayout.LayoutParams(-2, dp(context, 34)));
        }

        card.addView(header);

        String trimmed = raw.trim();
        boolean commandEchoOnly = trimmed.startsWith("$ ") && trimmed.indexOf('\n') < 0 && "Command".equals(info.verb);
        if (!trimmed.isEmpty() && !commandEchoOnly) {
            View sep = new View(context);
            sep.setBackgroundColor(pal.divider);
            card.addView(sep, new LinearLayout.LayoutParams(-1, 1));

            String displaySource = info.hasDiff ? ToolPresentation.extractDiffBody(raw) : raw;
            PreviewSlice slice = previewLines(displaySource, TOOL_PREVIEW_LINES, TOOL_PREVIEW_CHARS);

            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            hScroll.setHorizontalScrollBarEnabled(true);

            String hlLang = info.hasDiff ? "diff"
                    : (trimmed.startsWith("$ ") ? "sh" : "log");
            CharSequence styled = formatCodeOrDiff(hlLang, slice.preview, pal);
            TextView body = text(context, styled, ToolPresentation.KIND_SHELL.equals(info.kind) && trimmed.startsWith("$ ")
                    ? pal.command : pal.output, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.NORMAL);
            body.setTypeface(Typeface.MONOSPACE);
            body.setTextIsSelectable(true);
            body.setLineSpacing(dp(context, 2), 1f);
            body.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
            hScroll.addView(body);
            card.addView(hScroll, new LinearLayout.LayoutParams(-1, -2));

            if (slice.truncated && expandHandler != null) {
                View fSep = new View(context);
                fSep.setBackgroundColor(pal.divider);
                card.addView(fSep, new LinearLayout.LayoutParams(-1, 1));

                TextView moreBtn = text(context, context.getString(R.string.tool_open_full_output),
                        pal.accent, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
                moreBtn.setGravity(Gravity.CENTER);
                moreBtn.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
                moreBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        String content = info.hasDiff ? ToolPresentation.extractDiffBody(raw) : raw;
                        String lang = info.hasDiff ? "diff" : "log";
                        expandHandler.expand(info.headline(), content, lang, true);
                    }
                });
                card.addView(moreBtn, new LinearLayout.LayoutParams(-1, -2));
            }
        }

        return card;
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
                    addTable(context, parent, b, pal, formatter);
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

    /** Formats code or unified diff spans cleanly for both code cards and Canvas viewer. */
    public static SpannableString formatCodeOrDiff(String lang, String code, AppTheme.ThemePalette pal) {
        String safeCode = code == null ? "" : code;
        SpannableString ss = new SpannableString(safeCode);
        String lk = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT);
        boolean isDiff = "diff".equals(lk) || "patch".equals(lk)
                || (lk.isEmpty() && ToolPresentation.looksLikeUnifiedDiff(safeCode));
        String hlLang = isDiff ? "diff" : lk;

        List<MarkdownBlockParser.HighlightSpan> spans = MarkdownBlockParser.highlightCode(hlLang, safeCode);
        int maxLen = ss.length();
        for (MarkdownBlockParser.HighlightSpan sp : spans) {
            if (sp.start >= 0 && sp.end <= maxLen && sp.start < sp.end) {
                ss.setSpan(new ForegroundColorSpan(pal.syntaxColor(sp.kind)),
                        sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (isDiff) {
                    if ("add".equals(sp.kind)) {
                        ss.setSpan(new LineBgSpan(pal.diffAddBg), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else if ("del".equals(sp.kind)) {
                        ss.setSpan(new LineBgSpan(pal.diffDelBg), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
            }
        }
        return ss;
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
                                 AppTheme.ThemePalette pal, TextFormatter formatter) {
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
            String rawH = block.headers.get(c);
            CharSequence formattedH = formatter != null ? formatter.format(rawH) : rawH;
            TextView cell = text(context, formattedH, pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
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
                CharSequence formattedC = formatter != null ? formatter.format(val) : val;
                TextView cell = text(context, formattedC, pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.NORMAL);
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
        final boolean isDiff = "diff".equals(code.lang) || "patch".equals(code.lang)
                || ("text".equals(code.lang) && ToolPresentation.looksLikeUnifiedDiff(code.code));
        final String effectiveLang = isDiff ? "diff" : code.lang;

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

        if (isDiff) {
            int[] dc = ToolPresentation.countDiffLines(code.code);
            if (dc[0] > 0) header.addView(pillBadge(context, "+" + dc[0], pal.diffAddFg, pal.diffAddBg));
            if (dc[1] > 0) header.addView(pillBadge(context, "-" + dc[1], pal.diffDelFg, pal.diffDelBg));
        }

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
                    expandHandler.expand(effectiveLang.toUpperCase(Locale.ROOT), code.code, effectiveLang, true);
                }
            });
            header.addView(expBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));
        }

        final TextView copyBtn = headerAction(context, context.getString(R.string.code_copy), pal.accent);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                if (copyHandler != null) copyHandler.copy(code.code);
                showCopiedFeedback(context, copyBtn, pal);
            }
        });
        header.addView(copyBtn, new LinearLayout.LayoutParams(-2, dp(context, 40)));

        card.addView(header);

        View sep = new View(context);
        sep.setBackgroundColor(pal.divider);
        card.addView(sep, new LinearLayout.LayoutParams(-1, 1));

        final boolean collapsible = code.lineCount > CODE_COLLAPSE_THRESHOLD_LINES;
        final PreviewSlice initialSlice = collapsible
                ? previewLines(code.code, CODE_PREVIEW_LINES, Integer.MAX_VALUE)
                : new PreviewSlice(code.code, false);

        HorizontalScrollView hScroll = new HorizontalScrollView(context);
        hScroll.setHorizontalScrollBarEnabled(true);

        final SpannableString previewStyled = formatCodeOrDiff(effectiveLang, initialSlice.preview, pal);
        final SpannableString[] fullStyledHolder = new SpannableString[1];

        final TextView source = text(context, previewStyled, pal.codeFg, AppTheme.TEXT_SIZE_CODE_SP, Typeface.NORMAL);
        source.setTypeface(Typeface.MONOSPACE);
        source.setTextIsSelectable(true);
        source.setLineSpacing(dp(context, 2), 1f);
        source.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 12));
        hScroll.addView(source);

        card.addView(hScroll, new LinearLayout.LayoutParams(-1, -2));

        if (collapsible && initialSlice.truncated) {
            View bSep = new View(context);
            bSep.setBackgroundColor(pal.divider);
            card.addView(bSep, new LinearLayout.LayoutParams(-1, 1));

            final boolean[] expanded = new boolean[] { false };
            final TextView toggleBar = text(context,
                    context.getString(R.string.code_show_all_lines, code.lineCount),
                    pal.accent, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
            toggleBar.setGravity(Gravity.CENTER);
            toggleBar.setBackgroundColor(pal.codeHeaderBg);
            toggleBar.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
            toggleBar.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    expanded[0] = !expanded[0];
                    if (expanded[0]) {
                        if (fullStyledHolder[0] == null) {
                            fullStyledHolder[0] = formatCodeOrDiff(effectiveLang, code.code, pal);
                        }
                        source.setText(fullStyledHolder[0]);
                        toggleBar.setText(context.getString(R.string.code_show_less));
                    } else {
                        source.setText(previewStyled);
                        toggleBar.setText(context.getString(R.string.code_show_all_lines, code.lineCount));
                    }
                }
            });
            card.addView(toggleBar, new LinearLayout.LayoutParams(-1, -2));
        }

        parent.addView(card, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 8)));
    }

    private static void showCopiedFeedback(final Context context, final TextView btn, final AppTheme.ThemePalette pal) {
        if (btn == null || context == null) return;
        final CharSequence origText = btn.getText();
        final int origColor = btn.getCurrentTextColor();
        try {
            btn.setText(context.getString(R.string.code_copied));
            btn.setTextColor(pal.ok);
            btn.postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        btn.setText(origText);
                        btn.setTextColor(origColor);
                    } catch (Throwable ignored) { }
                }
            }, 1500L);
        } catch (Throwable ignored) { }
    }

    private static TextView pillBadge(Context context, String label, int fg, int bg) {
        TextView badge = text(context, label, fg, AppTheme.TEXT_SIZE_TINY_SP + 1, Typeface.BOLD);
        badge.setPadding(dp(context, 7), dp(context, 2), dp(context, 7), dp(context, 2));
        badge.setBackground(shape(bg, Color.TRANSPARENT, dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(context, 4), 0, 0, 0);
        badge.setLayoutParams(lp);
        return badge;
    }

    private static final class PreviewSlice {
        final String preview;
        final boolean truncated;
        PreviewSlice(String preview, boolean truncated) {
            this.preview = preview;
            this.truncated = truncated;
        }
    }

    private static PreviewSlice previewLines(String text, int maxLines, int maxChars) {
        if (text == null || text.isEmpty()) return new PreviewSlice("", false);
        int lines = 1;
        int cutIdx = -1;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (i >= maxChars) {
                cutIdx = i;
                break;
            }
            if (text.charAt(i) == '\n') {
                if (lines >= maxLines) {
                    cutIdx = i;
                    break;
                }
                lines++;
            }
        }
        if (cutIdx < 0) return new PreviewSlice(text, false);
        return new PreviewSlice(text.substring(0, cutIdx), true);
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

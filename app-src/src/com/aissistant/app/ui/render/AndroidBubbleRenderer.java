package com.aissistant.app.ui.render;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineBackgroundSpan;
import android.util.LruCache;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.data.AttachmentHelper;
import com.aissistant.app.ui.model.ToolPresentation;
import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android-only interleaved Markdown + Bubble + Unified Diff + Semantic Tool renderer.
 * BubbleViewFactory and ToolPresentation remain pure Java for host tests.
 */
public final class AndroidBubbleRenderer {
    public interface TextFormatter { CharSequence format(String text); }
    public interface CopyHandler { void copy(String text); }
    public interface ExpandHandler { void expand(String title, String content, String lang, boolean isCode); }
    public interface RunShellHandler { void runShell(String command); }
    public interface AttachmentHandler {
        void onOpenImage(String path, String name);
        default void onOpenImageGallery(List<String> paths, List<String> names, int index) {
            if (paths != null && index >= 0 && index < paths.size()) {
                String n = (names != null && index < names.size()) ? names.get(index) : "image.jpg";
                onOpenImage(paths.get(index), n);
            }
        }
        void onOpenFile(String path, String name, String mimeType);
        default void onDownloadImage(String path, String name, Runnable onSaved) { }
        default void onShareImage(String path, String name) { }
        default void onCopyImage(String path, String name) { }
        default void onImageLongPress(View anchor, String path, String name) { }
    }

    private static final int THUMB_CACHE_KB = (int) Math.min(16384L, Math.max(4096L,
            Runtime.getRuntime().maxMemory() / 1024L / 16L));
    private static final LruCache<String, Bitmap> THUMB_CACHE = new LruCache<String, Bitmap>(THUMB_CACHE_KB) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };
    private static final ExecutorService THUMB_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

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
        return create(context, item, palette, formatter, copyHandler, expandHandler, runShellHandler, null);
    }

    public static View create(final Context context,
                              final UiMessageItem item,
                              final AppTheme.ThemePalette palette,
                              final TextFormatter formatter,
                              final CopyHandler copyHandler,
                              final ExpandHandler expandHandler,
                              final RunShellHandler runShellHandler,
                              final AttachmentHandler attachmentHandler) {
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpecLightweight(item);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);

        boolean isUser = item != null && item.isUser();
        boolean isToolCard = spec.isCardContainer;
        if (isUser) {
            content.setPadding(dp(context, 15), dp(context, 11),
                    dp(context, 15), dp(context, 11));
            content.setBackground(shape(pal.surfaceUserBubble, pal.surfaceUserBubbleBorder,
                    dp(context, spec.cornerRadiusTopLeft), dp(context, spec.cornerRadiusTopRight),
                    dp(context, spec.cornerRadiusBottomRight), dp(context, spec.cornerRadiusBottomLeft)));
            int maxUserWidth = Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.82f);
            int maxInnerWidth = maxUserWidth - dp(context, 30);

            JSONArray attachments = item.metadata() != null ? item.metadata().optJSONArray("attachments") : null;
            boolean hasAttachments = attachments != null && attachments.length() > 0;
            if (hasAttachments) {
                addUserAttachments(context, content, attachments, maxInnerWidth, pal, attachmentHandler);
            }

            String caption = item.rawText() == null ? "" : item.rawText();
            if (!caption.trim().isEmpty() || !hasAttachments) {
                TextView userTv = text(context, caption, pal.fgStrong, 15.5f, Typeface.NORMAL);
                userTv.setTextIsSelectable(true);
                userTv.setLineSpacing(dp(context, 3), 1.08f);
                userTv.setMaxWidth(maxInnerWidth);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
                if (hasAttachments) tlp.setMargins(0, dp(context, 8), 0, 0);
                content.addView(userTv, tlp);
            }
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

        JSONArray attachments = item != null && item.metadata() != null ? item.metadata().optJSONArray("attachments") : null;
        if (attachments != null && attachments.length() > 0) {
            int maxAssistantWidth = Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.88f);
            LinearLayout attWrap = new LinearLayout(context);
            attWrap.setOrientation(LinearLayout.VERTICAL);
            addUserAttachments(context, attWrap, attachments, maxAssistantWidth, pal, attachmentHandler,
                    Math.min(maxAssistantWidth, dp(context, 300)), dp(context, 380), true);
            LinearLayout.LayoutParams awlp = new LinearLayout.LayoutParams(-2, -2);
            if (content.getChildCount() > 0) awlp.setMargins(0, dp(context, 8), 0, 0);
            content.addView(attWrap, awlp);
        }

        if (content.getChildCount() == 0) {
            addBody(context, content, "", pal.fg, AppTheme.TEXT_SIZE_BODY_SP, Typeface.NORMAL);
        }
        return content;
    }

    /** Semantic mobile card for expanded tool calls (coding diffs, shell debug, UI, inspect, teamwork). */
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
                            || ToolPresentation.KIND_SHELL.equals(info.kind) || ToolPresentation.KIND_INSPECT.equals(info.kind);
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
                    float sp = b.level <= 1 ? 22f : (b.level == 2 ? 19f : (b.level == 3 ? 16.5f : 15.5f));
                    int topDp = i == 0 ? 2 : (b.level <= 1 ? 20 : (b.level == 2 ? 22 : (b.level == 3 ? 16 : 12)));
                    int botDp = b.level <= 2 ? 8 : 6;
                    CharSequence styled = formatter != null ? formatter.format(b.text) : b.text;
                    TextView hv = text(context, styled, pal.fgStrong, sp, Typeface.BOLD);
                    if (Build.VERSION.SDK_INT >= 21 && b.level <= 2) {
                        hv.setLetterSpacing(-0.015f);
                    }
                    hv.setTextIsSelectable(true);
                    hv.setLineSpacing(dp(context, 2), 1.05f);
                    parent.addView(hv, lp(-1, -2, 0, dp(context, topDp), 0, dp(context, botDp)));
                    break;
                }
                case PROSE: {
                    CharSequence styled = formatter != null ? formatter.format(b.text) : b.text;
                    TextView pv = text(context, styled, pal.fg, 16f, Typeface.NORMAL);
                    pv.setTextIsSelectable(true);
                    enableLinksWithoutBreakingSelection(pv);
                    pv.setLineSpacing(dp(context, 4), 1.12f);
                    parent.addView(pv, lp(-1, -2, 0, 0, 0, dp(context, 10)));
                    break;
                }
                case LIST: {
                    addList(context, parent, b, pal, formatter);
                    break;
                }
                case MATH: {
                    View mv = NativeMathView.create(context, b.tex, pal, copyHandler);
                    parent.addView(mv, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 12)));
                    break;
                }
                case CODE: {
                    addCodeCard(context, parent, b, pal, copyHandler, expandHandler, runShellHandler);
                    break;
                }
                case TABLE: {
                    addTable(context, parent, b, pal, formatter, copyHandler);
                    break;
                }
                case QUOTE: {
                    addQuote(context, parent, b.text, b.callout, pal, formatter);
                    break;
                }
                case HR: {
                    View line = new View(context);
                    line.setBackgroundColor(pal.divider);
                    parent.addView(line, lp(-1, Math.max(1, dp(context, 1)), 0, dp(context, 16), 0, dp(context, 16)));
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
        parent.addView(wrap, lp(-1, -2, 0, 0, 0, dp(context, 12)));
    }

    private static void addBody(Context context, LinearLayout parent, CharSequence body, int color, int sp, int style) {
        TextView tv = text(context, body, color, (float) sp, style);
        tv.setTextIsSelectable(true);
        enableLinksWithoutBreakingSelection(tv);
        tv.setLineSpacing(dp(context, 4), 1.12f);
        parent.addView(tv, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addList(Context context,
                                LinearLayout parent,
                                MarkdownBlockParser.Block block,
                                AppTheme.ThemePalette pal,
                                TextFormatter formatter) {
        if (block.items == null || block.items.isEmpty()) return;
        LinearLayout listWrap = new LinearLayout(context);
        listWrap.setOrientation(LinearLayout.VERTICAL);

        for (int idx = 0; idx < block.items.size(); idx++) {
            MarkdownBlockParser.ListItem item = block.items.get(idx);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);

            int markerColor = item.checked != null
                    ? (item.checked.booleanValue() ? pal.ok : pal.muted)
                    : pal.listMarker;
            float markerSp = block.ordered ? 15f : 16f;
            int markerStyle = (block.ordered || item.checked != null) ? Typeface.BOLD : Typeface.NORMAL;
            TextView markerTv = text(context, item.marker, markerColor, markerSp, markerStyle);
            int minMarkerDp = block.ordered ? Math.max(24, item.marker.length() * 9 + 6) : 18;
            markerTv.setGravity(block.ordered ? Gravity.END : Gravity.CENTER_HORIZONTAL);
            markerTv.setLineSpacing(dp(context, 4), 1.12f);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(context, minMarkerDp), -2);
            mlp.rightMargin = dp(context, 8);
            row.addView(markerTv, mlp);

            CharSequence formatted = formatter != null ? formatter.format(item.text) : item.text;
            TextView bodyTv = text(context, formatted, pal.fg, 16f, Typeface.NORMAL);
            bodyTv.setTextIsSelectable(true);
            enableLinksWithoutBreakingSelection(bodyTv);
            bodyTv.setLineSpacing(dp(context, 4), 1.12f);
            row.addView(bodyTv, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.leftMargin = dp(context, item.depth * 16);
            rlp.bottomMargin = (idx + 1 < block.items.size()) ? dp(context, 6) : 0;
            listWrap.addView(row, rlp);
        }

        parent.addView(listWrap, lp(-1, -2, 0, dp(context, 2), 0, dp(context, 10)));
    }

    private static void addQuote(Context context, LinearLayout parent, String quoteText,
                                 String calloutKind, AppTheme.ThemePalette pal, TextFormatter formatter) {
        String cleanCallout = calloutKind == null ? "" : calloutKind.trim().toLowerCase(Locale.ROOT);
        boolean isCallout = !cleanCallout.isEmpty();
        int[] cColors = isCallout ? pal.calloutColors(cleanCallout) : new int[] { pal.quoteBg, pal.quoteBar };
        int bgColor = cColors[0];
        int barColor = cColors[1];

        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(shape(bgColor, Color.TRANSPARENT,
                dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10)));
        box.setPadding(dp(context, 12), dp(context, 12), dp(context, 14), dp(context, 12));

        View bar = new View(context);
        GradientDrawable barShape = shape(barColor, Color.TRANSPARENT,
                dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 2));
        bar.setBackground(barShape);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(context, 4), -1);
        blp.setMargins(0, dp(context, 2), dp(context, 12), dp(context, 2));
        box.addView(bar, blp);

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        if (isCallout) {
            TextView titleTv = text(context, cleanCallout.toUpperCase(Locale.ROOT), barColor, 12f, Typeface.BOLD);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
            tlp.bottomMargin = dp(context, 4);
            col.addView(titleTv, tlp);
        }

        CharSequence formatted = formatter != null ? formatter.format(quoteText) : quoteText;
        TextView qv = text(context, formatted, pal.fg, 15.5f, Typeface.NORMAL);
        qv.setTextIsSelectable(true);
        enableLinksWithoutBreakingSelection(qv);
        qv.setLineSpacing(dp(context, 4), 1.10f);
        col.addView(qv, new LinearLayout.LayoutParams(-1, -2));

        box.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        parent.addView(box, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 12)));
    }

    private static void addTable(final Context context, LinearLayout parent,
                                 final MarkdownBlockParser.Block block,
                                 final AppTheme.ThemePalette pal, TextFormatter formatter,
                                 final CopyHandler copyHandler) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        int radius = dp(context, AppTheme.RADIUS_CARD_DP);
        card.setBackground(shape(pal.surfaceCard, pal.tableBorder, radius, radius, radius, radius));
        applyRoundedClip(card, radius);

        if (copyHandler != null) {
            LinearLayout topBar = new LinearLayout(context);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setBackgroundColor(pal.tableHeaderBg);
            topBar.setPadding(dp(context, 14), dp(context, 4), dp(context, 8), dp(context, 4));
            TextView labelTv = text(context,
                    block.headers.size() + " cols \u00B7 " + block.rows.size() + " rows",
                    pal.muted, 11f, Typeface.BOLD);
            topBar.addView(labelTv, new LinearLayout.LayoutParams(0, -2, 1f));

            final TextView copyBtn = headerAction(context, context.getString(R.string.code_copy), pal.accent);
            copyBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    copyHandler.copy(toMarkdownTable(block));
                    showCopiedFeedback(context, copyBtn, pal);
                }
            });
            topBar.addView(copyBtn, new LinearLayout.LayoutParams(-2, dp(context, 30)));
            card.addView(topBar);

            View tSep = new View(context);
            tSep.setBackgroundColor(pal.tableBorder);
            card.addView(tSep, new LinearLayout.LayoutParams(-1, 1));
        }

        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(true);
        scroll.setFillViewport(true);

        TableLayout table = new TableLayout(context);
        table.setStretchAllColumns(true);

        TableRow headerRow = new TableRow(context);
        headerRow.setBackgroundColor(pal.tableHeaderBg);
        for (int c = 0; c < block.headers.size(); c++) {
            String rawH = block.headers.get(c);
            CharSequence formattedH = formatter != null ? formatter.format(rawH) : rawH;
            TextView cell = text(context, formattedH, pal.fgStrong, 13f, Typeface.BOLD);
            cell.setGravity(tableGravity(block.alignments, c));
            cell.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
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
                TextView cell = text(context, formattedC, pal.fg, 13.5f, Typeface.NORMAL);
                cell.setGravity(tableGravity(block.alignments, c));
                cell.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
                cell.setTextIsSelectable(true);
                cell.setLineSpacing(dp(context, 2), 1.05f);
                dataRow.addView(cell);
            }
            table.addView(dataRow);
        }

        scroll.addView(table, new HorizontalScrollView.LayoutParams(-2, -2));
        card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(card, lp(-1, -2, 0, dp(context, 8), 0, dp(context, 12)));
    }

    private static int tableGravity(List<String> alignments, int colIdx) {
        if (alignments != null && colIdx >= 0 && colIdx < alignments.size()) {
            String a = alignments.get(colIdx);
            if ("center".equals(a)) return Gravity.CENTER_HORIZONTAL;
            if ("right".equals(a)) return Gravity.END;
        }
        return Gravity.START;
    }

    private static String toMarkdownTable(MarkdownBlockParser.Block block) {
        StringBuilder sb = new StringBuilder();
        sb.append("| ");
        for (int i = 0; i < block.headers.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(block.headers.get(i));
        }
        sb.append(" |\n| ");
        for (int i = 0; i < block.headers.size(); i++) {
            if (i > 0) sb.append(" | ");
            String a = i < block.alignments.size() ? block.alignments.get(i) : "left";
            sb.append("center".equals(a) ? ":---:" : ("right".equals(a) ? "---:" : "---"));
        }
        sb.append(" |");
        for (List<String> row : block.rows) {
            sb.append("\n| ");
            for (int c = 0; c < block.headers.size(); c++) {
                if (c > 0) sb.append(" | ");
                sb.append(c < row.size() ? row.get(c) : "");
            }
            sb.append(" |");
        }
        return sb.toString();
    }

    private static void enableLinksWithoutBreakingSelection(final TextView tv) {
        if (tv == null) return;
        tv.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() != MotionEvent.ACTION_UP) return false;
                if (tv.getSelectionStart() != tv.getSelectionEnd()) return false;
                CharSequence cs = tv.getText();
                if (!(cs instanceof Spanned)) return false;
                Layout layout = tv.getLayout();
                if (layout == null) return false;
                int x = (int) event.getX() - tv.getTotalPaddingLeft() + tv.getScrollX();
                int y = (int) event.getY() - tv.getTotalPaddingTop() + tv.getScrollY();
                int line = layout.getLineForVertical(y);
                int off = layout.getOffsetForHorizontal(line, x);
                ClickableSpan[] spans = ((Spanned) cs).getSpans(off, off, ClickableSpan.class);
                if (spans != null && spans.length > 0) {
                    spans[0].onClick(tv);
                    return true;
                }
                return false;
            }
        });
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

    private static TextView text(Context context, CharSequence value, int color, float sp, int style) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(sp);
        view.setTypeface(Typeface.DEFAULT, style);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static TextView text(Context context, CharSequence value, int color, int sp, int style) {
        return text(context, value, color, (float) sp, style);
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

    private static void addUserAttachments(final Context context,
                                           final LinearLayout parent,
                                           final JSONArray attachments,
                                           final int maxInnerWidth,
                                           final AppTheme.ThemePalette pal,
                                           final AttachmentHandler handler) {
        addUserAttachments(context, parent, attachments, maxInnerWidth, pal, handler,
                Math.min(maxInnerWidth, dp(context, 230)), dp(context, 260), false);
    }

    private static void addUserAttachments(final Context context,
                                           final LinearLayout parent,
                                           final JSONArray attachments,
                                           final int maxInnerWidth,
                                           final AppTheme.ThemePalette pal,
                                           final AttachmentHandler handler,
                                           final int singleMaxW,
                                           final int singleMaxH,
                                           final boolean showDownloadOverlay) {
        final List<JSONObject> images = new ArrayList<>();
        final List<JSONObject> files = new ArrayList<>();
        for (int i = 0; i < attachments.length(); i++) {
            JSONObject obj = attachments.optJSONObject(i);
            if (obj == null) continue;
            String path = obj.optString("path", "").trim();
            if (path.isEmpty()) continue;
            boolean isImg = obj.optBoolean("isImage", AttachmentHelper.isImagePath(path));
            if (isImg) images.add(obj);
            else files.add(obj);
        }

        if (!images.isEmpty()) {
            final List<String> galleryPaths = new ArrayList<>();
            final List<String> galleryNames = new ArrayList<>();
            final int[] imageToGalleryIdx = new int[images.size()];
            for (int i = 0; i < images.size(); i++) {
                JSONObject imgObj = images.get(i);
                String p = imgObj.optString("path", "");
                String n = imgObj.optString("name", "image.jpg");
                if (new File(p).isFile()) {
                    imageToGalleryIdx[i] = galleryPaths.size();
                    galleryPaths.add(p);
                    galleryNames.add(n);
                } else {
                    imageToGalleryIdx[i] = -1;
                }
            }
            if (images.size() == 1) {
                JSONObject img = images.get(0);
                View tile = createImagePreviewView(context, img, Math.min(maxInnerWidth, singleMaxW),
                        singleMaxH, false, showDownloadOverlay, pal, handler,
                        galleryPaths, galleryNames, imageToGalleryIdx[0]);
                parent.addView(tile, new LinearLayout.LayoutParams(-2, -2));
            } else {
                LinearLayout grid = new LinearLayout(context);
                grid.setOrientation(LinearLayout.VERTICAL);
                int gap = dp(context, 6);
                int tileSize = Math.min(dp(context, 118), Math.max(dp(context, 84), (maxInnerWidth - gap) / 2));
                LinearLayout row = null;
                for (int i = 0; i < images.size(); i++) {
                    if (i % 2 == 0) {
                        row = new LinearLayout(context);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
                        if (i > 0) rlp.setMargins(0, gap, 0, 0);
                        grid.addView(row, rlp);
                    }
                    View tile = createImagePreviewView(context, images.get(i), tileSize, tileSize,
                            true, showDownloadOverlay, pal, handler,
                            galleryPaths, galleryNames, imageToGalleryIdx[i]);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(tileSize, tileSize);
                    if (i % 2 == 1) tlp.setMargins(gap, 0, 0, 0);
                    row.addView(tile, tlp);
                }
                parent.addView(grid, new LinearLayout.LayoutParams(-2, -2));
            }
        }

        for (int i = 0; i < files.size(); i++) {
            View card = createFileAttachmentCard(context, files.get(i), maxInnerWidth, pal, handler);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(Math.min(maxInnerWidth, dp(context, 270)), -2);
            if (!images.isEmpty() || i > 0) flp.setMargins(0, dp(context, 6), 0, 0);
            parent.addView(card, flp);
        }
    }

    private static View createImagePreviewView(final Context context,
                                               final JSONObject img,
                                               final int targetW,
                                               final int targetH,
                                               final boolean squareCrop,
                                               final boolean showDownloadOverlay,
                                               final AppTheme.ThemePalette pal,
                                               final AttachmentHandler handler,
                                               final List<String> galleryPaths,
                                               final List<String> galleryNames,
                                               final int galleryIndex) {
        final String path = img.optString("path", "");
        final String name = img.optString("name", "image.jpg");
        final File f = new File(path);
        if (!f.isFile()) {
            return createFileAttachmentCard(context, img, targetW, pal, handler);
        }

        int cornerPx = dp(context, showDownloadOverlay ? 16 : 12);
        final FrameLayout card = new FrameLayout(context);
        card.setBackground(shape(pal.surfaceCard, pal.border, cornerPx, cornerPx, cornerPx, cornerPx));
        applyRoundedClip(card, cornerPx);

        final ImageView iv = new ImageView(context);
        iv.setScaleType(squareCrop ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(!squareCrop);
        if (!squareCrop) {
            iv.setMaxWidth(targetW);
            iv.setMaxHeight(targetH);
            iv.setMinimumWidth(dp(context, 120));
            iv.setMinimumHeight(dp(context, 90));
        }
        iv.setContentDescription(name);
        iv.setClickable(true);
        iv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (handler == null) return;
                if (galleryPaths != null && galleryPaths.size() > 1 && galleryIndex >= 0) {
                    handler.onOpenImageGallery(galleryPaths, galleryNames, galleryIndex);
                } else {
                    handler.onOpenImage(path, name);
                }
            }
        });
        iv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (handler != null) handler.onImageLongPress(v, path, name);
                return true;
            }
        });

        card.addView(iv, new FrameLayout.LayoutParams(
                squareCrop ? targetW : -2, squareCrop ? targetH : -2));
        loadThumbnailAsync(iv, path, Math.max(targetW, targetH));

        if (showDownloadOverlay) {
            int btnSize = dp(context, squareCrop ? 34 : 38);
            int padPx = dp(context, squareCrop ? 7 : 9);
            int marginPx = dp(context, squareCrop ? 6 : 8);

            final ImageButton dlBtn = new ImageButton(context);
            dlBtn.setImageResource(R.drawable.ic_download_20);
            dlBtn.setImageTintList(ColorStateList.valueOf(0xFFF2F4F8));
            dlBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            dlBtn.setPadding(padPx, padPx, padPx, padPx);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setShape(GradientDrawable.OVAL);
            badgeBg.setColor(0xA8111318);
            badgeBg.setStroke(dp(context, 1), 0x33FFFFFF);
            dlBtn.setBackground(badgeBg);
            dlBtn.setContentDescription(context.getString(R.string.a11y_download_image));

            final Runnable onSaved = new Runnable() {
                @Override public void run() {
                    dlBtn.setImageResource(R.drawable.ic_check_16);
                    dlBtn.setImageTintList(ColorStateList.valueOf(pal.ok));
                    MAIN_HANDLER.postDelayed(new Runnable() {
                        @Override public void run() {
                            dlBtn.setImageResource(R.drawable.ic_download_20);
                            dlBtn.setImageTintList(ColorStateList.valueOf(0xFFF2F4F8));
                        }
                    }, 1800L);
                }
            };
            dlBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (handler != null) handler.onDownloadImage(path, name, onSaved);
                }
            });

            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.END);
            dlp.setMargins(marginPx, marginPx, marginPx, marginPx);
            card.addView(dlBtn, dlp);
        }

        return card;
    }

    private static View createFileAttachmentCard(final Context context,
                                                 final JSONObject fileObj,
                                                 final int maxWidth,
                                                 final AppTheme.ThemePalette pal,
                                                 final AttachmentHandler handler) {
        final String path = fileObj.optString("path", "");
        final String name = fileObj.optString("name", "attachment");
        final String mime = fileObj.optString("mime", AttachmentHelper.detectMimeType(name));
        final String badge = fileObj.optString("badge", AttachmentHelper.fileExtensionBadge(name));
        final String sizeLabel = fileObj.optString("sizeLabel", "");
        final String docMeta = fileObj.optString("docMeta", "");

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        card.setBackground(shape(pal.surfaceCard, pal.border, dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12)));
        card.setMinimumHeight(dp(context, 48));

        LinearLayout iconBox = new LinearLayout(context);
        iconBox.setOrientation(LinearLayout.VERTICAL);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setPadding(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6));
        iconBox.setBackground(shape(pal.accentBg, Color.TRANSPARENT, dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8)));

        ImageView fileIc = new ImageView(context);
        fileIc.setImageResource(R.drawable.ic_file_20);
        fileIc.setColorFilter(pal.accent);
        iconBox.addView(fileIc, new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));

        TextView extTv = text(context, badge, pal.accent, AppTheme.TEXT_SIZE_TINY_SP, Typeface.BOLD);
        extTv.setSingleLine(true);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-2, -2);
        elp.setMargins(0, dp(context, 2), 0, 0);
        iconBox.addView(extTv, elp);

        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(dp(context, 42), -2);
        iblp.setMargins(0, 0, dp(context, 10), 0);
        card.addView(iconBox, iblp);

        LinearLayout metaCol = new LinearLayout(context);
        metaCol.setOrientation(LinearLayout.VERTICAL);

        TextView nameTv = text(context, name, pal.fg, AppTheme.TEXT_SIZE_CAPTION_SP, Typeface.BOLD);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        metaCol.addView(nameTv, new LinearLayout.LayoutParams(-1, -2));

        String metaLine = !sizeLabel.isEmpty() ? (sizeLabel + "  \u00b7  " + badge) : badge;
        if (!docMeta.isEmpty()) metaLine = metaLine + "  \u00b7  " + docMeta;
        TextView subTv = text(context, metaLine, pal.muted, AppTheme.TEXT_SIZE_TINY_SP + 1, Typeface.NORMAL);
        subTv.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(context, 2), 0, 0);
        metaCol.addView(subTv, slp);

        LinearLayout.LayoutParams mclp = new LinearLayout.LayoutParams(0, -2, 1f);
        mclp.setMargins(0, 0, dp(context, 6), 0);
        card.addView(metaCol, mclp);

        ImageView openIc = new ImageView(context);
        openIc.setImageResource(R.drawable.ic_open_in_new_20);
        openIc.setColorFilter(pal.muted);
        card.addView(openIc, new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18)));

        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (handler != null) handler.onOpenFile(path, name, mime);
            }
        });
        return card;
    }

    public static void applyRoundedClip(View view, final int radiusPx) {
        if (Build.VERSION.SDK_INT >= 21 && view != null) {
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx);
                }
            });
            view.setClipToOutline(true);
        }
    }

    public static void loadThumbnailAsync(final ImageView target, final String path, final int maxDimPx) {
        if (target == null || path == null || path.isEmpty()) return;
        final int targetPx = Math.max(96, Math.min(720, maxDimPx));
        final String key = path + "@" + targetPx;
        target.setTag(key);
        Bitmap cached = THUMB_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }
        THUMB_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                final Bitmap decoded = decodeSampledBitmap(path, targetPx);
                if (decoded == null) return;
                THUMB_CACHE.put(key, decoded);
                MAIN_HANDLER.post(new Runnable() {
                    @Override public void run() {
                        Object curTag = target.getTag();
                        if (key.equals(curTag) && !decoded.isRecycled()) {
                            target.setImageBitmap(decoded);
                        }
                    }
                });
            }
        });
    }

    private static Bitmap decodeSampledBitmap(String path, int reqMaxPx) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while (w / (sample * 2) >= reqMaxPx || h / (sample * 2) >= reqMaxPx) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Throwable t) {
            return null;
        }
    }
}

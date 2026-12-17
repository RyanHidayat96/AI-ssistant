package com.aissistant.app.ui.render;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.SpannableString;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.ui.model.ToolPresentation;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-height artifact, code, and structured command details viewer sheet.
 * Respects edge-to-edge status/cutout/navigation insets on Android 15+ and renders
 * wrapped or horizontally scrollable code & shell output cards.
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

        final Dialog dialog = createFullDialog(context, pal);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pal.bg);

        final boolean[] wrapState = isCode ? new boolean[] { false } : null;
        final List<Runnable> wrapSyncs = new ArrayList<Runnable>();

        LinearLayout header = buildHeaderBar(context, dialog, pal, cleanTitle, raw, raw, copyHandler,
                wrapState, isCode ? new Runnable() {
                    @Override public void run() {
                        for (int i = 0; i < wrapSyncs.size(); i++) wrapSyncs.get(i).run();
                    }
                } : null);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(context);
        divider.setBackgroundColor(pal.divider);
        root.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 1))));

        ScrollView verticalScroll = new ScrollView(context);
        verticalScroll.setFillViewport(true);
        LinearLayout bodyContainer = new LinearLayout(context);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);

        if (isCode) {
            final FrameLayout codeContainer = new FrameLayout(context);
            final String[] lines = raw.split("\\r?\\n", -1);
            final StringBuilder nums = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) nums.append('\n');
                nums.append(i + 1);
            }
            final SpannableString ss = AndroidBubbleRenderer.formatCodeOrDiff(lang, raw, pal);
            Runnable syncCode = new Runnable() {
                @Override public void run() {
                    codeContainer.removeAllViews();
                    LinearLayout row = new LinearLayout(context);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setBackground(box(pal.codeBg, pal.border, dp(context, 12)));
                    row.setPadding(dp(context, 10), dp(context, 12), dp(context, 12), dp(context, 12));

                    if (wrapState != null && wrapState[0]) {
                        TextView codeView = buildMonospaceCodeView(context, ss, pal, 0);
                        row.addView(codeView, new LinearLayout.LayoutParams(-1, -2));
                    } else {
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
                        TextView codeView = buildMonospaceCodeView(context, ss, pal, 0);
                        hScroll.addView(codeView);
                        row.addView(hScroll, new LinearLayout.LayoutParams(0, -2, 1f));
                    }
                    codeContainer.addView(row, new FrameLayout.LayoutParams(-1, -2));
                }
            };
            syncCode.run();
            wrapSyncs.add(syncCode);
            bodyContainer.addView(codeContainer, new LinearLayout.LayoutParams(-1, -2));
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

        applyEdgeToEdgeInsets(context, root, header, bodyContainer);
        if (!AppSheetDialog.isActivityAlive(context)) return;
        dialog.setContentView(root);
        try {
            dialog.show();
            root.requestApplyInsets();
        } catch (WindowManager.BadTokenException ignored) { }
    }

    /**
     * Structured full-screen inspector for tool & shell command entries.
     * Separates metadata chips, syntax-highlighted command, and output into
     * clean cards with per-card Copy and global line-wrap toggle.
     */
    public static void showToolEntry(final Context context,
                                     final AppTheme.ThemePalette palette,
                                     final ToolPresentation.Entry entry,
                                     final AndroidBubbleRenderer.CopyHandler copyHandler) {
        if (context == null || entry == null || !AppSheetDialog.isActivityAlive(context)) return;
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final String barTitle = context.getString(R.string.canvas_command_title);
        final String cmdText = entry.rawCommand == null ? "" : entry.rawCommand.trim();
        final String outText = entry.rawOutputPreview == null ? "" : entry.rawOutputPreview.trim();
        String bodyDump = "";
        try { bodyDump = entry.inspectBody(); } catch (Throwable ignored) { }
        if (bodyDump == null || bodyDump.trim().isEmpty()) {
            StringBuilder fb = new StringBuilder();
            if (!cmdText.isEmpty()) fb.append("$ ").append(cmdText);
            if (!outText.isEmpty()) {
                if (fb.length() > 0) fb.append("\n\n");
                fb.append(outText);
            }
            if (fb.length() == 0) fb.append(entry.displayHeadline());
            bodyDump = fb.toString();
        }
        final String sharePayload = bodyDump;

        final Dialog dialog = createFullDialog(context, pal);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pal.bg);

        final boolean[] wrapState = new boolean[] { true };
        final List<Runnable> wrapSyncs = new ArrayList<Runnable>();

        LinearLayout header = buildHeaderBar(context, dialog, pal, barTitle, sharePayload, sharePayload,
                copyHandler, wrapState, new Runnable() {
                    @Override public void run() {
                        for (int i = 0; i < wrapSyncs.size(); i++) wrapSyncs.get(i).run();
                    }
                });
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(context);
        divider.setBackgroundColor(pal.divider);
        root.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 1))));

        ScrollView verticalScroll = new ScrollView(context);
        verticalScroll.setFillViewport(true);
        LinearLayout bodyContainer = new LinearLayout(context);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);

        // 1. Metadata summary card
        LinearLayout metaCard = new LinearLayout(context);
        metaCard.setOrientation(LinearLayout.VERTICAL);
        metaCard.setBackground(box(pal.surfaceCard, pal.border, dp(context, 14)));
        metaCard.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));

        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);

        String statusLabel = (entry.ok ? "\u2713 " : "\u2715 ")
                + context.getString(entry.ok ? R.string.canvas_status_completed : R.string.canvas_status_failed);
        chipRow.addView(metaPill(context, statusLabel,
                entry.ok ? pal.ok : pal.danger,
                entry.ok ? pal.diffAddBg : pal.diffDelBg,
                Color.TRANSPARENT, false));

        String verb = entry.displayVerb();
        if (!verb.isEmpty()) {
            chipRow.addView(metaPill(context, verb, pal.fg, pal.surfaceElevated, pal.border, false));
        }

        String dur = entry.durationLabel();
        if (!dur.isEmpty()) {
            chipRow.addView(metaPill(context, dur, pal.muted, pal.surfaceElevated, pal.border, true));
        }

        if (entry.exitCode >= 0) {
            chipRow.addView(metaPill(context, "exit " + entry.exitCode,
                    entry.exitCode == 0 ? pal.muted : pal.danger,
                    entry.exitCode == 0 ? pal.surfaceElevated : pal.diffDelBg,
                    entry.exitCode == 0 ? pal.border : withAlpha(pal.danger, 120), true));
        }

        if (entry.hasDiff && entry.diffAdd > 0) {
            chipRow.addView(metaPill(context, "+" + entry.diffAdd,
                    pal.diffAddFg, pal.diffAddBg, Color.TRANSPARENT, true));
        }
        if (entry.hasDiff && entry.diffDel > 0) {
            chipRow.addView(metaPill(context, "-" + entry.diffDel,
                    pal.diffDelFg, pal.diffDelBg, Color.TRANSPARENT, true));
        }

        chipScroll.addView(chipRow, new HorizontalScrollView.LayoutParams(-2, -2));
        metaCard.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));

        if (!entry.detail.isEmpty() && !entry.hasDiff) {
            TextView detailTv = new TextView(context);
            detailTv.setText(entry.detail);
            detailTv.setTextColor(pal.muted);
            detailTv.setTextSize(12.5f);
            detailTv.setLineSpacing(dp(context, 2), 1f);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.setMargins(0, dp(context, 8), 0, 0);
            metaCard.addView(detailTv, dlp);
        }

        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.setMargins(0, 0, 0, dp(context, 12));
        bodyContainer.addView(metaCard, mlp);

        // 2. Command card
        if (!cmdText.isEmpty()) {
            LinearLayout cmdCard = buildCodeSectionCard(
                    context, pal,
                    context.getString(R.string.canvas_section_command),
                    cmdText, "sh", false, copyHandler, wrapState, wrapSyncs);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, 0, 0, dp(context, 12));
            bodyContainer.addView(cmdCard, clp);
        }

        // 3. Output card
        if (!outText.isEmpty()) {
            boolean isDiff = entry.hasDiff || ToolPresentation.looksLikeUnifiedDiff(outText);
            LinearLayout outCard = buildCodeSectionCard(
                    context, pal,
                    context.getString(R.string.canvas_section_output),
                    outText, isDiff ? "diff" : "", !entry.ok, copyHandler, wrapState, wrapSyncs);
            bodyContainer.addView(outCard, new LinearLayout.LayoutParams(-1, -2));
        }

        // 4. Fallback if neither command nor output preview exists
        if (cmdText.isEmpty() && outText.isEmpty()) {
            TextView fallbackTv = new TextView(context);
            fallbackTv.setText(entry.displayHeadline());
            fallbackTv.setTextColor(pal.fg);
            fallbackTv.setTextSize(14f);
            fallbackTv.setTextIsSelectable(true);
            bodyContainer.addView(fallbackTv, new LinearLayout.LayoutParams(-1, -2));
        }

        verticalScroll.addView(bodyContainer, new ScrollView.LayoutParams(-1, -2));
        root.addView(verticalScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        applyEdgeToEdgeInsets(context, root, header, bodyContainer);
        if (!AppSheetDialog.isActivityAlive(context)) return;
        dialog.setContentView(root);
        try {
            dialog.show();
            root.requestApplyInsets();
        } catch (WindowManager.BadTokenException ignored) { }
    }

    private static Dialog createFullDialog(Context context, AppTheme.ThemePalette pal) {
        Dialog dialog = new Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
                try {
                    WindowInsetsController controller = w.getInsetsController();
                    if (controller != null) {
                        int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        controller.setSystemBarsAppearance(pal.dark ? 0 : lightMask, lightMask);
                    }
                } catch (Throwable ignored) { }
            } else {
                w.setStatusBarColor(pal.drawer);
                w.setNavigationBarColor(pal.bg);
            }
        }
        return dialog;
    }

    private static void applyEdgeToEdgeInsets(final Context context,
                                              final View root,
                                              final View header,
                                              final View bodyContainer) {
        final int hPad = dp(context, 10);
        final int vPad = dp(context, 8);
        final int initialTop = (Build.VERSION.SDK_INT >= 30 ? fallbackStatusBarHeight(context) : 0) + vPad;
        header.setPadding(hPad, initialTop, hPad, vPad);

        final int bodyH = dp(context, 14);
        final int bodyTop = dp(context, 14);
        final int bodyBotBase = dp(context, 28);
        bodyContainer.setPadding(bodyH, bodyTop, bodyH, bodyBotBase);

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @SuppressWarnings("deprecation")
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int topInset = 0;
                int bottomInset = 0;
                if (insets != null) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        Insets top = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                        Insets bot = insets.getInsets(WindowInsets.Type.navigationBars());
                        topInset = top.top;
                        bottomInset = bot.bottom;
                    } else {
                        topInset = insets.getSystemWindowInsetTop();
                        bottomInset = insets.getSystemWindowInsetBottom();
                    }
                }
                header.setPadding(hPad, topInset + vPad, hPad, vPad);
                bodyContainer.setPadding(bodyH, bodyTop, bodyH, bottomInset + bodyBotBase);
                return insets;
            }
        });
    }

    private static int fallbackStatusBarHeight(Context context) {
        int id = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? context.getResources().getDimensionPixelSize(id) : dp(context, 28);
    }

    private static LinearLayout buildHeaderBar(final Context context,
                                             final Dialog dialog,
                                             final AppTheme.ThemePalette pal,
                                             final String title,
                                             final String shareText,
                                             final String copyText,
                                             final AndroidBubbleRenderer.CopyHandler copyHandler,
                                             final boolean[] wrapState,
                                             final Runnable onWrapToggled) {
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(pal.drawer);

        FrameLayout backBtn = iconActionBtn(context, R.drawable.ic_arrow_back_24, 20, pal.fg,
                pal.surfaceElevated, context.getString(R.string.canvas_close));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        header.addView(backBtn, new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40)));

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextColor(pal.fgStrong);
        titleView.setTextSize(16f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.setMargins(dp(context, 8), 0, dp(context, 6), 0);
        header.addView(titleView, tlp);

        if (wrapState != null && onWrapToggled != null) {
            final TextView wrapBtn = new TextView(context);
            wrapBtn.setText(context.getString(R.string.canvas_wrap_lines));
            wrapBtn.setTextSize(11.5f);
            wrapBtn.setTypeface(Typeface.DEFAULT_BOLD);
            wrapBtn.setGravity(Gravity.CENTER);
            wrapBtn.setPadding(dp(context, 10), 0, dp(context, 10), 0);
            styleWrapToggle(context, wrapBtn, pal, wrapState[0]);
            wrapBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    wrapState[0] = !wrapState[0];
                    styleWrapToggle(context, wrapBtn, pal, wrapState[0]);
                    onWrapToggled.run();
                }
            });
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-2, dp(context, 32));
            wlp.setMargins(0, 0, dp(context, 6), 0);
            header.addView(wrapBtn, wlp);
        }

        FrameLayout shareBtn = iconActionBtn(context, R.drawable.ic_share_20, 18, pal.fg,
                pal.surfaceElevated, context.getString(R.string.canvas_share));
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, title);
                    send.putExtra(Intent.EXTRA_TEXT, shareText);
                    context.startActivity(Intent.createChooser(send, title));
                } catch (Throwable ignored) { }
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40));
        slp.setMargins(0, 0, dp(context, 6), 0);
        header.addView(shareBtn, slp);

        final FrameLayout copyBtn = iconActionBtn(context, R.drawable.ic_copy_20, 18, pal.accent,
                pal.accentBg, context.getString(R.string.code_copy));
        final ImageView copyIcon = (ImageView) copyBtn.getChildAt(0);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (copyHandler != null) copyHandler.copy(copyText);
                try {
                    copyIcon.setImageResource(R.drawable.ic_check_16);
                    copyIcon.setColorFilter(pal.ok);
                    copyBtn.postDelayed(new Runnable() {
                        @Override public void run() {
                            try {
                                copyIcon.setImageResource(R.drawable.ic_copy_20);
                                copyIcon.setColorFilter(pal.accent);
                            } catch (Throwable ignored) { }
                        }
                    }, 1400L);
                } catch (Throwable ignored) { }
            }
        });
        header.addView(copyBtn, new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40)));

        return header;
    }

    private static void styleWrapToggle(Context ctx, TextView btn, AppTheme.ThemePalette pal, boolean active) {
        if (active) {
            btn.setTextColor(pal.accent);
            btn.setBackground(box(pal.accentBg, withAlpha(pal.accent, 140), dp(ctx, 16)));
        } else {
            btn.setTextColor(pal.muted);
            btn.setBackground(box(pal.surfaceElevated, pal.border, dp(ctx, 16)));
        }
    }

    private static FrameLayout iconActionBtn(Context ctx, int iconRes, int iconDp,
                                             int iconTint, int bgColor, String contentDesc) {
        FrameLayout btn = new FrameLayout(ctx);
        btn.setContentDescription(contentDesc);
        btn.setBackground(box(bgColor, Color.TRANSPARENT, dp(ctx, 20)));
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(iconTint);
        int sz = dp(ctx, iconDp);
        btn.addView(iv, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));
        return btn;
    }

    private static LinearLayout buildCodeSectionCard(final Context context,
                                                     final AppTheme.ThemePalette pal,
                                                     final String sectionTitle,
                                                     final String bodyText,
                                                     final String lang,
                                                     final boolean errorAccent,
                                                     final AndroidBubbleRenderer.CopyHandler copyHandler,
                                                     final boolean[] wrapState,
                                                     final List<Runnable> wrapSyncs) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        int stroke = errorAccent ? withAlpha(pal.danger, 120) : pal.border;
        card.setBackground(box(pal.codeBg, stroke, dp(context, 14)));

        LinearLayout hdr = new LinearLayout(context);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setBackground(topRoundedBox(pal.codeHeaderBg, dp(context, 14)));
        hdr.setPadding(dp(context, 12), dp(context, 6), dp(context, 8), dp(context, 6));

        int linesCount = bodyText.split("\\r?\\n", -1).length;
        String linesLabel = linesCount == 1
                ? context.getString(R.string.canvas_line_one)
                : context.getString(R.string.canvas_lines_count, linesCount);
        TextView labelTv = new TextView(context);
        labelTv.setText(sectionTitle.toUpperCase(Locale.ROOT) + " \u00b7 " + linesLabel);
        labelTv.setTextColor(pal.muted);
        labelTv.setTextSize(11f);
        labelTv.setTypeface(Typeface.DEFAULT_BOLD);
        labelTv.setSingleLine(true);
        labelTv.setEllipsize(TextUtils.TruncateAt.END);
        hdr.addView(labelTv, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView cardCopyBtn = new TextView(context);
        cardCopyBtn.setText(context.getString(R.string.code_copy));
        cardCopyBtn.setTextColor(pal.accent);
        cardCopyBtn.setTextSize(11.5f);
        cardCopyBtn.setTypeface(Typeface.DEFAULT_BOLD);
        cardCopyBtn.setGravity(Gravity.CENTER);
        cardCopyBtn.setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4));
        cardCopyBtn.setBackground(box(pal.accentBg, Color.TRANSPARENT, dp(context, 14)));
        cardCopyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (copyHandler != null) copyHandler.copy(bodyText);
                final CharSequence orig = cardCopyBtn.getText();
                cardCopyBtn.setText(context.getString(R.string.code_copied));
                cardCopyBtn.setTextColor(pal.ok);
                cardCopyBtn.postDelayed(new Runnable() {
                    @Override public void run() {
                        try {
                            cardCopyBtn.setText(orig);
                            cardCopyBtn.setTextColor(pal.accent);
                        } catch (Throwable ignored) { }
                    }
                }, 1400L);
            }
        });
        hdr.addView(cardCopyBtn, new LinearLayout.LayoutParams(-2, dp(context, 28)));
        card.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

        View sep = new View(context);
        sep.setBackgroundColor(pal.divider);
        card.addView(sep, new LinearLayout.LayoutParams(-1, 1));

        final FrameLayout bodySlot = new FrameLayout(context);
        final CharSequence rendered = (lang != null && !lang.isEmpty())
                ? AndroidBubbleRenderer.formatCodeOrDiff(lang, bodyText, pal)
                : bodyText;

        Runnable syncWrap = new Runnable() {
            @Override public void run() {
                bodySlot.removeAllViews();
                TextView codeView = buildMonospaceCodeView(context, rendered, pal, dp(context, 12));
                if (wrapState != null && wrapState[0]) {
                    bodySlot.addView(codeView, new FrameLayout.LayoutParams(-1, -2));
                } else {
                    HorizontalScrollView hScroll = new HorizontalScrollView(context);
                    hScroll.setHorizontalScrollBarEnabled(true);
                    hScroll.addView(codeView, new HorizontalScrollView.LayoutParams(-2, -2));
                    bodySlot.addView(hScroll, new FrameLayout.LayoutParams(-1, -2));
                }
            }
        };
        syncWrap.run();
        if (wrapSyncs != null) wrapSyncs.add(syncWrap);

        card.addView(bodySlot, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private static TextView buildMonospaceCodeView(Context ctx, CharSequence text,
                                                   AppTheme.ThemePalette pal, int padPx) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(pal.codeFg);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(ctx, 3), 1f);
        if (padPx > 0) tv.setPadding(padPx, padPx, padPx, padPx);
        return tv;
    }

    private static TextView metaPill(Context ctx, String text, int fg, int bg, int stroke, boolean mono) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(11.5f);
        tv.setTypeface(mono ? Typeface.MONOSPACE : Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4));
        tv.setBackground(box(bg, stroke, dp(ctx, 13)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(ctx, 26));
        lp.setMargins(0, 0, dp(ctx, 6), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static GradientDrawable box(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != Color.TRANSPARENT) d.setStroke(1, stroke);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private static GradientDrawable topRoundedBox(int fill, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadii(new float[] {
                radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f
        });
        return d;
    }

    private static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (clamped << 24) | (color & 0x00FFFFFF);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

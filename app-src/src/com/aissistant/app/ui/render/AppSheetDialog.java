package com.aissistant.app.ui.render;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;

/**
 * Unified themed dialog & bottom sheet system following {@link AppTheme.ThemePalette}
 * across OLED Dark, Light Mode, and Accent presets with Android 15 system-bar insets.
 */
public final class AppSheetDialog {

    public interface FormSubmitListener {
        boolean onSubmit(Dialog dialog);
    }

    public interface ChecklistSubmitListener {
        boolean onSubmit(Dialog dialog, boolean[] checked);
    }

    public static final class SheetItem {
        public final int id;
        public final String label;
        public final String subtitle;
        public final int iconRes;
        public final String badge;
        public final boolean destructive;
        public final Runnable onClick;

        public SheetItem(int id, String label, int iconRes, boolean destructive, Runnable onClick) {
            this(id, label, "", iconRes, "", destructive, onClick);
        }

        public SheetItem(int id, String label, String subtitle, int iconRes, String badge,
                         boolean destructive, Runnable onClick) {
            this.id = id;
            this.label = label == null ? "" : label;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.iconRes = iconRes;
            this.badge = badge == null ? "" : badge;
            this.destructive = destructive;
            this.onClick = onClick;
        }
    }

    private AppSheetDialog() { }

    private static AppTheme.ThemePalette safePal(AppTheme.ThemePalette p) {
        return p != null ? p : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
    }

    /** Unwraps Activity and verifies window lifecycle before calling Dialog.show(). */
    public static boolean isActivityAlive(Context context) {
        Context cur = context;
        int depth = 0;
        while (cur instanceof ContextWrapper && depth < 12) {
            if (cur instanceof Activity) {
                Activity a = (Activity) cur;
                if (a.isFinishing()) return false;
                if (Build.VERSION.SDK_INT >= 17 && a.isDestroyed()) return false;
                return true;
            }
            cur = ((ContextWrapper) cur).getBaseContext();
            depth++;
        }
        return false;
    }

    /** Shows any custom view inside a themed bottom sheet or centered modal with proper insets. */
    public static Dialog showCustomSheet(final Context context,
                                         final AppTheme.ThemePalette palette,
                                         final boolean bottomSheet,
                                         final View content,
                                         final DialogInterface.OnCancelListener onCancel,
                                         final DialogInterface.OnDismissListener onDismiss) {
        if (context == null || content == null || !isActivityAlive(context)) return null;
        final AppTheme.ThemePalette pal = safePal(palette);

        final Dialog dialog = new Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(pal.dark ? 0.72f : 0.45f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    bottomSheet ? WindowManager.LayoutParams.MATCH_PARENT : WindowManager.LayoutParams.MATCH_PARENT);
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
        }

        final FrameLayout scrim = new FrameLayout(context);
        scrim.setBackgroundColor(Color.TRANSPARENT);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.cancel(); }
        });

        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);

        if (bottomSheet) {
            card.setBackground(topRoundedBox(pal.drawer, pal.border, dp(context, 22)));
            LinearLayout handleWrap = new LinearLayout(context);
            handleWrap.setGravity(Gravity.CENTER_HORIZONTAL);
            handleWrap.setPadding(0, dp(context, 10), 0, dp(context, 4));
            View handle = new View(context);
            handle.setBackground(roundBox(withAlpha(pal.muted, 95), Color.TRANSPARENT, dp(context, 2)));
            handleWrap.addView(handle, new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4)));
            card.addView(handleWrap, new LinearLayout.LayoutParams(-1, -2));

            final int maxSheetH = Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.86f);
            ScrollView scroll = new ScrollView(context) {
                @Override protected void onMeasure(int wSpec, int hSpec) {
                    super.onMeasure(wSpec, View.MeasureSpec.makeMeasureSpec(maxSheetH, View.MeasureSpec.AT_MOST));
                }
            };
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
            card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            scrim.addView(card, clp);

            scrim.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @SuppressWarnings("deprecation")
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int bottom = 0;
                    int top = 0;
                    if (insets != null) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            bottom = Math.max(
                                    insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                                    insets.getInsets(WindowInsets.Type.ime()).bottom);
                            top = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
                        } else {
                            bottom = insets.getSystemWindowInsetBottom();
                            top = insets.getSystemWindowInsetTop();
                        }
                    }
                    scrim.setPadding(0, top, 0, 0);
                    card.setPadding(0, 0, 0, bottom + dp(context, 12));
                    return insets;
                }
            });
            card.setPadding(0, 0, 0, dp(context, 20));
        } else {
            card.setBackground(roundBox(pal.drawer, pal.border, dp(context, 20)));
            int maxW = Math.min(dp(context, 420),
                    context.getResources().getDisplayMetrics().widthPixels - dp(context, 36));
            final int maxModalH = Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.82f);
            ScrollView scroll = new ScrollView(context) {
                @Override protected void onMeasure(int wSpec, int hSpec) {
                    super.onMeasure(wSpec, View.MeasureSpec.makeMeasureSpec(maxModalH, View.MeasureSpec.AT_MOST));
                }
            };
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
            card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(maxW, -2, Gravity.CENTER);
            scrim.addView(card, clp);

            scrim.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @SuppressWarnings("deprecation")
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int bottom = 0;
                    int top = 0;
                    if (insets != null) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            Insets sb = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                            Insets navIme = insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.ime());
                            top = sb.top;
                            bottom = navIme.bottom;
                        } else {
                            top = insets.getSystemWindowInsetTop();
                            bottom = insets.getSystemWindowInsetBottom();
                        }
                    }
                    scrim.setPadding(dp(context, 16), top + dp(context, 12), dp(context, 16), bottom + dp(context, 12));
                    return insets;
                }
            });
            scrim.setPadding(dp(context, 16), dp(context, 24), dp(context, 16), dp(context, 24));
        }

        if (onCancel != null) dialog.setOnCancelListener(onCancel);
        if (onDismiss != null) dialog.setOnDismissListener(onDismiss);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setContentView(scrim);
        try {
            dialog.show();
            scrim.requestApplyInsets();
            return dialog;
        } catch (WindowManager.BadTokenException ignored) {
            return null;
        }
    }

    public static Dialog showInfo(Context context, AppTheme.ThemePalette palette,
                                  String title, String message, String okLabel) {
        return showConfirm(context, palette, title, message,
                okLabel == null || okLabel.isEmpty() ? context.getString(android.R.string.ok) : okLabel,
                false, null, null, null, null);
    }

    public static Dialog showConfirm(final Context context,
                                     final AppTheme.ThemePalette palette,
                                     final String title,
                                     final String message,
                                     final String positiveLabel,
                                     final boolean destructive,
                                     final String negativeLabel,
                                     final Runnable onPositive,
                                     final Runnable onNegative,
                                     final Runnable onCancel) {
        if (context == null) return null;
        final AppTheme.ThemePalette pal = safePal(palette);
        LinearLayout body = buildModalContainer(context, pal, title, message);

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, -2);
        brLp.setMargins(0, dp(context, 18), 0, 0);

        final Dialog[] holder = new Dialog[1];

        if (negativeLabel != null && !negativeLabel.trim().isEmpty()) {
            TextView negBtn = secondaryButton(context, pal, negativeLabel, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    if (onNegative != null) onNegative.run();
                }
            });
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(context, 44), 1f);
            nlp.setMargins(0, 0, dp(context, 8), 0);
            btnRow.addView(negBtn, nlp);
        }

        String posTxt = (positiveLabel == null || positiveLabel.trim().isEmpty())
                ? context.getString(android.R.string.ok) : positiveLabel;
        View.OnClickListener posClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                if (onPositive != null) onPositive.run();
            }
        };
        TextView posBtn = destructive
                ? dangerButton(context, pal, posTxt, posClick)
                : primaryButton(context, pal, posTxt, posClick);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, dp(context, 44), 1f);
        btnRow.addView(posBtn, plp);
        body.addView(btnRow, brLp);

        holder[0] = showCustomSheet(context, pal, false, body,
                onCancel == null ? null : new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) { onCancel.run(); }
                }, null);
        return holder[0];
    }

    public static Dialog showThreeWay(final Context context,
                                      final AppTheme.ThemePalette palette,
                                      final String title,
                                      final String message,
                                      final String primaryLabel,
                                      final boolean primaryDestructive,
                                      final String secondaryLabel,
                                      final String cancelLabel,
                                      final Runnable onPrimary,
                                      final Runnable onSecondary) {
        if (context == null) return null;
        final AppTheme.ThemePalette pal = safePal(palette);
        LinearLayout body = buildModalContainer(context, pal, title, message);
        final Dialog[] holder = new Dialog[1];

        View.OnClickListener pClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                if (onPrimary != null) onPrimary.run();
            }
        };
        TextView pBtn = primaryDestructive
                ? dangerButton(context, pal, primaryLabel, pClick)
                : primaryButton(context, pal, primaryLabel, pClick);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(context, 44));
        plp.setMargins(0, dp(context, 16), 0, 0);
        body.addView(pBtn, plp);

        if (secondaryLabel != null && !secondaryLabel.trim().isEmpty()) {
            TextView sBtn = secondaryButton(context, pal, secondaryLabel, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    if (onSecondary != null) onSecondary.run();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(context, 44));
            slp.setMargins(0, dp(context, 8), 0, 0);
            body.addView(sBtn, slp);
        }

        if (cancelLabel != null && !cancelLabel.trim().isEmpty()) {
            TextView cBtn = secondaryButton(context, pal, cancelLabel, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].cancel();
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(context, 44));
            clp.setMargins(0, dp(context, 8), 0, 0);
            body.addView(cBtn, clp);
        }

        holder[0] = showCustomSheet(context, pal, false, body, null, null);
        return holder[0];
    }

    public static Dialog showActionSheet(final Context context,
                                         final AppTheme.ThemePalette palette,
                                         final String title,
                                         final String subtitle,
                                         final List<SheetItem> items) {
        if (context == null || items == null) return null;
        final AppTheme.ThemePalette pal = safePal(palette);

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(context, 16), dp(context, 6), dp(context, 16), dp(context, 8));

        final Dialog[] holder = new Dialog[1];

        LinearLayout hdr = new LinearLayout(context);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(context, 4), dp(context, 2), dp(context, 0), dp(context, 10));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(context);
        titleTv.setText(title == null ? "" : title);
        titleTv.setTextColor(pal.fgStrong);
        titleTv.setTextSize(17f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(titleTv);
        if (subtitle != null && !subtitle.trim().isEmpty()) {
            TextView subTv = new TextView(context);
            subTv.setText(subtitle);
            subTv.setTextColor(pal.muted);
            subTv.setTextSize(12.5f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.setMargins(0, dp(context, 2), 0, 0);
            titleCol.addView(subTv, slp);
        }
        hdr.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView closeX = new TextView(context);
        closeX.setText("\u00d7");
        closeX.setTextColor(pal.muted);
        closeX.setTextSize(20f);
        closeX.setGravity(Gravity.CENTER);
        closeX.setContentDescription(context.getString(R.string.common_cancel));
        closeX.setBackground(themeRipple(context, pal, Color.TRANSPARENT, Color.TRANSPARENT, 18));
        closeX.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
            }
        });
        hdr.addView(closeX, new LinearLayout.LayoutParams(dp(context, 36), dp(context, 36)));
        body.addView(hdr);

        for (int i = 0; i < items.size(); i++) {
            final SheetItem item = items.get(i);
            if (item == null) continue;
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(context, 52));
            row.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
            int fill = item.destructive ? pal.diffDelBg : pal.surfaceCard;
            int stroke = item.destructive ? withAlpha(pal.danger, 110) : pal.border;
            row.setBackground(themeRipple(context, pal, fill, stroke, 14));
            row.setClickable(true);
            row.setFocusable(true);

            if (item.iconRes != 0) {
                ImageView iv = new ImageView(context);
                iv.setImageResource(item.iconRes);
                iv.setImageTintList(ColorStateList.valueOf(item.destructive ? pal.danger : pal.accent));
                iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
                ilp.setMargins(0, 0, dp(context, 12), 0);
                row.addView(iv, ilp);
            }

            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView lbl = new TextView(context);
            lbl.setText(item.label);
            lbl.setTextColor(item.destructive ? pal.danger : pal.fg);
            lbl.setTextSize(14.5f);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            col.addView(lbl);
            if (!item.subtitle.isEmpty()) {
                TextView sub = new TextView(context);
                sub.setText(item.subtitle);
                sub.setTextColor(pal.muted);
                sub.setTextSize(12f);
                LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, -2);
                sblp.setMargins(0, dp(context, 2), 0, 0);
                col.addView(sub, sblp);
            }
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

            if (!item.badge.isEmpty()) {
                TextView bdg = new TextView(context);
                bdg.setText(item.badge);
                bdg.setTextColor(pal.muted);
                bdg.setTextSize(11.5f);
                bdg.setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3));
                bdg.setBackground(roundBox(pal.surfaceElevated, pal.border, dp(context, 10)));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
                blp.setMargins(dp(context, 8), 0, 0, 0);
                row.addView(bdg, blp);
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    if (item.onClick != null) item.onClick.run();
                }
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rlp.setMargins(0, dp(context, 8), 0, 0);
            body.addView(row, rlp);
        }

        holder[0] = showCustomSheet(context, pal, true, body, null, null);
        return holder[0];
    }

    public static Dialog showForm(final Context context,
                                  final AppTheme.ThemePalette palette,
                                  final String title,
                                  final String subtitle,
                                  final View formContent,
                                  final String positiveLabel,
                                  final boolean destructive,
                                  final String negativeLabel,
                                  final FormSubmitListener onSubmit,
                                  final Runnable onCancel) {
        if (context == null || formContent == null) return null;
        final AppTheme.ThemePalette pal = safePal(palette);
        LinearLayout body = buildModalContainer(context, pal, title, subtitle);

        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.setMargins(0, dp(context, 12), 0, 0);
        body.addView(formContent, flp);

        final Dialog[] holder = new Dialog[1];

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, -2);
        brLp.setMargins(0, dp(context, 18), 0, 0);

        String negTxt = (negativeLabel == null || negativeLabel.trim().isEmpty())
                ? context.getString(R.string.common_cancel) : negativeLabel;
        TextView negBtn = secondaryButton(context, pal, negTxt, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].cancel();
            }
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(context, 44), 1f);
        nlp.setMargins(0, 0, dp(context, 8), 0);
        btnRow.addView(negBtn, nlp);

        String posTxt = (positiveLabel == null || positiveLabel.trim().isEmpty())
                ? context.getString(R.string.common_save) : positiveLabel;
        View.OnClickListener posClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (onSubmit == null || onSubmit.onSubmit(holder[0])) {
                    if (holder[0] != null) holder[0].dismiss();
                }
            }
        };
        TextView posBtn = destructive
                ? dangerButton(context, pal, posTxt, posClick)
                : primaryButton(context, pal, posTxt, posClick);
        btnRow.addView(posBtn, new LinearLayout.LayoutParams(0, dp(context, 44), 1f));
        body.addView(btnRow, brLp);

        holder[0] = showCustomSheet(context, pal, false, body,
                onCancel == null ? null : new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) { onCancel.run(); }
                }, null);
        return holder[0];
    }

    public static Dialog showChecklist(final Context context,
                                       final AppTheme.ThemePalette palette,
                                       final String title,
                                       final String message,
                                       final String[] labels,
                                       final boolean[] checked,
                                       final String positiveLabel,
                                       final boolean destructive,
                                       final ChecklistSubmitListener onSubmit) {
        if (context == null || labels == null || checked == null) return null;
        final AppTheme.ThemePalette pal = safePal(palette);
        LinearLayout body = buildModalContainer(context, pal, title, message);

        final LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, -2);
        listLp.setMargins(0, dp(context, 12), 0, 0);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
            row.setMinimumHeight(dp(context, 48));

            final android.widget.CheckBox cb = new android.widget.CheckBox(context);
            cb.setChecked(checked[idx]);
            cb.setClickable(false);
            cb.setFocusable(false);
            cb.setButtonTintList(ColorStateList.valueOf(pal.accent));
            row.addView(cb, new LinearLayout.LayoutParams(-2, -2));

            TextView tv = new TextView(context);
            tv.setText(labels[idx]);
            tv.setTextColor(pal.fg);
            tv.setTextSize(13.5f);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
            tlp.setMargins(dp(context, 8), 0, 0, 0);
            row.addView(tv, tlp);

            styleChecklistRow(context, pal, row, checked[idx]);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    checked[idx] = !checked[idx];
                    cb.setChecked(checked[idx]);
                    styleChecklistRow(context, pal, row, checked[idx]);
                }
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rlp.setMargins(0, dp(context, 6), 0, 0);
            list.addView(row, rlp);
        }
        body.addView(list, listLp);

        final Dialog[] holder = new Dialog[1];
        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, -2);
        brLp.setMargins(0, dp(context, 18), 0, 0);

        TextView negBtn = secondaryButton(context, pal, context.getString(R.string.common_cancel), new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].cancel();
            }
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(context, 44), 1f);
        nlp.setMargins(0, 0, dp(context, 8), 0);
        btnRow.addView(negBtn, nlp);

        View.OnClickListener posClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (onSubmit == null || onSubmit.onSubmit(holder[0], checked)) {
                    if (holder[0] != null) holder[0].dismiss();
                }
            }
        };
        TextView posBtn = destructive
                ? dangerButton(context, pal, positiveLabel, posClick)
                : primaryButton(context, pal, positiveLabel, posClick);
        btnRow.addView(posBtn, new LinearLayout.LayoutParams(0, dp(context, 44), 1f));
        body.addView(btnRow, brLp);

        holder[0] = showCustomSheet(context, pal, false, body, null, null);
        return holder[0];
    }

    private static void styleChecklistRow(Context ctx, AppTheme.ThemePalette pal, LinearLayout row, boolean active) {
        row.setBackground(themeRipple(ctx, pal,
                active ? pal.surfaceElevated : pal.surfaceCard,
                active ? pal.accent : pal.border, 12));
    }

    public static LinearLayout buildModalContainer(Context context, AppTheme.ThemePalette pal,
                                                   String title, String message) {
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(context, 20), dp(context, 20), dp(context, 20), dp(context, 18));

        if (title != null && !title.trim().isEmpty()) {
            TextView titleTv = new TextView(context);
            titleTv.setText(title);
            titleTv.setTextColor(pal.fgStrong);
            titleTv.setTextSize(17.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            body.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));
        }

        if (message != null && !message.trim().isEmpty()) {
            TextView msgTv = new TextView(context);
            msgTv.setText(message);
            msgTv.setTextColor(pal.muted);
            msgTv.setTextSize(13.5f);
            msgTv.setLineSpacing(dp(context, 3), 1f);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            if (title != null && !title.trim().isEmpty()) mlp.setMargins(0, dp(context, 8), 0, 0);
            body.addView(msgTv, mlp);
        }
        return body;
    }

    public static EditText styledInput(Context context, AppTheme.ThemePalette pal, String hint) {
        EditText et = new EditText(context);
        et.setHint(hint == null ? "" : hint);
        et.setHintTextColor(pal.muted);
        et.setTextColor(pal.fg);
        et.setTextSize(14f);
        et.setSingleLine(true);
        et.setMinHeight(dp(context, 48));
        et.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
        et.setBackground(roundBox(pal.bg, pal.border, dp(context, 12)));
        return et;
    }

    public static TextView primaryButton(Context context, AppTheme.ThemePalette pal,
                                         String label, View.OnClickListener click) {
        return styledButton(context, pal, label, pal.onAccent, pal.accent, Color.TRANSPARENT, click);
    }

    public static TextView secondaryButton(Context context, AppTheme.ThemePalette pal,
                                           String label, View.OnClickListener click) {
        return styledButton(context, pal, label, pal.fg, pal.surfaceElevated, pal.border, click);
    }

    public static TextView dangerButton(Context context, AppTheme.ThemePalette pal,
                                        String label, View.OnClickListener click) {
        return styledButton(context, pal, label, pal.danger, pal.diffDelBg, withAlpha(pal.danger, 115), click);
    }

    private static TextView styledButton(Context context, AppTheme.ThemePalette pal,
                                         String label, int fg, int bg, int stroke, View.OnClickListener click) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextColor(fg);
        btn.setTextSize(14f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        btn.setBackground(themeRipple(context, pal, bg, stroke, 12));
        btn.setClickable(true);
        btn.setFocusable(true);
        if (click != null) btn.setOnClickListener(click);
        return btn;
    }

    public static Drawable themeRipple(Context context, AppTheme.ThemePalette pal,
                                       int fill, int stroke, int radiusDp) {
        int rippleColor = (pal == null || pal.dark) ? 0x2EFFFFFF : 0x1A000000;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                roundBox(fill, stroke, dp(context, radiusDp)), null);
    }

    public static GradientDrawable roundBox(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != Color.TRANSPARENT && stroke != 0) d.setStroke(1, stroke);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable topRoundedBox(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != Color.TRANSPARENT && stroke != 0) d.setStroke(1, stroke);
        d.setCornerRadii(new float[] {
                radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f
        });
        return d;
    }

    public static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (clamped << 24) | (color & 0x00FFFFFF);
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

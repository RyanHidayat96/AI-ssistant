package com.aissistant.app.ui.render;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;

/**
 * Themed dropdown popup menu replacing platform {@code PopupMenu}.
 * Uses {@link AppTheme.ThemePalette} (OLED Dark & Light Mode), optional leading icons,
 * danger tinting for destructive actions, and edge-safe positioning.
 */
public final class AppPopupMenu {

    public static final class MenuItem {
        public final int id;
        public final String label;
        public final String subtitle;
        public final int iconRes;
        public final boolean destructive;
        public final Runnable onClick;

        public MenuItem(int id, String label, int iconRes, boolean destructive, Runnable onClick) {
            this(id, label, "", iconRes, destructive, onClick);
        }

        public MenuItem(int id, String label, String subtitle, int iconRes, boolean destructive, Runnable onClick) {
            this.id = id;
            this.label = label == null ? "" : label;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.iconRes = iconRes;
            this.destructive = destructive;
            this.onClick = onClick;
        }
    }

    private AppPopupMenu() { }

    public static PopupWindow show(final Context context,
                                   final View anchor,
                                   final AppTheme.ThemePalette palette,
                                   final List<MenuItem> items) {
        if (context == null || anchor == null || items == null || items.isEmpty()) return null;
        if (!anchor.isAttachedToWindow() || anchor.getWindowToken() == null) return null;
        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AppSheetDialog.roundBox(pal.surfaceElevated, pal.border, dp(context, 16)));
        card.setElevation(dp(context, 10));
        card.setPadding(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6));

        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        int menuW = Math.min(screenW - dp(context, 32), dp(context, 248));

        final PopupWindow popup = new PopupWindow(card, menuW, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(context, 10));
        final Runnable[] dismissRef = new Runnable[] {
                new Runnable() {
                    @Override public void run() {
                        try { popup.dismiss(); } catch (Throwable ignored) { }
                    }
                }
        };

        for (int i = 0; i < items.size(); i++) {
            final MenuItem item = items.get(i);
            if (item == null) continue;
            if (item.destructive && i > 0) {
                View div = new View(context);
                div.setBackgroundColor(pal.divider);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 1)));
                dlp.setMargins(dp(context, 8), dp(context, 4), dp(context, 8), dp(context, 4));
                card.addView(div, dlp);
            }

            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(context, 44));
            row.setPadding(dp(context, 10), dp(context, 8), dp(context, 12), dp(context, 8));
            int rowBg = item.destructive ? Color.TRANSPARENT : Color.TRANSPARENT;
            row.setBackground(AppSheetDialog.themeRipple(context, pal, rowBg, Color.TRANSPARENT, 11));
            row.setClickable(true);
            row.setFocusable(true);

            if (item.iconRes != 0) {
                ImageView iv = new ImageView(context);
                iv.setImageResource(item.iconRes);
                iv.setImageTintList(ColorStateList.valueOf(item.destructive ? pal.danger : pal.muted));
                iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18));
                ilp.setMargins(0, 0, dp(context, 10), 0);
                row.addView(iv, ilp);
            }

            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView lbl = new TextView(context);
            lbl.setText(item.label);
            lbl.setTextColor(item.destructive ? pal.danger : pal.fg);
            lbl.setTextSize(14f);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(lbl);

            if (!item.subtitle.isEmpty()) {
                TextView sub = new TextView(context);
                sub.setText(item.subtitle);
                sub.setTextColor(pal.muted);
                sub.setTextSize(11.5f);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(sub);
            }
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (dismissRef[0] != null) dismissRef[0].run();
                    if (item.onClick != null) item.onClick.run();
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        card.measure(
                View.MeasureSpec.makeMeasureSpec(menuW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST));
        int measuredH = card.getMeasuredHeight();

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int x = loc[0] + anchor.getWidth() - menuW;
        x = Math.max(dp(context, 12), Math.min(screenW - menuW - dp(context, 12), x));

        int yBelow = loc[1] + anchor.getHeight() + dp(context, 4);
        int yAbove = loc[1] - measuredH - dp(context, 4);
        int y = (yBelow + measuredH <= screenH - dp(context, 16) || yAbove < dp(context, 24))
                ? yBelow : yAbove;

        try {
            popup.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, y);
        } catch (WindowManager.BadTokenException badToken) {
            try { popup.dismiss(); } catch (Throwable ignored) { }
            if (card.getParent() instanceof ViewGroup) {
                ((ViewGroup) card.getParent()).removeView(card);
            }
            Activity act = unwrapActivity(context);
            if (act == null) act = unwrapActivity(anchor.getContext());
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                return null;
            }
            final Dialog dialog = new Dialog(act);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            dialog.setContentView(card, new ViewGroup.LayoutParams(menuW, ViewGroup.LayoutParams.WRAP_CONTENT));
            Window win = dialog.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams lp = win.getAttributes();
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = x;
                lp.y = y;
                lp.width = menuW;
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                win.setAttributes(lp);
            }
            dismissRef[0] = new Runnable() {
                @Override public void run() {
                    try {
                        if (dialog.isShowing()) dialog.dismiss();
                    } catch (Throwable ignored) { }
                }
            };
            try {
                dialog.show();
            } catch (Throwable ignored) { }
            return null;
        }
        return popup;
    }

    private static Activity unwrapActivity(Context ctx) {
        Context cur = ctx;
        int depth = 0;
        while (cur instanceof ContextWrapper && depth < 12) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
            depth++;
        }
        return null;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

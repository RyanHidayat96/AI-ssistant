package com.aissistant.app.ui.render;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.data.ImageMediaExporter;
import com.aissistant.app.ui.theme.AppTheme;

import java.io.File;

/**
 * Fullscreen immersive image viewer:
 * pinch/double-tap zoom, swipe-down dismiss, translucent top metadata bar,
 * floating bottom action pill (Download, Share, Copy, Open), and image info sheet.
 */
public final class ImageViewerDialog {

    public interface Actions {
        void onDownload(String path, String name, Runnable onSaved);
        void onShare(String path, String name);
        void onCopy(String path, String name);
        void onOpenExternal(String path, String name);
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());

    private ImageViewerDialog() { }

    public static void show(final Context context,
                            final String path,
                            final String name,
                            final AppTheme.ThemePalette palette,
                            final Actions actions) {
        if (context == null || path == null || path.trim().isEmpty()
                || !AppSheetDialog.isActivityAlive(context)) return;
        final File file = new File(path);
        if (!file.isFile()) return;

        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final ImageMediaExporter.ImageInfo info = ImageMediaExporter.probeImage(path, name);
        final String titleText = (info.displayName == null || info.displayName.isEmpty())
                ? file.getName() : info.displayName;

        final Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setStatusBarColor(0xFF000000);
            win.setNavigationBarColor(0xFF000000);
            if (Build.VERSION.SDK_INT >= 30) {
                win.setDecorFitsSystemWindows(false);
            }
        }

        final FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(0xFF000000);

        final ZoomableImageView zoomIv = new ZoomableImageView(context);
        zoomIv.setContentDescription(titleText);
        root.addView(zoomIv, new FrameLayout.LayoutParams(-1, -1));

        // Top translucent gradient bar
        final LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xE0090B10, 0x80090B10, 0x00090B10});
        topBar.setBackground(topGrad);
        final int topPadH = dp(context, 10);
        final int topPadV = dp(context, 14);
        topBar.setPadding(topPadH, topPadV, topPadH, dp(context, 22));

        ImageButton backBtn = chromeIconButton(context, R.drawable.ic_arrow_back_24, 0xFFF2F4F8,
                context.getString(R.string.a11y_close_viewer), new View.OnClickListener() {
                    @Override public void onClick(View v) { dialog.dismiss(); }
                });
        topBar.addView(backBtn);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(context);
        titleTv.setText(titleText);
        titleTv.setTextColor(0xFFF2F4F8);
        titleTv.setTextSize(15);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(titleTv);

        if (info.summary != null && !info.summary.isEmpty()) {
            TextView subTv = new TextView(context);
            subTv.setText(info.summary);
            subTv.setTextColor(0xB8F2F4F8);
            subTv.setTextSize(12);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.setMargins(0, dp(context, 2), 0, 0);
            titleCol.addView(subTv, slp);
        }
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, -2, 1f);
        tclp.setMargins(dp(context, 4), 0, dp(context, 6), 0);
        topBar.addView(titleCol, tclp);

        final ImageButton topDownloadBtn = chromeIconButton(context, R.drawable.ic_download_20, 0xFFF2F4F8,
                context.getString(R.string.a11y_download_image), null);
        topBar.addView(topDownloadBtn);

        final ImageButton moreBtn = chromeIconButton(context, R.drawable.ic_more_vert_24, 0xFFF2F4F8,
                context.getString(R.string.a11y_image_more), null);
        topBar.addView(moreBtn);

        root.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // Bottom thumb-friendly action pill bar
        final FrameLayout bottomWrap = new FrameLayout(context);
        final int botPadH = dp(context, 16);
        final int botPadBottom = dp(context, 20);
        bottomWrap.setPadding(botPadH, dp(context, 10), botPadH, botPadBottom);

        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(context, 8), dp(context, 6), dp(context, 8), dp(context, 6));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xE614171E);
        pillBg.setStroke(dp(context, 1), 0x2EFFFFFF);
        pillBg.setCornerRadius(dp(context, 28));
        pill.setBackground(pillBg);

        final ActionCell downloadCell = createPillAction(context, R.drawable.ic_download_20,
                context.getString(R.string.image_action_download),
                context.getString(R.string.a11y_download_image));
        final ActionCell shareCell = createPillAction(context, R.drawable.ic_share_20,
                context.getString(R.string.image_action_share),
                context.getString(R.string.a11y_share_image));
        final ActionCell copyCell = createPillAction(context, R.drawable.ic_copy_20,
                context.getString(R.string.image_action_copy),
                context.getString(R.string.a11y_copy_image));
        final ActionCell openCell = createPillAction(context, R.drawable.ic_open_in_new_20,
                context.getString(R.string.image_action_open_with),
                context.getString(R.string.attachment_open_external));

        pill.addView(downloadCell.root, new LinearLayout.LayoutParams(-2, -2));
        pill.addView(shareCell.root, new LinearLayout.LayoutParams(-2, -2));
        pill.addView(copyCell.root, new LinearLayout.LayoutParams(-2, -2));
        pill.addView(openCell.root, new LinearLayout.LayoutParams(-2, -2));

        bottomWrap.addView(pill, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(bottomWrap, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        final Runnable markSavedUi = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                topDownloadBtn.setImageResource(R.drawable.ic_check_16);
                topDownloadBtn.setImageTintList(ColorStateList.valueOf(pal.ok));
                downloadCell.icon.setImageResource(R.drawable.ic_check_16);
                downloadCell.icon.setImageTintList(ColorStateList.valueOf(pal.ok));
                UI.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!dialog.isShowing()) return;
                        topDownloadBtn.setImageResource(R.drawable.ic_download_20);
                        topDownloadBtn.setImageTintList(ColorStateList.valueOf(0xFFF2F4F8));
                        downloadCell.icon.setImageResource(R.drawable.ic_download_20);
                        downloadCell.icon.setImageTintList(ColorStateList.valueOf(0xFFF2F4F8));
                    }
                }, 1800L);
            }
        };

        View.OnClickListener downloadClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (actions != null) actions.onDownload(path, titleText, markSavedUi);
            }
        };
        topDownloadBtn.setOnClickListener(downloadClick);
        downloadCell.root.setOnClickListener(downloadClick);

        shareCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (actions != null) actions.onShare(path, titleText);
            }
        });
        copyCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (actions != null) actions.onCopy(path, titleText);
            }
        });
        openCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (actions != null) actions.onOpenExternal(path, titleText);
            }
        });

        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                java.util.ArrayList<AppPopupMenu.MenuItem> items = new java.util.ArrayList<AppPopupMenu.MenuItem>();
                items.add(new AppPopupMenu.MenuItem(1, context.getString(R.string.image_action_info),
                        R.drawable.ic_info_20, false, new Runnable() {
                            @Override public void run() { showInfoDialog(context, path, titleText, pal); }
                        }));
                items.add(new AppPopupMenu.MenuItem(2, context.getString(R.string.attachment_open_external),
                        R.drawable.ic_open_in_new_20, false, new Runnable() {
                            @Override public void run() {
                                if (actions != null) actions.onOpenExternal(path, titleText);
                            }
                        }));
                AppPopupMenu.show(context, v, pal, items);
            }
        });

        final boolean[] chromeVisible = { true };
        zoomIv.setViewerGestureListener(new ZoomableImageView.ViewerGestureListener() {
            @Override public void onSingleTap() {
                chromeVisible[0] = !chromeVisible[0];
                float targetAlpha = chromeVisible[0] ? 1f : 0f;
                int vis = chromeVisible[0] ? View.VISIBLE : View.INVISIBLE;
                if (chromeVisible[0]) {
                    topBar.setVisibility(View.VISIBLE);
                    bottomWrap.setVisibility(View.VISIBLE);
                }
                topBar.animate().alpha(targetAlpha).setDuration(180).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) topBar.setVisibility(vis); }
                }).start();
                bottomWrap.animate().alpha(targetAlpha).setDuration(180).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) bottomWrap.setVisibility(vis); }
                }).start();
            }

            @Override public void onDragProgress(float offsetFraction) {
                int bgAlpha = Math.max(80, Math.round(255 * (1f - offsetFraction * 0.65f)));
                root.setBackgroundColor(Color.argb(bgAlpha, 0, 0, 0));
                float chromeAlpha = chromeVisible[0] ? Math.max(0f, 1f - offsetFraction * 1.8f) : 0f;
                topBar.setAlpha(chromeAlpha);
                bottomWrap.setAlpha(chromeAlpha);
            }

            @Override public void onSwipeDismiss() {
                dialog.dismiss();
            }
        });

        if (Build.VERSION.SDK_INT >= 29) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @SuppressWarnings("deprecation")
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int topInset;
                    int bottomInset;
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets sb = insets.getInsets(WindowInsets.Type.systemBars());
                        topInset = sb.top;
                        bottomInset = sb.bottom;
                    } else {
                        topInset = insets.getSystemWindowInsetTop();
                        bottomInset = insets.getSystemWindowInsetBottom();
                    }
                    topBar.setPadding(topPadH, topPadV + topInset, topPadH, dp(context, 22));
                    bottomWrap.setPadding(botPadH, dp(context, 10), botPadH, botPadBottom + bottomInset);
                    return insets;
                }
            });
        }

        final Bitmap[] loadedRef = new Bitmap[1];
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                Bitmap bm = loadedRef[0];
                loadedRef[0] = null;
                if (bm != null && !bm.isRecycled()) bm.recycle();
            }
        });

        final int maxDim = Math.max(1080, Math.min(2048,
                Math.max(context.getResources().getDisplayMetrics().widthPixels,
                        context.getResources().getDisplayMetrics().heightPixels)));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    BitmapFactory.Options b = new BitmapFactory.Options();
                    b.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(path, b);
                    int sample = 1;
                    while (b.outWidth / (sample * 2) >= maxDim || b.outHeight / (sample * 2) >= maxDim) {
                        sample *= 2;
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    final Bitmap bm = BitmapFactory.decodeFile(path, o);
                    UI.post(new Runnable() {
                        @Override public void run() {
                            if (bm != null && dialog.isShowing()) {
                                loadedRef[0] = bm;
                                zoomIv.setImageBitmap(bm);
                            } else if (bm != null && !bm.isRecycled()) {
                                bm.recycle();
                            }
                        }
                    });
                } catch (Throwable ignored) { }
            }
        }, "img-viewer").start();

        dialog.setContentView(root);
        try {
            dialog.show();
        } catch (WindowManager.BadTokenException ignored) { }
    }

    public static void showInfoDialog(Context context, String path, String name, AppTheme.ThemePalette palette) {
        if (context == null || path == null || path.trim().isEmpty()) return;
        ImageMediaExporter.ImageInfo info = ImageMediaExporter.probeImage(path, name);
        StringBuilder sb = new StringBuilder();
        sb.append(context.getString(R.string.image_info_filename)).append(": ").append(info.displayName).append('\n');
        if (info.width > 0 && info.height > 0) {
            sb.append(context.getString(R.string.image_info_dimensions)).append(": ")
                    .append(info.width).append(" \u00d7 ").append(info.height).append(" px\n");
        }
        if (info.sizeLabel != null && !info.sizeLabel.isEmpty()) {
            sb.append(context.getString(R.string.image_info_size)).append(": ")
                    .append(info.sizeLabel).append(" (").append(info.sizeBytes).append(" B)\n");
        }
        sb.append(context.getString(R.string.image_info_type)).append(": ").append(info.mimeType).append('\n');
        sb.append(context.getString(R.string.image_info_path)).append(": ").append(info.path);

        AppSheetDialog.showInfo(
                context,
                palette,
                context.getString(R.string.image_info_title),
                sb.toString(),
                context.getString(android.R.string.ok));
    }

    private static final class ActionCell {
        final LinearLayout root;
        final ImageView icon;
        ActionCell(LinearLayout root, ImageView icon) {
            this.root = root;
            this.icon = icon;
        }
    }

    private static ActionCell createPillAction(Context context, int iconRes, String label, String a11y) {
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setMinimumWidth(dp(context, 68));
        cell.setMinimumHeight(dp(context, 48));
        cell.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setContentDescription(a11y);

        GradientDrawable rippleShape = new GradientDrawable();
        rippleShape.setColor(Color.TRANSPARENT);
        rippleShape.setCornerRadius(dp(context, 16));
        cell.setBackground(rippleShape);

        ImageView iv = new ImageView(context);
        iv.setImageResource(iconRes);
        iv.setImageTintList(ColorStateList.valueOf(0xFFF2F4F8));
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        cell.addView(iv, new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(0xE6F2F4F8);
        tv.setTextSize(11);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.setMargins(0, dp(context, 4), 0, 0);
        cell.addView(tv, tlp);

        return new ActionCell(cell, iv);
    }

    private static ImageButton chromeIconButton(Context context, int iconRes, int tint, String a11y,
                                              View.OnClickListener listener) {
        ImageButton btn = new ImageButton(context);
        btn.setImageResource(iconRes);
        btn.setImageTintList(ColorStateList.valueOf(tint));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.TRANSPARENT);
        bg.setShape(GradientDrawable.OVAL);
        btn.setBackground(bg);
        btn.setContentDescription(a11y);
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));
        if (listener != null) btn.setOnClickListener(listener);
        return btn;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

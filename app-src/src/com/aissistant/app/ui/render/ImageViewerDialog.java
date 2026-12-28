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
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;

import com.aissistant.app.R;
import com.aissistant.app.data.ImageMediaExporter;
import com.aissistant.app.ui.model.ImageGalleryModel;
import com.aissistant.app.ui.theme.AppTheme;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fullscreen immersive image viewer & swipeable multi-image gallery:
 * horizontal paging with smooth snap (zero AndroidX dependency), pinch/double-tap zoom,
 * swipe-down dismiss, translucent top metadata bar, page counter pill, floating bottom action
 * pill (Download, Share, Copy, Open), and image info sheet.
 */
public final class ImageViewerDialog {

    public interface Actions {
        void onDownload(String path, String name, Runnable onSaved);
        void onShare(String path, String name);
        void onCopy(String path, String name);
        void onOpenExternal(String path, String name);
    }

    private interface OnPageChangedListener {
        void onPageChanged(int newIndex, int previousIndex);
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());

    private ImageViewerDialog() { }

    public static void show(final Context context,
                            final String path,
                            final String name,
                            final AppTheme.ThemePalette palette,
                            final Actions actions) {
        if (path == null || path.trim().isEmpty()) return;
        showGallery(context, Collections.singletonList(new ImageGalleryModel.Item(path, name)),
                0, palette, actions);
    }

    public static void showGallery(final Context context,
                                   final List<ImageGalleryModel.Item> items,
                                   final int initialIndex,
                                   final AppTheme.ThemePalette palette,
                                   final Actions actions) {
        if (context == null || items == null || items.isEmpty()
                || !AppSheetDialog.isActivityAlive(context)) return;

        final ArrayList<ImageGalleryModel.Item> valid = new ArrayList<ImageGalleryModel.Item>();
        int startIndex = 0;
        for (int i = 0; i < items.size(); i++) {
            ImageGalleryModel.Item it = items.get(i);
            if (it == null || it.path.trim().isEmpty()) continue;
            File f = new File(it.path);
            if (!f.isFile()) continue;
            if (i == initialIndex) startIndex = valid.size();
            String safeName = (it.name == null || it.name.trim().isEmpty()) ? f.getName() : it.name;
            valid.add(new ImageGalleryModel.Item(it.path, safeName));
        }
        if (valid.isEmpty()) return;
        startIndex = ImageGalleryModel.clampIndex(startIndex, valid.size());

        final AppTheme.ThemePalette pal = palette != null
                ? palette : AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, AppTheme.AccentPreset.EMERALD.id());
        final int count = valid.size();
        final ImageMediaExporter.ImageInfo[] infos = new ImageMediaExporter.ImageInfo[count];
        final String[] titles = new String[count];
        final Bitmap[] loadedBitmaps = new Bitmap[count];
        final boolean[] loadingFlags = new boolean[count];
        final int[] activeIdx = { startIndex };

        final ImageMediaExporter.ImageInfo firstInfo = getOrProbeInfo(valid, infos, titles, startIndex);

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

        final ZoomableImageView[] pages = new ZoomableImageView[count];
        final HorizontalGalleryPager pager = new HorizontalGalleryPager(context, pages, startIndex);
        for (int i = 0; i < count; i++) {
            ZoomableImageView zoomIv = new ZoomableImageView(context);
            zoomIv.setContentDescription(valid.get(i).name);
            pages[i] = zoomIv;
            pager.addView(zoomIv, new ViewGroup.LayoutParams(-1, -1));
        }
        root.addView(pager, new FrameLayout.LayoutParams(-1, -1));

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
        final TextView titleTv = new TextView(context);
        titleTv.setText(titles[startIndex]);
        titleTv.setTextColor(0xFFF2F4F8);
        titleTv.setTextSize(15);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(titleTv);

        final TextView subTv = new TextView(context);
        subTv.setText(firstInfo.summary == null ? "" : firstInfo.summary);
        subTv.setVisibility(firstInfo.summary == null || firstInfo.summary.isEmpty() ? View.GONE : View.VISIBLE);
        subTv.setTextColor(0xB8F2F4F8);
        subTv.setTextSize(12);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(context, 2), 0, 0);
        titleCol.addView(subTv, slp);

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

        // Bottom container: optional page counter pill + thumb-friendly action pill bar
        final LinearLayout bottomWrap = new LinearLayout(context);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        final int botPadH = dp(context, 16);
        final int botPadBottom = dp(context, 20);
        bottomWrap.setPadding(botPadH, dp(context, 10), botPadH, botPadBottom);

        final TextView counterPill = new TextView(context);
        if (count > 1) {
            counterPill.setText(ImageGalleryModel.formatCounter(startIndex, count));
            counterPill.setTextColor(0xFFF2F4F8);
            counterPill.setTextSize(12);
            counterPill.setTypeface(null, Typeface.BOLD);
            counterPill.setPadding(dp(context, 12), dp(context, 5), dp(context, 12), dp(context, 5));
            GradientDrawable counterBg = new GradientDrawable();
            counterBg.setColor(0xCC14171E);
            counterBg.setStroke(dp(context, 1), 0x2EFFFFFF);
            counterBg.setCornerRadius(dp(context, 14));
            counterPill.setBackground(counterBg);
            LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(-2, -2);
            cplp.setMargins(0, 0, 0, dp(context, 10));
            bottomWrap.addView(counterPill, cplp);
        } else {
            counterPill.setVisibility(View.GONE);
        }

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

        bottomWrap.addView(pill, new LinearLayout.LayoutParams(-2, -2));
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
                int idx = activeIdx[0];
                getOrProbeInfo(valid, infos, titles, idx);
                if (actions != null) actions.onDownload(valid.get(idx).path, titles[idx], markSavedUi);
            }
        };
        topDownloadBtn.setOnClickListener(downloadClick);
        downloadCell.root.setOnClickListener(downloadClick);

        shareCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = activeIdx[0];
                getOrProbeInfo(valid, infos, titles, idx);
                if (actions != null) actions.onShare(valid.get(idx).path, titles[idx]);
            }
        });
        copyCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = activeIdx[0];
                getOrProbeInfo(valid, infos, titles, idx);
                if (actions != null) actions.onCopy(valid.get(idx).path, titles[idx]);
            }
        });
        openCell.root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = activeIdx[0];
                getOrProbeInfo(valid, infos, titles, idx);
                if (actions != null) actions.onOpenExternal(valid.get(idx).path, titles[idx]);
            }
        });

        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final int idx = activeIdx[0];
                getOrProbeInfo(valid, infos, titles, idx);
                final String curPath = valid.get(idx).path;
                final String curTitle = titles[idx];
                ArrayList<AppPopupMenu.MenuItem> menuItems = new ArrayList<AppPopupMenu.MenuItem>();
                menuItems.add(new AppPopupMenu.MenuItem(1, context.getString(R.string.image_action_info),
                        R.drawable.ic_info_20, false, new Runnable() {
                            @Override public void run() { showInfoDialog(context, curPath, curTitle, pal); }
                        }));
                menuItems.add(new AppPopupMenu.MenuItem(2, context.getString(R.string.attachment_open_external),
                        R.drawable.ic_open_in_new_20, false, new Runnable() {
                            @Override public void run() {
                                if (actions != null) actions.onOpenExternal(curPath, curTitle);
                            }
                        }));
                AppPopupMenu.show(context, v, pal, menuItems);
            }
        });

        final boolean[] chromeVisible = { true };
        ZoomableImageView.ViewerGestureListener gestureListener = new ZoomableImageView.ViewerGestureListener() {
            @Override public void onSingleTap() {
                chromeVisible[0] = !chromeVisible[0];
                final float targetAlpha = chromeVisible[0] ? 1f : 0f;
                final int vis = chromeVisible[0] ? View.VISIBLE : View.INVISIBLE;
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
        };
        for (int i = 0; i < count; i++) {
            pages[i].setViewerGestureListener(gestureListener);
        }

        final int maxDim = Math.max(1080, Math.min(2048,
                Math.max(context.getResources().getDisplayMetrics().widthPixels,
                        context.getResources().getDisplayMetrics().heightPixels)));

        final Runnable[] refreshPageWindow = new Runnable[1];
        refreshPageWindow[0] = new Runnable() {
            @Override public void run() {
                final int cur = activeIdx[0];
                for (int i = 0; i < count; i++) {
                    boolean near = Math.abs(i - cur) <= 1;
                    if (!near && count > 3 && loadedBitmaps[i] != null) {
                        Bitmap old = loadedBitmaps[i];
                        loadedBitmaps[i] = null;
                        pages[i].setImageDrawable(null);
                        if (!old.isRecycled()) old.recycle();
                    } else if (near && loadedBitmaps[i] == null && !loadingFlags[i]) {
                        loadingFlags[i] = true;
                        final int pageIndex = i;
                        final String imgPath = valid.get(i).path;
                        new Thread(new Runnable() {
                            @Override public void run() {
                                Bitmap decoded = null;
                                try {
                                    BitmapFactory.Options b = new BitmapFactory.Options();
                                    b.inJustDecodeBounds = true;
                                    BitmapFactory.decodeFile(imgPath, b);
                                    int sample = 1;
                                    while (b.outWidth / (sample * 2) >= maxDim
                                            || b.outHeight / (sample * 2) >= maxDim) {
                                        sample *= 2;
                                    }
                                    BitmapFactory.Options o = new BitmapFactory.Options();
                                    o.inSampleSize = sample;
                                    decoded = BitmapFactory.decodeFile(imgPath, o);
                                } catch (Throwable ignored) { }
                                final Bitmap bm = decoded;
                                UI.post(new Runnable() {
                                    @Override public void run() {
                                        loadingFlags[pageIndex] = false;
                                        if (bm != null && dialog.isShowing()
                                                && (count <= 3 || Math.abs(pageIndex - activeIdx[0]) <= 1)) {
                                            loadedBitmaps[pageIndex] = bm;
                                            pages[pageIndex].setImageBitmap(bm);
                                        } else if (bm != null && !bm.isRecycled()) {
                                            bm.recycle();
                                        }
                                    }
                                });
                            }
                        }, "img-viewer-" + pageIndex).start();
                    }
                }
            }
        };

        pager.setOnPageChangedListener(new OnPageChangedListener() {
            @Override public void onPageChanged(int newIndex, int previousIndex) {
                if (previousIndex >= 0 && previousIndex < count && previousIndex != newIndex) {
                    pages[previousIndex].resetZoom();
                }
                activeIdx[0] = newIndex;
                ImageMediaExporter.ImageInfo curInfo = getOrProbeInfo(valid, infos, titles, newIndex);
                titleTv.setText(titles[newIndex]);
                String sum = curInfo.summary == null ? "" : curInfo.summary;
                subTv.setText(sum);
                subTv.setVisibility(sum.isEmpty() ? View.GONE : View.VISIBLE);
                if (count > 1) {
                    counterPill.setText(ImageGalleryModel.formatCounter(newIndex, count));
                }
                refreshPageWindow[0].run();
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

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                for (int i = 0; i < count; i++) {
                    Bitmap bm = loadedBitmaps[i];
                    loadedBitmaps[i] = null;
                    if (bm != null && !bm.isRecycled()) bm.recycle();
                }
            }
        });

        dialog.setContentView(root);
        try {
            dialog.show();
            refreshPageWindow[0].run();
        } catch (WindowManager.BadTokenException ignored) { }
    }

    private static ImageMediaExporter.ImageInfo getOrProbeInfo(
            List<ImageGalleryModel.Item> valid,
            ImageMediaExporter.ImageInfo[] infos,
            String[] titles,
            int index) {
        if (infos[index] == null) {
            ImageGalleryModel.Item it = valid.get(index);
            ImageMediaExporter.ImageInfo probed = ImageMediaExporter.probeImage(it.path, it.name);
            infos[index] = probed;
            titles[index] = (probed.displayName == null || probed.displayName.isEmpty())
                    ? new File(it.path).getName() : probed.displayName;
        }
        return infos[index];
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

    /** Zero-dependency horizontal gallery pager with rubber-band edge drag and zoom-aware intercept. */
    private static final class HorizontalGalleryPager extends ViewGroup {
        private final ZoomableImageView[] pages;
        private final OverScroller scroller;
        private final int touchSlop;
        private final int minFlingVel;
        private VelocityTracker velocityTracker;
        private OnPageChangedListener pageChangedListener;

        private int currentPage;
        private int lastLaidOutWidth = 0;
        private float downX;
        private float downY;
        private float lastX;
        private boolean isDragging;

        HorizontalGalleryPager(Context context, ZoomableImageView[] pages, int initialPage) {
            super(context);
            this.pages = pages;
            this.currentPage = ImageGalleryModel.clampIndex(initialPage, pages.length);
            this.scroller = new OverScroller(context, new DecelerateInterpolator());
            ViewConfiguration vc = ViewConfiguration.get(context);
            this.touchSlop = vc.getScaledTouchSlop();
            this.minFlingVel = vc.getScaledMinimumFlingVelocity();
        }

        void setOnPageChangedListener(OnPageChangedListener listener) {
            this.pageChangedListener = listener;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            setMeasuredDimension(w, h);
            int childW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            int childH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).measure(childW, childH);
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int h = b - t;
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).layout(i * w, 0, (i + 1) * w, h);
            }
            if (w > 0 && w != lastLaidOutWidth) {
                lastLaidOutWidth = w;
                scroller.abortAnimation();
                scrollTo(currentPage * w, 0);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (pages.length <= 1) return false;
            int action = ev.getActionMasked();
            if (ev.getPointerCount() > 1) {
                isDragging = false;
                return false;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                if (!scroller.isFinished()) scroller.abortAnimation();
                downX = ev.getX();
                downY = ev.getY();
                lastX = downX;
                isDragging = false;
                resetVelocityTracker();
                velocityTracker.addMovement(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                    int panDir = dx > 0f ? -1 : 1;
                    if (currentPage >= 0 && currentPage < pages.length
                            && pages[currentPage].canPanHorizontally(panDir)) {
                        return false;
                    }
                    isDragging = true;
                    lastX = ev.getX();
                    if (velocityTracker != null) velocityTracker.addMovement(ev);
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isDragging = false;
                releaseVelocityTracker();
            }
            return isDragging;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (pages.length <= 1) return super.onTouchEvent(ev);
            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
            velocityTracker.addMovement(ev);

            int action = ev.getActionMasked();
            int w = getWidth();
            int maxScroll = Math.max(0, (pages.length - 1) * w);

            if (action == MotionEvent.ACTION_DOWN) {
                if (!scroller.isFinished()) scroller.abortAnimation();
                downX = ev.getX();
                lastX = downX;
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float curX = ev.getX();
                float deltaX = lastX - curX;
                lastX = curX;
                float nextScroll = getScrollX() + deltaX;
                if (nextScroll < 0f || nextScroll > maxScroll) {
                    nextScroll = getScrollX() + deltaX * 0.35f;
                }
                scrollTo(Math.round(nextScroll), 0);
                isDragging = true;
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float totalDx = ev.getX() - downX;
                velocityTracker.computeCurrentVelocity(1000);
                float vx = velocityTracker.getXVelocity();
                releaseVelocityTracker();
                isDragging = false;

                int prevPage = currentPage;
                int nextPage = ImageGalleryModel.resolveSwipeTarget(
                        currentPage, pages.length, totalDx, Math.max(1, w), vx, minFlingVel * 2f);
                currentPage = nextPage;
                int targetScrollX = nextPage * w;
                int dx = targetScrollX - getScrollX();
                scroller.startScroll(getScrollX(), 0, dx, 0, 220);
                postInvalidateOnAnimation();
                if (nextPage != prevPage && pageChangedListener != null) {
                    pageChangedListener.onPageChanged(nextPage, prevPage);
                }
                return true;
            }
            return true;
        }

        @Override
        public void computeScroll() {
            if (scroller.computeScrollOffset()) {
                scrollTo(scroller.getCurrX(), 0);
                postInvalidateOnAnimation();
            }
        }

        private void resetVelocityTracker() {
            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
            else velocityTracker.clear();
        }

        private void releaseVelocityTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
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

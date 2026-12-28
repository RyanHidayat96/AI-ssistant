package com.aissistant.app.ui.render;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

/**
 * Pure-Android pinch-to-zoom, double-tap, pan, single-tap, and swipe-to-dismiss ImageView
 * with zero external dependencies.
 */
public final class ZoomableImageView extends ImageView {

    public interface ViewerGestureListener {
        void onSingleTap();
        void onDragProgress(float offsetFraction);
        void onSwipeDismiss();
    }

    private static final float MIN_SCALE = 1.0f;
    private static final float DOUBLE_TAP_SCALE = 2.5f;
    private static final float MAX_SCALE = 5.0f;

    private final Matrix drawMatrix = new Matrix();
    private final Matrix baseMatrix = new Matrix();
    private final float[] matrixValues = new float[9];
    private final RectF displayRect = new RectF();

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final int touchSlop;
    private final float dismissThresholdPx;

    private float currentScale = 1.0f;
    private boolean baseReady = false;
    private boolean isPinching = false;
    private boolean isDraggingDismiss = false;
    private final PointF downPoint = new PointF();

    private ViewerGestureListener listener;
    private ValueAnimator activeAnimator;

    public ZoomableImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        setImageMatrix(drawMatrix);
        float density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        dismissThresholdPx = 110f * density;

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                cancelAnimator();
                isPinching = true;
                requestParentIntercept(true);
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                if (Float.isNaN(factor) || Float.isInfinite(factor) || factor <= 0f) return false;
                float targetScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, currentScale * factor));
                float applied = targetScale / currentScale;
                if (Math.abs(applied - 1.0f) < 0.0001f) return true;
                drawMatrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
                currentScale = targetScale;
                clampTranslation();
                setImageMatrix(drawMatrix);
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                isPinching = false;
                if (currentScale < 1.02f) {
                    animateToScale(1.0f, getWidth() * 0.5f, getHeight() * 0.5f);
                }
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (!isDraggingDismiss && listener != null) {
                    listener.onSingleTap();
                    return true;
                }
                return false;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (!baseReady) return false;
                float target = currentScale > 1.45f ? MIN_SCALE : DOUBLE_TAP_SCALE;
                animateToScale(target, e.getX(), e.getY());
                return true;
            }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (isPinching || isDraggingDismiss || e2.getPointerCount() > 1) return false;
                if (currentScale <= 1.02f) return false;
                if (Math.abs(distanceX) > Math.abs(distanceY) * 1.1f
                        && !canPanHorizontally(distanceX > 0f ? 1 : -1)) {
                    requestParentIntercept(false);
                    return false;
                }
                requestParentIntercept(true);
                drawMatrix.postTranslate(-distanceX, -distanceY);
                clampTranslation();
                setImageMatrix(drawMatrix);
                return true;
            }
        });
    }

    public void setViewerGestureListener(ViewerGestureListener listener) {
        this.listener = listener;
    }

    /** Returns true if this zoomed image can still pan horizontally in {@code direction} (>0 left, <0 right). */
    public boolean canPanHorizontally(int direction) {
        Drawable d = getDrawable();
        if (d == null || currentScale <= 1.02f || getWidth() <= 0) return false;
        displayRect.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        drawMatrix.mapRect(displayRect);
        if (displayRect.width() <= getWidth() + 1f) return false;
        if (direction < 0) return displayRect.left < -1.5f;
        if (direction > 0) return displayRect.right > getWidth() + 1.5f;
        return false;
    }

    public void resetZoom() {
        cancelAnimator();
        currentScale = MIN_SCALE;
        setTranslationY(0f);
        configureBaseMatrix();
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        currentScale = MIN_SCALE;
        setTranslationY(0f);
        configureBaseMatrix();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed || !baseReady) {
            float prevScale = currentScale;
            configureBaseMatrix();
            if (baseReady && prevScale > 1.02f) {
                drawMatrix.postScale(prevScale, prevScale, getWidth() * 0.5f, getHeight() * 0.5f);
                currentScale = prevScale;
                clampTranslation();
                setImageMatrix(drawMatrix);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getDrawable() == null) return super.onTouchEvent(event);

        scaleDetector.onTouchEvent(event);
        boolean handled = gestureDetector.onTouchEvent(event);

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downPoint.set(event.getRawX(), event.getRawY());
            isDraggingDismiss = false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!isPinching && event.getPointerCount() == 1 && currentScale <= 1.02f) {
                float dy = event.getRawY() - downPoint.y;
                float dx = event.getRawX() - downPoint.x;
                if (!isDraggingDismiss && Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                    isDraggingDismiss = true;
                    requestParentIntercept(true);
                }
                if (isDraggingDismiss) {
                    setTranslationY(dy);
                    float progress = Math.min(1f, Math.abs(dy) / (dismissThresholdPx * 2.2f));
                    if (listener != null) listener.onDragProgress(progress);
                    return true;
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            requestParentIntercept(false);
            if (isDraggingDismiss) {
                isDraggingDismiss = false;
                if (Math.abs(getTranslationY()) >= dismissThresholdPx && action == MotionEvent.ACTION_UP) {
                    if (listener != null) listener.onSwipeDismiss();
                } else {
                    animate().translationY(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
                    if (listener != null) listener.onDragProgress(0f);
                }
                return true;
            }
        }
        return handled || isPinching || super.onTouchEvent(event);
    }

    private void configureBaseMatrix() {
        Drawable d = getDrawable();
        int vw = getWidth() - getPaddingLeft() - getPaddingRight();
        int vh = getHeight() - getPaddingTop() - getPaddingBottom();
        if (d == null || vw <= 0 || vh <= 0) {
            baseReady = false;
            return;
        }
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) {
            baseReady = false;
            return;
        }
        float scale = Math.min((float) vw / dw, (float) vh / dh);
        float dx = (vw - dw * scale) * 0.5f + getPaddingLeft();
        float dy = (vh - dh * scale) * 0.5f + getPaddingTop();

        baseMatrix.reset();
        baseMatrix.postScale(scale, scale);
        baseMatrix.postTranslate(dx, dy);
        drawMatrix.set(baseMatrix);
        currentScale = MIN_SCALE;
        baseReady = true;
        setImageMatrix(drawMatrix);
    }

    private void animateToScale(final float targetScale, final float focusX, final float focusY) {
        cancelAnimator();
        final float startScale = currentScale;
        activeAnimator = ValueAnimator.ofFloat(0f, 1f);
        activeAnimator.setDuration(210);
        activeAnimator.setInterpolator(new DecelerateInterpolator());
        activeAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                float t = (float) animation.getAnimatedValue();
                float nextScale = startScale + (targetScale - startScale) * t;
                if (nextScale <= 1.001f && targetScale <= MIN_SCALE) {
                    drawMatrix.set(baseMatrix);
                    currentScale = MIN_SCALE;
                } else {
                    float factor = nextScale / currentScale;
                    drawMatrix.postScale(factor, factor, focusX, focusY);
                    currentScale = nextScale;
                    clampTranslation();
                }
                setImageMatrix(drawMatrix);
            }
        });
        activeAnimator.start();
    }

    private void clampTranslation() {
        Drawable d = getDrawable();
        if (d == null) return;
        displayRect.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        drawMatrix.mapRect(displayRect);

        float vw = getWidth();
        float vh = getHeight();
        float deltaX = 0f;
        float deltaY = 0f;

        if (displayRect.width() <= vw) {
            deltaX = (vw - displayRect.width()) * 0.5f - displayRect.left;
        } else if (displayRect.left > 0f) {
            deltaX = -displayRect.left;
        } else if (displayRect.right < vw) {
            deltaX = vw - displayRect.right;
        }

        if (displayRect.height() <= vh) {
            deltaY = (vh - displayRect.height()) * 0.5f - displayRect.top;
        } else if (displayRect.top > 0f) {
            deltaY = -displayRect.top;
        } else if (displayRect.bottom < vh) {
            deltaY = vh - displayRect.bottom;
        }

        if (deltaX != 0f || deltaY != 0f) {
            drawMatrix.postTranslate(deltaX, deltaY);
        }
        drawMatrix.getValues(matrixValues);
    }

    private void cancelAnimator() {
        if (activeAnimator != null) {
            activeAnimator.cancel();
            activeAnimator = null;
        }
    }

    private void requestParentIntercept(boolean disallow) {
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }
}

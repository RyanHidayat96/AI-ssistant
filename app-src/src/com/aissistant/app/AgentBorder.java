package com.aissistant.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.RoundedCorner;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.aissistant.app.data.run.TargetOperationLease;
import com.aissistant.core.NativeCore;

/**
 * Animated edge while the agent drives another app.
 *
 * Mirrors "someone is operating this screen" the way a browser agent outlines its window.
 * Non-focusable, non-touchable and invisible to accessibility, so it can never steal the
 * focus or show up in the agent's own uiautomator dumps.
 */
public final class AgentBorder {

    private static final Handler H = new Handler(Looper.getMainLooper());
    /** A launch returns before Activity.onPause on many devices; retain its edge through that handoff. */
    private static final long LAUNCH_BORDER_SETTLE_MS = 900L;
    /** Short model thinking stays on target app; long thinking returns the session page. */
    private static final long LONG_THINK_SESSION_RETURN_MS = 15000L;
    /** Local on-device models need longer prefill/decode windows before bouncing back to main. */
    private static final long LOCAL_LONG_THINK_SESSION_RETURN_MS = 45000L;

    private static View view;
    private static View stopView;
    private static WindowManager.LayoutParams stopLp;
    private static int attachedWindowType;
    private static int lastStopWinX = Integer.MIN_VALUE;
    private static int lastStopWinY = Integer.MIN_VALUE;
    private static WindowManager wm;
    private static Pulse pulse;
    private static Context lastContext;
    /** Obsolete queued handoff holder; kept only so older queued callbacks can be cancelled safely. */
    private static Runnable pendingReturnToMain;
    /** Number of target-app actions in flight. Main-thread only. */
    private static int activeOperations;
    /** True from first target action until the owning agent run finishes. Main-thread only. */
    private static boolean targetAppSession;
    /** At least one foreground target operation, including a launch, happened in this session. */
    private static boolean targetOperationCompleted;
    /** Ref-counted screenshot suppression lock. Main-thread only. */
    private static int captureSuppressedCount;
    /** Ref-counted pass-through lock so gestures never tap the stop button. Main-thread only. */
    private static int stopPassThroughCount;
    private static final int MODE_ACTIVE = 1;
    private static final int MODE_HOLD = 2;
    private static final int MODE_OBSERVING = 3;
    /** Active = orbital aurora control, observing = reading screen, hold = calm thinking violet/indigo. */
    private static int visualMode;
    private static String statusLabel = "Working\u2026";
    /** Local on-device models use a wider thinking window before leaving target app. */
    private static volatile boolean preferLocalThinkWindow;

    private AgentBorder() { }

    /** Sets whether current run uses a local GGUF model needing a longer thinking grace window. */
    public static void setLocalThinkWindow(boolean localModel) {
        preferLocalThinkWindow = localModel;
    }

    /** Updates the live micro pill label on the overlay edge without changing visual mode. */
    public static void setStatusLabel(final String label) {
        if (label == null || label.trim().isEmpty()) return;
        H.post(new Runnable() { @Override public void run() {
            statusLabel = label.trim();
            if (view instanceof Edge) ((Edge) view).setLabel(statusLabel);
        } });
    }

    private static String labelForCommand(String cmd) {
        return NativeCore.callString("runtime.gates", "borderLabelForCommand", cmd);
    }

    /** Start one command that controls or observes another app. Always pair with {@link #endOperation()}. */
    public static boolean beginOperation(Context ctx, String cmd) {
        try {
            final String c = cmd == null ? "" : cmd.toLowerCase(java.util.Locale.ENGLISH);
            if (!controlsTargetApp(c)) return false;
            android.util.Log.i("AIssistant", "border operation start: "
                    + c.substring(0, Math.min(60, c.length())));
            final String cmdLabel = labelForCommand(c);
            final Context ac = ctx.getApplicationContext();
            lastContext = ac;
            H.post(new Runnable() { @Override public void run() {
                cancelQueuedReturnToMain();
                targetAppSession = true;
                targetOperationCompleted = true;
                activeOperations++;
                visualMode = MODE_ACTIVE;
                statusLabel = cmdLabel;
                show(ac);
            } });
            return true;
        } catch (Throwable ignored) { }
        return false;
    }

    /** Main activity is now behind an app while an action remains in flight. */
    public static void showForBackgroundOperation(final Context ctx) {
        if (ctx == null) return;
        final Context ac = ctx.getApplicationContext();
        lastContext = ac;
        // onPause happens before onStop, so MainActivity.appVisible can still be true here.
        // This callback is the lifecycle proof that the target app is taking the foreground.
        H.post(new Runnable() { @Override public void run() { show(ac, true); } });
    }

    /** Recreate edge only if target-app action still runs after UI isolation ends. */
    public static void restoreForActiveOperation(Context ctx) {
        showForBackgroundOperation(ctx);
    }

    /** Rehydrate only dim ownership after process recovery; never foreground an app or replay action. */
    public static void restoreTargetLease(Context ctx, TargetOperationLease lease) {
        if (ctx == null || lease == null || !lease.isUsable(System.currentTimeMillis())) return;
        final Context ac = ctx.getApplicationContext();
        lastContext = ac;
        H.post(new Runnable() { @Override public void run() {
            if (MainActivity.appVisible) return;
            cancelQueuedReturnToMain();
            activeOperations = 0;
            targetAppSession = true;
            targetOperationCompleted = true;
            showReserved(ac);
        } });
    }

    /** User returned to AI-ssistant; keep run state but remove duplicate visual chrome. */
    public static void hideForForegroundApp() {
        H.post(new Runnable() { @Override public void run() {
            cancelQueuedReturnToMain();
            drop();
            if (activeOperations == 0) {
                targetAppSession = false;
                targetOperationCompleted = false;
                visualMode = 0;
            }
        } });
    }

    /** Begin a target-window Accessibility action. This path never performs raw screen input. */
    public static boolean beginAccessibilityOperation(Context ctx) {
        return beginAccessibilityWithMode(ctx, MODE_ACTIVE, "Acting\u2026");
    }

    /** Begin a target-window Accessibility action with an explicit micro status pill label. */
    public static boolean beginAccessibilityOperation(Context ctx, final String label) {
        String clean = (label == null || label.trim().isEmpty()) ? "Acting\u2026" : label.trim();
        return beginAccessibilityWithMode(ctx, MODE_ACTIVE, clean);
    }

    /** Begin an Accessibility screen-reading phase with the calm observing palette. */
    public static boolean beginObservingOperation(Context ctx, final String label) {
        String clean = (label == null || label.trim().isEmpty()) ? "Observing screen" : label.trim();
        return beginAccessibilityWithMode(ctx, MODE_OBSERVING, clean);
    }

    private static boolean beginAccessibilityWithMode(Context ctx, final int mode, final String label) {
        try {
            if (ctx == null) return false;
            final Context ac = ctx.getApplicationContext();
            lastContext = ac;
            final String fg = AgentA11y.foregroundPackageName();
            final boolean anotherAppForeground = !fg.isEmpty() && !fg.equals(ac.getPackageName());
            final java.util.concurrent.atomic.AtomicBoolean done =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            boolean completed = onMainAndWait(new Runnable() { @Override public void run() {
                cancelQueuedReturnToMain();
                targetAppSession = true;
                targetOperationCompleted = true;
                activeOperations++;
                visualMode = mode;
                if (label != null && !label.isEmpty()) statusLabel = label;
                show(ac, anotherAppForeground);
                done.set(true);
            } }, 700L);
            return completed && done.get();
        } catch (Throwable ignored) { }
        return false;
    }

    /** Temporarily make only the Stop button non-touchable during coordinate gestures while keeping visuals lit. */
    static void setStopButtonPassThrough(final boolean passThrough) {
        H.post(new Runnable() {
            @Override public void run() {
                if (passThrough) stopPassThroughCount++;
                else if (stopPassThroughCount > 0) stopPassThroughCount--;
                applyStopPassThroughOnMain();
            }
        });
    }

    private static void applyStopPassThroughOnMain() {
        if (stopView == null || stopLp == null || wm == null) return;
        int nextFlags = stopPassThroughCount > 0
                ? (stopLp.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                : (stopLp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        if (nextFlags == stopLp.flags) return;
        stopLp.flags = nextFlags;
        try { wm.updateViewLayout(stopView, stopLp); } catch (Throwable ignored) { }
    }

    /** Short visual hold for one-click Accessibility actions; repeated calls merge into one pulse. */
    public static boolean pulseAccessibilityOperation(Context ctx) {
        return pulseAccessibilityOperation(ctx, "Acting\u2026");
    }

    /** Short visual hold with an action-specific micro status pill label. */
    public static boolean pulseAccessibilityOperation(Context ctx, final String label) {
        String clean = (label == null || label.trim().isEmpty()) ? "Acting\u2026" : label.trim();
        if (!beginAccessibilityWithMode(ctx, MODE_ACTIVE, clean)) return false;
        H.postDelayed(new Runnable() { @Override public void run() { endOperation(); } }, 800L);
        return true;
    }

    /** Morph the held target border into the calm Thinking state while the model plans the next step. */
    public static void markThinking(final String label) {
        H.post(new Runnable() { @Override public void run() {
            if (!targetAppSession || activeOperations != 0 || MainActivity.appVisible) return;
            statusLabel = (label == null || label.trim().isEmpty()) ? "Thinking\u2026" : label.trim();
            hold();
        } });
    }

    /** End one target-app action and remove only its visual indicator. */
    public static void endOperation() {
        H.post(new Runnable() { @Override public void run() { endOperationOnMain(); } });
    }

    /**
     * Finish a shell operation. Starting another Activity often returns before its pause
     * lifecycle callback, so hold only launch commands briefly for a visible, reliable edge.
     */
    public static void endOperationAfterCommand(String cmd) {
        String c = cmd == null ? "" : cmd.toLowerCase(java.util.Locale.ENGLISH);
        long delay = launchesTargetApp(c) ? LAUNCH_BORDER_SETTLE_MS : 0L;
        H.postDelayed(new Runnable() { @Override public void run() { endOperationOnMain(); } }, delay);
    }

    private static void endOperationOnMain() {
        if (activeOperations > 0) activeOperations--;
        if (activeOperations == 0) {
            if (targetAppSession && !MainActivity.appVisible) hold();
            else drop();
        }
    }
    /** Enter a UI-critical phase before the command can read or touch another app. */
    public static boolean prepareTargetScreen(Context ctx, String cmd) {
        try {
            String c = cmd == null ? "" : cmd.toLowerCase(java.util.Locale.ENGLISH);
            if (!drivesTargetApp(c)) return false;
            return OverlayView.ensureAgentIsolation(ctx) && suppressForAgentRun();
        } catch (Throwable ignored) { }
        return false;
    }

    /** Restore overlay after one UI command. */
    public static void finishTargetScreen(Context ctx, String cmd) {
        try {
            String c = cmd == null ? "" : cmd.toLowerCase(java.util.Locale.ENGLISH);
            if (!drivesTargetApp(c)) return;
            if (OverlayHub.agentIsolation()) return;
            OverlayView.finishAgentObservation(ctx);
        } catch (Throwable ignored) { }
    }

    private static boolean drivesTargetApp(String c) {
        return NativeCore.callBoolean("runtime.gates", "borderDrivesTargetApp", c);
    }

    /** UI state reads still isolate overlay, but do not claim user app is being operated. */
    private static boolean controlsTargetApp(String c) {
        return NativeCore.callBoolean("runtime.gates", "borderControlsTargetApp", c);
    }

    /** Public classifier for the run loop: true means keep the target app in front for this command. */
    public static boolean drivesTargetAppCommand(String cmd) {
        String c = cmd == null ? "" : cmd.toLowerCase(java.util.Locale.ENGLISH);
        return drivesTargetApp(c);
    }

    /**
     * Keep a just-operated target in front through one cheap, read-only supporting check. This
     * avoids needless app/session bouncing while the next UI action is being chosen. Expensive or
     * independent work still hands off immediately and the model-thinking timer remains the cap.
     */
    static boolean supportsImmediateTargetFollowup(String cmd) {
        return NativeCore.callBoolean("runtime.gates", "borderSupportsImmediateTargetFollowup", cmd);
    }

    /** Starting a target immediately is necessary; the first input/gesture waits after launch. */
    private static boolean launchesTargetApp(String c) {
        return NativeCore.callBoolean("runtime.gates", "borderLaunchesTargetApp", c);
    }

    private static boolean observesTargetScreen(String c) {
        return NativeCore.callBoolean("runtime.gates", "borderObservesTargetScreen", c);
    }

    /** Synchronize raw-command transition. Border remains only for an in-flight target action. */
    static boolean suppressForAgentRun() {
        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        boolean completed = onMainAndWait(new Runnable() {
            @Override public void run() {
                try {
                    if (activeOperations == 0 || MainActivity.appVisible) drop();
                    done.set(true);
                } catch (Throwable t) {
                    android.util.Log.e("AIssistant", "border isolate failed: " + t);
                }
            }
        }, 700L);
        return completed && done.get();
    }

    /** Hide border, pill, and stop button synchronously and block re-attach during screenshot capture. */
    static boolean beginScreenshotSuppression() {
        return beginScreenshotSuppression(false);
    }

    static boolean beginScreenshotSuppression(final boolean forceVsyncWait) {
        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean hadSurface =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        boolean completed = onMainAndWait(new Runnable() {
            @Override public void run() {
                try {
                    captureSuppressedCount++;
                    boolean hadBorder = dropPreservingState();
                    hadSurface.set(hadBorder || forceVsyncWait);
                    done.set(true);
                } catch (Throwable t) {
                    android.util.Log.e("AIssistant", "border screenshot suppress failed: " + t);
                }
            }
        }, 700L);
        if (!completed || !done.get()) return false;
        if (hadSurface.get()) awaitDisplayCommitBarrier();
        return true;
    }

    /** Release screenshot suppression and restore active or hold border if still operating target app. */
    static void endScreenshotSuppression(final Context ctx) {
        H.post(new Runnable() {
            @Override public void run() {
                if (captureSuppressedCount > 0) captureSuppressedCount--;
                if (captureSuppressedCount > 0 || MainActivity.appVisible) return;
                Context ac = ctx != null ? ctx.getApplicationContext() : lastContext;
                if (ac == null) return;
                if (activeOperations > 0) show(ac, true);
                else if (targetAppSession) hold();
            }
        });
    }

    private static void awaitDisplayCommitBarrier() {
        if (Looper.myLooper() == Looper.getMainLooper()) return;
        final java.util.concurrent.CountDownLatch frames =
                new java.util.concurrent.CountDownLatch(1);
        H.post(new Runnable() {
            @Override public void run() {
                try {
                    final Choreographer ch = Choreographer.getInstance();
                    ch.postFrameCallback(new Choreographer.FrameCallback() {
                        @Override public void doFrame(long frameTimeNanos) {
                            ch.postFrameCallback(new Choreographer.FrameCallback() {
                                @Override public void doFrame(long nextFrameTimeNanos) {
                                    frames.countDown();
                                }
                            });
                        }
                    });
                } catch (Throwable ignored) {
                    frames.countDown();
                }
            }
        });
        try { frames.await(160L, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        try { Thread.sleep(25L); }
        catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }


    private static long lastFocusCheck;

    /** If our overlay holds focus while the agent drives another app, release it immediately. */
    public static void standDownIfOurs(Context ctx) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastFocusCheck < 2500L) return;      // cheap: at most one probe per 2.5s
            lastFocusCheck = now;
            if (!Boolean.TRUE.equals(RootShell.state())) {
                String activePkg = AgentA11y.activeWindowPackage();
                if (!"com.aissistant.app".equals(activePkg)) return;
            } else {
                String out = RootShell.run("dumpsys window | grep -m1 mCurrentFocus", 6);
                if (out == null || !out.contains("com.aissistant.app")) return;
            }
            android.util.Log.i("AIssistant", "overlay held focus - release focus");
            try { OverlayView.releaseFocus(); } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
    }

    /** Stop current target visuals without changing the foreground app. */
    public static void hide() {
        H.post(new Runnable() { @Override public void run() {
            activeOperations = 0;
            stopPassThroughCount = 0;
            visualMode = 0;
            drop();
        } });
    }

    /**
     * The worker has conclusively finished.  This is the only point at which returning the
     * session page is safe: no later model turn can still need the target app in front.
     */
    public static void finishRun() {
        H.post(new Runnable() { @Override public void run() {
            activeOperations = 0;
            stopPassThroughCount = 0;
            visualMode = 0;
            drop();
            returnToSessionIfIdleOnMain();
        } });
    }

    /**
     * The agent has switched from operating a target app to ordinary non-UI work or final output.
     * Return the session page immediately when no target action is in flight.
     */
    public static void handoffToSessionIfIdle() {
        H.post(new Runnable() { @Override public void run() { returnToSessionIfIdleOnMain(); } });
    }

    /** Model thinking often emits the next UI action quickly; avoid bouncing unless it takes long. */
    public static void handoffToSessionIfLongThinking() {
        handoffToSessionIfLongThinking(preferLocalThinkWindow);
    }

    /** Adaptive long-thinking handoff: local GGUF models get a wider window before leaving target. */
    public static void handoffToSessionIfLongThinking(final boolean localModel) {
        H.post(new Runnable() { @Override public void run() {
            cancelQueuedReturnToMain();
            if (activeOperations != 0 || !targetAppSession) return;
            if (MainActivity.appVisible) {
                targetAppSession = false;
                targetOperationCompleted = false;
                return;
            }
            statusLabel = "Thinking\u2026";
            hold();
            pendingReturnToMain = new Runnable() {
                @Override public void run() {
                    pendingReturnToMain = null;
                    returnToSessionIfIdleOnMain();
                }
            };
            long timeoutMs = localModel ? LOCAL_LONG_THINK_SESSION_RETURN_MS : LONG_THINK_SESSION_RETURN_MS;
            H.postDelayed(pendingReturnToMain, timeoutMs);
        } });
    }

    private static void returnToSessionIfIdleOnMain() {
        cancelQueuedReturnToMain();
        if (activeOperations != 0 || !targetAppSession) return;
        if (MainActivity.appVisible) {
            targetAppSession = false;
            targetOperationCompleted = false;
            visualMode = 0;
            return;
        }
        targetAppSession = false;
        targetOperationCompleted = false;
        visualMode = 0;
        drop();
        MainActivity host = MainActivity.instance;
        if (host != null) host.returnToMainAfterTargetOperation();
    }

    /** Any next target action wins over queued idle handoff. */
    private static void cancelQueuedReturnToMain() {
        if (pendingReturnToMain == null) return;
        H.removeCallbacks(pendingReturnToMain);
        pendingReturnToMain = null;
    }

    private static boolean onMainAndWait(final Runnable work, long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            work.run();
            return true;
        }
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        H.post(new Runnable() {
            @Override public void run() {
                try { work.run(); }
                finally { done.countDown(); }
            }
        });
        try { return done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (Throwable ignored) { return false; }
    }

    private static void hold() {
        visualMode = MODE_HOLD;
        if (captureSuppressedCount > 0) return;
        try {
            if (!(view instanceof Edge) && lastContext != null && !MainActivity.appVisible) showReserved(lastContext);
            if (view instanceof Edge) {
                Edge edge = (Edge) view;
                edge.setMode(MODE_HOLD);
                edge.setLabel(statusLabel);
                if (pulse == null) { pulse = new Pulse(edge); pulse.start(); }
                else pulse.bump();
            }
            android.util.Log.i("AIssistant", "border hold");
        } catch (Throwable ignored) { }
    }

    private static WindowManager.LayoutParams buildOverlayParams(int windowType) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setTitle("AI-ssistant Border");
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        return lp;
    }

    /** Prefer TYPE_APPLICATION_OVERLAY when granted (avoids OEM a11y window-add timeouts), falling back to a11y overlay. */
    private static boolean addBorderWindow(Context fallbackCtx, Edge e, String modeTag) {
        if (fallbackCtx != null && android.provider.Settings.canDrawOverlays(fallbackCtx)) {
            try {
                WindowManager appWm = (WindowManager) fallbackCtx.getSystemService(Context.WINDOW_SERVICE);
                if (appWm != null) {
                    appWm.addView(e, buildOverlayParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY));
                    wm = appWm;
                    attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                    android.util.Log.i("AIssistant", modeTag + " (overlay)");
                    return true;
                }
            } catch (Throwable t) {
                android.util.Log.w("AIssistant", "overlay border attach failed, trying a11y: " + t);
            }
        }
        AgentA11y a11y = AgentA11y.live;
        if (a11y != null) {
            try {
                WindowManager a11yWm = (WindowManager) a11y.getSystemService(Context.WINDOW_SERVICE);
                if (a11yWm != null) {
                    a11yWm.addView(e, buildOverlayParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY));
                    wm = a11yWm;
                    attachedWindowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                    android.util.Log.i("AIssistant", modeTag + " (a11y)");
                    return true;
                }
            } catch (Throwable t) {
                android.util.Log.w("AIssistant", modeTag + " FAILED: " + t);
            }
        } else {
            android.util.Log.w("AIssistant", modeTag + " skipped: no overlay or a11y surface permission");
        }
        return false;
    }

    private static WindowManager.LayoutParams buildStopOverlayParams(int windowType, int sizePx) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                sizePx, sizePx,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        lp.setTitle("AI-ssistant Border Stop");
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        return lp;
    }

    private static View createStopButtonView(Context ctx) {
        final float density = ctx.getResources().getDisplayMetrics().density;
        final int visualPx = Math.round(28f * density);
        final FrameLayout root = new FrameLayout(ctx);
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setVisibility(View.INVISIBLE);
        root.setAlpha(0f);
        try {
            root.setContentDescription(ctx.getString(R.string.a11y_stop_run));
        } catch (Throwable ignored) {
            root.setContentDescription("Stop");
        }

        final FrameLayout circle = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.argb(116, 185, 28, 28));
        bg.setStroke(Math.max(1, Math.round(1.1f * density)), Color.argb(118, 248, 113, 113));
        circle.setBackground(bg);
        root.addView(circle, new FrameLayout.LayoutParams(visualPx, visualPx, Gravity.CENTER));

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(R.drawable.ic_stop_20);
        icon.setColorFilter(Color.argb(232, 248, 250, 252));
        int iconPx = Math.round(12f * density);
        circle.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));

        root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                int act = event.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    circle.setScaleX(0.90f);
                    circle.setScaleY(0.90f);
                    circle.setAlpha(0.72f);
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    circle.setScaleX(1f);
                    circle.setScaleY(1f);
                    circle.setAlpha(1f);
                }
                return false;
            }
        });
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.setEnabled(false);
                android.util.Log.i("AIssistant", "border stop tapped");
                activeOperations = 0;
                visualMode = 0;
                drop();
                MainActivity.requestGlobalStop();
            }
        });
        return root;
    }

    private static void attachStopWindow(Context ctx) {
        removeStopWindow();
        if (captureSuppressedCount > 0) return;
        if (ctx == null || wm == null || attachedWindowType == 0) return;
        try {
            float density = ctx.getResources().getDisplayMetrics().density;
            int sizePx = Math.round(36f * density);
            View sv = createStopButtonView(ctx);
            WindowManager.LayoutParams lp = buildStopOverlayParams(attachedWindowType, sizePx);
            if (stopPassThroughCount > 0) {
                lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            }
            wm.addView(sv, lp);
            stopView = sv;
            stopLp = lp;
            lastStopWinX = Integer.MIN_VALUE;
            lastStopWinY = Integer.MIN_VALUE;
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "border stop attach FAILED: " + t);
            stopView = null;
            stopLp = null;
        }
    }

    private static boolean removeStopWindow() {
        boolean hadStop = stopView != null;
        try {
            if (stopView != null && wm != null) {
                try { wm.removeViewImmediate(stopView); }
                catch (Throwable ignored) {
                    try { wm.removeView(stopView); } catch (Throwable ignored2) { }
                }
            }
        } catch (Throwable ignored) { }
        stopView = null;
        stopLp = null;
        lastStopWinX = Integer.MIN_VALUE;
        lastStopWinY = Integer.MIN_VALUE;
        return hadStop;
    }

    private static void syncStopButtonPosition(final Edge owner, final int winX, final int winY) {
        H.post(new Runnable() {
            @Override public void run() {
                if (captureSuppressedCount > 0 || view != owner || stopView == null || stopLp == null || wm == null) return;
                if (lastStopWinX != winX || lastStopWinY != winY) {
                    lastStopWinX = winX;
                    lastStopWinY = winY;
                    stopLp.x = winX;
                    stopLp.y = winY;
                    try { wm.updateViewLayout(stopView, stopLp); } catch (Throwable ignored) { }
                }
                if (stopView.getVisibility() != View.VISIBLE) {
                    stopView.setVisibility(View.VISIBLE);
                    stopView.animate().alpha(1f).setDuration(180L).start();
                }
            }
        });
    }

    private static void onEdgeDetached(Edge detached) {
        if (Looper.myLooper() != Looper.getMainLooper() || view != detached) return;
        removeStopWindow();
        if (pulse != null) { pulse.stop(); pulse = null; }
        view = null;
        attachedWindowType = 0;
    }

    /** Reserved target-app state: visible cue without claiming an input/scroll is currently firing. */
    private static void showReserved(Context ctx) {
        try {
            if (captureSuppressedCount > 0) {
                if (ctx != null) lastContext = ctx;
                return;
            }
            if (ctx == null || MainActivity.appVisible || view != null) return;
            lastContext = ctx;
            if (statusLabel == null || statusLabel.isEmpty()) statusLabel = "Thinking\u2026";
            Edge e = new Edge(ctx);
            e.setHold(true);
            e.setLabel(statusLabel);
            e.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (!addBorderWindow(ctx, e, "border hold window added")) return;
            view = e;
            attachStopWindow(ctx);
            pulse = new Pulse(e);
            pulse.start();
        } catch (Throwable t) { android.util.Log.w("AIssistant", "border hold show FAILED: " + t); }
    }

    private static boolean dropPreservingState() {
        boolean hadStop = removeStopWindow();
        boolean hadView = view != null;
        try {
            if (pulse != null) { pulse.stop(); pulse = null; }
            if (view != null && wm != null) {
                try { wm.removeViewImmediate(view); }
                catch (Throwable ignored) {
                    try { wm.removeView(view); } catch (Throwable ignored2) { }
                }
                android.util.Log.i("AIssistant", "border gone");
            }
        } catch (Throwable ignored) { }
        view = null;
        attachedWindowType = 0;
        return hadView || hadStop;
    }

    private static void drop() {
        visualMode = 0;
        dropPreservingState();
    }

    private static void show(Context ctx) { show(ctx, false); }

    /** onPause has already proved the app left foreground even though onStop may not run yet. */
    private static void show(Context ctx, boolean duringBackgroundTransition) {
        try {
            // Non-touchable and hidden from Accessibility. Active mode means touch/scroll/input;
            // observing mode means reading screen; hold mode means thinking/planning next step.
            if (activeOperations <= 0 || (MainActivity.appVisible && !duringBackgroundTransition)) return;
            int targetMode = visualMode == MODE_OBSERVING ? MODE_OBSERVING : MODE_ACTIVE;
            visualMode = targetMode;
            lastContext = ctx;
            if (captureSuppressedCount > 0) return;
            if (view instanceof Edge) {
                Edge edge = (Edge) view;
                edge.setMode(targetMode);
                edge.setLabel(statusLabel);
                if (pulse != null) pulse.bump();
                return;
            }
            lastContext = ctx;
            Edge e = new Edge(ctx);
            e.setMode(targetMode);
            e.setLabel(statusLabel);
            e.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (!addBorderWindow(ctx, e, "border window added")) return;
            view = e;
            attachStopWindow(ctx);
            pulse = new Pulse(e);
            pulse.start();
        } catch (Throwable t) { android.util.Log.w("AIssistant", "border show FAILED: " + t); }
    }

    /**
     * One continuous ambient orbital aurora edge + non-touchable floating micro status pill.
     * Android 13+ draws the perimeter with one AGSL RuntimeShader; API 26-32 uses a seamless
     * rotating SweepGradient rounded-rect renderer with zero corner-overlap artifacts.
     */
    private static final class Edge extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint pillMeasurePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pillRect = new RectF();
        private final long t0 = System.currentTimeMillis();
        private long lastAnimMs = t0;
        private int lastPostedStopX = Integer.MIN_VALUE;
        private int lastPostedStopY = Integer.MIN_VALUE;
        private String cachedRawLabel;
        private int cachedMaxTextW = -1;
        private String cachedRenderText = "";
        private final float density;
        private final RectF displayBounds = new RectF();
        private Path physicalScreen;
        private RuntimeShader runtime;
        private AuroraFallback fallback;
        private int mode = MODE_ACTIVE;
        private String label = "Working\u2026";
        private boolean hold;
        private float holdBlend;
        private float observeBlend;
        private float fadeAlpha;
        private float topInsetPx;
        private float innerCutoutInset;
        private float tlX, tlY, tlR;
        private float trX, trY, trR;
        private float brX, brY, brR;
        private float blX, blY, blR;

        /*
         * Orbital aurora light field measured around the perimeter with physical rounded corners.
         * Smoothly morphs between Active (Cyan -> Blue -> Mint), Observing (Sky -> Cyan), and
         * Thinking (Indigo -> Violet -> Sky) states.
         */
        private static final String AMBIENT_EDGE_SHADER =
                "uniform float2 u_resolution;\n"
                        + "uniform float u_density;\n"
                        + "uniform float u_time;\n"
                        + "uniform float u_hold;\n"
                        + "uniform float u_observe;\n"
                        + "uniform float u_fade;\n"
                        + "uniform float3 u_tl;\n"
                        + "uniform float3 u_tr;\n"
                        + "uniform float3 u_br;\n"
                        + "uniform float3 u_bl;\n"
                        + "half4 main(float2 fragCoord) {\n"
                        + "  float w = u_resolution.x;\n"
                        + "  float h = u_resolution.y;\n"
                        + "  float l = fragCoord.x;\n"
                        + "  float r = w - fragCoord.x;\n"
                        + "  float t = fragCoord.y;\n"
                        + "  float b = h - fragCoord.y;\n"
                        + "  float edge = min(min(l, r), min(t, b));\n"
                        + "  float activeTL = step(0.5, u_tl.z) * step(fragCoord.x, u_tl.x) * step(fragCoord.y, u_tl.y);\n"
                        + "  float activeTR = step(0.5, u_tr.z) * step(u_tr.x, fragCoord.x) * step(fragCoord.y, u_tr.y);\n"
                        + "  float activeBR = step(0.5, u_br.z) * step(u_br.x, fragCoord.x) * step(u_br.y, fragCoord.y);\n"
                        + "  float activeBL = step(0.5, u_bl.z) * step(fragCoord.x, u_bl.x) * step(u_bl.y, fragCoord.y);\n"
                        + "  float roundTL = mix(1000000.0, u_tl.z - length(fragCoord - u_tl.xy), activeTL);\n"
                        + "  float roundTR = mix(1000000.0, u_tr.z - length(fragCoord - u_tr.xy), activeTR);\n"
                        + "  float roundBR = mix(1000000.0, u_br.z - length(fragCoord - u_br.xy), activeBR);\n"
                        + "  float roundBL = mix(1000000.0, u_bl.z - length(fragCoord - u_bl.xy), activeBL);\n"
                        + "  edge = min(edge, min(min(roundTL, roundTR), min(roundBR, roundBL)));\n"
                        + "  float hold = clamp(u_hold, 0.0, 1.0);\n"
                        + "  float obs = clamp(u_observe, 0.0, 1.0) * (1.0 - hold);\n"
                        + "  float fadeIn = clamp(u_fade, 0.0, 1.0);\n"
                        + "  float speed = mix(mix(2.6, 1.5, obs), 0.75, hold);\n"
                        + "  float theta = atan(fragCoord.y - h * 0.5, fragCoord.x - w * 0.5);\n"
                        + "  float orb = 0.5 + 0.5 * sin(theta * 2.0 - u_time * speed);\n"
                        + "  float orb2 = 0.5 + 0.5 * cos(theta * 3.0 + u_time * speed * 0.65);\n"
                        + "  float dPx = max(edge, 0.0) / max(u_density, 0.001);\n"
                        + "  float rim = 1.0 - smoothstep(0.0, 2.2, dPx);\n"
                        + "  float bloom = exp(-dPx / mix(5.8, 4.4, hold)) * (1.0 - smoothstep(14.0, 18.0, dPx));\n"
                        + "  float beamWeight = mix(0.68, 1.18, orb * 0.68 + orb2 * 0.32);\n"
                        + "  float intensity = mix(mix(1.0, 0.80, obs), 0.58, hold);\n"
                        + "  float alphaF = (rim * 0.88 + bloom * 0.48) * beamWeight * intensity * fadeIn;\n"
                        + "  half3 actA = half3(0.133, 0.827, 0.933);\n"
                        + "  half3 actB = half3(0.231, 0.510, 0.965);\n"
                        + "  half3 actC = half3(0.063, 0.725, 0.506);\n"
                        + "  half3 obsA = half3(0.220, 0.741, 0.973);\n"
                        + "  half3 obsB = half3(0.231, 0.510, 0.965);\n"
                        + "  half3 obsC = half3(0.024, 0.714, 0.831);\n"
                        + "  half3 thkA = half3(0.388, 0.400, 0.945);\n"
                        + "  half3 thkB = half3(0.659, 0.333, 0.969);\n"
                        + "  half3 thkC = half3(0.220, 0.741, 0.973);\n"
                        + "  half3 actCol = mix(mix(actA, actB, orb), actC, orb2 * 0.45);\n"
                        + "  half3 obsCol = mix(mix(obsA, obsB, orb), obsC, orb2 * 0.35);\n"
                        + "  half3 thkCol = mix(mix(thkA, thkB, orb), thkC, orb2 * 0.35);\n"
                        + "  half3 col = mix(mix(actCol, obsCol, obs), thkCol, hold);\n"
                        + "  half alpha = half(clamp(alphaF, 0.0, 0.95));\n"
                        + "  return half4(col * alpha, alpha);\n"
                        + "}\n";

        Edge(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            float scaledDensity = c.getResources().getDisplayMetrics().scaledDensity;
            topInsetPx = 28f * density;
            p.setStyle(Paint.Style.FILL);
            p.setDither(true);
            pillBgPaint.setStyle(Paint.Style.FILL);
            pillBorderPaint.setStyle(Paint.Style.STROKE);
            pillBorderPaint.setStrokeWidth(1.2f * density);
            pillTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            pillTextPaint.setTextSize(11.5f * scaledDensity);
            pillTextPaint.setShadowLayer(2.2f * density, 0f, 0.6f * density, Color.argb(150, 0, 0, 0));
            pillMeasurePaint.set(pillTextPaint);
            dotPaint.setStyle(Paint.Style.FILL);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            if (Build.VERSION.SDK_INT >= 33) initRuntimeShader();
        }

        boolean isHold() { return hold; }
        int getMode() { return mode; }

        void setMode(int newMode) {
            this.mode = newMode;
            this.hold = (newMode == MODE_HOLD);
            invalidate();
        }

        void setHold(boolean hold) {
            setMode(hold ? MODE_HOLD : MODE_ACTIVE);
        }

        void setLabel(String label) {
            String next = (label == null || label.trim().isEmpty()) ? "Working\u2026" : label.trim();
            if (!next.equals(this.label)) {
                this.label = next;
                invalidate();
            }
        }

        @SuppressWarnings("NewApi")
        private void initRuntimeShader() {
            try {
                runtime = new RuntimeShader(AMBIENT_EDGE_SHADER);
                runtime.setFloatUniform("u_hold", holdBlend);
                runtime.setFloatUniform("u_observe", observeBlend);
                runtime.setFloatUniform("u_fade", fadeAlpha);
                p.setShader(runtime);
            } catch (Throwable ignored) {
                runtime = null;
                p.setShader(null);
            }
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (w <= 0 || h <= 0) return;
            rebuildScreenShape(getRootWindowInsets());
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            requestApplyInsets();
            post(new Runnable() { @Override public void run() { rebuildScreenShape(getRootWindowInsets()); } });
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            onEdgeDetached(this);
        }

        @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            rebuildScreenShape(insets);
            return super.onApplyWindowInsets(insets);
        }

        /** Build exact display contour once per resize/insets event, never during animation frames. */
        private void rebuildScreenShape(WindowInsets insets) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            readTopInset(insets);
            readRoundedCorners(insets, w, h);
            displayBounds.set(0, 0, w, h);
            Path shape = new Path();
            shape.addRoundRect(displayBounds, new float[] {
                    tlR, tlR, trR, trR, brR, brR, blR, blR
            }, Path.Direction.CW);
            // Camera dots/notches are hardware occlusions, not a route for the activity cue.
            // Keep the rim continuous across them; the display compositor naturally hides pixels
            // where a device has no usable panel.
            physicalScreen = shape;
            float maxR = Math.max(Math.max(tlR, trR), Math.max(brR, blR));
            innerCutoutInset = Math.max(24f * density, maxR * 0.35f + 22f * density);
            if (runtime != null) {
                setRuntimeSize(w, h);
                setRuntimeCorners();
            } else {
                fallback = new AuroraFallback(density, w, h, tlR, trR, brR, blR);
            }
            invalidate();
        }

        private void readTopInset(WindowInsets insets) {
            int top = 0;
            if (insets != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        top = Math.max(top, insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top);
                    } catch (Throwable ignored) { }
                } else {
                    try { top = Math.max(top, insets.getSystemWindowInsetTop()); } catch (Throwable ignored) { }
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) top = Math.max(top, cutout.getSafeInsetTop());
                    } catch (Throwable ignored) { }
                }
            }
            topInsetPx = top > 0 ? top : (28f * density);
        }

        /** API 31 returns each physical corner radius and its true center for this window. */
        private void readRoundedCorners(WindowInsets insets, int w, int h) {
            tlX = 0; tlY = 0; tlR = 0;
            trX = w; trY = 0; trR = 0;
            brX = w; brY = h; brR = 0;
            blX = 0; blY = h; blR = 0;
            if (insets == null || Build.VERSION.SDK_INT < 31) return;
            applyCorner(insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT), 0);
            applyCorner(insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT), 1);
            applyCorner(insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT), 2);
            applyCorner(insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT), 3);
        }

        @SuppressWarnings("NewApi")
        private void applyCorner(RoundedCorner corner, int position) {
            if (corner == null || corner.getRadius() <= 0) return;
            float x = corner.getCenter().x;
            float y = corner.getCenter().y;
            float r = corner.getRadius();
            if (position == 0) { tlX = x; tlY = y; tlR = r; }
            else if (position == 1) { trX = x; trY = y; trR = r; }
            else if (position == 2) { brX = x; brY = y; brR = r; }
            else { blX = x; blY = y; blR = r; }
        }

        @SuppressWarnings("NewApi")
        private void setRuntimeSize(int w, int h) {
            runtime.setFloatUniform("u_resolution", (float) w, (float) h);
            runtime.setFloatUniform("u_density", density);
            runtime.setFloatUniform("u_hold", holdBlend);
            runtime.setFloatUniform("u_observe", observeBlend);
            runtime.setFloatUniform("u_fade", fadeAlpha);
        }

        @SuppressWarnings("NewApi")
        private void setRuntimeCorners() {
            runtime.setFloatUniform("u_tl", tlX, tlY, tlR);
            runtime.setFloatUniform("u_tr", trX, trY, trR);
            runtime.setFloatUniform("u_br", brX, brY, brR);
            runtime.setFloatUniform("u_bl", blX, blY, blR);
        }

        @Override protected void onDraw(Canvas c) {
            long now = System.currentTimeMillis();
            float dt = Math.min(0.10f, Math.max(0.004f, (now - lastAnimMs) / 1000f));
            lastAnimMs = now;
            float seconds = (now - t0) / 1000f;
            float targetHold = mode == MODE_HOLD ? 1f : 0f;
            float targetObs = mode == MODE_OBSERVING ? 1f : 0f;
            float blendStep = Math.min(1f, dt / 0.32f);
            holdBlend += (targetHold - holdBlend) * blendStep;
            observeBlend += (targetObs - observeBlend) * blendStep;
            fadeAlpha = Math.min(1f, Math.max(0.05f, seconds / 0.22f));

            int clipped = -1;
            if (physicalScreen != null) {
                clipped = c.save();
                c.clipPath(physicalScreen);
                if (innerCutoutInset > 0f && getWidth() > innerCutoutInset * 2f && getHeight() > innerCutoutInset * 2f) {
                    c.clipOutRect(innerCutoutInset, innerCutoutInset,
                            getWidth() - innerCutoutInset, getHeight() - innerCutoutInset);
                }
            }
            if (runtime != null) drawRuntime(c, seconds);
            else if (fallback != null) fallback.draw(c, p, seconds, holdBlend, observeBlend, fadeAlpha);
            if (clipped >= 0) c.restoreToCount(clipped);

            drawStatusPill(c, seconds);
        }

        @SuppressWarnings("NewApi")
        private void drawRuntime(Canvas c, float seconds) {
            runtime.setFloatUniform("u_time", seconds);
            runtime.setFloatUniform("u_hold", holdBlend);
            runtime.setFloatUniform("u_observe", observeBlend);
            runtime.setFloatUniform("u_fade", fadeAlpha);
            c.drawPaint(p);
        }

        private void drawStatusPill(Canvas c, float seconds) {
            int w = getWidth();
            if (w <= 0) return;
            String rawText = "AI \u00b7 " + label;
            float pillH = 28f * density;
            float stopVisual = 28f * density;
            float stopPad = 4f * density;
            float gap = 6f * density;
            float hPad = 12f * density;
            float dotSpace = 14f * density;
            float maxPillW = Math.max(80f * density, w - 32f * density - gap - stopVisual);
            float maxTextW = Math.max(24f * density, maxPillW - hPad * 2f - dotSpace);
            int maxTextWRound = Math.round(maxTextW);
            if (!rawText.equals(cachedRawLabel) || maxTextWRound != cachedMaxTextW) {
                cachedRawLabel = rawText;
                cachedMaxTextW = maxTextWRound;
                cachedRenderText = TextUtils.ellipsize(
                        rawText, pillMeasurePaint, maxTextW, TextUtils.TruncateAt.END).toString();
            }
            String text = cachedRenderText;
            float textW = pillTextPaint.measureText(text);
            float pillW = Math.min(maxPillW, hPad * 2f + dotSpace + textW);
            float totalW = pillW + gap + stopVisual;
            float left = (w - totalW) * 0.5f;
            float top = topInsetPx + 8f * density;
            pillRect.set(left, top, left + pillW, top + pillH);

            int stopWinX = Math.round(left + pillW + gap - stopPad);
            int stopWinY = Math.round(top - stopPad);
            if (stopWinX != lastPostedStopX || stopWinY != lastPostedStopY) {
                lastPostedStopX = stopWinX;
                lastPostedStopY = stopWinY;
                syncStopButtonPosition(this, stopWinX, stopWinY);
            }

            float obs = observeBlend * (1f - holdBlend);
            int actAccent = Color.rgb(34, 211, 238);
            int obsAccent = Color.rgb(56, 189, 248);
            int thkAccent = Color.rgb(168, 85, 247);
            int accentColor = lerpColor(lerpColor(actAccent, obsAccent, obs), thkAccent, holdBlend);

            float radius = pillH * 0.5f;
            pillBgPaint.setColor(Color.argb((int) (116f * fadeAlpha), 11, 16, 27));
            c.drawRoundRect(pillRect, radius, radius, pillBgPaint);

            pillBorderPaint.setColor(withAlpha(accentColor, (int) (118f * fadeAlpha)));
            c.drawRoundRect(pillRect, radius, radius, pillBorderPaint);

            float dotCx = left + hPad + 3.5f * density;
            float dotCy = top + pillH * 0.5f;
            float pulseWave = 0.5f + 0.5f * (float) Math.sin(seconds * 4.5f);
            dotPaint.setColor(withAlpha(accentColor, (int) ((38f + 44f * pulseWave) * fadeAlpha)));
            c.drawCircle(dotCx, dotCy, 6.5f * density, dotPaint);
            dotPaint.setColor(withAlpha(accentColor, (int) (216f * fadeAlpha)));
            c.drawCircle(dotCx, dotCy, 3.4f * density, dotPaint);

            Paint.FontMetrics fm = pillTextPaint.getFontMetrics();
            float baseline = dotCy - (fm.ascent + fm.descent) * 0.5f;
            pillTextPaint.setColor(Color.argb((int) (232f * fadeAlpha), 248, 250, 252));
            c.drawText(text, left + hPad + dotSpace, baseline, pillTextPaint);
        }

        private static int withAlpha(int color, int alpha) {
            int clamped = Math.max(0, Math.min(255, alpha));
            return (clamped << 24) | (color & 0x00FFFFFF);
        }

        private static int lerpColor(int a, int b, float t) {
            float k = Math.max(0f, Math.min(1f, t));
            int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * k);
            int g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * k);
            int bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k);
            return Color.rgb(r, g, bl);
        }

        /** Seamless SweepGradient rounded-rect renderer for API 26-32 with zero corner artifacts. */
        private static final class AuroraFallback {
            private static final int[] ACTIVE_COLORS = {
                    0xFF22D3EE, 0xFF3B82F6, 0xFF10B981, 0xFF38BDF8, 0xFF22D3EE
            };
            private static final int[] OBSERVE_COLORS = {
                    0xFF38BDF8, 0xFF3B82F6, 0xFF06B6D4, 0xFF60A5FA, 0xFF38BDF8
            };
            private static final int[] THINK_COLORS = {
                    0xFF6366F1, 0xFFA855F7, 0xFF38BDF8, 0xFF818CF8, 0xFF6366F1
            };
            private static final float[] STOPS = { 0f, 0.25f, 0.5f, 0.75f, 1f };

            private final float density;
            private final int width, height;
            private final Path contourPath = new Path();
            private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix rotMatrix = new Matrix();
            private final int[] mixedColors = new int[5];
            private SweepGradient sweep;
            private int lastHoldQuant = -1;
            private int lastObsQuant = -1;

            AuroraFallback(float density, int w, int h, float tlR, float trR, float brR, float blR) {
                this.density = density;
                this.width = w;
                this.height = h;
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                strokePaint.setStrokeJoin(Paint.Join.ROUND);
                strokePaint.setDither(true);

                float pad = 1.1f * density;
                float defR = (tlR <= 0f && trR <= 0f && brR <= 0f && blR <= 0f) ? 10f * density : 0f;
                float rTL = tlR > 0f ? tlR : defR;
                float rTR = trR > 0f ? trR : defR;
                float rBR = brR > 0f ? brR : defR;
                float rBL = blR > 0f ? blR : defR;
                RectF r = new RectF(pad, pad, w - pad, h - pad);
                contourPath.addRoundRect(r, new float[] {
                        rTL, rTL, rTR, rTR, rBR, rBR, rBL, rBL
                }, Path.Direction.CW);
            }

            void draw(Canvas c, Paint unused, float seconds, float holdBlend, float observeBlend, float fadeAlpha) {
                float obs = observeBlend * (1f - holdBlend);
                int qHold = Math.round(holdBlend * 32f);
                int qObs = Math.round(obs * 32f);
                if (sweep == null || qHold != lastHoldQuant || qObs != lastObsQuant) {
                    lastHoldQuant = qHold;
                    lastObsQuant = qObs;
                    for (int i = 0; i < 5; i++) {
                        int base = Edge.lerpColor(ACTIVE_COLORS[i], OBSERVE_COLORS[i], obs);
                        mixedColors[i] = Edge.lerpColor(base, THINK_COLORS[i], holdBlend);
                    }
                    sweep = new SweepGradient(width * 0.5f, height * 0.5f, mixedColors, STOPS);
                    strokePaint.setShader(sweep);
                }

                float speedDegPerSec = 52f * (1f - 0.35f * obs) * (1f - 0.58f * holdBlend) + 18f * holdBlend;
                rotMatrix.setRotate((seconds * speedDegPerSec) % 360f, width * 0.5f, height * 0.5f);
                sweep.setLocalMatrix(rotMatrix);

                float breath = 0.88f + 0.12f * (float) Math.sin(seconds * (1.25f + 1.15f * (1f - holdBlend)));
                float modeIntensity = (1f - 0.18f * obs) * (1f - 0.38f * holdBlend);
                float k = breath * modeIntensity * fadeAlpha;

                strokePaint.setStrokeWidth(16f * density);
                strokePaint.setAlpha(clampAlpha(58f * k));
                c.drawPath(contourPath, strokePaint);

                strokePaint.setStrokeWidth(7f * density);
                strokePaint.setAlpha(clampAlpha(115f * k));
                c.drawPath(contourPath, strokePaint);

                strokePaint.setStrokeWidth(2.6f * density);
                strokePaint.setAlpha(clampAlpha(238f * k));
                c.drawPath(contourPath, strokePaint);
            }

            private static int clampAlpha(float v) {
                return Math.max(0, Math.min(255, Math.round(v)));
            }
        }
    }

    /** Vsync pacing keeps the orbital edge smooth while capping redraws (~40 FPS active, ~30 FPS observing, ~24 FPS thinking). */
    private static final class Pulse implements Choreographer.FrameCallback {
        private final Edge edge;
        private boolean on;
        private long lastDrawNs;

        Pulse(Edge edge) { this.edge = edge; }

        void start() {
            on = true;
            lastDrawNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }

        void stop() {
            on = false;
            Choreographer.getInstance().removeFrameCallback(this);
        }

        void bump() {
            if (on) {
                lastDrawNs = 0L;
                edge.postInvalidateOnAnimation();
            }
        }

        @Override public void doFrame(long frameTimeNanos) {
            if (!on) return;
            int m = edge.getMode();
            long minIntervalNs = m == MODE_HOLD ? 42_000_000L
                    : (m == MODE_OBSERVING ? 33_000_000L : 25_000_000L);
            if (lastDrawNs == 0L || (frameTimeNanos - lastDrawNs) >= minIntervalNs) {
                lastDrawNs = frameTimeNanos;
                try { edge.invalidate(); } catch (Throwable ignored) { }
            }
            if (on) Choreographer.getInstance().postFrameCallback(this);
        }
    }
}

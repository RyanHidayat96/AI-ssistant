package com.aissistant.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.aissistant.app.execution.PrivilegedUiClient;
import com.aissistant.app.execution.PrivilegedUiProtocol;
import com.aissistant.app.runtime.UiReadinessAdvisor;
import com.aissistant.core.NativeCore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lets the agent operate other apps through the target app's accessibility tree, non-root
 * dispatchGesture coordinate actions, and universal text input (ACTION_SET_TEXT -> Clipboard+Paste).
 *
 * Why: `input tap` goes through the physical hit-test, so an overlay of ours can swallow a tap meant
 * for the target app. Accessibility node actions target nodes directly, while coordinate gestures and
 * screenshots isolate our overlay around each physical interaction.
 */
public class AgentA11y extends AccessibilityService {
    private static final Object LOCK = new Object();
    private static final int MAX_NODES = 180;
    private static final long CONNECT_WAIT_MS = 1600L;
    private static final long OBSERVE_LAUNCH_WAIT_MS = 6500L;
    private static final long ACTION_RELAUNCH_WAIT_MS = 4000L;
    private static final long RECOVERY_WAIT_MS = 3000L;
    private static final long RECOVERY_PAUSE_MS = 120L;
    private static final long AUTO_REBIND_COOLDOWN_MS = 4000L;
    private static volatile long lastAutoRebindAttemptMs = 0L;
    private static final AtomicBoolean autoRebindInFlight = new AtomicBoolean(false);
    private static long lastToken;
    private static String lastPackage = "";
    private static String lastTreeFingerprint = "";
    private static boolean lastSnapshotPrivileged;
    private static HashMap<String, NodeRef> lastNodes = new HashMap<String, NodeRef>();
    private static volatile String lastLaunchedTargetPkg = "";
    private static volatile long lastLaunchedTargetAtMs = 0L;

    interface StatusListener {
        void onAccessibilityStatusChanged(boolean ready);
    }

    static volatile AgentA11y live;
    private static volatile Context appContext;
    private static final CopyOnWriteArrayList<StatusListener> STATUS_LISTENERS =
            new CopyOnWriteArrayList<StatusListener>();
    private static volatile boolean connectedOnce;
    private static volatile boolean cancelled;
    private static final Object UI_EVENT_LOCK = new Object();
    private static volatile long lastTargetUiEventMs = 0L;

    static void initContext(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            appContext = app != null ? app : ctx;
        }
    }

    static void addStatusListener(StatusListener listener) {
        if (listener != null && !STATUS_LISTENERS.contains(listener)) {
            STATUS_LISTENERS.add(listener);
        }
    }

    static void removeStatusListener(StatusListener listener) {
        if (listener != null) {
            STATUS_LISTENERS.remove(listener);
        }
    }

    private static void notifyStatusListeners(boolean ready) {
        for (StatusListener l : STATUS_LISTENERS) {
            try {
                l.onAccessibilityStatusChanged(ready);
            } catch (Throwable ignored) { }
        }
    }

    static boolean isEnabledInSettings(Context ctx) {
        Context c = ctx != null ? ctx : appContext;
        if (c == null) return false;
        try {
            String enabled = Settings.Secure.getString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null || enabled.trim().isEmpty()) return false;
            ComponentName service = new ComponentName(c, AgentA11y.class);
            String full = service.flattenToString();
            String shortName = service.flattenToShortString();
            for (String name : enabled.split(":")) {
                String item = name == null ? "" : name.trim();
                if (full.equals(item) || shortName.equals(item)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    static boolean hasWriteSecureSettings(Context ctx) {
        Context c = ctx != null ? ctx : appContext;
        if (c == null) return false;
        try {
            return c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Self-heals an OS-killed/crashed Accessibility binding when {@code WRITE_SECURE_SETTINGS}
     * has been granted (once via ADB, Shizuku, or root). Preserves every other enabled service.
     */
    static boolean tryAutoRebind(Context ctx, boolean forceEvenIfMissingFromSettings) {
        if (ready()) return true;
        Context c = ctx != null ? (ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx) : appContext;
        if (c == null || !hasWriteSecureSettings(c)) return false;
        if (!forceEvenIfMissingFromSettings && !isEnabledInSettings(c)) return false;
        long now = android.os.SystemClock.elapsedRealtime();
        if (!forceEvenIfMissingFromSettings
                && lastAutoRebindAttemptMs > 0L
                && (now - lastAutoRebindAttemptMs) < AUTO_REBIND_COOLDOWN_MS) {
            return false;
        }
        if (!autoRebindInFlight.compareAndSet(false, true)) return false;
        try {
            lastAutoRebindAttemptMs = android.os.SystemClock.elapsedRealtime();
            ComponentName cn = new ComponentName(c, AgentA11y.class);
            String full = cn.flattenToString();
            String shortName = cn.flattenToShortString();
            String current = Settings.Secure.getString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String withoutSelf = UiReadinessAdvisor.removeServiceEntry(current, full, shortName);
            Settings.Secure.putString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withoutSelf);
            sleepQuiet(150L);
            String withSelf = UiReadinessAdvisor.addServiceEntry(withoutSelf, full, shortName);
            Settings.Secure.putString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withSelf);
            Settings.Secure.putInt(
                    c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            boolean bound = awaitLive(1500L) != null;
            android.util.Log.i("AIssistant", "Accessibility auto-rebind ok=" + bound);
            return bound;
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "Accessibility auto-rebind failed: " + t);
            return false;
        } finally {
            autoRebindInFlight.set(false);
        }
    }

    static void cancel() {
        cancelled = true;
        synchronized (UI_EVENT_LOCK) { UI_EVENT_LOCK.notifyAll(); }
    }
    static void resetCancel() { cancelled = false; }
    static boolean isCancelled() { return cancelled; }

    @Override public void onServiceConnected() {
        initContext(this);
        synchronized (LOCK) {
            live = this;
            connectedOnce = true;
            lastToken = 0L;
            lastPackage = "";
            lastTreeFingerprint = "";
            lastSnapshotPrivileged = false;
            lastNodes = new HashMap<String, NodeRef>();
            LOCK.notifyAll();
        }
        android.util.Log.i("AIssistant", "Accessibility connected");
        notifyStatusListeners(true);
    }

    @Override public boolean onUnbind(Intent intent) {
        clearLive(this);
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        clearLive(this);
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            CharSequence pkg = e.getPackageName();
            if (pkg != null && !pkg.toString().equals(getPackageName())) {
                synchronized (UI_EVENT_LOCK) {
                    lastTargetUiEventMs = android.os.SystemClock.elapsedRealtime();
                    UI_EVENT_LOCK.notifyAll();
                }
            }
        }
    }

    static boolean isTargetWindowCurrent(String expectedPkg, int expectedWindowId) {
        if (cancelled) return false;
        boolean priv;
        synchronized (LOCK) { priv = lastSnapshotPrivileged; }
        if (priv && Boolean.TRUE.equals(RootShell.state())) {
            String fg = foregroundPackageName();
            String exp = expectedPkg == null ? "" : expectedPkg.trim();
            return exp.isEmpty() || fg.isEmpty() || exp.equals(fg) || "com.aissistant.app".equals(fg);
        }
        AgentA11y s = live;
        if (s == null) return false;
        Target t = s.target(expectedPkg);
        if (t == null) return false;
        return expectedWindowId <= 0 || t.windowId == expectedWindowId;
    }

    static void waitForUiSettle(String expectedPkg, long sinceElapsedMs, long quietMs, long maxWaitMs) {
        if (cancelled || maxWaitMs <= 0L) return;
        long now = android.os.SystemClock.elapsedRealtime();
        long deadline = now + maxWaitMs;
        long noEventDeadline = now + Math.min(maxWaitMs, Math.max(quietMs, 150L));
        synchronized (UI_EVENT_LOCK) {
            while (!cancelled) {
                long cur = android.os.SystemClock.elapsedRealtime();
                if (cur >= deadline) break;
                long lastEv = lastTargetUiEventMs;
                if (lastEv >= sinceElapsedMs) {
                    long settledAt = lastEv + quietMs;
                    if (cur >= settledAt) break;
                    long wait = Math.min(deadline - cur, settledAt - cur);
                    try { UI_EVENT_LOCK.wait(Math.max(1L, wait)); } catch (InterruptedException ignored) { break; }
                } else {
                    if (cur >= noEventDeadline) break;
                    long wait = Math.min(deadline - cur, noEventDeadline - cur);
                    try { UI_EVENT_LOCK.wait(Math.max(1L, wait)); } catch (InterruptedException ignored) { break; }
                }
            }
        }
    }

    @Override public void onInterrupt() { }

    static boolean ready() { return live != null; }

    static String activeWindowPackage() {
        AgentA11y s = live;
        if (s == null) return "";
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root != null) {
                return text(root.getPackageName());
            }
        } catch (Throwable ignored) { }
        return "";
    }

    static String foregroundPackageName() {
        AgentA11y s = live;
        if (s != null) {
            try {
                Target t = s.target("");
                if (t != null && !empty(t.packageName)) return t.packageName;
            } catch (Throwable ignored) { }
            String active = activeWindowPackage();
            if (!empty(active)) return active;
        }
        if (Boolean.TRUE.equals(RootShell.state())) {
            String winOut = RootShell.run("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'", 3);
            if (winOut != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/")
                        .matcher(winOut);
                String lastPkg = "";
                while (m.find()) {
                    lastPkg = m.group(1);
                }
                if (!empty(lastPkg)) return lastPkg;
            }
        }
        return "";
    }

    static boolean isKeyboardVisible() {
        AgentA11y s = live;
        if (s != null) {
            try {
                List<AccessibilityWindowInfo> windows = s.getWindows();
                if (windows != null) {
                    for (AccessibilityWindowInfo w : windows) {
                        if (w != null && w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) { }
        }
        if (Boolean.TRUE.equals(RootShell.state())) {
            String imOut = RootShell.run("dumpsys input_method | grep -E 'mInputShown=true|isInputViewShown=true'", 3);
            if (imOut != null && (imOut.contains("mInputShown=true") || imOut.contains("isInputViewShown=true"))) {
                return true;
            }
        }
        return false;
    }

    static String currentTreeFingerprint(String packageName) {
        synchronized (LOCK) {
            if (lastTreeFingerprint == null || lastTreeFingerprint.isEmpty()) return "";
            String wanted = packageName == null ? "" : packageName.trim();
            if (!wanted.isEmpty() && !wanted.equals(lastPackage)) return "";
            return lastTreeFingerprint;
        }
    }

    static File captureTempScreenFile(Context ctx, boolean hasRoot) {
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), "ui_verify");
        if (!dir.exists()) dir.mkdirs();
        File tmp = new File(dir, "screen_" + System.currentTimeMillis() + ".png");
        boolean ok = false;
        boolean panelIsolated = OverlayView.ensureAgentIsolation(ctx);
        boolean borderSuppressed = panelIsolated
                && AgentBorder.beginScreenshotSuppression(OverlayView.consumeLastIsolationDetachedPanel());
        try {
            if (borderSuppressed) {
                if (ready()) {
                    StringBuilder err = new StringBuilder();
                    ok = takeScreenshotToFile(tmp, err);
                }
                if (!ok && hasRoot) {
                    RootShell.run("screencap -p " + shQuoteStatic(tmp.getAbsolutePath())
                            + " && chmod 644 " + shQuoteStatic(tmp.getAbsolutePath()), 8);
                    ok = tmp.isFile() && tmp.length() > 100;
                }
            }
        } finally {
            if (borderSuppressed) {
                try { AgentBorder.endScreenshotSuppression(ctx); } catch (Throwable ignored) { }
            }
            if (panelIsolated) {
                try { OverlayView.finishAgentObservation(ctx); } catch (Throwable ignored) { }
            }
        }
        if (!ok) {
            try { tmp.delete(); } catch (Throwable ignored) { }
            return null;
        }
        return tmp;
    }

    private static String shQuoteStatic(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    static boolean takeScreenshotToFile(final File outFile, final StringBuilder errorOut) {
        if (outFile == null) {
            if (errorOut != null) errorOut.append("missing output path");
            return false;
        }
        if (Build.VERSION.SDK_INT < 30) {
            if (errorOut != null) errorOut.append("Accessibility screenshot requires Android 11+ (API 30+)");
            return false;
        }
        AgentA11y s = awaitLive(CONNECT_WAIT_MS);
        if (s == null) {
            if (errorOut != null) errorOut.append("Accessibility service not enabled");
            return false;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = new boolean[1];
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            s.takeScreenshot(Display.DEFAULT_DISPLAY, exec, new AccessibilityService.TakeScreenshotCallback() {
                @Override
                public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    HardwareBuffer buffer = null;
                    Bitmap hwBmp = null;
                    Bitmap swBmp = null;
                    try {
                        buffer = result.getHardwareBuffer();
                        if (buffer == null) {
                            if (errorOut != null) errorOut.append("empty hardware buffer");
                            return;
                        }
                        ColorSpace cs = result.getColorSpace();
                        hwBmp = Bitmap.wrapHardwareBuffer(buffer, cs);
                        if (hwBmp == null) {
                            if (errorOut != null) errorOut.append("failed to wrap hardware buffer");
                            return;
                        }
                        swBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false);
                        if (swBmp == null) {
                            if (errorOut != null) errorOut.append("failed to copy bitmap");
                            return;
                        }
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            if (swBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                                fos.flush();
                                try { outFile.setReadable(true, false); } catch (Throwable ignored) { }
                                ok[0] = outFile.isFile() && outFile.length() > 0;
                            } else if (errorOut != null) {
                                errorOut.append("PNG compression failed");
                            }
                        }
                    } catch (Throwable t) {
                        if (errorOut != null) errorOut.append(t.getMessage() == null ? t.toString() : t.getMessage());
                    } finally {
                        try { if (swBmp != null && !swBmp.isRecycled()) swBmp.recycle(); } catch (Throwable ignored) { }
                        try { if (hwBmp != null && !hwBmp.isRecycled()) hwBmp.recycle(); } catch (Throwable ignored) { }
                        try { if (buffer != null) buffer.close(); } catch (Throwable ignored) { }
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    if (errorOut != null) {
                        switch (errorCode) {
                            case AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW:
                                errorOut.append("target window uses FLAG_SECURE (system blocks screenshot)");
                                break;
                            case AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT:
                                errorOut.append("screenshot rate limited by Android; wait 1s and retry");
                                break;
                            case AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS:
                                errorOut.append("Accessibility screenshot permission unavailable (re-enable Accessibility service)");
                                break;
                            default:
                                errorOut.append("takeScreenshot error code " + errorCode);
                                break;
                        }
                    }
                    latch.countDown();
                }
            });
            if (!latch.await(6, TimeUnit.SECONDS)) {
                if (errorOut != null && errorOut.length() == 0) errorOut.append("screenshot timed out");
                return false;
            }
            return ok[0];
        } catch (Throwable t) {
            if (errorOut != null) errorOut.append(t.getMessage() == null ? t.toString() : t.getMessage());
            return false;
        } finally {
            exec.shutdownNow();
        }
    }

    static String statusLine() {
        if (ready()) {
            return "target-window accessibility: enabled";
        }
        if (appContext != null && isEnabledInSettings(appContext)) {
            return "target-window accessibility: disconnected/crashed (enabled in Settings, needs OFF->ON toggle)";
        }
        return "target-window accessibility: disabled; enable AI-ssistant in Android Accessibility settings";
    }

    /** When the target window vanished, relaunch it once and give it a moment. Usual cause: the
     *  target's own gate / anti-tamper closed its activity, so focus fell to whatever app was last used. */
    private static void relaunchTarget(Context ctx, String pkg) {
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            lastLaunchedTargetPkg = pkg == null ? "" : pkg.trim();
            lastLaunchedTargetAtMs = android.os.SystemClock.elapsedRealtime();
        } catch (Throwable ignored) { }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private static Target waitForTarget(AgentA11y s, String packageName, long timeoutMs) {
        if (s == null || cancelled) return null;
        Target target = s.target(packageName);
        if (target != null || timeoutMs <= 0L) return target;
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        while (!cancelled && android.os.SystemClock.elapsedRealtime() < deadline) {
            if (!pause(180L) || cancelled) return null;
            target = s.target(packageName);
            if (target != null) return target;
        }
        return null;
    }

    static final class ObservedSnapshot {
        final boolean ok;
        final boolean restricted;
        final String packageName;
        final String rawObserveText;
        final String structuredJson;
        final int windowId;

        ObservedSnapshot(boolean ok, boolean restricted, String packageName,
                         String rawObserveText, String structuredJson) {
            this(ok, restricted, packageName, rawObserveText, structuredJson, -1);
        }

        ObservedSnapshot(boolean ok, boolean restricted, String packageName,
                         String rawObserveText, String structuredJson, int windowId) {
            this.ok = ok;
            this.restricted = restricted;
            this.packageName = packageName == null ? "" : packageName;
            this.rawObserveText = rawObserveText == null ? "" : rawObserveText;
            this.structuredJson = structuredJson == null ? "{}" : structuredJson;
            this.windowId = windowId;
        }
    }

    static String observe(String packageName) {
        return observeForFastUi(packageName).rawObserveText;
    }

    private static boolean isSelfForeground(Context ctx) {
        if (ctx == null) return false;
        String fg = foregroundPackageName();
        return !fg.isEmpty() && fg.equals(ctx.getPackageName());
    }

    static ObservedSnapshot observeForFastUi(String packageName) {
        if (cancelled) {
            return new ObservedSnapshot(false, false, packageName, "[observe_app stopped: cancelled]", "{}");
        }
        AgentA11y s = awaitLive(CONNECT_WAIT_MS);
        if (s == null) {
            boolean hasRoot = Boolean.TRUE.equals(RootShell.state()) || RootShell.ensureDetected();
            Context ctx = MainActivity.instance;
            if (hasRoot && ctx != null) {
                boolean borderActive = (!empty(packageName) || !isSelfForeground(ctx))
                        && AgentBorder.beginObservingOperation(ctx, "Observing screen");
                try {
                    ObservedSnapshot priv = observeViaPrivilegedUi(ctx, packageName);
                    if (priv == null && !empty(packageName)) {
                        long settleDeadline = android.os.SystemClock.elapsedRealtime() + 1200L;
                        while (!cancelled && priv == null && android.os.SystemClock.elapsedRealtime() < settleDeadline) {
                            pause(250L);
                            priv = observeViaPrivilegedUi(ctx, packageName);
                        }
                    }
                    if (priv == null && !empty(packageName)) {
                        relaunchTarget(ctx, packageName);
                        long deadline = android.os.SystemClock.elapsedRealtime() + 4500L;
                        while (!cancelled && priv == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                            pause(350L);
                            priv = observeViaPrivilegedUi(ctx, packageName);
                        }
                    }
                    if (priv != null) return priv;
                } finally {
                    if (borderActive) AgentBorder.endOperation();
                }
            }
            return new ObservedSnapshot(false, false, packageName, unavailable(), "{}");
        }
        if (cancelled) {
            return new ObservedSnapshot(false, false, packageName, "[observe_app stopped: cancelled]", "{}");
        }
        boolean borderActive = false;
        try {
            if (!empty(packageName) || !isSelfForeground(s)) {
                borderActive = AgentBorder.beginObservingOperation(s, "Observing screen");
            }
            boolean hasRoot = Boolean.TRUE.equals(RootShell.state()) || RootShell.ensureDetected();
            Target target = waitForTarget(s, packageName, empty(packageName) ? 800L : 1200L);
            if (target == null) {
                String winOut = null;
                boolean alreadyForeground = false;
                if (hasRoot && !empty(packageName)) {
                    winOut = RootShell.run("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'", 4);
                    alreadyForeground = winOut != null && winOut.contains(packageName);
                }
                if (!empty(packageName)) {
                    if (alreadyForeground) {
                        target = waitForTarget(s, packageName, 400L);
                    } else {
                        relaunchTarget(s, packageName);
                        if (hasRoot) {
                            target = waitForTarget(s, packageName, 2200L);
                            if (target == null) {
                                winOut = RootShell.run("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'", 4);
                                alreadyForeground = winOut != null && winOut.contains(packageName);
                                if (!alreadyForeground) {
                                    long remain = Math.max(0L, OBSERVE_LAUNCH_WAIT_MS - 2200L);
                                    target = waitForTarget(s, packageName, remain);
                                }
                            }
                        } else {
                            target = waitForTarget(s, packageName, OBSERVE_LAUNCH_WAIT_MS);
                        }
                    }
                }
                if (target == null) {
                    clearSnapshot(packageName);
                    if (hasRoot) {
                        ObservedSnapshot priv = observeViaPrivilegedUi(s, packageName);
                        if (priv != null) return priv;
                    }
                    int winCount = 0;
                    int otherAppWins = 0;
                    String activePkg = "";
                    try {
                        List<AccessibilityWindowInfo> ws = s.getWindows();
                        winCount = ws == null ? -1 : ws.size();
                        if (ws != null) {
                            String selfPkg = s.getPackageName();
                            for (AccessibilityWindowInfo w : ws) {
                                if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                                AccessibilityNodeInfo wr = null;
                                try { wr = w.getRoot(); } catch (Throwable ignored) { }
                                String wp = wr != null ? text(wr.getPackageName()) : "";
                                if (!wp.isEmpty() && !wp.equals(selfPkg)) otherAppWins++;
                            }
                        }
                        AccessibilityNodeInfo ar = s.getRootInActiveWindow();
                        if (ar != null) activePkg = text(ar.getPackageName());
                    } catch (Throwable ignored) { }

                    boolean restrictedForeground = false;
                    if (!empty(packageName)) {
                        if (winOut != null && winOut.contains(packageName)) {
                            restrictedForeground = true;
                        } else if (!hasRoot && !MainActivity.appVisible && otherAppWins == 0 && activePkg.isEmpty()
                                && packageName.equals(lastLaunchedTargetPkg)
                                && (android.os.SystemClock.elapsedRealtime() - lastLaunchedTargetAtMs) <= 45000L) {
                            restrictedForeground = true;
                        }
                    }
                    if (restrictedForeground) {
                        android.util.Log.w("AIssistant", "observe_app accessibility_tree=restricted req="
                                + packageName + " winCount=" + winCount + " activePkg=" + activePkg);
                        String txt = "TARGET WINDOW foreground_confirmed=true package=" + packageName
                                + " accessibility_tree=restricted\n"
                                + "The target app is open in foreground, but the OS/app hides its Accessibility tree. "
                                + "Do NOT repeat observe_app or drive_app_fast, and do NOT run raw shell `screencap`, `tesseract`, or `input tap`/`swipe`/`text`. "
                                + "Read exact tap(x, y) coordinates from OCR_TEXT_COORDS and/or the attached coordinate-grid screenshot, "
                                + "then operate exclusively via gesture_app (which returns automatic screen_changed + post-action OCR_TEXT_COORDS), "
                                + "type_text, scroll_app (node=\"auto\"), and take_screenshot. "
                                + "Do not re-run `am start` while already inside the target app screen; inspect `screen_changed` in verification output instead of repeating submissions.";
                        return new ObservedSnapshot(false, true, packageName, txt, "{}");
                    }
                    android.util.Log.w("AIssistant", "observe_app window not visible req=" + packageName
                            + " winCount=" + winCount + " activePkg=" + activePkg);
                    String fallbackAdvice = hasRoot
                            ? "if the app opened visually without exposing Accessibility nodes (common on restricted/custom/game UIs), use take_screenshot + gesture_app + type_text + scroll_app; if it keeps disappearing, switch to static (jadx/apktool) or hook (frida).]"
                            : "if the app opened visually without exposing Accessibility nodes (restricted/Flutter/WebView/game), use take_screenshot + gesture_app + type_text + scroll_app; otherwise inspect via inspect_dispatch or re-open cleanly.]";
                    String txt = "[target app Accessibility window not visible: "
                            + (empty(packageName) ? "foreground app" : packageName)
                            + ". Launch/wait was attempted but no target application window appeared within "
                            + (OBSERVE_LAUNCH_WAIT_MS / 1000L)
                            + "s. If the app is already open, wait briefly and call observe_app once more; "
                            + fallbackAdvice;
                    return new ObservedSnapshot(false, false, packageName, txt, "{}");
                }
            }
            long token = System.currentTimeMillis();
            HashMap<String, NodeRef> refs = new HashMap<String, NodeRef>();
            StringBuilder b = new StringBuilder();
            b.append("TARGET WINDOW token=").append(token)
                    .append(" package=").append(target.packageName)
                    .append(" window=").append(target.windowId)
                    .append('\n');
            b.append("AI-ssistant overlay excluded. Use act_app with node ids below.\n");
            ArrayList<CapturedNode> collected = new ArrayList<CapturedNode>();
            walkCaptured(target.root, "", 0, collected, "");
            ArrayList<CapturedNode> emitted = new ArrayList<CapturedNode>();
            for (CapturedNode c : collected) {
                if (c.absorbedByClickableParent) continue;
                boolean interactive = c.click || c.longClick || c.edit || c.scroll || c.check;
                if (!interactive && c.text.isEmpty() && c.desc.isEmpty()) continue;
                if (collected.size() > 1 && c.path.isEmpty() && !interactive && c.text.isEmpty() && c.desc.isEmpty()) continue;
                emitted.add(c);
            }
            if (emitted.isEmpty()) emitted.addAll(collected);
            Collections.sort(emitted, new Comparator<CapturedNode>() {
                @Override public int compare(CapturedNode a, CapturedNode d) {
                    int rowA = a.bounds.top / 24;
                    int rowB = d.bounds.top / 24;
                    if (rowA != rowB) return Integer.compare(rowA, rowB);
                    int leftCmp = Integer.compare(a.bounds.left, d.bounds.left);
                    if (leftCmp != 0) return leftCmp;
                    return Integer.compare(a.order, d.order);
                }
            });
            JSONArray jsonNodes = new JSONArray();
            int emittedCount = 0;
            for (CapturedNode c : emitted) {
                if (b.length() > 60000 || emittedCount >= MAX_NODES) break;
                String id = "n" + emittedCount++;
                refs.put(id, new NodeRef(target.packageName, c.path, c.node));
                b.append(id).append(' ').append(describeCompact(c)).append('\n');
                try {
                    JSONObject no = new JSONObject();
                    no.put("id", id);
                    no.put("class", c.cls);
                    no.put("text", !c.text.isEmpty() ? c.text : c.descendantLabel);
                    no.put("desc", c.desc);
                    no.put("viewId", c.viewId);
                    no.put("left", c.bounds.left);
                    no.put("top", c.bounds.top);
                    no.put("right", c.bounds.right);
                    no.put("bottom", c.bounds.bottom);
                    no.put("click", c.click);
                    no.put("longClick", c.longClick);
                    no.put("edit", c.edit);
                    no.put("scroll", c.scroll);
                    no.put("check", c.check);
                    if (c.check) no.put("checked", c.checked);
                    if (c.selected) no.put("selected", true);
                    if (c.focused) no.put("focused", true);
                    if (!c.editValue.isEmpty()) no.put("currentValue", c.editValue);
                    jsonNodes.put(no);
                } catch (Throwable ignored) { }
            }
            if (emittedCount == 0) {
                if (Boolean.TRUE.equals(RootShell.state())) {
                    ObservedSnapshot priv = observeViaPrivilegedUi(s, target.packageName);
                    if (priv != null) return priv;
                }
                b.append("(no useful target nodes; use take_screenshot + gesture_app + type_text + scroll_app for Flutter/WebView/canvas/game UIs)\n");
            }
            synchronized (LOCK) {
                lastToken = token;
                lastPackage = target.packageName;
                lastNodes = refs;
                lastSnapshotPrivileged = false;
                lastTreeFingerprint = NativeCore.callString(
                        "agent.ui_resolver", "treeFingerprint", jsonNodes.toString());
            }
            String struct = "{}";
            try {
                android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
                JSONObject rootJson = new JSONObject();
                rootJson.put("package", target.packageName);
                rootJson.put("screenWidth", dm != null ? dm.widthPixels : 1080);
                rootJson.put("screenHeight", dm != null ? dm.heightPixels : 2400);
                rootJson.put("nodes", jsonNodes);
                struct = rootJson.toString();
            } catch (Throwable ignored) { }
            return new ObservedSnapshot(emittedCount > 0, false, target.packageName, b.toString(), struct, target.windowId);
        } catch (Throwable t) {
            return new ObservedSnapshot(false, false, packageName, "observe_app failed: " + t, "{}");
        } finally {
            if (borderActive) AgentBorder.endOperation();
        }
    }

    static String performBack() {
        if (cancelled) return "[act_app stopped: cancelled]";
        AgentA11y s = awaitLive(CONNECT_WAIT_MS);
        boolean hasRoot = Boolean.TRUE.equals(RootShell.state());
        if (s == null && !hasRoot) return unavailable();
        if (cancelled) return "[act_app stopped: cancelled]";
        if (s != null) AgentBorder.pulseAccessibilityOperation(s, "Back\u2026");
        boolean ok = false;
        if (s != null) {
            try { ok = s.performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) { }
        }
        if (!ok && hasRoot) {
            Context ctx = s != null ? s : MainActivity.instance;
            if (ctx != null && PrivilegedUiClient.keyEvent(ctx, 4)) {
                ok = true;
            } else {
                String out = RootShell.run("input keyevent 4", 4);
                ok = out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out);
            }
        }
        String pkg;
        synchronized (LOCK) { pkg = lastPackage; }
        if (ok) clearSnapshot(pkg);
        return "act_app package=" + pkg + " action=back ok=" + ok;
    }

    static String act(String packageName, String nodeId, String action, String text) {
        if (cancelled) return "[act_app stopped: cancelled]";
        AgentA11y s = awaitLive(CONNECT_WAIT_MS);
        try {
            if (empty(nodeId)) return "[act_app error: missing node id. Run observe_app first.]";
            if (empty(action)) return "[act_app error: missing action.]";
            String act = action.trim().toLowerCase(Locale.ENGLISH);
            NodeRef ref;
            long token;
            synchronized (LOCK) {
                ref = lastNodes.get(nodeId.trim());
                token = lastToken;
            }
            if (ref == null) {
                if (s == null) return unavailable();
                return "[act_app error: stale or unknown node id " + nodeId + ". Run observe_app again.]";
            }
            if (!empty(packageName) && !packageName.trim().equals(ref.packageName)) {
                return "[act_app refused: node belongs to " + ref.packageName + ", not " + packageName + "]";
            }
            if (ref.privileged) {
                return actViaPrivilegedUi(s != null ? s : MainActivity.instance, token, nodeId, ref, act, text);
            }
            if (s == null) return unavailable();
            if (cancelled) return "[act_app stopped: cancelled]";
            Target target = waitForTarget(s, ref.packageName, 800L);
            if (target == null) {
                relaunchTarget(s, ref.packageName);
                Target again = waitForTarget(s, ref.packageName, ACTION_RELAUNCH_WAIT_MS);
                if (again == null) return "[act_app error: " + ref.packageName + " closed its own window. Relaunched "
                        + "once; if it keeps closing, use the static/hook route instead of chasing focus.]";
                target = again;
            }
            AccessibilityNodeInfo node = byPath(target.root, ref.path);
            boolean drifted = node == null
                    || (!ref.viewId.isEmpty() && !ref.viewId.equals(clean(text(node.getViewIdResourceName())).replace(":id/", "/")));
            String recoveredFrom = "";
            if (drifted) {
                AccessibilityNodeInfo resolved = recoverDriftedNode(target, ref, act);
                if (resolved != null) {
                    node = resolved;
                    recoveredFrom = " (resolved via UI resolver)";
                }
            }
            if (node == null) return "[act_app error: node changed since observe_app. Run observe_app again.]";
            String nodePackage = text(node.getPackageName());
            if (nodePackage.startsWith(s.getPackageName())) {
                return "[act_app refused: node belongs to AI-ssistant overlay]";
            }

            boolean ok;
            if ("click".equals(act)) {
                AccessibilityNodeInfo c = clickable(node);
                if (c == null) c = firstClickableDescendant(node, 2);
                if (c == null) {
                    Rect r = new Rect();
                    try { node.getBoundsInScreen(r); } catch (Throwable ignored) { }
                    int cx = Math.max(1, r.centerX());
                    int cy = Math.max(1, r.centerY());
                    return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                            + " action=click ok=false\n[act_app refused: node is not clickable ("
                            + describe(node, ref.path) + "). Pick a node marked 'click'/'edit', "
                            + "or use gesture_app(action=\"tap\", x=" + cx + ", y=" + cy + ").]";
                }
                AgentBorder.pulseAccessibilityOperation(s, "Clicking\u2026");
                ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            } else if ("long_click".equals(act)) {
                AgentBorder.pulseAccessibilityOperation(s, "Long pressing\u2026");
                ok = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
            } else if ("focus".equals(act)) {
                AgentBorder.pulseAccessibilityOperation(s, "Focusing\u2026");
                ok = node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            } else if ("set_text".equals(act)) {
                AccessibilityNodeInfo edit = editable(node);
                if (edit == null) edit = firstEditableDescendant(node, 3);
                if (edit == null) {
                    return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                            + " action=set_text ok=false\n[act_app refused: node is not editable ("
                            + describe(node, ref.path) + "). Click the search/input bar first, call observe_app, "
                            + "then call set_text/type_text on the node marked 'edit'.]";
                }
                String payload = text == null ? "" : text;
                Bundle b = new Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, payload);
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                AgentBorder.pulseAccessibilityOperation(s, "Typing\u2026");
                ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                if (!ok && !payload.isEmpty() && AgentImeService.ready()) {
                    ok = AgentImeService.commitText(payload, true, false);
                }
                if (!ok && !payload.isEmpty() && setClipboardTextMainThread(s, payload)) {
                    ok = edit.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                }
            } else if ("submit".equals(act)) {
                AccessibilityNodeInfo targetNode = editable(node);
                if (targetNode == null) targetNode = firstEditableDescendant(node, 3);
                if (targetNode == null) targetNode = node;
                AgentBorder.pulseAccessibilityOperation(s, "Submitting\u2026");
                targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                ok = false;
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    try {
                        ok = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                    } catch (Throwable ignored) { }
                }
                if (!ok && Boolean.TRUE.equals(RootShell.state())) {
                    String keyOut = RootShell.run("input keyevent 66", 4);
                    if (keyOut != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(keyOut)) {
                        ok = true;
                    }
                }
            } else if ("scroll_forward".equals(act)) {
                AccessibilityNodeInfo scroll = scrollable(node);
                if (scroll == null) {
                    return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                            + " action=" + act + " ok=false\n[act_app refused: node is not scrollable]";
                }
                AgentBorder.pulseAccessibilityOperation(s, "Scrolling\u2026");
                ok = scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            } else if ("scroll_backward".equals(act)) {
                AccessibilityNodeInfo scroll = scrollable(node);
                if (scroll == null) {
                    return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                            + " action=" + act + " ok=false\n[act_app refused: node is not scrollable]";
                }
                AgentBorder.pulseAccessibilityOperation(s, "Scrolling\u2026");
                ok = scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            } else {
                return "[act_app error: unsupported action " + act
                        + ". Use click, long_click, focus, set_text, submit, scroll_forward, scroll_backward.]";
            }
            String detail = describe(node, ref.path);
            // Any successful node action can change hierarchy/focus. Never let a later tool call
            // reuse this node map; it must observe a current target snapshot first.
            if (ok) clearSnapshot(ref.packageName);
            return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                    + " action=" + act + " ok=" + ok + recoveredFrom + "\n" + detail;
        } catch (Throwable t) {
            return "act_app failed: " + t;
        }
    }

    /**
     * Repeats a node scroll for a bounded duration. Unlike `input swipe`, this action is delivered
     * to the target node, so the user can keep using the visible AI-ssistant overlay.
     */
    static String scrollFor(String packageName, String nodeId, String direction, int durationMs, int intervalMs) {
        String pkgTrimmed = packageName == null ? "" : packageName.trim();
        AgentA11y s = awaitLive(CONNECT_WAIT_MS);
        String way = direction == null ? "" : direction.trim().toLowerCase(Locale.ENGLISH);
        if (!"forward".equals(way) && !"backward".equals(way))
            return "[scroll_app error: direction must be forward or backward.]";
        if (durationMs < 100 || durationMs > 30000)
            return "[scroll_app error: duration_ms must be 100 to 30000.]";
        int interval = intervalMs <= 0 ? 450 : intervalMs;
        if (interval < 80 || interval > 2000)
            return "[scroll_app error: interval_ms must be 80 to 2000.]";
        if (s == null) {
            if (Boolean.TRUE.equals(RootShell.state()) && !pkgTrimmed.isEmpty()) {
                return scrollViaRootShell(null, pkgTrimmed, way, durationMs, interval);
            }
            return unavailable();
        }
        boolean borderActive = false;
        try {
            NodeRef ref = null;
            long token = 0L;
            if (!empty(nodeId)) {
                synchronized (LOCK) {
                    ref = lastNodes.get(nodeId.trim());
                    token = lastToken;
                }
            }
            if (ref != null && !pkgTrimmed.isEmpty() && !pkgTrimmed.equals(ref.packageName)) {
                ref = null;
            }
            if (ref == null) {
                if (pkgTrimmed.isEmpty()) {
                    return "[scroll_app error: missing package or valid node id. Run observe_app first.]";
                }
                Target autoTarget = waitForTarget(s, pkgTrimmed, 1200L);
                if (autoTarget == null) {
                    relaunchTarget(s, pkgTrimmed);
                    autoTarget = waitForTarget(s, pkgTrimmed, OBSERVE_LAUNCH_WAIT_MS);
                }
                if (autoTarget != null) {
                    String path = firstScrollablePath(autoTarget.root, "", 0);
                    if (path != null) {
                        ref = new NodeRef(autoTarget.packageName, path, byPath(autoTarget.root, path));
                        token = System.currentTimeMillis();
                    }
                }
                if (ref == null) {
                    if (s != null && Build.VERSION.SDK_INT >= 24) {
                        return scrollViaDispatchGesture(s, pkgTrimmed, way, durationMs, interval);
                    }
                    if (Boolean.TRUE.equals(RootShell.state())) {
                        return scrollViaRootShell(s, pkgTrimmed, way, durationMs, interval);
                    }
                    return "[scroll_app error: scrollable UI node not found for " + pkgTrimmed + ". Run observe_app first.]";
                }
            }

            Target initialTarget = waitForTarget(s, ref.packageName, 800L);
            if (initialTarget == null) {
                relaunchTarget(s, ref.packageName);
                initialTarget = waitForTarget(s, ref.packageName, ACTION_RELAUNCH_WAIT_MS);
                if (initialTarget == null) {
                    if (Boolean.TRUE.equals(RootShell.state())) {
                        return scrollViaRootShell(s, ref.packageName, way, durationMs, interval);
                    }
                    return "[scroll_app error: " + ref.packageName + " closed its own window. "
                            + "Relaunched once; if it keeps closing, use the static/hook route instead of chasing focus.]";
                }
            }
            AccessibilityNodeInfo initialNode = resolveScrollable(initialTarget, ref);
            if (initialNode == null) {
                if (Build.VERSION.SDK_INT >= 24) {
                    return scrollViaDispatchGesture(s, ref.packageName, way, durationMs, interval);
                }
                if (Boolean.TRUE.equals(RootShell.state())) {
                    return scrollViaRootShell(s, ref.packageName, way, durationMs, interval);
                }
                return "[scroll_app error: node changed since observe_app. Run observe_app again.]";
            }
            if (text(initialNode.getPackageName()).startsWith(s.getPackageName()))
                return "[scroll_app refused: node belongs to AI-ssistant overlay]";
            if (scrollable(initialNode) == null) return "[scroll_app refused: node is not scrollable]";
            borderActive = AgentBorder.beginAccessibilityOperation(s);
            if (borderActive) AgentBorder.setStatusLabel("Scrolling\u2026");

            long started = android.os.SystemClock.elapsedRealtime();
            long deadline = started + durationMs;
            int steps = 0;
            String stopped = "duration reached";
            long reconnectSince = -1L;
            while (!cancelled && android.os.SystemClock.elapsedRealtime() < deadline) {
                long now = android.os.SystemClock.elapsedRealtime();
                long remain = deadline - now;
                AgentA11y current = awaitLive(Math.min(RECOVERY_PAUSE_MS, Math.max(0L, remain)));
                if (cancelled) { stopped = "cancelled"; break; }
                if (current == null) {
                    if (reconnectSince < 0L) reconnectSince = now;
                    if (now - reconnectSince >= RECOVERY_WAIT_MS) {
                        stopped = "accessibility service reconnecting";
                        break;
                    }
                    pause(Math.min(RECOVERY_PAUSE_MS, Math.max(0L, remain)));
                    continue;
                }
                reconnectSince = -1L;
                Target target = current.target(ref.packageName);
                if (target == null) { stopped = "target not visible"; break; }
                AccessibilityNodeInfo node = resolveScrollable(target, ref);
                if (node == null) { stopped = "scroll target changed"; break; }
                String nodePackage = text(node.getPackageName());
                if (nodePackage.startsWith(s.getPackageName())) {
                    stopped = "refused AI-ssistant overlay";
                    break;
                }
                boolean ok = node.performAction("forward".equals(way)
                        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                if (!ok) { stopped = "target cannot scroll further"; break; }
                steps++;
                long afterActionRemaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (afterActionRemaining <= 0) break;
                if (!pause(Math.min((long) interval, afterActionRemaining))) {
                    stopped = cancelled ? "cancelled" : "interrupted";
                    break;
                }
            }
            if (cancelled) stopped = "cancelled";
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            if (steps > 0) clearSnapshot(ref.packageName);
            String doneNote = (steps > 0 && "duration reached".equals(stopped))
                    ? ("\nScroll action completed (" + steps + " steps, " + elapsed
                    + " ms). If no further action was requested, give a brief final reply in plain text now without calling more tools.")
                    : "";
            return "scroll_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                    + " direction=" + way + " elapsed_ms=" + elapsed + " steps=" + steps + " stopped=" + stopped
                    + "\nAI-ssistant overlay excluded." + doneNote;
        } catch (Throwable t) {
            return "scroll_app failed: " + t;
        } finally {
            if (borderActive) AgentBorder.endOperation();
        }
    }

    /**
     * Redirect ordinary raw swipes only when Accessibility already exposes a real scroll target.
     * Canvas/game UIs without a scroll node retain their raw-input fallback.
     */
    static String rawSwipeRedirect() {
        AgentA11y s = live;
        if (s == null) return "";
        try {
            Target target = s.target("");
            if (target == null) return "";
            String path = firstScrollablePath(target.root, "", 0);
            if (path == null) return "";
            long token = System.currentTimeMillis();
            HashMap<String, NodeRef> refs = new HashMap<String, NodeRef>();
            refs.put("n0", new NodeRef(target.packageName, path, byPath(target.root, path)));
            synchronized (LOCK) {
                lastToken = token;
                lastPackage = target.packageName;
                lastNodes = refs;
            }
            return "[RAW SCROLL NOT EXECUTED: target package " + target.packageName
                    + " has Accessibility scroll node n0. Use scroll_app with package=\"" + target.packageName
                    + "\", node=\"n0\", direction=\"forward\" or \"backward\", and requested duration_ms. "
                    + "This keeps AI-ssistant overlay visible and excluded from agent UI access.]";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Accessibility can be rebound by Android while the app process remains alive. Wait briefly
     * for that normal lifecycle event instead of treating a transient null reference as revoked
     * user permission. */
    private static AgentA11y awaitLive(long timeoutMs) {
        AgentA11y current = live;
        if (current != null || timeoutMs <= 0L) return current;
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        synchronized (LOCK) {
            while ((current = live) == null) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0L) return null;
                try { LOCK.wait(Math.min(remaining, 200L)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return current;
        }
    }

    private static void clearLive(AgentA11y service) {
        boolean cleared = false;
        synchronized (LOCK) {
            if (live != service) return; // Never let a stale instance clear a newly rebound one.
            live = null;
            lastToken = 0L;
            lastPackage = "";
            lastTreeFingerprint = "";
            lastSnapshotPrivileged = false;
            lastNodes = new HashMap<String, NodeRef>();
            LOCK.notifyAll();
            cleared = true;
        }
        android.util.Log.i("AIssistant", "Accessibility disconnected");
        if (cleared) notifyStatusListeners(false);
    }

    private static String unavailable() {
        if (connectedOnce) {
            return "[accessibility service reconnecting; wait briefly and retry the same target-window action]";
        }
        if (appContext != null && isEnabledInSettings(appContext)) {
            return "[accessibility service is enabled in Android Settings but disconnected/crashed by the OS. Stop shell retries and ask the user to open Android Accessibility settings and toggle AI-ssistant OFF then ON.]";
        }
        return "[accessibility service not enabled. Stop shell retries without root and ask the user to enable AI-ssistant in Android Accessibility settings.]";
    }

    /** Token for the currently actionable tree. Empty means raw/canvas fallback may be considered. */
    static String activeSnapshotToken(String packageName) {
        synchronized (LOCK) {
            if (lastToken <= 0L || lastNodes.isEmpty()) return "";
            String wanted = packageName == null ? "" : packageName.trim();
            if (!wanted.isEmpty() && !wanted.equals(lastPackage)) return "";
            return String.valueOf(lastToken);
        }
    }

    static boolean hasActionableSnapshot() {
        return !activeSnapshotToken("").isEmpty();
    }

    private static void clearSnapshot(String packageName) {
        synchronized (LOCK) {
            String wanted = packageName == null ? "" : packageName.trim();
            if (!wanted.isEmpty() && !wanted.equals(lastPackage)) return;
            lastToken = 0L;
            lastPackage = "";
            lastTreeFingerprint = "";
            lastSnapshotPrivileged = false;
            lastNodes = new HashMap<String, NodeRef>();
        }
    }

    private static boolean pause(long delayMs) {
        if (cancelled) return false;
        if (delayMs <= 0L) return true;
        long deadline = android.os.SystemClock.elapsedRealtime() + delayMs;
        while (!cancelled) {
            long remain = deadline - android.os.SystemClock.elapsedRealtime();
            if (remain <= 0L) return !cancelled;
            try {
                Thread.sleep(Math.min(100L, remain));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Resolve a scrolling container again after list rows or window hierarchy change. */
    private static AccessibilityNodeInfo resolveScrollable(Target target, NodeRef ref) {
        if (target == null || ref == null) return null;
        AccessibilityNodeInfo node = byPath(target.root, ref.path);
        AccessibilityNodeInfo scroll = scrollable(node);
        if (scroll != null) return scroll;
        scroll = findScrollable(target.root, ref.scrollViewId, ref.scrollClassName, 0);
        if (scroll != null) return scroll;
        return ref.hadScrollableAncestor ? firstScrollableNode(target.root, 0) : null;
    }

    private static AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node, String wantedId,
            String wantedClass, int depth) {
        if (node == null || depth > 18) return null;
        boolean idMatch = !empty(wantedId) && wantedId.equals(text(node.getViewIdResourceName()));
        boolean classMatch = empty(wantedId) && !empty(wantedClass)
                && wantedClass.equals(text(node.getClassName()));
        if (safe(node, "scroll") && (idMatch || classMatch)) return node;
        int children;
        try { children = node.getChildCount(); } catch (Throwable ignored) { children = 0; }
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo found;
            try { found = findScrollable(node.getChild(i), wantedId, wantedClass, depth + 1); }
            catch (Throwable ignored) { found = null; }
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo firstScrollableNode(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 18) return null;
        if (safe(node, "scroll")) return node;
        int children;
        try { children = node.getChildCount(); } catch (Throwable ignored) { children = 0; }
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo found;
            try { found = firstScrollableNode(node.getChild(i), depth + 1); }
            catch (Throwable ignored) { found = null; }
            if (found != null) return found;
        }
        return null;
    }

    private Target target(String requestedPackage) {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) return null;
        String want = requestedPackage == null ? "" : requestedPackage.trim();
        AccessibilityNodeInfo activeRoot = null;
        int activeWid = -1;
        try {
            activeRoot = getRootInActiveWindow();
            if (activeRoot != null) activeWid = activeRoot.getWindowId();
        } catch (Throwable ignored) { }

        Target best = null;
        int bestScore = Integer.MIN_VALUE;
        int bestLayer = Integer.MIN_VALUE;
        int bestWid = Integer.MIN_VALUE;
        for (AccessibilityWindowInfo window : windows) {
            if (window == null) continue;
            // Only app windows can be the target. System/overlay/input-method windows are not
            // valid fallback targets even when they momentarily receive focus.
            try {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            } catch (Throwable ignored) { continue; }
            AccessibilityNodeInfo root;
            try { root = window.getRoot(); } catch (Throwable t) { root = null; }
            if (root == null) continue;
            String pkg = text(root.getPackageName());
            if (pkg.isEmpty() || pkg.equals(getPackageName())) continue;
            if (!want.isEmpty() && !want.equals(pkg)) continue;
            int id = -1;
            try { id = window.getId(); } catch (Throwable ignored) { }
            int layer = 0;
            try { layer = window.getLayer(); } catch (Throwable ignored) { }
            int score = 0;
            if (!want.isEmpty() && want.equals(pkg)) score += 20;
            if (activeWid != -1 && id == activeWid) score += 16;
            try { if (window.isActive()) score += 8; } catch (Throwable ignored) { }
            try { if (window.isFocused()) score += 4; } catch (Throwable ignored) { }
            if (best == null
                    || score > bestScore
                    || (score == bestScore && (layer > bestLayer || (layer == bestLayer && id > bestWid)))) {
                best = new Target(root, pkg, id);
                bestScore = score;
                bestLayer = layer;
                bestWid = id;
            }
        }
        if (best == null && activeRoot != null) {
            String pkg = text(activeRoot.getPackageName());
            if (!pkg.isEmpty() && !pkg.equals(getPackageName())
                    && (want.isEmpty() || want.equals(pkg))) {
                best = new Target(activeRoot, pkg, activeWid);
            }
        }
        return best;
    }

    /** Bounded root-shell swipe fallback when an app hides its Accessibility tree or window. */
    private static String scrollViaRootShell(AgentA11y s, String packageName, String way,
                                             int durationMs, int intervalMs) {
        Context borderCtx = s != null ? s : MainActivity.instance;
        boolean borderActive = borderCtx != null && AgentBorder.beginOperation(borderCtx, "input swipe");
        if (borderActive) AgentBorder.setStatusLabel("Scrolling\u2026");
        AgentBorder.setStopButtonPassThrough(true);
        try {
            if (s != null && !empty(packageName)) {
                relaunchTarget(s, packageName);
                pause(1500L);
            } else if (!empty(packageName)) {
                RootShell.run("monkey -p " + RootShell.posixQuote(packageName)
                        + " -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1", 8);
                pause(1500L);
            }
            if (borderActive) AgentBorder.showForBackgroundOperation(borderCtx);
            int w = 1080;
            int h = 2400;
            String wmOut = RootShell.run("wm size", 5);
            if (wmOut != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)x(\\d+)").matcher(wmOut);
                if (m.find()) {
                    try {
                        w = Math.max(320, Integer.parseInt(m.group(1)));
                        h = Math.max(480, Integer.parseInt(m.group(2)));
                    } catch (Throwable ignored) { }
                }
            }
            int x = w / 2;
            int yStart = "forward".equals(way) ? (int) (h * 0.72) : (int) (h * 0.28);
            int yEnd = "forward".equals(way) ? (int) (h * 0.28) : (int) (h * 0.72);
            int swipeMs = Math.max(180, Math.min(350, intervalMs));
            String swipeCmd = "input swipe " + x + " " + yStart + " " + x + " " + yEnd + " " + swipeMs;

            long started = android.os.SystemClock.elapsedRealtime();
            long deadline = started + durationMs;
            int steps = 0;
            boolean usedPrivileged = false;
            while (!cancelled && android.os.SystemClock.elapsedRealtime() < deadline) {
                long stepStart = android.os.SystemClock.elapsedRealtime();
                boolean stepDone = borderCtx != null && PrivilegedUiClient.swipe(borderCtx, x, yStart, x, yEnd, swipeMs);
                if (stepDone) {
                    usedPrivileged = true;
                } else {
                    RootShell.run(swipeCmd, 8);
                }
                if (cancelled) break;
                steps++;
                long elapsedStep = android.os.SystemClock.elapsedRealtime() - stepStart;
                long remain = deadline - android.os.SystemClock.elapsedRealtime();
                if (remain <= 0L) break;
                long wait = Math.min(Math.max(0L, intervalMs - elapsedStep), remain);
                if (wait > 0L && !pause(wait)) break;
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            String doneNote = steps > 0
                    ? ("\nScroll action completed (" + steps + " steps, " + elapsed
                    + " ms). If no further action was requested, give a brief final reply in plain text now without calling more tools.")
                    : "";
            return "scroll_app package=" + (packageName == null ? "" : packageName)
                    + " mode=" + (usedPrivileged ? "privileged_swipe" : "root_swipe")
                    + " direction=" + way + " elapsed_ms=" + elapsed
                    + " steps=" + steps + " stopped=duration reached" + doneNote;
        } finally {
            AgentBorder.setStopButtonPassThrough(false);
            if (borderActive) AgentBorder.endOperation();
        }
    }

    /** Non-root swipe loop using AccessibilityService.dispatchGesture (API 24+). */
    private static String scrollViaDispatchGesture(AgentA11y s, String packageName, String way,
                                                   int durationMs, int intervalMs) {
        if (s == null || Build.VERSION.SDK_INT < 24) {
            return Boolean.TRUE.equals(RootShell.state())
                    ? scrollViaRootShell(s, packageName, way, durationMs, intervalMs)
                    : unavailable();
        }
        int w = 1080;
        int h = 2400;
        try {
            android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
            if (dm != null && dm.widthPixels > 100 && dm.heightPixels > 100) {
                w = dm.widthPixels;
                h = dm.heightPixels;
            }
        } catch (Throwable ignored) { }
        int x = w / 2;
        int yStart = "forward".equals(way) ? (int) (h * 0.72) : (int) (h * 0.28);
        int yEnd = "forward".equals(way) ? (int) (h * 0.28) : (int) (h * 0.72);
        int swipeMs = Math.max(180, Math.min(380, intervalMs));

        boolean passThrough = OverlayView.beginRawInputPassThrough(s);
        boolean borderActive = AgentBorder.beginAccessibilityOperation(s, "Scrolling\u2026");
        AgentBorder.setStopButtonPassThrough(true);
        try {
            long started = android.os.SystemClock.elapsedRealtime();
            long deadline = started + durationMs;
            int steps = 0;
            while (!cancelled && android.os.SystemClock.elapsedRealtime() < deadline) {
                Path p = new Path();
                p.moveTo(x, yStart);
                p.lineTo(x, yEnd);
                GestureDescription gd = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p, 0L, swipeMs))
                        .build();
                if (!dispatchGestureSync(s, gd, swipeMs + 1500L)) break;
                steps++;
                long remain = deadline - android.os.SystemClock.elapsedRealtime();
                if (remain <= 0L) break;
                if (!pause(Math.min((long) Math.max(120, intervalMs - swipeMs), remain))) break;
            }
            if (steps == 0 && Boolean.TRUE.equals(RootShell.state())) {
                AgentBorder.setStopButtonPassThrough(false);
                if (borderActive) {
                    AgentBorder.endOperation();
                    borderActive = false;
                }
                if (passThrough) {
                    try { OverlayView.finishRawInputPassThrough(); } catch (Throwable ignored) { }
                    passThrough = false;
                }
                return scrollViaRootShell(s, packageName, way, durationMs, intervalMs);
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            clearSnapshot(packageName);
            return "scroll_app package=" + (packageName == null ? "" : packageName)
                    + " mode=a11y_gesture_swipe direction=" + way + " elapsed_ms=" + elapsed
                    + " steps=" + steps + " stopped=" + (steps > 0 ? "duration reached" : "gesture failed");
        } finally {
            AgentBorder.setStopButtonPassThrough(false);
            if (borderActive) AgentBorder.endOperation();
            if (passThrough) {
                try { OverlayView.finishRawInputPassThrough(); } catch (Throwable ignored) { }
            }
        }
    }

    /** Resolves drifted nodes by feature scoring via Rust agent.ui_resolver. */
    private static AccessibilityNodeInfo recoverDriftedNode(Target target, NodeRef ref, String requiredAction) {
        if (target == null || target.root == null || ref == null) return null;
        try {
            ArrayList<CapturedNode> collected = new ArrayList<CapturedNode>();
            walkCaptured(target.root, "", 0, collected, "");
            if (collected.isEmpty()) return null;
            JSONArray arr = new JSONArray();
            HashMap<String, AccessibilityNodeInfo> byId = new HashMap<String, AccessibilityNodeInfo>();
            int idx = 0;
            for (CapturedNode c : collected) {
                if (idx >= MAX_NODES) break;
                String id = "n" + idx++;
                byId.put(id, c.node);
                JSONObject no = new JSONObject();
                no.put("id", id);
                no.put("class", c.cls);
                no.put("text", !c.text.isEmpty() ? c.text : c.descendantLabel);
                no.put("desc", c.desc);
                no.put("viewId", c.viewId);
                no.put("left", c.bounds.left);
                no.put("top", c.bounds.top);
                no.put("right", c.bounds.right);
                no.put("bottom", c.bounds.bottom);
                no.put("click", c.click);
                no.put("longClick", c.longClick);
                no.put("edit", c.edit);
                no.put("scroll", c.scroll);
                no.put("check", c.check);
                arr.put(no);
            }
            String resp = NativeCore.callString(
                    "agent.ui_resolver", "resolveCandidate",
                    ref.toTargetRefJson(), arr.toString(), requiredAction);
            JSONObject obj = new JSONObject(resp);
            if (obj.optBoolean("matched", false)) {
                String matchId = obj.optString("id", "");
                return byId.get(matchId);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean setClipboardTextMainThread(final Context ctx, final String text) {
        if (ctx == null || text == null) return false;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        Runnable task = new Runnable() {
            @Override public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("aissistant", text));
                        ok.set(true);
                    }
                } catch (Throwable ignored) { }
                latch.countDown();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
            return ok.get();
        }
        new Handler(Looper.getMainLooper()).post(task);
        try { latch.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return ok.get();
    }

    /** Compact post-capture audit of which text items are fully visible vs clipped at screen edges. */
    static final class VisibleScreenReport {
        final String foregroundPkg;
        final boolean a11yAvailable;
        final boolean a11yRestricted;
        final int screenWidth;
        final int screenHeight;
        final List<String> fullyVisibleItems;
        final List<String> clippedEdgeItems;

        VisibleScreenReport(String foregroundPkg, boolean a11yAvailable, boolean a11yRestricted,
                            int screenWidth, int screenHeight,
                            List<String> fullyVisibleItems, List<String> clippedEdgeItems) {
            this.foregroundPkg = foregroundPkg == null ? "" : foregroundPkg;
            this.a11yAvailable = a11yAvailable;
            this.a11yRestricted = a11yRestricted;
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.fullyVisibleItems = fullyVisibleItems == null
                    ? Collections.<String>emptyList() : fullyVisibleItems;
            this.clippedEdgeItems = clippedEdgeItems == null
                    ? Collections.<String>emptyList() : clippedEdgeItems;
        }

        String formatCompact(int maxItems) {
            int cap = maxItems > 0 ? maxItems : 16;
            StringBuilder sb = new StringBuilder();
            sb.append("CAPTURED_VISIBLE_CONTENT: foreground=")
                    .append(foregroundPkg.isEmpty() ? "unknown" : foregroundPkg)
                    .append(" a11y=").append(a11yAvailable ? (a11yRestricted ? "restricted" : "ok") : "unavailable")
                    .append(" screen=").append(screenWidth).append("x").append(screenHeight);
            if (!fullyVisibleItems.isEmpty()) {
                sb.append("\nfully_visible: ");
                int n = Math.min(cap, fullyVisibleItems.size());
                for (int i = 0; i < n; i++) {
                    if (i > 0) sb.append(" | ");
                    sb.append(fullyVisibleItems.get(i));
                }
                if (fullyVisibleItems.size() > n) {
                    sb.append(" | (+").append(fullyVisibleItems.size() - n).append(" more)");
                }
            } else {
                sb.append("\nfully_visible: (none readable from accessibility tree)");
            }
            if (!clippedEdgeItems.isEmpty()) {
                sb.append("\nclipped_edges: ");
                int c = Math.min(6, clippedEdgeItems.size());
                for (int i = 0; i < c; i++) {
                    if (i > 0) sb.append(" | ");
                    sb.append(clippedEdgeItems.get(i));
                }
            }
            return sb.toString();
        }
    }

    /**
     * Inspects what is currently visible and unclipped inside the target app viewport without
     * mutating UI state. Uses Accessibility nodes only (zero root / zero uiautomator dump).
     */
    static VisibleScreenReport inspectVisibleScreen(String expectedPkg) {
        AgentA11y s = live;
        String fg = foregroundPackageName();
        int w = 1080;
        int h = 2400;
        Context dmCtx = s != null ? s : (appContext != null ? appContext : MainActivity.instance);
        if (dmCtx != null) {
            try {
                android.util.DisplayMetrics dm = dmCtx.getResources().getDisplayMetrics();
                if (dm != null && dm.widthPixels > 100 && dm.heightPixels > 100) {
                    w = dm.widthPixels;
                    h = dm.heightPixels;
                }
            } catch (Throwable ignored) { }
        }
        if (s == null) {
            return new VisibleScreenReport(fg, false, false, w, h,
                    Collections.<String>emptyList(), Collections.<String>emptyList());
        }
        Target t = s.target(expectedPkg == null ? "" : expectedPkg.trim());
        if (t == null || t.root == null) {
            return new VisibleScreenReport(fg, true, true, w, h,
                    Collections.<String>emptyList(), Collections.<String>emptyList());
        }
        String pkg = !empty(t.packageName) ? t.packageName : fg;
        final int topSafe = h * 6 / 100;
        final int bottomSafe = h * 92 / 100;
        final List<int[]> fullBounds = new ArrayList<int[]>();
        final List<String> fullLabels = new ArrayList<String>();
        final List<String> clippedLabels = new ArrayList<String>();
        final HashSet<String> seenFull = new HashSet<String>();
        final HashSet<String> seenClipped = new HashSet<String>();
        collectVisibleLabels(t.root, topSafe, bottomSafe, w, h, 0,
                fullBounds, fullLabels, clippedLabels, seenFull, seenClipped);

        // Sort fully visible items top-to-bottom (ties left-to-right).
        List<Integer> order = new ArrayList<Integer>();
        for (int i = 0; i < fullLabels.size(); i++) order.add(Integer.valueOf(i));
        Collections.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                int[] ba = fullBounds.get(a.intValue());
                int[] bb = fullBounds.get(b.intValue());
                int dy = Integer.compare(ba[1], bb[1]);
                return dy != 0 ? dy : Integer.compare(ba[0], bb[0]);
            }
        });
        List<String> sortedFull = new ArrayList<String>();
        for (Integer idx : order) {
            if (sortedFull.size() >= 24) break;
            sortedFull.add(fullLabels.get(idx.intValue()));
        }
        boolean restricted = sortedFull.isEmpty() && clippedLabels.isEmpty();
        return new VisibleScreenReport(pkg, true, restricted, w, h, sortedFull, clippedLabels);
    }

    private static void collectVisibleLabels(AccessibilityNodeInfo node, int topSafe, int bottomSafe,
                                             int screenW, int screenH, int depth,
                                             List<int[]> fullBounds, List<String> fullLabels,
                                             List<String> clippedLabels,
                                             HashSet<String> seenFull, HashSet<String> seenClipped) {
        if (node == null || depth > 28 || fullLabels.size() >= 48) return;
        try {
            if (!node.isVisibleToUser()) return;
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() >= 12 && r.height() >= 12 && r.right > 0 && r.left < screenW
                    && r.bottom > 0 && r.top < screenH) {
                String raw = text(node.getText());
                if (empty(raw)) raw = text(node.getContentDescription());
                String label = cleanVisibleLabel(raw);
                if (!label.isEmpty()) {
                    String key = label.toLowerCase(Locale.ENGLISH);
                    boolean fullyIn = r.top >= topSafe && r.bottom <= bottomSafe;
                    boolean clippedTop = r.top < topSafe && r.bottom > topSafe + 6;
                    boolean clippedBottom = r.top < bottomSafe - 6 && r.bottom > bottomSafe;
                    if (fullyIn) {
                        if (seenFull.add(key)) {
                            fullBounds.add(new int[] { r.left, r.top });
                            fullLabels.add(label);
                        }
                    } else if ((clippedTop || clippedBottom) && clippedLabels.size() < 6) {
                        if (!seenFull.contains(key) && seenClipped.add(key)) {
                            clippedLabels.add(label);
                        }
                    }
                }
            }
            int childCount = node.getChildCount();
            for (int i = 0; i < childCount && i < 60; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    collectVisibleLabels(child, topSafe, bottomSafe, screenW, screenH, depth + 1,
                            fullBounds, fullLabels, clippedLabels, seenFull, seenClipped);
                }
            }
        } catch (Throwable ignored) { }
    }

    private static String cleanVisibleLabel(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.length() < 2) return "";
        if (s.length() > 90) s = s.substring(0, 87).trim() + "...";
        return s;
    }

    private static boolean dispatchGestureSync(AgentA11y s, GestureDescription gd, long timeoutMs) {
        if (s == null || gd == null || Build.VERSION.SDK_INT < 24) return false;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        try {
            boolean accepted = s.dispatchGesture(gd, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    ok.set(true);
                    latch.countDown();
                }
                @Override public void onCancelled(GestureDescription gestureDescription) {
                    ok.set(false);
                    latch.countDown();
                }
            }, null);
            if (!accepted) return false;
            latch.await(Math.max(1200L, timeoutMs), TimeUnit.MILLISECONDS);
            return ok.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Two-phase anti-fling gesture (API 26+): moves steadily to (x2, y2) with willContinue=true,
     * then immediately chains a stationary hold via continueStroke so Android's VelocityTracker
     * settles to 0 px/s before ACTION_UP, preventing RecyclerView fling momentum across all OEMs.
     */
    private static boolean dispatchAntiFlingDrag(final AgentA11y s, int x1, int y1, int x2, int y2,
                                                 long moveMs, final long holdMs) {
        if (s == null || Build.VERSION.SDK_INT < 24) return false;
        if (Build.VERSION.SDK_INT < 26) {
            Path p = new Path();
            p.moveTo(x1, y1);
            p.lineTo(x2, y2);
            GestureDescription gd = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0L, Math.max(450L, moveMs)))
                    .build();
            return dispatchGestureSync(s, gd, moveMs + 1500L);
        }
        final long clampedMove = Math.max(250L, Math.min(2500L, moveMs));
        final long clampedHold = Math.max(80L, Math.min(400L, holdMs));
        Path movePath = new Path();
        movePath.moveTo(x1, y1);
        movePath.lineTo(x2, y2);
        final GestureDescription.StrokeDescription moveStroke =
                new GestureDescription.StrokeDescription(movePath, 0L, clampedMove, true);
        GestureDescription moveGesture = new GestureDescription.Builder()
                .addStroke(moveStroke)
                .build();
        final Path holdPath = new Path();
        holdPath.moveTo(x2, y2);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        try {
            boolean accepted = s.dispatchGesture(moveGesture, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    if (cancelled) {
                        latch.countDown();
                        return;
                    }
                    try {
                        GestureDescription.StrokeDescription holdStroke =
                                moveStroke.continueStroke(holdPath, 0L, clampedHold, false);
                        GestureDescription holdGesture = new GestureDescription.Builder()
                                .addStroke(holdStroke)
                                .build();
                        boolean holdAccepted = s.dispatchGesture(holdGesture, new GestureResultCallback() {
                            @Override public void onCompleted(GestureDescription g2) {
                                ok.set(true);
                                latch.countDown();
                            }
                            @Override public void onCancelled(GestureDescription g2) {
                                ok.set(false);
                                latch.countDown();
                            }
                        }, null);
                        if (!holdAccepted) {
                            // Move itself succeeded even if hold rejected; still signal done cleanly.
                            ok.set(true);
                            latch.countDown();
                        }
                    } catch (Throwable ignored) {
                        latch.countDown();
                    }
                }
                @Override public void onCancelled(GestureDescription gestureDescription) {
                    ok.set(false);
                    latch.countDown();
                }
            }, null);
            if (!accepted) return false;
            latch.await(clampedMove + clampedHold + 2000L, TimeUnit.MILLISECONDS);
            return ok.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Scrolls down one controlled viewport fraction with zero fling momentum for scrolling
     * screenshot capture. Keeps the agent border visible with "Scrolling..." during the gesture.
     */
    static boolean performAntiFlingScroll(Context ctx, String expectedPkg, double contentFraction) {
        if (cancelled) return false;
        boolean hasRoot = Boolean.TRUE.equals(RootShell.state()) || RootShell.ensureDetected();
        AgentA11y s = live != null ? live : awaitLive(500L);
        String exp = expectedPkg == null ? "" : expectedPkg.trim();
        String selfPkg = ctx != null ? ctx.getPackageName() : "";
        String fg = foregroundPackageName();
        if (!exp.isEmpty() && !fg.isEmpty() && !fg.equals(exp) && !fg.equals(selfPkg)) {
            return false;
        }
        double frac = Double.isNaN(contentFraction) || contentFraction <= 0.0
                ? 0.52 : Math.max(0.35, Math.min(0.62, contentFraction));
        int w = 1080;
        int h = 2400;
        Context dmCtx = s != null ? s : (ctx != null ? ctx : MainActivity.instance);
        if (dmCtx != null) {
            try {
                android.util.DisplayMetrics dm = dmCtx.getResources().getDisplayMetrics();
                if (dm != null && dm.widthPixels > 100 && dm.heightPixels > 100) {
                    w = dm.widthPixels;
                    h = dm.heightPixels;
                }
            } catch (Throwable ignored) { }
        }
        int x = w / 2;
        int yStart = (int) (h * 0.74);
        int travel = (int) (h * frac);
        int yEnd = Math.max((int) (h * 0.14), yStart - travel);
        if (yStart - yEnd < 120) return false;

        Context borderCtx = ctx != null ? ctx : (s != null ? s : MainActivity.instance);
        boolean passThrough = ctx != null && OverlayView.beginRawInputPassThrough(ctx);
        boolean borderActive = borderCtx != null
                && AgentBorder.beginAccessibilityOperation(borderCtx, "Scrolling\u2026");
        AgentBorder.setStopButtonPassThrough(true);
        boolean ok = false;
        try {
            if (s != null && Build.VERSION.SDK_INT >= 24) {
                ok = dispatchAntiFlingDrag(s, x, yStart, x, yEnd, 520L, 130L);
            }
            if (!ok && hasRoot && ctx != null) {
                ok = PrivilegedUiClient.swipe(ctx, x, yStart, x, yEnd, 600);
            }
            if (!ok && hasRoot) {
                String out = RootShell.run("input swipe " + x + " " + yStart + " " + x + " " + yEnd + " 600", 8);
                ok = out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out);
            }
            if (ok) clearSnapshot(exp);
            return ok;
        } finally {
            AgentBorder.setStopButtonPassThrough(false);
            if (borderActive) AgentBorder.endOperation();
            if (passThrough) {
                try { OverlayView.finishRawInputPassThrough(); } catch (Throwable ignored) { }
            }
        }
    }

    /** Executes physical coordinate or global gestures with foreground verification and overlay isolation. */
    static String performGesture(Context ctx, String expectedPkg, String action,
                                 int x, int y, int x2, int y2, int durationMs) {
        if (cancelled) return "[gesture_app stopped: cancelled]";
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ENGLISH);
        if (empty(act)) return "[gesture_app error: missing action.]";
        boolean hasRoot = Boolean.TRUE.equals(RootShell.state()) || RootShell.ensureDetected();
        AgentA11y s = live != null ? live : awaitLive(500L);
        String exp = expectedPkg == null ? "" : expectedPkg.trim();
        String selfPkg = ctx != null ? ctx.getPackageName() : "";
        Context borderCtx = ctx != null ? ctx : (s != null ? s : MainActivity.instance);

        if ("back".equals(act) || "home".equals(act) || "recents".equals(act)) {
            if (borderCtx != null) {
                String globalLabel = "home".equals(act) ? "Home\u2026"
                        : ("recents".equals(act) ? "Recents\u2026" : "Back\u2026");
                AgentBorder.pulseAccessibilityOperation(borderCtx, globalLabel);
            }
            boolean ok = false;
            String mode = "global";
            if (s != null) {
                int globalId = "home".equals(act) ? GLOBAL_ACTION_HOME
                        : ("recents".equals(act) ? GLOBAL_ACTION_RECENTS : GLOBAL_ACTION_BACK);
                try { ok = s.performGlobalAction(globalId); } catch (Throwable ignored) { }
            }
            if (!ok && hasRoot) {
                int key = "home".equals(act) ? 3 : ("recents".equals(act) ? 187 : 4);
                if (ctx != null && PrivilegedUiClient.keyEvent(ctx, key)) {
                    ok = true;
                    mode = "privileged_input";
                } else {
                    mode = "root_input";
                    String out = RootShell.run("input keyevent " + key, 5);
                    ok = out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out);
                }
            }
            if (ok) clearSnapshot("");
            return "gesture_app package=" + foregroundPackageName() + " action=" + act
                    + " mode=" + mode + " ok=" + ok + " kb=" + isKeyboardVisible();
        }

        if (x < 0 || y < 0) {
            return "[gesture_app error: x and y coordinates (>= 0) are required for action=" + act + ".]";
        }
        String fg = foregroundPackageName();
        if (!exp.isEmpty() && !fg.isEmpty() && !fg.equals(exp) && !fg.equals(selfPkg)) {
            return "[gesture_app refused: foreground app is " + fg + ", expected " + exp
                    + ". Bring the target app back to foreground before dispatching coordinates.]";
        }

        String gestureLabel = "tap".equals(act) ? "Tapping\u2026"
                : ("double_tap".equals(act) ? "Double tapping\u2026"
                : ("long_press".equals(act) ? "Long pressing\u2026"
                : ("swipe".equals(act) ? "Swiping\u2026"
                : ("drag".equals(act) ? "Dragging\u2026" : "Acting\u2026"))));
        boolean passThrough = ctx != null && OverlayView.beginRawInputPassThrough(ctx);
        boolean borderActive = borderCtx != null && AgentBorder.beginAccessibilityOperation(borderCtx, gestureLabel);
        AgentBorder.setStopButtonPassThrough(true);
        boolean ok = false;
        String mode = "none";
        try {
            if (s != null && Build.VERSION.SDK_INT >= 24) {
                mode = "a11y_gesture";
                if ("tap".equals(act)) {
                    int dur = durationMs > 0 ? Math.max(40, Math.min(300, durationMs)) : 60;
                    Path p = new Path();
                    p.moveTo(x, y);
                    GestureDescription gd = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(p, 0L, dur)).build();
                    ok = dispatchGestureSync(s, gd, dur + 1500L);
                } else if ("double_tap".equals(act)) {
                    Path p1 = new Path();
                    p1.moveTo(x, y);
                    Path p2 = new Path();
                    p2.moveTo(x, y);
                    GestureDescription gd = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(p1, 0L, 50L))
                            .addStroke(new GestureDescription.StrokeDescription(p2, 130L, 50L)).build();
                    ok = dispatchGestureSync(s, gd, 2000L);
                } else if ("long_press".equals(act)) {
                    int dur = durationMs > 0 ? Math.max(450, Math.min(3000, durationMs)) : 650;
                    Path p = new Path();
                    p.moveTo(x, y);
                    GestureDescription gd = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(p, 0L, dur)).build();
                    ok = dispatchGestureSync(s, gd, dur + 1500L);
                } else if ("swipe".equals(act) || "drag".equals(act)) {
                    if (x2 < 0 || y2 < 0) {
                        return "[gesture_app error: x2 and y2 are required for swipe/drag.]";
                    }
                    int dur = durationMs > 0 ? Math.max(120, Math.min(2500, durationMs))
                            : ("drag".equals(act) ? 450 : 280);
                    if ("drag".equals(act) && Build.VERSION.SDK_INT >= 26) {
                        ok = dispatchAntiFlingDrag(s, x, y, x2, y2, dur, 120L);
                    } else {
                        Path p = new Path();
                        p.moveTo(x, y);
                        p.lineTo(x2, y2);
                        GestureDescription gd = new GestureDescription.Builder()
                                .addStroke(new GestureDescription.StrokeDescription(p, 0L, dur)).build();
                        ok = dispatchGestureSync(s, gd, dur + 1500L);
                    }
                } else {
                    return "[gesture_app error: unsupported action " + act + ".]";
                }
            }
            if (!ok && hasRoot && ctx != null) {
                if ("tap".equals(act)) {
                    int dur = durationMs > 0 ? Math.max(40, Math.min(300, durationMs)) : 45;
                    ok = PrivilegedUiClient.tap(ctx, x, y, dur);
                } else if ("double_tap".equals(act)) {
                    ok = PrivilegedUiClient.doubleTap(ctx, x, y);
                } else if ("long_press".equals(act)) {
                    int dur = durationMs > 0 ? Math.max(450, Math.min(3000, durationMs)) : 650;
                    ok = PrivilegedUiClient.longPress(ctx, x, y, dur);
                } else if ("swipe".equals(act) || "drag".equals(act)) {
                    if (x2 < 0 || y2 < 0) return "[gesture_app error: x2 and y2 are required for swipe/drag.]";
                    int dur = durationMs > 0 ? Math.max(120, Math.min(2500, durationMs))
                            : ("drag".equals(act) ? 450 : 280);
                    ok = PrivilegedUiClient.swipe(ctx, x, y, x2, y2, dur);
                }
                if (ok) mode = "privileged_input";
            }
            if (!ok && hasRoot) {
                mode = "root_input";
                String cmd;
                if ("tap".equals(act)) {
                    cmd = "input tap " + x + " " + y;
                } else if ("double_tap".equals(act)) {
                    cmd = "input tap " + x + " " + y + " && input tap " + x + " " + y;
                } else if ("long_press".equals(act)) {
                    int dur = durationMs > 0 ? Math.max(450, Math.min(3000, durationMs)) : 650;
                    cmd = "input swipe " + x + " " + y + " " + x + " " + y + " " + dur;
                } else if ("swipe".equals(act) || "drag".equals(act)) {
                    if (x2 < 0 || y2 < 0) return "[gesture_app error: x2 and y2 are required for swipe/drag.]";
                    int dur = durationMs > 0 ? Math.max(120, Math.min(2500, durationMs))
                            : ("drag".equals(act) ? 450 : 280);
                    cmd = "input swipe " + x + " " + y + " " + x2 + " " + y2 + " " + dur;
                } else {
                    return "[gesture_app error: unsupported action " + act + ".]";
                }
                String out = RootShell.run(cmd, 8);
                ok = out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out);
            }
        } finally {
            AgentBorder.setStopButtonPassThrough(false);
            if (borderActive) AgentBorder.endOperation();
            if (passThrough) {
                try { OverlayView.finishRawInputPassThrough(); } catch (Throwable ignored) { }
            }
        }
        if (ok) clearSnapshot(exp);
        String afterFg = foregroundPackageName();
        return "gesture_app package=" + (afterFg.isEmpty() ? exp : afterFg)
                + " action=" + act + " coords=" + x + "," + y
                + (("swipe".equals(act) || "drag".equals(act)) ? ("->" + x2 + "," + y2) : "")
                + " mode=" + mode + " ok=" + ok + " kb=" + isKeyboardVisible();
    }

    /** 3-tier universal text entry: A11y ACTION_SET_TEXT -> Clipboard + Paste (ACTION_PASTE / KEYCODE_PASTE) -> Safe ASCII. */
    static String typeText(Context ctx, String expectedPkg, String nodeId,
                           String text, boolean clearFirst, boolean submit) {
        if (cancelled) return "[type_text stopped: cancelled]";
        if (text == null) return "[type_text error: text is required.]";
        String exp = expectedPkg == null ? "" : expectedPkg.trim();
        boolean hasRoot = Boolean.TRUE.equals(RootShell.state()) || RootShell.ensureDetected();
        AgentA11y s = live != null ? live : awaitLive(400L);
        String fg = foregroundPackageName();
        String selfPkg = ctx != null ? ctx.getPackageName() : "";
        if (!exp.isEmpty() && !fg.isEmpty() && !fg.equals(exp) && !fg.equals(selfPkg)) {
            return "[type_text refused: foreground app is " + fg + ", expected " + exp + ".]";
        }

        boolean ok = false;
        String method = "none";
        boolean submitted = false;
        AccessibilityNodeInfo editNode = null;
        Context borderCtx = ctx != null ? ctx : (s != null ? s : MainActivity.instance);
        boolean borderActive = borderCtx != null && AgentBorder.beginAccessibilityOperation(
                borderCtx, submit ? "Submitting\u2026" : "Typing\u2026");
        try {
        NodeRef explicitRef = null;
        if (!empty(nodeId)) {
            synchronized (LOCK) { explicitRef = lastNodes.get(nodeId.trim()); }
        }

        if (s != null) {
            if (explicitRef != null && !explicitRef.privileged) {
                Target t = waitForTarget(s, explicitRef.packageName, 400L);
                if (t != null) {
                    AccessibilityNodeInfo cand = byPath(t.root, explicitRef.path);
                    if (cand == null) cand = recoverDriftedNode(t, explicitRef, "set_text");
                    if (cand != null) {
                        editNode = editable(cand);
                        if (editNode == null) editNode = firstEditableDescendant(cand, 3);
                    }
                }
            }
            if (editNode == null) {
                try {
                    AccessibilityNodeInfo focused = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (focused != null && safe(focused, "edit")) editNode = focused;
                } catch (Throwable ignored) { }
            }
            if (editNode == null) {
                Target t = s.target(exp);
                if (t != null && t.root != null) {
                    editNode = firstEditableDescendant(t.root, 8);
                }
            }
        }

        // Tier 1: Accessibility ACTION_SET_TEXT (or Privileged UiAutomation node set_text)
        if (editNode != null) {
            try {
                editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                String combined = text;
                if (!clearFirst) {
                    boolean hintOnly = false;
                    if (Build.VERSION.SDK_INT >= 26) {
                        try { hintOnly = editNode.isShowingHintText(); } catch (Throwable ignored) { }
                    }
                    String existing = hintOnly ? "" : text(editNode.getText());
                    if (!existing.isEmpty()) combined = existing + text;
                }
                Bundle b = new Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined);
                ok = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                if (ok) method = "a11y_set_text";
            } catch (Throwable ignored) { }
        } else if (explicitRef != null && explicitRef.privileged && hasRoot && ctx != null) {
            String privOut = actViaPrivilegedUi(ctx, lastToken, nodeId, explicitRef, "set_text", text);
            if (privOut.contains(" ok=true")) {
                ok = true;
                method = "privileged_set_text";
            }
        }

        // Tier 2: Built-in Automation IME (uses existing IME session or auto-switches temporarily)
        String imeFailReason = "";
        if (!ok) {
            AgentImeService.TextCommitResult imeRes =
                    AgentImeService.commitBestEffort(ctx, text, clearFirst, submit);
            if (imeRes.ok) {
                ok = true;
                method = imeRes.method;
                if (submit) submitted = true;
            } else {
                imeFailReason = imeRes.reason;
            }
        }

        // Tier 2.5: On Android 10-15 background ClipboardManager.setPrimaryClip is silently blocked.
        // Prefer direct root `input text` for pure single-line ASCII (excluding '%') when no node is bound.
        if (!ok && editNode == null && hasRoot && !text.isEmpty()) {
            boolean pureAsciiSafe = true;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < 0x20 || c > 0x7e || c == '%') {
                    pureAsciiSafe = false;
                    break;
                }
            }
            if (pureAsciiSafe) {
                if (clearFirst) {
                    RootShell.run("input keyevent 123 && input keycombination 113 29 && input keyevent 67", 4);
                }
                String encoded = text.replace(" ", "%s");
                String out = RootShell.run("input text " + shQuoteStatic(encoded), 6);
                if (out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out)) {
                    ok = true;
                    method = "root_input_ascii";
                }
            }
        }

        // Tier 3: Clipboard + Paste (exact spaces, symbols, Unicode, emoji)
        if (!ok && ctx != null && !text.isEmpty() && setClipboardTextMainThread(ctx, text)) {
            if (editNode != null) {
                if (clearFirst) {
                    Bundle clr = new Bundle();
                    clr.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
                    try { editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clr); } catch (Throwable ignored) { }
                }
                try {
                    if (editNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                        ok = true;
                        method = "a11y_paste";
                    }
                } catch (Throwable ignored) { }
            }
            if (!ok && explicitRef != null && explicitRef.privileged && hasRoot) {
                JSONObject pRes = PrivilegedUiClient.act(ctx, explicitRef.packageName, explicitRef.path, "paste", "");
                if (pRes.optBoolean("ok", false)) {
                    ok = true;
                    method = "privileged_paste";
                }
            }
            if (!ok && hasRoot) {
                if (clearFirst) {
                    RootShell.run("input keyevent 123 && input keycombination 113 29 && input keyevent 67", 4);
                }
                if (PrivilegedUiClient.keyEvent(ctx, 279)) {
                    ok = true;
                    method = "privileged_clipboard_paste";
                } else {
                    String pasteOut = RootShell.run("input keyevent 279", 4);
                    if (pasteOut != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(pasteOut)) {
                        ok = true;
                        method = "clipboard_keycode_paste";
                    }
                }
            }
        }

        // Tier 4: Safe ASCII-only shell fallback
        if (!ok && hasRoot && !text.isEmpty()) {
            boolean pureAscii = true;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < 0x20 || c > 0x7e) {
                    pureAscii = false;
                    break;
                }
            }
            if (!pureAscii) {
                return "type_text package=" + (fg.isEmpty() ? exp : fg)
                        + " method=rejected_non_ascii chars=" + text.length() + " submit=" + submit
                        + " ok=false\n[type_text failed: non-ASCII/Unicode text requires focused editable Accessibility node, Automation IME, or Clipboard+KEYCODE_PASTE.]";
            }
            String encoded = text.replace(" ", "%s");
            String out = RootShell.run("input text " + shQuoteStatic(encoded), 6);
            if (out != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(out)) {
                ok = true;
                method = "root_input_ascii";
            }
        }

        if (ok && submit && !submitted) {
            if (editNode != null && Build.VERSION.SDK_INT >= 30) {
                try {
                    submitted = editNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                } catch (Throwable ignored) { }
            }
            if (!submitted && explicitRef != null && explicitRef.privileged && hasRoot && ctx != null) {
                JSONObject sRes = PrivilegedUiClient.act(ctx, explicitRef.packageName, explicitRef.path, "submit", "");
                submitted = sRes.optBoolean("ok", false);
            }
            if (!submitted && hasRoot) {
                if (ctx != null && PrivilegedUiClient.keyEvent(ctx, 66)) {
                    submitted = true;
                } else {
                    String enterOut = RootShell.run("input keyevent 66", 4);
                    submitted = enterOut != null && !com.aissistant.app.runtime.TaskRunPolicy.failed(enterOut);
                }
            }
        }
        if (ok) clearSnapshot(exp);
        String afterFg = foregroundPackageName();
        String imeHint = "";
        if (!ok && !hasRoot && !AgentImeService.ready()) {
            boolean canAutoIme = (s != null && Build.VERSION.SDK_INT >= 33)
                    || AgentImeService.isEnabledInSystem(ctx)
                    || (Build.VERSION.SDK_INT < 34 && AgentA11y.hasWriteSecureSettings(ctx));
            if ("no_input_connection".equals(imeFailReason) || canAutoIme) {
                imeHint = "\n[hint: target input box had no active keyboard InputConnection. Tap inside the editable input box with gesture_app(action='tap') so cursor focus opens, then retry type_text.]";
            } else {
                imeHint = "\n[BLOCKER: AUTOMATION_IME_REQUIRED] Non-root typing into views without an editable Accessibility node failed (method=none). Do NOT inspect APKs, DEX files, agent-memory, or run shell input commands. Stop now and instruct the user to enable AI-ssistant Automation IME in Keyboard settings OR enable Accessibility Service.]";
            }
        }
        return "type_text package=" + (afterFg.isEmpty() ? exp : afterFg)
                + " method=" + method + " chars=" + text.length()
                + " submit=" + (submit ? submitted : false)
                + " ok=" + ok + " kb=" + isKeyboardVisible()
                + imeHint;
        } finally {
            if (borderActive) AgentBorder.endOperation();
        }
    }

    private static void walkCaptured(AccessibilityNodeInfo n, String path, int depth,
            ArrayList<CapturedNode> out, String clickableAncestorLabel) {
        if (n == null || depth > 14 || out.size() >= MAX_NODES * 2) return;
        String nextAncestorLabel = clickableAncestorLabel;
        if (visible(n) && useful(n)) {
            Rect r = new Rect();
            try { n.getBoundsInScreen(r); } catch (Throwable ignored) { }
            String cls = text(n.getClassName());
            int dot = cls.lastIndexOf('.');
            String shortCls = cls.isEmpty() ? "" : (dot >= 0 ? cls.substring(dot + 1) : cls);
            String t = clean(text(n.getText()));
            String d = clean(text(n.getContentDescription()));
            String id = clean(text(n.getViewIdResourceName())).replace(":id/", "/");
            boolean click = safe(n, "click");
            boolean longClick = safe(n, "long");
            boolean edit = safe(n, "edit");
            boolean scroll = safe(n, "scroll");
            boolean focus = safe(n, "focus");
            boolean check = safe(n, "check");
            boolean checked = check && safe(n, "checked");
            boolean selected = safe(n, "selected");
            boolean focused = safe(n, "focused");
            String editValue = "";
            if (edit) {
                boolean hintOnly = false;
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    try { hintOnly = n.isShowingHintText(); } catch (Throwable ignored) { }
                }
                if (!hintOnly) editValue = t;
            }

            String descLabel = "";
            if ((click || edit) && t.isEmpty() && d.isEmpty()) {
                descLabel = collectDescendantLabel(n, 0, 70);
            }
            boolean interactive = click || longClick || edit || scroll || check;
            String ownLabel = !t.isEmpty() ? t : d;
            boolean absorbed = !interactive && clickableAncestorLabel != null && !clickableAncestorLabel.isEmpty()
                    && !ownLabel.isEmpty()
                    && clickableAncestorLabel.toLowerCase(Locale.ENGLISH).contains(ownLabel.toLowerCase(Locale.ENGLISH));
            out.add(new CapturedNode(path, n, r, shortCls, t, d, id,
                    click, longClick, edit, scroll, focus, check, checked, selected, focused, editValue,
                    descLabel, absorbed, out.size()));
            if (click || edit) {
                String combined = !descLabel.isEmpty() ? descLabel
                        : (!t.isEmpty() && !d.isEmpty() && !t.equalsIgnoreCase(d) ? (t + " " + d) : ownLabel);
                if (!combined.isEmpty()) nextAncestorLabel = combined;
            }
        }
        int children;
        try { children = n.getChildCount(); } catch (Throwable t) { children = 0; }
        for (int i = 0; i < children && out.size() < MAX_NODES * 2; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable t) { child = null; }
            walkCaptured(child, path.isEmpty() ? String.valueOf(i) : path + "." + i, depth + 1, out, nextAncestorLabel);
        }
    }

    private static String collectDescendantLabel(AccessibilityNodeInfo n, int depth, int cap) {
        if (n == null || depth > 5) return "";
        StringBuilder sb = new StringBuilder();
        collectDescendantText(n, depth, cap, sb);
        return sb.toString();
    }

    private static void collectDescendantText(AccessibilityNodeInfo n, int depth, int cap, StringBuilder sb) {
        if (n == null || depth > 5 || sb.length() >= cap) return;
        int children;
        try { children = n.getChildCount(); } catch (Throwable t) { children = 0; }
        for (int i = 0; i < children && sb.length() < cap; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable t) { child = null; }
            if (child == null || !visible(child)) continue;
            String t = clean(text(child.getText()));
            String d = clean(text(child.getContentDescription()));
            String piece = !t.isEmpty() ? t : d;
            if (!piece.isEmpty()) {
                String cur = sb.toString();
                if (!cur.toLowerCase(Locale.ENGLISH).contains(piece.toLowerCase(Locale.ENGLISH))) {
                    if (sb.length() > 0) sb.append(" \u00b7 ");
                    int remain = cap - sb.length();
                    if (remain > 0) {
                        sb.append(piece.length() <= remain ? piece : piece.substring(0, remain));
                    }
                }
            }
            collectDescendantText(child, depth + 1, cap, sb);
        }
    }

    private static String describeCompact(CapturedNode c) {
        StringBuilder b = new StringBuilder();
        if (!c.cls.isEmpty()) b.append("class=").append(c.cls);
        String shownText = !c.text.isEmpty() ? c.text : c.descendantLabel;
        if (!shownText.isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append("text=\"").append(limit(shownText)).append('"');
        }
        if (!c.desc.isEmpty() && !c.desc.equalsIgnoreCase(shownText)) {
            if (b.length() > 0) b.append(' ');
            b.append("desc=\"").append(limit(c.desc)).append('"');
        }
        if (!c.viewId.isEmpty() && !c.viewId.toLowerCase(Locale.ENGLISH).contains("obfuscated")) {
            if (b.length() > 0) b.append(' ');
            b.append("id=").append(limit(c.viewId));
        }
        if (b.length() > 0) b.append(' ');
        b.append("bounds=").append(c.bounds.left).append(',').append(c.bounds.top)
                .append('-').append(c.bounds.right).append(',').append(c.bounds.bottom);
        if (c.click) b.append(" click");
        if (c.longClick) b.append(" long");
        if (c.edit) b.append(" edit");
        if (c.scroll) b.append(" scroll");
        if (c.focus && !c.click && !c.edit) b.append(" focus");
        if (c.check) b.append(" check");
        return b.toString();
    }

    private static AccessibilityNodeInfo byPath(AccessibilityNodeInfo root, String path) {
        if (root == null) return null;
        if (path == null || path.isEmpty()) return root;
        AccessibilityNodeInfo n = root;
        for (String part : path.split("\\.")) {
            int index;
            try { index = Integer.parseInt(part); } catch (Throwable t) { return null; }
            try { n = n.getChild(index); } catch (Throwable t) { return null; }
            if (n == null) return null;
        }
        return n;
    }

    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        for (int i = 0; i < 8 && n != null; i++) {
            try { if (n.isClickable()) return n; } catch (Throwable ignored) { }
            try { n = n.getParent(); } catch (Throwable t) { return null; }
        }
        return null;
    }

    private static AccessibilityNodeInfo firstClickableDescendant(AccessibilityNodeInfo n, int maxDepth) {
        if (n == null || maxDepth < 0) return null;
        try { if (n.isClickable()) return n; } catch (Throwable ignored) { }
        if (maxDepth == 0) return null;
        int children;
        try { children = n.getChildCount(); } catch (Throwable ignored) { children = 0; }
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable ignored) { child = null; }
            AccessibilityNodeInfo found = firstClickableDescendant(child, maxDepth - 1);
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo editable(AccessibilityNodeInfo n) {
        for (int i = 0; i < 8 && n != null; i++) {
            try { if (n.isEditable()) return n; } catch (Throwable ignored) { }
            try { n = n.getParent(); } catch (Throwable t) { return null; }
        }
        return null;
    }

    private static AccessibilityNodeInfo firstEditableDescendant(AccessibilityNodeInfo n, int maxDepth) {
        if (n == null || maxDepth < 0) return null;
        try { if (n.isEditable()) return n; } catch (Throwable ignored) { }
        if (maxDepth == 0) return null;
        int children;
        try { children = n.getChildCount(); } catch (Throwable ignored) { children = 0; }
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable ignored) { child = null; }
            AccessibilityNodeInfo found = firstEditableDescendant(child, maxDepth - 1);
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo scrollable(AccessibilityNodeInfo n) {
        for (int i = 0; i < 8 && n != null; i++) {
            try { if (n.isScrollable()) return n; } catch (Throwable ignored) { }
            try { n = n.getParent(); } catch (Throwable t) { return null; }
        }
        return null;
    }

    private static String firstScrollablePath(AccessibilityNodeInfo n, String path, int depth) {
        if (n == null || depth > 14) return null;
        if (safe(n, "scroll")) return path;
        int children;
        try { children = n.getChildCount(); } catch (Throwable t) { children = 0; }
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable t) { child = null; }
            String found = firstScrollablePath(child, path.isEmpty() ? String.valueOf(i) : path + "." + i, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean useful(AccessibilityNodeInfo n) {
        return safe(n, "click") || safe(n, "long") || safe(n, "edit") || safe(n, "scroll")
                || safe(n, "focus") || safe(n, "check")
                || !text(n.getText()).isEmpty()
                || !text(n.getContentDescription()).isEmpty()
                || !text(n.getViewIdResourceName()).isEmpty();
    }

    private static boolean visible(AccessibilityNodeInfo n) {
        try { return n.isVisibleToUser(); } catch (Throwable t) { return true; }
    }

    private static boolean safe(AccessibilityNodeInfo n, String flag) {
        try {
            if ("click".equals(flag)) return n.isClickable();
            if ("long".equals(flag)) return n.isLongClickable();
            if ("edit".equals(flag)) return n.isEditable();
            if ("scroll".equals(flag)) return n.isScrollable();
            if ("focus".equals(flag)) return n.isFocusable();
            if ("check".equals(flag)) return n.isCheckable();
            if ("checked".equals(flag)) return n.isChecked();
            if ("selected".equals(flag)) return n.isSelected();
            if ("focused".equals(flag)) return n.isFocused();
        } catch (Throwable ignored) { }
        return false;
    }

    private static String describe(AccessibilityNodeInfo n, String path) {
        Rect r = new Rect();
        try { n.getBoundsInScreen(r); } catch (Throwable ignored) { }
        StringBuilder b = new StringBuilder();
        b.append("path=").append(path == null || path.isEmpty() ? "root" : path);
        String cls = text(n.getClassName());
        int dot = cls.lastIndexOf('.');
        if (!cls.isEmpty()) b.append(" class=").append(dot >= 0 ? cls.substring(dot + 1) : cls);
        String t = clean(text(n.getText()));
        String d = clean(text(n.getContentDescription()));
        String id = clean(text(n.getViewIdResourceName()));
        if (!t.isEmpty()) b.append(" text=\"").append(limit(t)).append('"');
        if (!d.isEmpty()) b.append(" desc=\"").append(limit(d)).append('"');
        if (!id.isEmpty()) b.append(" id=").append(limit(id.replace(":id/", "/")));
        b.append(" bounds=").append(r.left).append(',').append(r.top).append('-').append(r.right).append(',').append(r.bottom);
        if (safe(n, "click")) b.append(" click");
        if (safe(n, "long")) b.append(" long");
        if (safe(n, "edit")) b.append(" edit");
        if (safe(n, "scroll")) b.append(" scroll");
        if (safe(n, "focus")) b.append(" focus");
        if (safe(n, "check")) b.append(" check");
        return b.toString();
    }

    private static String text(CharSequence v) { return v == null ? "" : v.toString(); }
    private static boolean empty(String s) { return s == null || s.trim().isEmpty(); }
    private static String clean(String s) { return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim(); }
    private static String limit(String s) { return s.length() <= 90 ? s : s.substring(0, 90) + "..."; }

    private static final class CapturedNode {
        final String path;
        final AccessibilityNodeInfo node;
        final Rect bounds;
        final String cls;
        final String text;
        final String desc;
        final String viewId;
        final boolean click;
        final boolean longClick;
        final boolean edit;
        final boolean scroll;
        final boolean focus;
        final boolean check;
        final boolean checked;
        final boolean selected;
        final boolean focused;
        final String editValue;
        final String descendantLabel;
        final boolean absorbedByClickableParent;
        final int order;

        CapturedNode(String path, AccessibilityNodeInfo node, Rect bounds, String cls, String text,
                String desc, String viewId, boolean click, boolean longClick, boolean edit, boolean scroll,
                boolean focus, boolean check, boolean checked, boolean selected, boolean focused, String editValue,
                String descendantLabel, boolean absorbedByClickableParent, int order) {
            this.path = path == null ? "" : path;
            this.node = node;
            this.bounds = bounds;
            this.cls = cls;
            this.text = text;
            this.desc = desc;
            this.viewId = viewId;
            this.click = click;
            this.longClick = longClick;
            this.edit = edit;
            this.scroll = scroll;
            this.focus = focus;
            this.check = check;
            this.checked = checked;
            this.selected = selected;
            this.focused = focused;
            this.editValue = editValue == null ? "" : editValue;
            this.descendantLabel = descendantLabel;
            this.absorbedByClickableParent = absorbedByClickableParent;
            this.order = order;
        }
    }

    /** Attempts privileged root UiAutomation snapshot when AccessibilityService cannot see the tree. */
    private static ObservedSnapshot observeViaPrivilegedUi(Context ctx, String requestedPkg) {
        if (ctx == null || (!Boolean.TRUE.equals(RootShell.state()) && !RootShell.ensureDetected())) return null;
        try {
            JSONObject resp = PrivilegedUiClient.observe(ctx, requestedPkg);
            if (!resp.optBoolean("ok", false)) return null;
            JSONArray rawNodes = resp.optJSONArray("nodes");
            if (rawNodes == null || rawNodes.length() == 0) return null;

            String pkg = resp.optString("package", requestedPkg == null ? "" : requestedPkg);
            int wid = resp.optInt("windowId", -1);
            int sw = resp.optInt("screenWidth", 1080);
            int sh = resp.optInt("screenHeight", 2400);
            long token = System.currentTimeMillis();

            PrivilegedUiProtocol.FormattedObservation fmt =
                    PrivilegedUiProtocol.formatObserveText(token, pkg, wid, sw, sh, rawNodes);
            if (fmt.emittedCount <= 0) return null;

            HashMap<String, NodeRef> refs = new HashMap<String, NodeRef>();
            for (int i = 0; i < rawNodes.length() && i < 180; i++) {
                JSONObject o = rawNodes.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "n" + i);
                refs.put(id, new NodeRef(pkg, o));
            }
            String structNodes = "[]";
            try {
                structNodes = new JSONObject(fmt.structuredJson).getJSONArray("nodes").toString();
            } catch (Throwable ignored) { }
            String fp = NativeCore.callString("agent.ui_resolver", "treeFingerprint", structNodes);
            synchronized (LOCK) {
                lastToken = token;
                lastPackage = pkg;
                lastNodes = refs;
                lastSnapshotPrivileged = true;
                lastTreeFingerprint = fp;
            }
            return new ObservedSnapshot(true, false, pkg, fmt.rawObserveText, fmt.structuredJson, wid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Executes an act_app / type_text node action through PrivilegedUiClient with resolver recovery. */
    private static String actViaPrivilegedUi(Context ctx, long token, String nodeId, NodeRef ref,
                                             String act, String text) {
        if (ctx == null || !Boolean.TRUE.equals(RootShell.state())) {
            return "[act_app error: root/context unavailable for privileged UI node.]";
        }
        String effAct = "set_text".equals(act) ? "set_text" : act;
        JSONObject res = PrivilegedUiClient.act(ctx, ref.packageName, ref.path, effAct, text == null ? "" : text);
        String resolvedFrom = "";
        if (!res.optBoolean("ok", false) && res.optBoolean("drifted", false)) {
            JSONObject fresh = PrivilegedUiClient.observe(ctx, ref.packageName);
            JSONArray nodes = fresh.optJSONArray("nodes");
            if (nodes != null && nodes.length() > 0) {
                try {
                    String matchRaw = NativeCore.callString("agent.ui_resolver", "resolveCandidate",
                            ref.toTargetRefJson(), nodes.toString(), effAct);
                    JSONObject mObj = new JSONObject(matchRaw);
                    if (mObj.optBoolean("matched", false)) {
                        String mid = mObj.optString("id", "");
                        for (int i = 0; i < nodes.length(); i++) {
                            JSONObject cand = nodes.optJSONObject(i);
                            if (cand != null && mid.equals(cand.optString("id", ""))) {
                                String newPath = cand.optString("path", "");
                                res = PrivilegedUiClient.act(ctx, ref.packageName, newPath, effAct, text == null ? "" : text);
                                resolvedFrom = " (resolved via UI resolver)";
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) { }
            }
        }
        boolean ok = res.optBoolean("ok", false);
        if (!ok && "set_text".equals(act) && text != null && !text.isEmpty() && setClipboardTextMainThread(ctx, text)) {
            JSONObject pRes = PrivilegedUiClient.act(ctx, ref.packageName, ref.path, "paste", "");
            ok = pRes.optBoolean("ok", false);
        }
        if (ok) clearSnapshot(ref.packageName);
        return "act_app token=" + token + " package=" + ref.packageName + " node=" + nodeId
                + " action=" + act + " ok=" + ok + " privileged=true" + resolvedFrom;
    }

    private static final class Target {
        final AccessibilityNodeInfo root;
        final String packageName;
        final int windowId;

        Target(AccessibilityNodeInfo root, String packageName, int windowId) {
            this.root = root;
            this.packageName = packageName;
            this.windowId = windowId;
        }
    }

    private static final class NodeRef {
        final String packageName;
        final String path;
        final String scrollViewId;
        final String scrollClassName;
        final boolean hadScrollableAncestor;
        final String viewId;
        final String cls;
        final String text;
        final String desc;
        final Rect bounds;
        final boolean privileged;

        NodeRef(String packageName, String path, AccessibilityNodeInfo node) {
            this.packageName = packageName;
            this.path = path == null ? "" : path;
            this.privileged = false;
            AccessibilityNodeInfo scroll = scrollable(node);
            this.hadScrollableAncestor = scroll != null;
            this.scrollViewId = scroll == null ? "" : text(scroll.getViewIdResourceName());
            this.scrollClassName = scroll == null ? "" : text(scroll.getClassName());
            String fullCls = node == null ? "" : text(node.getClassName());
            int dot = fullCls.lastIndexOf('.');
            this.cls = fullCls.isEmpty() ? "" : (dot >= 0 ? fullCls.substring(dot + 1) : fullCls);
            this.viewId = node == null ? "" : clean(text(node.getViewIdResourceName())).replace(":id/", "/");
            this.text = node == null ? "" : clean(text(node.getText()));
            this.desc = node == null ? "" : clean(text(node.getContentDescription()));
            Rect r = new Rect();
            if (node != null) {
                try { node.getBoundsInScreen(r); } catch (Throwable ignored) { }
            }
            this.bounds = r;
        }

        NodeRef(String packageName, JSONObject privNode) {
            this.packageName = packageName;
            this.path = privNode == null ? "" : privNode.optString("path", "");
            this.privileged = true;
            this.hadScrollableAncestor = privNode != null && privNode.optBoolean("scroll", false);
            this.scrollViewId = "";
            this.scrollClassName = "";
            this.cls = privNode == null ? "" : privNode.optString("class", "");
            this.viewId = privNode == null ? "" : privNode.optString("viewId", "");
            this.text = privNode == null ? "" : privNode.optString("text", "");
            this.desc = privNode == null ? "" : privNode.optString("desc", "");
            this.bounds = new Rect(
                    privNode == null ? 0 : privNode.optInt("left", 0),
                    privNode == null ? 0 : privNode.optInt("top", 0),
                    privNode == null ? 0 : privNode.optInt("right", 0),
                    privNode == null ? 0 : privNode.optInt("bottom", 0));
        }

        String toTargetRefJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("viewId", viewId);
                o.put("class", cls);
                o.put("text", text);
                o.put("desc", desc);
                o.put("left", bounds.left);
                o.put("top", bounds.top);
                o.put("right", bounds.right);
                o.put("bottom", bounds.bottom);
                return o.toString();
            } catch (Throwable ignored) {
                return "{}";
            }
        }
    }
}

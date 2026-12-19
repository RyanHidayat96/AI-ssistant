package com.aissistant.app;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.aissistant.app.runtime.UiReadinessAdvisor;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-process Automation InputMethodService (keyboard) enabling exact Unicode, emoji, newline,
 * and symbol insertion via {@link InputConnection#commitText(CharSequence, int)} across non-root
 * and restricted Android views that reject Accessibility ACTION_SET_TEXT or clipboard paste.
 */
public class AgentImeService extends InputMethodService {

    static volatile AgentImeService live;

    @Override
    public void onCreate() {
        super.onCreate();
        live = this;
    }

    @Override
    public void onBindInput() {
        super.onBindInput();
        live = this;
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        live = this;
    }

    @Override
    public void onDestroy() {
        if (live == this) live = null;
        super.onDestroy();
    }

    @Override
    public View onCreateInputView() {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#0F1419"));
        int padH = Math.round(14 * dp);
        int padV = Math.round(10 * dp);
        bar.setPadding(padH, padV, padH, padV);
        bar.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText(getString(R.string.agent_ime_label));
        title.setTextColor(Color.parseColor("#DCE4EC"));
        title.setTextSize(13f);
        LinearLayout.LayoutParams lpTitle = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(title, lpTitle);

        Button switchBtn = new Button(this);
        switchBtn.setText("Switch");
        switchBtn.setAllCaps(false);
        switchBtn.setTextColor(Color.parseColor("#E5EAF0"));
        switchBtn.setTextSize(12f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1D2630"));
        bg.setCornerRadius(14 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), Color.parseColor("#2E3A48"));
        switchBtn.setBackground(bg);
        switchBtn.setPadding(Math.round(12 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        switchBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showInputMethodPicker();
                } catch (Throwable ignored) { }
            }
        });
        bar.addView(switchBtn);
        return bar;
    }

    public static boolean ready() {
        AgentImeService s = live;
        if (s == null) return false;
        try {
            return s.getCurrentInputConnection() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isEnabledInSystem(Context ctx) {
        if (ctx == null) return false;
        try {
            Object svc = ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (!(svc instanceof InputMethodManager)) return false;
            List<InputMethodInfo> list = ((InputMethodManager) svc).getEnabledInputMethodList();
            if (list == null) return false;
            String pkg = ctx.getPackageName();
            for (InputMethodInfo imi : list) {
                if (imi != null && pkg.equals(imi.getPackageName())) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    public static String currentImeId(Context ctx) {
        if (ctx == null) return "";
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                Object svc = ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (svc instanceof InputMethodManager) {
                    InputMethodInfo cur = ((InputMethodManager) svc).getCurrentInputMethodInfo();
                    if (cur != null && cur.getId() != null) return cur.getId();
                }
            } catch (Throwable ignored) { }
        }
        try {
            String def = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            return def == null ? "" : def.trim();
        } catch (Throwable ignored) { }
        return "";
    }

    public static boolean isSelectedAsDefault(Context ctx) {
        if (ctx == null) return false;
        String def = currentImeId(ctx);
        if (def.isEmpty()) return false;
        String pkg = ctx.getPackageName();
        return def.startsWith(pkg + "/") || def.contains("AgentImeService");
    }

    public static boolean commitText(final String text, final boolean clearFirst, final boolean submit) {
        final AgentImeService s = live;
        if (s == null || text == null) return false;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        Runnable task = new Runnable() {
            @Override public void run() {
                try {
                    InputConnection ic = s.getCurrentInputConnection();
                    if (ic == null) return;
                    if (clearFirst) {
                        ic.performContextMenuAction(android.R.id.selectAll);
                        ic.commitText("", 1);
                    }
                    boolean committed = ic.commitText(text, 1);
                    if (committed && submit) {
                        boolean handled = false;
                        EditorInfo ei = s.getCurrentInputEditorInfo();
                        if (ei != null) {
                            int action = ei.imeOptions & EditorInfo.IME_MASK_ACTION;
                            if (action == EditorInfo.IME_ACTION_SEND
                                    || action == EditorInfo.IME_ACTION_SEARCH
                                    || action == EditorInfo.IME_ACTION_GO
                                    || action == EditorInfo.IME_ACTION_DONE
                                    || action == EditorInfo.IME_ACTION_NEXT) {
                                handled = ic.performEditorAction(action);
                            }
                        }
                        if (!handled) {
                            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
                        }
                    }
                    ok.set(committed);
                } catch (Throwable ignored) {
                } finally {
                    latch.countDown();
                }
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

    static final class TextCommitResult {
        final boolean ok;
        final String method;
        final String reason;

        TextCommitResult(boolean ok, String method, String reason) {
            this.ok = ok;
            this.method = method;
            this.reason = reason == null ? "" : reason;
        }
    }

    static String findServiceImeId(Context ctx) {
        if (ctx == null) return "";
        try {
            Object svc = ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (svc instanceof InputMethodManager) {
                List<InputMethodInfo> list = ((InputMethodManager) svc).getInputMethodList();
                if (list != null) {
                    String pkg = ctx.getPackageName();
                    for (InputMethodInfo imi : list) {
                        if (imi != null && pkg.equals(imi.getPackageName())) {
                            return imi.getId();
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        return new ComponentName(ctx, AgentImeService.class).flattenToShortString();
    }

    private static boolean waitForImeReady(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (!ready() && SystemClock.elapsedRealtime() < deadline) {
            try { Thread.sleep(40L); } catch (InterruptedException ignored) { break; }
        }
        return ready();
    }

    /**
     * Commits text via Automation IME. On Android 11+ (with Accessibility bound) temporarily
     * enables (API 33+) and switches to Automation IME via SoftKeyboardController without
     * touching restricted Settings.Secure keys on targetSdk 34+, restoring the user's prior
     * keyboard immediately after committing. Falls back to WRITE_SECURE_SETTINGS on API 26-33.
     */
    static TextCommitResult commitBestEffort(Context ctx, String text, boolean clearFirst, boolean submit) {
        if (ready() && commitText(text, clearFirst, submit)) {
            return new TextCommitResult(true, "agent_ime", "");
        }
        if (ctx == null || text == null) {
            return new TextCommitResult(false, "none", "");
        }
        String imeId = findServiceImeId(ctx);
        if (imeId.isEmpty()) {
            return new TextCommitResult(false, "none", "");
        }

        // Preferred API 30+/33+ path via AccessibilityService.SoftKeyboardController (safe on targetSdk 35).
        AgentA11y a11y = AgentA11y.live;
        if (Build.VERSION.SDK_INT >= 30 && a11y != null) {
            AccessibilityService.SoftKeyboardController skc = a11y.getSoftKeyboardController();
            String prevImeId = currentImeId(ctx);
            boolean enabledByUs = false;
            boolean switchedByUs = false;
            try {
                if (!isEnabledInSystem(ctx)) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        int res = skc.setInputMethodEnabled(imeId, true);
                        enabledByUs = (res == AccessibilityService.SoftKeyboardController.ENABLE_IME_SUCCESS);
                        if (!enabledByUs) {
                            android.util.Log.w("AIssistant", "SoftKeyboardController.setInputMethodEnabled code=" + res);
                        }
                    } else if (AgentA11y.hasWriteSecureSettings(ctx)) {
                        ContentResolver cr = ctx.getContentResolver();
                        String prevEn = Settings.Secure.getString(cr, Settings.Secure.ENABLED_INPUT_METHODS);
                        String nextEn = UiReadinessAdvisor.addImeEntryIfMissing(prevEn, imeId);
                        if (!nextEn.equals(prevEn == null ? "" : prevEn.trim())) {
                            Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, nextEn);
                            enabledByUs = true;
                        }
                    }
                }
                if (isEnabledInSystem(ctx) || enabledByUs) {
                    if (!isSelectedAsDefault(ctx)) {
                        switchedByUs = skc.switchToInputMethod(imeId);
                    }
                    if (waitForImeReady(1000L) && commitText(text, clearFirst, submit)) {
                        if (submit) {
                            try { Thread.sleep(120L); } catch (InterruptedException ignored) { }
                        }
                        return new TextCommitResult(true, switchedByUs ? "agent_ime_auto" : "agent_ime", "");
                    }
                    return new TextCommitResult(false, "none",
                            (switchedByUs || isSelectedAsDefault(ctx)) ? "no_input_connection" : "switch_failed");
                }
            } catch (Throwable t) {
                android.util.Log.w("AIssistant", "SoftKeyboardController IME switch failed: " + t);
            } finally {
                try {
                    if (switchedByUs && !prevImeId.isEmpty() && !imeId.equals(prevImeId)) {
                        skc.switchToInputMethod(prevImeId);
                        try { Thread.sleep(60L); } catch (InterruptedException ignored) { }
                    }
                    if (enabledByUs && Build.VERSION.SDK_INT >= 33) {
                        skc.setInputMethodEnabled(imeId, false);
                    }
                } catch (Throwable ignored) { }
            }
        }

        // Legacy fallback for API 26-33 with WRITE_SECURE_SETTINGS when Accessibility is not handling IME.
        if (Build.VERSION.SDK_INT >= 34 || !AgentA11y.hasWriteSecureSettings(ctx)) {
            return new TextCommitResult(false, "none", "ime_disabled");
        }
        ContentResolver cr = ctx.getContentResolver();
        String prevEnabled = null;
        String prevDefault = null;
        String prevSubtype = null;
        boolean modifiedEnabled = false;
        boolean modifiedDefault = false;
        try {
            prevEnabled = Settings.Secure.getString(cr, Settings.Secure.ENABLED_INPUT_METHODS);
            prevDefault = Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD);
            prevSubtype = Settings.Secure.getString(cr, Settings.Secure.SELECTED_INPUT_METHOD_SUBTYPE);

            String nextEnabled = UiReadinessAdvisor.addImeEntryIfMissing(prevEnabled, imeId);
            if (!nextEnabled.equals(prevEnabled == null ? "" : prevEnabled.trim())) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, nextEnabled);
                modifiedEnabled = true;
            }
            if (!imeId.equals(prevDefault)) {
                Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, imeId);
                modifiedDefault = true;
            }

            if (waitForImeReady(1000L) && commitText(text, clearFirst, submit)) {
                if (submit) {
                    try { Thread.sleep(120L); } catch (InterruptedException ignored) { }
                }
                return new TextCommitResult(true, modifiedDefault ? "agent_ime_auto" : "agent_ime", "");
            }
            return new TextCommitResult(false, "none", "no_input_connection");
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "Automation IME auto-switch failed: " + t);
        } finally {
            try {
                if (modifiedDefault && prevDefault != null && !prevDefault.trim().isEmpty()
                        && !imeId.equals(prevDefault)) {
                    Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, prevDefault);
                }
                if (modifiedDefault && prevSubtype != null && !prevSubtype.trim().isEmpty()) {
                    Settings.Secure.putString(cr, Settings.Secure.SELECTED_INPUT_METHOD_SUBTYPE, prevSubtype);
                }
                if (modifiedEnabled && prevEnabled != null) {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, prevEnabled);
                }
            } catch (Throwable ignored) { }
        }
        return new TextCommitResult(false, "none", "");
    }
}

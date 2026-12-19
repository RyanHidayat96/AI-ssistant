package com.aissistant.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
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

    public static boolean isSelectedAsDefault(Context ctx) {
        if (ctx == null) return false;
        try {
            String def = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (def == null || def.trim().isEmpty()) return false;
            String pkg = ctx.getPackageName();
            return def.startsWith(pkg + "/") || def.contains("AgentImeService");
        } catch (Throwable ignored) { }
        return false;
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
}

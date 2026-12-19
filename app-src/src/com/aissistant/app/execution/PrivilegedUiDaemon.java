package com.aissistant.app.execution;

import android.app.UiAutomation;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Persistent root {@code app_process} daemon providing:
 * 1) Direct {@code InputManagerGlobal/InputManager.injectInputEvent} (~5-15ms/action).
 * 2) Lazy non-suppressing {@code UiAutomation} tree inspection & actions bypassing sideloaded
 *    {@code accessibilityDataSensitive} restrictions on Android 14+.
 *
 * Protocol: single-line JSON request on stdin -> single-line JSON response on stdout.
 */
public final class PrivilegedUiDaemon {

    private static final String SELF_PKG = "com.aissistant.app";
    private static final int MAX_NODES = 180;
    private static final int INJECT_MODE_WAIT_FINISH = 2;
    private static final int INJECT_MODE_ASYNC = 0;

    private Object inputManagerObj;
    private Method injectInputMethod;

    private HandlerThread uiThread;
    private UiAutomation uiAutomation;
    private boolean uiAutomationFailed;
    private String uiAutomationError = "";

    private PrivilegedUiDaemon() { }

    public static void main(String[] args) {
        final PrintStream protoOut = System.out;
        try {
            // Keep stdout strictly reserved for single-line JSON protocol responses.
            System.setOut(System.err);
        } catch (Throwable ignored) { }

        PrivilegedUiDaemon daemon = new PrivilegedUiDaemon();
        daemon.initLooperAndInput();

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                JSONObject resp = daemon.handleLine(trimmed);
                protoOut.println(resp.toString());
                protoOut.flush();
                if (resp.optBoolean("_shutdown", false)) {
                    break;
                }
            }
        } catch (Throwable t) {
            System.err.println("PrivilegedUiDaemon loop error: " + t);
        } finally {
            daemon.shutdown();
            System.exit(0);
        }
    }

    private void initLooperAndInput() {
        try {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper();
            }
        } catch (Throwable ignored) { }

        try {
            Class<?> img = Class.forName("android.hardware.input.InputManagerGlobal");
            Object inst = img.getMethod("getInstance").invoke(null);
            Method m = img.getMethod("injectInputEvent", InputEvent.class, int.class);
            if (inst != null) {
                inputManagerObj = inst;
                injectInputMethod = m;
                return;
            }
        } catch (Throwable ignored) { }

        try {
            Class<?> im = Class.forName("android.hardware.input.InputManager");
            Object inst = im.getMethod("getInstance").invoke(null);
            Method m = im.getMethod("injectInputEvent", InputEvent.class, int.class);
            if (inst != null) {
                inputManagerObj = inst;
                injectInputMethod = m;
            }
        } catch (Throwable ignored) { }
    }

    private synchronized boolean ensureUiAutomation() {
        if (uiAutomation != null) return true;
        if (uiAutomationFailed) return false;
        try {
            uiThread = new HandlerThread("aiss_uiauto");
            uiThread.start();
            Class<?> connCls = Class.forName("android.app.UiAutomationConnection");
            Object conn = connCls.getDeclaredConstructor().newInstance();
            Class<?> iConnCls = Class.forName("android.app.IUiAutomationConnection");
            Constructor<UiAutomation> ctor = UiAutomation.class.getDeclaredConstructor(Looper.class, iConnCls);
            ctor.setAccessible(true);
            UiAutomation uia = ctor.newInstance(uiThread.getLooper(), conn);
            try {
                // FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 1 (API 24+)
                Method connectFlags = UiAutomation.class.getMethod("connect", int.class);
                connectFlags.invoke(uia, 1);
            } catch (Throwable fallback) {
                Method connectPlain = UiAutomation.class.getMethod("connect");
                connectPlain.invoke(uia);
            }
            try {
                android.accessibilityservice.AccessibilityServiceInfo info = uia.getServiceInfo();
                if (info != null) {
                    info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                            | android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                    uia.setServiceInfo(info);
                }
            } catch (Throwable ignored) { }
            uiAutomation = uia;
            return true;
        } catch (Throwable t) {
            uiAutomationFailed = true;
            uiAutomationError = t.getClass().getSimpleName() + ": "
                    + (t.getMessage() == null ? "connect failed" : t.getMessage());
            System.err.println("UiAutomation init failed: " + uiAutomationError);
            return false;
        }
    }

    private void shutdown() {
        try {
            if (uiAutomation != null) {
                try {
                    Method disc = UiAutomation.class.getMethod("disconnect");
                    disc.invoke(uiAutomation);
                } catch (Throwable ignored) { }
                uiAutomation = null;
            }
            if (uiThread != null) {
                uiThread.quitSafely();
                uiThread = null;
            }
        } catch (Throwable ignored) { }
    }

    private JSONObject handleLine(String raw) {
        try {
            JSONObject req = new JSONObject(raw);
            String op = req.optString("op", "").trim().toLowerCase(Locale.ENGLISH);
            if ("ping".equals(op)) {
                return new JSONObject()
                        .put("ok", true)
                        .put("inputReady", injectInputMethod != null && inputManagerObj != null)
                        .put("pid", android.os.Process.myPid());
            }
            if ("shutdown".equals(op)) {
                return new JSONObject().put("ok", true).put("_shutdown", true);
            }
            if ("tap".equals(op)) {
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                int dur = req.optInt("durationMs", 45);
                boolean ok = injectTap(x, y, Math.max(20, Math.min(200, dur)));
                return new JSONObject().put("ok", ok);
            }
            if ("double_tap".equals(op)) {
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                boolean ok = injectTap(x, y, 45);
                if (ok) {
                    SystemClock.sleep(80L);
                    ok = injectTap(x, y, 45);
                }
                return new JSONObject().put("ok", ok);
            }
            if ("long_press".equals(op)) {
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                int dur = req.optInt("durationMs", 650);
                boolean ok = injectTap(x, y, Math.max(450, Math.min(3000, dur)));
                return new JSONObject().put("ok", ok);
            }
            if ("swipe".equals(op)) {
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                int x2 = req.optInt("x2", -1);
                int y2 = req.optInt("y2", -1);
                int dur = req.optInt("durationMs", 260);
                boolean ok = injectSwipe(x, y, x2, y2, Math.max(80, Math.min(2500, dur)));
                return new JSONObject().put("ok", ok);
            }
            if ("key".equals(op)) {
                int keyCode = req.optInt("keyCode", -1);
                boolean ok = injectKey(keyCode);
                return new JSONObject().put("ok", ok);
            }
            if ("observe".equals(op)) {
                return handleObserve(req.optString("package", ""));
            }
            if ("act".equals(op)) {
                return handleAct(
                        req.optString("package", ""),
                        req.optString("path", ""),
                        req.optString("action", ""),
                        req.optString("text", ""));
            }
            return new JSONObject().put("ok", false).put("error", "unknown op: " + op);
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false)
                        .put("error", t.getMessage() == null ? t.toString() : t.getMessage());
            } catch (Throwable ignored) {
                return new JSONObject();
            }
        }
    }

    private boolean injectEvent(InputEvent ev) {
        if (inputManagerObj == null || injectInputMethod == null || ev == null) return false;
        try {
            Object r = injectInputMethod.invoke(inputManagerObj, ev, INJECT_MODE_WAIT_FINISH);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable ignored) {
            try {
                Object r = injectInputMethod.invoke(inputManagerObj, ev, INJECT_MODE_ASYNC);
                return r instanceof Boolean && (Boolean) r;
            } catch (Throwable ignored2) {
                return false;
            }
        }
    }

    private boolean injectTap(int x, int y, int durationMs) {
        if (x < 0 || y < 0 || injectInputMethod == null) return false;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean ok1 = injectEvent(down);
        down.recycle();
        if (!ok1) return false;
        SystemClock.sleep(durationMs);
        long upTime = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean ok2 = injectEvent(up);
        up.recycle();
        return ok2;
    }

    private boolean injectSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0 || injectInputMethod == null) return false;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean ok = injectEvent(down);
        down.recycle();
        if (!ok) return false;

        int steps = Math.max(4, Math.min(60, durationMs / 12));
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / (float) steps;
            float cx = x1 + ((x2 - x1) * t);
            float cy = y1 + ((y2 - y1) * t);
            SystemClock.sleep(durationMs / steps);
            long now = SystemClock.uptimeMillis();
            MotionEvent move = MotionEvent.obtain(downTime, now, MotionEvent.ACTION_MOVE, cx, cy, 0);
            move.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            injectEvent(move);
            move.recycle();
        }
        long upTime = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x2, y2, 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean upOk = injectEvent(up);
        up.recycle();
        return upOk;
    }

    private boolean injectKey(int keyCode) {
        if (keyCode <= 0 || injectInputMethod == null) return false;
        long now = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        boolean ok1 = injectEvent(down);
        boolean ok2 = injectEvent(up);
        return ok1 && ok2;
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

    private static final class CapturedNode {
        final String path;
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

        CapturedNode(String path, Rect bounds, String cls, String text, String desc, String viewId,
                     boolean click, boolean longClick, boolean edit, boolean scroll, boolean focus,
                     boolean check, boolean checked, boolean selected, boolean focused,
                     String editValue, String descendantLabel, boolean absorbed, int order) {
            this.path = path;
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
            this.editValue = editValue;
            this.descendantLabel = descendantLabel;
            this.absorbedByClickableParent = absorbed;
            this.order = order;
        }
    }

    private Target findTarget(String requestedPackage) {
        if (uiAutomation == null) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            try { uiAutomation.clearCache(); } catch (Throwable ignored) { }
        }
        String want = requestedPackage == null ? "" : requestedPackage.trim();
        AccessibilityNodeInfo activeRoot = null;
        int activeWid = -1;
        try {
            activeRoot = uiAutomation.getRootInActiveWindow();
            if (activeRoot != null) activeWid = activeRoot.getWindowId();
        } catch (Throwable ignored) { }

        Target best = null;
        int bestScore = Integer.MIN_VALUE;
        int bestLayer = Integer.MIN_VALUE;
        int bestWid = Integer.MIN_VALUE;
        try {
            List<AccessibilityWindowInfo> windows = uiAutomation.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w == null) continue;
                    try {
                        if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    } catch (Throwable ignored) { continue; }
                    AccessibilityNodeInfo root;
                    try { root = w.getRoot(); } catch (Throwable t) { root = null; }
                    if (root == null) continue;
                    String pkg = str(root.getPackageName());
                    if (pkg.isEmpty() || pkg.equals(SELF_PKG)) continue;
                    if (!want.isEmpty() && !want.equals(pkg)) continue;
                    int wid = -1;
                    try { wid = w.getId(); } catch (Throwable ignored) { }
                    int layer = 0;
                    try { layer = w.getLayer(); } catch (Throwable ignored) { }
                    int score = 0;
                    if (!want.isEmpty() && want.equals(pkg)) score += 20;
                    if (activeWid != -1 && wid == activeWid) score += 16;
                    try { if (w.isActive()) score += 8; } catch (Throwable ignored) { }
                    try { if (w.isFocused()) score += 4; } catch (Throwable ignored) { }
                    if (best == null
                            || score > bestScore
                            || (score == bestScore && (layer > bestLayer || (layer == bestLayer && wid > bestWid)))) {
                        best = new Target(root, pkg, wid);
                        bestScore = score;
                        bestLayer = layer;
                        bestWid = wid;
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (best == null && activeRoot != null) {
            String pkg = str(activeRoot.getPackageName());
            if (!pkg.isEmpty() && !pkg.equals(SELF_PKG) && (want.isEmpty() || want.equals(pkg))) {
                best = new Target(activeRoot, pkg, activeWid);
            }
        }
        return best;
    }

    private Point queryScreenSize() {
        Point pt = new Point(1080, 2400);
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object wm = wmg.getMethod("getWindowManagerService").invoke(null);
            if (wm != null) {
                wm.getClass().getMethod("getInitialDisplaySize", int.class, Point.class).invoke(wm, 0, pt);
                if (pt.x > 100 && pt.y > 100) return pt;
            }
        } catch (Throwable ignored) { }
        return pt;
    }

    private JSONObject handleObserve(String requestedPkg) throws Exception {
        if (!ensureUiAutomation()) {
            return new JSONObject().put("ok", false).put("error",
                    uiAutomationError.isEmpty() ? "UiAutomation unavailable" : uiAutomationError);
        }
        Target t = findTarget(requestedPkg);
        if (t == null) {
            return new JSONObject().put("ok", false).put("error", "target window not visible");
        }
        ArrayList<CapturedNode> collected = new ArrayList<CapturedNode>();
        walkCaptured(t.root, "", 0, collected, "");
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

        JSONArray arr = new JSONArray();
        int count = 0;
        for (CapturedNode c : emitted) {
            if (count >= MAX_NODES) break;
            String id = "n" + count++;
            JSONObject no = new JSONObject();
            no.put("id", id);
            no.put("path", c.path);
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
            no.put("focus", c.focus);
            no.put("check", c.check);
            if (c.check) no.put("checked", c.checked);
            if (c.selected) no.put("selected", true);
            if (c.focused) no.put("focused", true);
            if (!c.editValue.isEmpty()) no.put("currentValue", c.editValue);
            arr.put(no);
        }
        Point sz = queryScreenSize();
        return new JSONObject()
                .put("ok", arr.length() > 0)
                .put("package", t.packageName)
                .put("windowId", t.windowId)
                .put("screenWidth", sz.x)
                .put("screenHeight", sz.y)
                .put("nodes", arr);
    }

    private JSONObject handleAct(String packageName, String path, String action, String text) throws Exception {
        if (!ensureUiAutomation()) {
            return new JSONObject().put("ok", false).put("error",
                    uiAutomationError.isEmpty() ? "UiAutomation unavailable" : uiAutomationError);
        }
        Target t = findTarget(packageName);
        if (t == null) {
            return new JSONObject().put("ok", false).put("error", "target window unavailable");
        }
        AccessibilityNodeInfo node = byPath(t.root, path);
        if (node == null) {
            return new JSONObject().put("ok", false).put("drifted", true).put("error", "node path missing");
        }
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ENGLISH);
        boolean ok = false;
        if ("click".equals(act)) {
            AccessibilityNodeInfo c = clickable(node);
            if (c == null) c = firstClickableDescendant(node, 2);
            if (c != null) ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } else if ("long_click".equals(act)) {
            ok = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
        } else if ("focus".equals(act)) {
            ok = node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        } else if ("set_text".equals(act)) {
            AccessibilityNodeInfo edit = editable(node);
            if (edit == null) edit = firstEditableDescendant(node, 3);
            if (edit != null) {
                Bundle b = new Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text == null ? "" : text);
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            }
        } else if ("paste".equals(act)) {
            AccessibilityNodeInfo edit = editable(node);
            if (edit == null) edit = firstEditableDescendant(node, 3);
            if (edit != null) {
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                ok = edit.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            }
        } else if ("submit".equals(act)) {
            AccessibilityNodeInfo targetNode = editable(node);
            if (targetNode == null) targetNode = firstEditableDescendant(node, 3);
            if (targetNode == null) targetNode = node;
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    ok = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                } catch (Throwable ignored) { }
            }
            if (!ok) ok = injectKey(KeyEvent.KEYCODE_ENTER);
        } else if ("scroll_forward".equals(act)) {
            AccessibilityNodeInfo sc = scrollable(node);
            if (sc != null) ok = sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        } else if ("scroll_backward".equals(act)) {
            AccessibilityNodeInfo sc = scrollable(node);
            if (sc != null) ok = sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        String viewId = clean(str(node.getViewIdResourceName())).replace(":id/", "/");
        return new JSONObject()
                .put("ok", ok)
                .put("package", t.packageName)
                .put("viewId", viewId);
    }

    private static void walkCaptured(AccessibilityNodeInfo n, String path, int depth,
                                     ArrayList<CapturedNode> out, String clickableAncestorLabel) {
        if (n == null || depth > 14 || out.size() >= MAX_NODES * 2) return;
        String nextAncestor = clickableAncestorLabel;
        if (visible(n) && useful(n)) {
            Rect r = new Rect();
            try { n.getBoundsInScreen(r); } catch (Throwable ignored) { }
            String fullCls = str(n.getClassName());
            int dot = fullCls.lastIndexOf('.');
            String shortCls = fullCls.isEmpty() ? "" : (dot >= 0 ? fullCls.substring(dot + 1) : fullCls);
            String t = clean(str(n.getText()));
            String d = clean(str(n.getContentDescription()));
            String id = clean(str(n.getViewIdResourceName())).replace(":id/", "/");
            boolean click = flag(n, "click");
            boolean longClick = flag(n, "long");
            boolean edit = flag(n, "edit");
            boolean scroll = flag(n, "scroll");
            boolean focus = flag(n, "focus");
            boolean check = flag(n, "check");
            boolean checked = check && flag(n, "checked");
            boolean selected = flag(n, "selected");
            boolean focused = flag(n, "focused");
            String editVal = "";
            if (edit) {
                boolean hintOnly = false;
                if (Build.VERSION.SDK_INT >= 26) {
                    try { hintOnly = n.isShowingHintText(); } catch (Throwable ignored) { }
                }
                if (!hintOnly) editVal = t;
            }
            String descLabel = "";
            if ((click || edit) && t.isEmpty() && d.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                collectDescendantText(n, 0, 70, sb);
                descLabel = sb.toString();
            }
            boolean interactive = click || longClick || edit || scroll || check;
            String ownLabel = !t.isEmpty() ? t : d;
            boolean absorbed = !interactive && clickableAncestorLabel != null && !clickableAncestorLabel.isEmpty()
                    && !ownLabel.isEmpty()
                    && clickableAncestorLabel.toLowerCase(Locale.ENGLISH).contains(ownLabel.toLowerCase(Locale.ENGLISH));
            out.add(new CapturedNode(path, r, shortCls, t, d, id, click, longClick, edit, scroll, focus,
                    check, checked, selected, focused, editVal, descLabel, absorbed, out.size()));
            if (click || edit) {
                String combined = !descLabel.isEmpty() ? descLabel
                        : (!t.isEmpty() && !d.isEmpty() && !t.equalsIgnoreCase(d) ? (t + " " + d) : ownLabel);
                if (!combined.isEmpty()) nextAncestor = combined;
            }
        }
        int children;
        try { children = n.getChildCount(); } catch (Throwable t) { children = 0; }
        for (int i = 0; i < children && out.size() < MAX_NODES * 2; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable t) { child = null; }
            walkCaptured(child, path.isEmpty() ? String.valueOf(i) : path + "." + i, depth + 1, out, nextAncestor);
        }
    }

    private static void collectDescendantText(AccessibilityNodeInfo n, int depth, int cap, StringBuilder sb) {
        if (n == null || depth > 5 || sb.length() >= cap) return;
        int children;
        try { children = n.getChildCount(); } catch (Throwable t) { children = 0; }
        for (int i = 0; i < children && sb.length() < cap; i++) {
            AccessibilityNodeInfo child;
            try { child = n.getChild(i); } catch (Throwable t) { child = null; }
            if (child == null || !visible(child)) continue;
            String t = clean(str(child.getText()));
            String d = clean(str(child.getContentDescription()));
            String piece = !t.isEmpty() ? t : d;
            if (!piece.isEmpty()) {
                String cur = sb.toString();
                if (!cur.toLowerCase(Locale.ENGLISH).contains(piece.toLowerCase(Locale.ENGLISH))) {
                    if (sb.length() > 0) sb.append(" \u00b7 ");
                    int remain = cap - sb.length();
                    if (remain > 0) sb.append(piece.length() <= remain ? piece : piece.substring(0, remain));
                }
            }
            collectDescendantText(child, depth + 1, cap, sb);
        }
    }

    private static AccessibilityNodeInfo byPath(AccessibilityNodeInfo root, String path) {
        if (root == null) return null;
        if (path == null || path.isEmpty()) return root;
        AccessibilityNodeInfo n = root;
        for (String part : path.split("\\.")) {
            int idx;
            try { idx = Integer.parseInt(part); } catch (Throwable t) { return null; }
            try { n = n.getChild(idx); } catch (Throwable t) { return null; }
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

    private static boolean visible(AccessibilityNodeInfo n) {
        try { return n.isVisibleToUser(); } catch (Throwable t) { return true; }
    }

    private static boolean useful(AccessibilityNodeInfo n) {
        return flag(n, "click") || flag(n, "long") || flag(n, "edit") || flag(n, "scroll")
                || flag(n, "focus") || flag(n, "check")
                || !str(n.getText()).isEmpty()
                || !str(n.getContentDescription()).isEmpty()
                || !str(n.getViewIdResourceName()).isEmpty();
    }

    private static boolean flag(AccessibilityNodeInfo n, String kind) {
        try {
            if ("click".equals(kind)) return n.isClickable();
            if ("long".equals(kind)) return n.isLongClickable();
            if ("edit".equals(kind)) return n.isEditable();
            if ("scroll".equals(kind)) return n.isScrollable();
            if ("focus".equals(kind)) return n.isFocusable();
            if ("check".equals(kind)) return n.isCheckable();
            if ("checked".equals(kind)) return n.isChecked();
            if ("selected".equals(kind)) return n.isSelected();
            if ("focused".equals(kind)) return n.isFocused();
        } catch (Throwable ignored) { }
        return false;
    }

    private static String str(CharSequence cs) { return cs == null ? "" : cs.toString(); }
    private static String clean(String s) { return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim(); }
}

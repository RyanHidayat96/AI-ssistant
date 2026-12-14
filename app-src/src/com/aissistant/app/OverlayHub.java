package com.aissistant.app;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;

import java.util.ArrayList;

/**
 * Floating overlay feed and strict isolation flags, backed by Rust {@code platform.overlay_hub}.
 */
final class OverlayHub {

    private OverlayHub() { }

    static void setStatus(String s) {
        NativeCore.callString("platform.overlay_hub", "setStatus", s == null ? "" : s);
    }

    static String status() {
        return NativeCore.callString("platform.overlay_hub", "status");
    }

    static void setBusy(boolean b) {
        NativeCore.callString("platform.overlay_hub", "setBusy", b);
    }

    static boolean busy() {
        return NativeCore.callBoolean("platform.overlay_hub", "busy");
    }

    static int version() {
        return NativeCore.callInt("platform.overlay_hub", "version");
    }

    static ArrayList<String> all() {
        return parseList(NativeCore.callString("platform.overlay_hub", "all"));
    }

    static void line(String s) {
        if (s == null || s.trim().isEmpty()) return;
        NativeCore.callString("platform.overlay_hub", "line", s);
    }

    static ArrayList<String> tail(int n) {
        return parseList(NativeCore.callString("platform.overlay_hub", "tail", n));
    }

    static void setAll(java.util.List<String> lines) {
        JSONArray arr = new JSONArray();
        if (lines != null) {
            for (String s : lines) {
                if (s != null) arr.put(s);
            }
        }
        NativeCore.callString("platform.overlay_hub", "setAll", arr.toString());
    }

    static void clear() {
        NativeCore.callString("platform.overlay_hub", "clear");
    }

    static boolean stopRequested() {
        return NativeCore.callBoolean("platform.overlay_hub", "stopRequested");
    }

    static void resetStop() {
        NativeCore.callString("platform.overlay_hub", "resetStop");
    }

    /** the overlay's STOP: same effect as the in-app Stop button */
    static void requestStop() {
        NativeCore.callString("platform.overlay_hub", "requestStop");
        try { AiClient.cancel(); } catch (Throwable ignored) { }
        try { RootShell.cancel(); } catch (Throwable ignored) { }
    }

    static void setVisible(boolean v) {
        NativeCore.callString("platform.overlay_hub", "setVisible", v);
    }

    static boolean isVisible() {
        return NativeCore.callBoolean("platform.overlay_hub", "isVisible");
    }

    static void suppressForDriving() {
        NativeCore.callString("platform.overlay_hub", "suppressForDriving");
    }

    static void allowOverlayForRun() {
        NativeCore.callString("platform.overlay_hub", "allowOverlayForRun");
    }

    static boolean overlaySuppressedForDriving() {
        return NativeCore.callBoolean("platform.overlay_hub", "overlaySuppressedForDriving");
    }

    static void setAgentPassThrough(boolean v) {
        NativeCore.callString("platform.overlay_hub", "setAgentPassThrough", v);
    }

    static boolean agentPassThrough() {
        return NativeCore.callBoolean("platform.overlay_hub", "agentPassThrough");
    }

    static void beginAgentRun() {
        NativeCore.callString("platform.overlay_hub", "beginAgentRun");
    }

    static void enterAgentIsolation() {
        NativeCore.callString("platform.overlay_hub", "enterAgentIsolation");
    }

    static void enterRawInputPassThrough() {
        NativeCore.callString("platform.overlay_hub", "enterRawInputPassThrough");
    }

    static void leaveAgentIsolation() {
        NativeCore.callString("platform.overlay_hub", "leaveAgentIsolation");
    }

    static void leaveRawInputPassThrough() {
        NativeCore.callString("platform.overlay_hub", "leaveRawInputPassThrough");
    }

    static void finishAgentRun() {
        NativeCore.callString("platform.overlay_hub", "finishAgentRun");
    }

    static boolean agentIsolation() {
        return NativeCore.callBoolean("platform.overlay_hub", "agentIsolation");
    }

    private static ArrayList<String> parseList(String raw) {
        ArrayList<String> out = new ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                out.add(arr.optString(i, ""));
            }
        } catch (Throwable ignored) { }
        return out;
    }
}

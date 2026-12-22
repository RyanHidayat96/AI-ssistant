package com.aissistant.app.runtime;

import org.json.JSONArray;
import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade over Rust {@code aissistant-runtime} for fenced tool blocks.
 */
public final class FencedToolCallParser {

    private FencedToolCallParser() { }

    public static boolean isKnownTool(String name) {
        return NativeCore.callBoolean("runtime.fenced", "isKnownTool", name);
    }

    public static JSONArray extractToolCalls(String text) {
        if (text == null || text.isEmpty()) return new JSONArray();
        String raw = NativeCore.callString(
                "runtime.fenced", "extractToolCalls", text);
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    public static String stripToolFences(String text) {
        if (text == null) return "";
        return NativeCore.callString(
                "runtime.fenced", "stripToolFences", text);
    }

    public static boolean hasMalformedToolFence(String text) {
        if (text == null || text.isEmpty()) return false;
        return NativeCore.callBoolean(
                "runtime.fenced", "hasMalformedToolFence", text);
    }
}

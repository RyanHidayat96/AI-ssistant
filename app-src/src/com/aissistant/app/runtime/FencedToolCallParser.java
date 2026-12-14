package com.aissistant.app.runtime;

import org.json.JSONArray;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code runtime-fenced-parser-rs} for fenced tool blocks.
 */
public final class FencedToolCallParser {

    private FencedToolCallParser() { }

    public static boolean isKnownTool(String name) {
        return AissistantCoreNative.callBoolean("runtime-fenced-parser-rs", "isKnownTool", name);
    }

    public static JSONArray extractToolCalls(String text) {
        if (text == null || text.isEmpty()) return new JSONArray();
        String raw = AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "extractToolCalls", text);
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    public static String stripToolFences(String text) {
        if (text == null) return "";
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "stripToolFences", text);
    }
}

package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * OpenCode-style doom-loop detector: catches 3 consecutive identical
 * (toolName, normalizedArgs) calls in a single run so local or cloud models
 * cannot burn turns repeating the exact same failing or noisy action.
 */
public final class DoomLoopDetector {

    public static final int DEFAULT_THRESHOLD = 3;

    public static final class CheckResult {
        public final boolean tripped;
        public final int streak;
        public final String signature;
        public final String guidance;

        CheckResult(boolean tripped, int streak, String signature, String guidance) {
            this.tripped = tripped;
            this.streak = streak;
            this.signature = signature;
            this.guidance = guidance;
        }
    }

    private final int threshold;
    private String lastSignature = "";
    private int consecutiveCount = 0;

    public DoomLoopDetector() {
        this(DEFAULT_THRESHOLD);
    }

    public DoomLoopDetector(int threshold) {
        this.threshold = Math.max(2, threshold);
    }

    public synchronized CheckResult record(String toolName, JSONObject args) {
        String sig = signature(toolName, args);
        if (sig.equals(lastSignature)) {
            consecutiveCount++;
        } else {
            lastSignature = sig;
            consecutiveCount = 1;
        }
        boolean tripped = consecutiveCount >= threshold;
        String guidance = tripped
                ? ("DOOM_LOOP_DETECTED: repeated identical call '"
                + (toolName == null ? "" : toolName)
                + "' " + consecutiveCount + " times in a row. "
                + "Change parameters, inspect the target with a read/observe tool, or switch approach instead of repeating the same arguments.")
                : "";
        return new CheckResult(tripped, consecutiveCount, sig, guidance);
    }

    public synchronized void reset() {
        lastSignature = "";
        consecutiveCount = 0;
    }

    public synchronized int currentStreak() {
        return consecutiveCount;
    }

    public static String signature(String toolName, JSONObject args) {
        String safeName = toolName == null ? "" : toolName.trim();
        return safeName + "::" + canonicalJson(args);
    }

    private static String canonicalJson(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "null";
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            List<String> keys = new ArrayList<String>();
            JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    keys.add(names.optString(i, ""));
                }
            }
            Collections.sort(keys);
            StringBuilder sb = new StringBuilder("{");
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) sb.append(',');
                String k = keys.get(i);
                sb.append(JSONObject.quote(k)).append(':').append(canonicalJson(obj.opt(k)));
            }
            sb.append('}');
            return sb.toString();
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < arr.length(); i++) {
                if (i > 0) sb.append(',');
                sb.append(canonicalJson(arr.opt(i)));
            }
            sb.append(']');
            return sb.toString();
        }
        if (value instanceof String) {
            return JSONObject.quote((String) value);
        }
        return String.valueOf(value);
    }
}

package com.aissistant.app.runtime;

import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade over Rust {@code aissistant-runtime} doom-loop detector.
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
    private String historyJson = "[]";

    public DoomLoopDetector() {
        this(DEFAULT_THRESHOLD);
    }

    public DoomLoopDetector(int threshold) {
        this.threshold = Math.max(2, threshold);
    }

    public synchronized CheckResult record(String toolName, JSONObject args) {
        String raw = NativeCore.callString(
                "runtime.router", "doomLoopRecordHistory",
                threshold, historyJson, toolName,
                args == null ? null : args.toString(), "ok");
        try {
            JSONObject o = new JSONObject(raw);
            String sig = o.optString("signature", "");
            int streak = o.optInt("streak", 0);
            historyJson = o.optString("historyJson", historyJson);
            lastSignature = sig;
            consecutiveCount = streak;
            return new CheckResult(
                    o.optBoolean("tripped", false),
                    streak,
                    sig,
                    o.optString("guidance", ""));
        } catch (Throwable e) {
            return new CheckResult(false, 0, "", "");
        }
    }

    /** Tags the most recent recorded call with its observed result class and returns guidance if a failure loop emerged. */
    public synchronized String annotateOutcome(String toolName, String result) {
        if (result == null || result.isEmpty()) return "";
        String low = result.toLowerCase(java.util.Locale.US);
        String kind = "";
        if ("read_file".equals(toolName)
                && (low.contains("file not found") || low.contains("no such file"))) {
            kind = "missing_file";
        } else if (low.contains("no files matched") || low.contains("no matches for")
                || ("run_shell".equals(toolName) && low.trim().isEmpty())) {
            kind = "empty_probe";
        } else if (("gesture_app".equals(toolName) || "act_app".equals(toolName))
                && low.contains("screen_changed=false")) {
            kind = "noop_ui_action";
        }
        if (kind.isEmpty()) return "";
        try {
            org.json.JSONArray arr = new org.json.JSONArray(historyJson);
            if (arr.length() > 0) {
                JSONObject last = arr.optJSONObject(arr.length() - 1);
                if (last != null) last.put("kind", kind);
                historyJson = arr.toString();
            }
            int missingReads = 0;
            int emptyProbes = 0;
            int noopUiActions = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String k = item.optString("kind", "");
                if ("read_file".equals(item.optString("tool")) && "missing_file".equals(k)) {
                    missingReads++;
                } else if ("empty_probe".equals(k)) {
                    emptyProbes++;
                } else if ("noop_ui_action".equals(k)) {
                    noopUiActions++;
                }
            }
            if (missingReads >= 2) {
                return "\n[DOOM_LOOP_DETECTED: repeated read_file calls failed because files do not exist yet. "
                        + "Create new files directly with write_file, or run glob_files(\"**/*\") once to inspect existing paths.]";
            }
            if (emptyProbes >= 2) {
                return "\n[DOOM_LOOP_DETECTED: repeated workspace search probes returned no files/matches. "
                        + "Proceed directly to create the needed artifacts with write_file or run a concrete action command.]";
            }
            if (noopUiActions >= 2) {
                return "\n[DOOM_LOOP_DETECTED: repeated UI actions produced screen_changed=false. "
                        + "Stop repeating ineffective taps; take a fresh screenshot/observation or change target coordinates.]";
            }
        } catch (Throwable ignored) { }
        return "";
    }

    public synchronized void reset() {
        lastSignature = "";
        consecutiveCount = 0;
        historyJson = "[]";
    }

    public synchronized int currentStreak() {
        return consecutiveCount;
    }

    public static String signature(String toolName, JSONObject args) {
        return NativeCore.callString(
                "runtime.router", "doomLoopSignature",
                toolName, args == null ? null : args.toString());
    }
}

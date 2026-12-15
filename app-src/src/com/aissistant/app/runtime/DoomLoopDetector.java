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

    public DoomLoopDetector() {
        this(DEFAULT_THRESHOLD);
    }

    public DoomLoopDetector(int threshold) {
        this.threshold = Math.max(2, threshold);
    }

    public synchronized CheckResult record(String toolName, JSONObject args) {
        String raw = NativeCore.callString(
                "runtime.router", "doomLoopRecord",
                threshold, lastSignature, consecutiveCount, toolName,
                args == null ? null : args.toString());
        try {
            JSONObject o = new JSONObject(raw);
            lastSignature = o.optString("signature", "");
            consecutiveCount = o.optInt("streak", 0);
            return new CheckResult(
                    o.optBoolean("tripped", false),
                    consecutiveCount,
                    lastSignature,
                    o.optString("guidance", ""));
        } catch (Throwable e) {
            return new CheckResult(false, 0, "", "");
        }
    }

    public synchronized void reset() {
        lastSignature = "";
        consecutiveCount = 0;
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

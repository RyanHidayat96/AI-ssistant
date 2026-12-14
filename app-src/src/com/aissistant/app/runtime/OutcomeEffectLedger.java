package com.aissistant.app.runtime;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI handle facade over Rust {@code runtime-orchestrator-rs} OutcomeEffectLedger.
 */
public final class OutcomeEffectLedger {
    public static final class Outcome {
        private static final Outcome NONE = new Outcome(false, "");
        private final boolean verified;
        private final String summary;

        private Outcome(boolean verified, String summary) {
            this.verified = verified;
            this.summary = summary;
        }

        public boolean verified() { return verified; }
        public String summary() { return summary; }
    }

    private final long nativeHandle;

    public OutcomeEffectLedger(String goal) {
        this.nativeHandle = AissistantCoreNative.callLong(
                "runtime-orchestrator-rs", "outcomeLedgerNew", goal);
    }

    public void setGoal(String goal) {
        AissistantCoreNative.invoke(
                "runtime-orchestrator-rs", "outcomeLedgerSetGoal", void.class, nativeHandle, goal);
    }

    public String blockDuplicate(String toolName, JSONObject args) {
        return AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "outcomeLedgerBlockDuplicate",
                nativeHandle, toolName, args == null ? null : args.toString());
    }

    public Outcome record(String toolName, JSONObject args, String result) {
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "outcomeLedgerRecord",
                nativeHandle, toolName, args == null ? null : args.toString(), result);
        try {
            JSONObject o = new JSONObject(raw);
            if (!o.optBoolean("verified", false)) return Outcome.NONE;
            return new Outcome(true, o.optString("summary", ""));
        } catch (Throwable ignored) {
            return Outcome.NONE;
        }
    }
}

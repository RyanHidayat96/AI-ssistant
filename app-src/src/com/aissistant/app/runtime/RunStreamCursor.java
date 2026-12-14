package com.aissistant.app.runtime;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code runtime-orchestrator-rs} stream sequence cursor.
 */
public final class RunStreamCursor {
    public enum Disposition { ACCEPTED, DUPLICATE, GAP, STALE_EPOCH }

    private long epoch;
    private long acknowledgedSequence;

    public RunStreamCursor() {
        this(0L, 0L);
    }

    public RunStreamCursor(long epoch, long acknowledgedSequence) {
        this.epoch = Math.max(0L, epoch);
        this.acknowledgedSequence = Math.max(0L, acknowledgedSequence);
    }

    public Disposition observe(long incomingEpoch, long incomingSequence) {
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "cursorObserve",
                epoch, acknowledgedSequence, incomingEpoch, incomingSequence);
        try {
            JSONObject o = new JSONObject(raw);
            this.epoch = o.optLong("epoch", epoch);
            this.acknowledgedSequence = o.optLong("acknowledgedSequence", acknowledgedSequence);
            return Disposition.valueOf(o.optString("disposition", "STALE_EPOCH"));
        } catch (Throwable ignored) {
            return Disposition.STALE_EPOCH;
        }
    }

    public void commitLocal(long localEpoch, long localSequence) {
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "cursorCommitLocal",
                epoch, acknowledgedSequence, localEpoch, localSequence);
        try {
            JSONObject o = new JSONObject(raw);
            this.epoch = o.optLong("epoch", epoch);
            this.acknowledgedSequence = o.optLong("acknowledgedSequence", acknowledgedSequence);
        } catch (Throwable ignored) { }
    }

    public long epoch() { return epoch; }
    public long acknowledgedSequence() { return acknowledgedSequence; }
    public long expectedSequence() { return acknowledgedSequence + 1L; }
}

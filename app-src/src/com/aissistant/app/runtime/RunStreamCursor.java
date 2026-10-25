package com.aissistant.app.runtime;

/**
 * Tracks one durable run stream. It accepts exactly the next event, identifies safe duplicate
 * replays, and reports a gap instead of silently skipping unseen state.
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
        long safeEpoch = Math.max(0L, incomingEpoch);
        long safeSequence = Math.max(0L, incomingSequence);
        if (safeEpoch < epoch) return Disposition.STALE_EPOCH;
        if (safeEpoch > epoch) {
            if (safeSequence != 1L) return Disposition.GAP;
            epoch = safeEpoch;
            acknowledgedSequence = 1L;
            return Disposition.ACCEPTED;
        }
        if (safeSequence <= acknowledgedSequence) return Disposition.DUPLICATE;
        if (safeSequence != acknowledgedSequence + 1L) return Disposition.GAP;
        acknowledgedSequence = safeSequence;
        return Disposition.ACCEPTED;
    }

    /** Records a locally committed event without treating its generated sequence as a gap. */
    public void commitLocal(long localEpoch, long localSequence) {
        long safeEpoch = Math.max(0L, localEpoch);
        long safeSequence = Math.max(0L, localSequence);
        if (safeEpoch > epoch) {
            epoch = safeEpoch;
            acknowledgedSequence = safeSequence;
        } else if (safeEpoch == epoch) {
            acknowledgedSequence = Math.max(acknowledgedSequence, safeSequence);
        }
    }

    public long epoch() { return epoch; }
    public long acknowledgedSequence() { return acknowledgedSequence; }
    public long expectedSequence() { return acknowledgedSequence + 1L; }
}

package com.aissistant.app.runtime;

import org.json.JSONArray;

/** Tracks one run's transient transcript span until it can be collapsed into a completion card. */
public final class RunActivityTracker {
    private int start = -1;
    private boolean closed;

    public synchronized void begin(int bubbleCount) {
        start = Math.max(0, bubbleCount);
        closed = false;
    }

    public synchronized void reset() {
        start = -1;
        closed = false;
    }

    /** Current transient range start, or -1 when there is no active task activity. */
    public synchronized int start() {
        return closed ? -1 : start;
    }

    /** Returns details only when a completed span merits a collapse card. */
    public synchronized CompletedActivity finish(JSONArray bubbles) {
        if (closed) return null;
        closed = true;
        int from = start;
        start = -1;
        if (from < 0 || bubbles == null) return null;
        int to = bubbles.length();
        RunActivitySummary.Counts counts = RunActivitySummary.count(bubbles, from, to);
        return RunActivitySummary.shouldCollapse(counts) ? new CompletedActivity(from, to, counts) : null;
    }

    public static final class CompletedActivity {
        public final int from;
        public final int to;
        public final RunActivitySummary.Counts counts;

        private CompletedActivity(int from, int to, RunActivitySummary.Counts counts) {
            this.from = from;
            this.to = to;
            this.counts = counts;
        }
    }
}

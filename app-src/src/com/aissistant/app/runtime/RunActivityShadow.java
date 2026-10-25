package com.aissistant.app.runtime;

import org.json.JSONArray;

/** Read-only parity check between raw transcript activity and its card projection. */
public final class RunActivityShadow {
    private RunActivityShadow() { }

    public static Result compare(JSONArray bubbles, int fromInclusive, int toExclusive,
                                 RunActivitySummary.Counts projected) {
        RunActivitySummary.Counts source = RunActivitySummary.count(bubbles, fromInclusive, toExclusive);
        boolean matches = projected != null && source.updates == projected.updates
                && source.commands == projected.commands && source.toolBubbles == projected.toolBubbles;
        if (!matches) RuntimeDiagnostics.count("activity.shadow_mismatch");
        else RuntimeDiagnostics.count("activity.shadow_match");
        return new Result(matches, source, projected == null ? new RunActivitySummary.Counts() : projected);
    }

    public static final class Result {
        public final boolean matches;
        public final RunActivitySummary.Counts source;
        public final RunActivitySummary.Counts projected;

        private Result(boolean matches, RunActivitySummary.Counts source,
                       RunActivitySummary.Counts projected) {
            this.matches = matches;
            this.source = source;
            this.projected = projected;
        }
    }
}

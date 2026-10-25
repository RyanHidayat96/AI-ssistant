package com.aissistant.app.runtime;

import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure, deterministic projection from durable run events to lightweight UI/export state.
 * Renderers may add presentation, but must not infer lifecycle truth outside this projection.
 */
public final class RunEventProjector {
    private RunEventProjector() { }

    public static Projection project(RunRecord record) {
        if (record == null) return Projection.empty();
        List<RunEvent> visible = new ArrayList<>();
        RunEvent latest = null;
        RunEvent terminal = null;
        long highestSequence = 0L;
        long highestEpoch = 0L;
        for (RunEvent event : record.events()) {
            highestEpoch = Math.max(highestEpoch, event.epoch());
            highestSequence = Math.max(highestSequence, event.sequence());
            if (RunEvent.VISIBILITY_VISIBLE.equals(event.visibility())) {
                visible.add(event);
                latest = event;
            }
            if (event.isTerminal()) terminal = event;
        }
        String state = stateFor(record.run().outcome(), terminal);
        return new Projection(state, terminal != null, highestEpoch, highestSequence, latest, terminal, visible);
    }

    private static String stateFor(String outcome, RunEvent terminal) {
        if (terminal != null) {
            if (RunEvent.TYPE_RUN_COMPLETED.equals(terminal.eventType())) return TaskRun.OUTCOME_COMPLETED;
            if (RunEvent.TYPE_RUN_STOPPED.equals(terminal.eventType())) return TaskRun.OUTCOME_STOPPED;
            return TaskRun.OUTCOME_FAILED;
        }
        return outcome == null || outcome.isEmpty() ? TaskRun.OUTCOME_RUNNING : outcome;
    }

    public static final class Projection {
        private final String state;
        private final boolean terminal;
        private final long epoch;
        private final long sequence;
        private final RunEvent latestVisible;
        private final RunEvent terminalEvent;
        private final List<RunEvent> visibleEvents;

        private Projection(String state, boolean terminal, long epoch, long sequence,
                           RunEvent latestVisible, RunEvent terminalEvent,
                           List<RunEvent> visibleEvents) {
            this.state = state;
            this.terminal = terminal;
            this.epoch = epoch;
            this.sequence = sequence;
            this.latestVisible = latestVisible;
            this.terminalEvent = terminalEvent;
            this.visibleEvents = Collections.unmodifiableList(new ArrayList<>(visibleEvents));
        }

        private static Projection empty() {
            return new Projection(TaskRun.OUTCOME_RUNNING, false, 0L, 0L,
                    null, null, Collections.<RunEvent>emptyList());
        }

        public String state() { return state; }
        public boolean terminal() { return terminal; }
        public long epoch() { return epoch; }
        public long sequence() { return sequence; }
        public RunEvent latestVisible() { return latestVisible; }
        public RunEvent terminalEvent() { return terminalEvent; }
        public List<RunEvent> visibleEvents() { return visibleEvents; }
    }
}

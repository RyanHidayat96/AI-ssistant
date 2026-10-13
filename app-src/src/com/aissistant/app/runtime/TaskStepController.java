package com.aissistant.app.runtime;

import java.util.Locale;

/**
 * Small, deterministic state machine around one agent run.
 *
 * <p>The model chooses the work. This class only preserves lifecycle facts which must
 * survive a tool result: what phase ran, whether a state-changing step now needs an
 * outcome check, and whether an interrupted effectful step must be observed before it
 * is replayed. It deliberately does not infer product-specific success.</p>
 */
public final class TaskStepController {
    public enum Phase { START, BASELINE, INSPECT, PREPARE, ACT, VERIFY }

    /** Bounded instruction appended to the tool result that the next model call receives. */
    public static final class Outcome {
        private final String note;
        private final boolean changedPhase;

        Outcome(String note, boolean changedPhase) {
            this.note = note;
            this.changedPhase = changedPhase;
        }

        public String note() { return note; }
        public boolean changedPhase() { return changedPhase; }
    }

    private int modelTurn;
    private int toolStep;
    private Phase phase = Phase.START;
    private boolean observed;
    private boolean acted;
    private boolean verified;
    private boolean outcomeCheckRequired;
    private boolean effectStateUncertain;

    public void beginTurn(int turn) {
        modelTurn = Math.max(1, turn);
    }

    /**
     * State stored before an effectful call. If Android kills the process in that small
     * window, the next run knows to observe current state before replaying the action.
     */
    public String pendingEffectState(String toolName, String action) {
        Phase next = phaseFor(toolName, action);
        return "RUNTIME TASK STATE\n"
                + "model_turn=" + modelTurn + "\n"
                + "tool_step=" + (toolStep + 1) + "\n"
                + "phase=" + next.name() + "\n"
                + "pending_effect_tool=" + safeToolName(toolName) + "\n"
                + "resume_rule=The prior effectful step may have changed state. Observe the target before replaying it.\n";
    }

    /** Record one completed or failed tool step and give the model its next-step discipline. */
    public Outcome record(String toolName, String action, String result) {
        Phase next = phaseFor(toolName, action);
        boolean ran = executed(result);
        boolean failed = TaskRunPolicy.failed(result);
        boolean effectful = mayHaveSideEffect(toolName, action);
        // A redirect is not a tool step. Keeping it out of the lifecycle prevents a blocked
        // command from inventing a phase change, target uncertainty, or resume work.
        if (ran) toolStep++;
        boolean changed = ran && next != phase;

        // A tool error may occur after a side effect reached the target. Preserve the
        // conservative recovery marker until a fresh observation reconciles that state.
        if (effectful && failed) effectStateUncertain = true;

        if (ran && (next == Phase.BASELINE || next == Phase.INSPECT)) observed = true;
        if (ran && (next == Phase.BASELINE || next == Phase.INSPECT) && effectStateUncertain) {
            // A fresh target observation reconciles an ambiguous prior effect. It does not
            // claim the requested outcome; a later VERIFY step still must do that.
            effectStateUncertain = false;
        }
        if (ran && next == Phase.ACT) {
            acted = true;
            outcomeCheckRequired = !failed;
        }
        if (ran && next == Phase.VERIFY && !failed) {
            verified = true;
            outcomeCheckRequired = false;
            effectStateUncertain = false;
        }
        if (ran) phase = next;

        return new Outcome(noteFor(next, ran, failed, effectful, changed), changed);
    }

    /** Compact recovery state for a resumed process. No commands, output, secrets, or target data. */
    public String stateSummary() {
        return "RUNTIME TASK STATE: model turn " + modelTurn + "; tool step " + toolStep
                + "; phase " + phase.name() + "; observed=" + observed + "; acted=" + acted
                + "; verified=" + verified + "; outcome_check_required=" + outcomeCheckRequired
                + "; effect_state_uncertain=" + effectStateUncertain + ".";
    }

    public boolean outcomeCheckRequired() { return outcomeCheckRequired; }
    public boolean effectStateUncertain() { return effectStateUncertain; }
    public boolean recoveryMarkerRequired() { return outcomeCheckRequired || effectStateUncertain; }
    public Phase phase() { return phase; }

    /** Hermes-style conservative default: an unknown tool can have side effects. */
    public static boolean mayHaveSideEffect(String toolName, String action) {
        String name = safeToolName(toolName);
        if ("run_shell".equals(name)) {
            String phase = TaskRunPolicy.shellPhase(action);
            return !("observe".equals(phase) || "inspect".equals(phase)
                    || "verify".equals(phase) || "toolchain".equals(phase));
        }
        return !("observe_app".equals(name) || "list_skills".equals(name)
                || "read_skill".equals(name) || "read_reference".equals(name)
                || "read_evidence".equals(name) || "list_evidence".equals(name) || "read_learnings".equals(name)
                || "save_checkpoint".equals(name) || "save_learning".equals(name));
    }

    private String noteFor(Phase next, boolean ran, boolean failed, boolean effectful, boolean changed) {
        StringBuilder note = new StringBuilder("[RUNTIME STEP: turn ")
                .append(modelTurn).append(", tool step ").append(toolStep)
                .append(", phase ").append(next.name()).append(". ");
        if (!ran) {
            note.append("Tool did not run. Correct its input or choose a different smallest step; do not claim progress.");
        } else if (failed) {
            if (effectful) {
                note.append("Tool did not establish success and target state may be unknown. Observe current state before replaying the same effectful action.");
            } else {
                note.append("Tool did not establish requested fact. Use this failure to choose one bounded alternative, not an unchanged retry.");
            }
        } else if (next == Phase.ACT) {
            note.append("This may have changed target state. Verify requested outcome before another state-changing action or a completion claim.");
        } else if (next == Phase.VERIFY) {
            note.append("Use this outcome to conclude only what it proves, or choose one evidence-backed next action.");
        } else if (next == Phase.BASELINE || next == Phase.INSPECT) {
            note.append("Use this evidence for the next decision. If it resolves current uncertainty, prepare, act, or verify; do not repeat equivalent inspection.");
        } else if (next == Phase.PREPARE) {
            note.append("Prepared capability or reference is available. Use it for the smallest decision-changing action; do not repeat setup without new evidence.");
        } else {
            note.append("Use result to select the smallest next step.");
        }
        if (changed) note.append(" Phase changed.");
        return note.append("]").toString();
    }

    private static Phase phaseFor(String toolName, String action) {
        String name = safeToolName(toolName);
        String raw = "run_shell".equals(name) ? TaskRunPolicy.shellPhase(action) : TaskRunPolicy.toolPhase(name);
        if ("observe".equals(raw)) return Phase.BASELINE;
        if ("inspect".equals(raw)) return Phase.INSPECT;
        if ("reference".equals(raw) || "guidance".equals(raw) || "toolchain".equals(raw)) return Phase.PREPARE;
        if ("operate".equals(raw) || "transform".equals(raw) || "change".equals(raw)) return Phase.ACT;
        if ("verify".equals(raw)) return Phase.VERIFY;
        return Phase.PREPARE;
    }

    private static boolean executed(String result) {
        String low = result == null ? "" : result.trim().toLowerCase(Locale.US);
        return !TaskRunPolicy.wasNotExecuted(result) && !low.startsWith("[runtime durability stop")
                && !low.startsWith("[tool error");
    }

    private static String safeToolName(String toolName) {
        String name = toolName == null ? "tool" : toolName.trim();
        return name.isEmpty() ? "tool" : name;
    }
}

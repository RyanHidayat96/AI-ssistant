package com.aissistant.app.runtime;

import com.aissistant.app.data.run.ToolInvocation;
import rustanything.AissistantCoreNative;
import com.aissistant.app.rea.ReaToolRegistry;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Small, deterministic state machine around one agent run.
 *
 * <p>Enforces explicit serial model/tool execution loops, tool-batch budgets,
 * iteration and wall-time limits, output truncation bounds, and structured tool call validation.</p>
 */
public final class TaskStepController {
    public enum Phase { START, BASELINE, INSPECT, PREPARE, ACT, VERIFY }

    public enum LoopTransition {
        CONTINUE,
        WAIT,
        BLOCK,
        CANCEL,
        FINISH
    }

    public static final int DEFAULT_MAX_ITERATIONS = 40;
    public static final int DEFAULT_MAX_TOOL_BATCH = 8;
    public static final long DEFAULT_MAX_WALL_TIME_MS = 15 * 60 * 1000L; // 15 mins
    public static final int DEFAULT_MAX_OUTPUT_CHARS = 32_000;
    public static final int DEFAULT_CONTEXT_CHAR_BUDGET = 95_000;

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

    public static final class ToolValidation {
        public final boolean valid;
        public final String name;
        public final JSONObject arguments;
        public final String error;

        public ToolValidation(boolean valid, String name, JSONObject arguments, String error) {
            this.valid = valid;
            this.name = name == null ? "" : name;
            this.arguments = arguments != null ? arguments : new JSONObject();
            this.error = error == null ? "" : error;
        }

        public static ToolValidation success(String name, JSONObject args) {
            return new ToolValidation(true, name, args, "");
        }

        public static ToolValidation failure(String error) {
            return new ToolValidation(false, "", new JSONObject(), error);
        }
    }

    private final int maxIterations;
    private final int maxToolBatch;
    private final long maxWallTimeMs;
    private final int maxOutputChars;
    private final int contextCharBudget;

    private int modelTurn;
    private int toolStep;
    private Phase phase = Phase.START;
    private boolean observed;
    private boolean acted;
    private boolean verified;
    private boolean outcomeCheckRequired;
    private boolean effectStateUncertain;
    private int historicalEvidenceReads;
    /** Same runtime redirect repeated means model must make a real branch change, not rephrase a probe. */
    private String lastRuntimeRedirect = "";
    private int repeatedRuntimeRedirects;
    private boolean replanRequired;
    private long startedAtMs = -1L;
    private long phaseStartedAtMs = -1L;

    public TaskStepController() {
        this(DEFAULT_MAX_ITERATIONS, DEFAULT_MAX_TOOL_BATCH, DEFAULT_MAX_WALL_TIME_MS,
                DEFAULT_MAX_OUTPUT_CHARS, DEFAULT_CONTEXT_CHAR_BUDGET);
    }

    public TaskStepController(int maxIterations, int maxToolBatch, long maxWallTimeMs,
                              int maxOutputChars, int contextCharBudget) {
        this.maxIterations = Math.max(1, maxIterations);
        this.maxToolBatch = Math.max(1, maxToolBatch);
        this.maxWallTimeMs = Math.max(10_000L, maxWallTimeMs);
        this.maxOutputChars = Math.max(1024, maxOutputChars);
        this.contextCharBudget = Math.max(10_000, contextCharBudget);
    }

    public void beginTurn(int turn) {
        modelTurn = Math.max(1, turn);
        if (startedAtMs <= 0) startedAtMs = System.currentTimeMillis();
        if (phaseStartedAtMs <= 0) phaseStartedAtMs = startedAtMs;
    }

    public int modelTurn() { return modelTurn; }
    public int toolStep() { return toolStep; }
    public int maxIterations() { return maxIterations; }
    public int maxToolBatch() { return maxToolBatch; }
    public int maxOutputChars() { return maxOutputChars; }

    /** Compact durable snapshot; this is execution state, never model reasoning or tool output. */
    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("model_turn", modelTurn);
            json.put("tool_step", toolStep);
            json.put("phase", phase.name());
            json.put("observed", observed);
            json.put("acted", acted);
            json.put("verified", verified);
            json.put("outcome_check_required", outcomeCheckRequired);
            json.put("effect_state_uncertain", effectStateUncertain);
            json.put("historical_evidence_reads", historicalEvidenceReads);
            json.put("last_runtime_redirect", lastRuntimeRedirect);
            json.put("repeated_runtime_redirects", repeatedRuntimeRedirects);
            json.put("replan_required", replanRequired);
            json.put("started_at_ms", startedAtMs);
        } catch (JSONException ignored) { }
        return json;
    }

    /** Restores only bounded state produced by {@link #toJson()}; malformed fields use safe defaults. */
    public static TaskStepController fromJson(JSONObject json) {
        TaskStepController restored = new TaskStepController();
        if (json == null) return restored;
        restored.modelTurn = Math.max(0, Math.min(restored.maxIterations, json.optInt("model_turn", 0)));
        restored.toolStep = Math.max(0, json.optInt("tool_step", 0));
        try { restored.phase = Phase.valueOf(json.optString("phase", Phase.START.name())); }
        catch (IllegalArgumentException ignored) { restored.phase = Phase.START; }
        restored.observed = json.optBoolean("observed", false);
        restored.acted = json.optBoolean("acted", false);
        restored.verified = json.optBoolean("verified", false);
        restored.outcomeCheckRequired = json.optBoolean("outcome_check_required", false);
        restored.effectStateUncertain = json.optBoolean("effect_state_uncertain", false);
        restored.historicalEvidenceReads = Math.max(0, json.optInt("historical_evidence_reads", 0));
        restored.lastRuntimeRedirect = json.optString("last_runtime_redirect", "");
        restored.repeatedRuntimeRedirects = Math.max(0, json.optInt("repeated_runtime_redirects", 0));
        restored.replanRequired = json.optBoolean("replan_required", false);
        restored.startedAtMs = Math.max(-1L, json.optLong("started_at_ms", -1L));
        return restored;
    }

    /**
     * Validates a model-emitted tool call JSON envelope.
     */
    public static ToolValidation validateToolCall(JSONObject call) {
        if (call == null) return ToolValidation.failure("Null tool call");
        JSONObject fn = call.optJSONObject("function");
        if (fn == null) return ToolValidation.failure("Missing 'function' object in tool call");
        String name = fn.optString("name", "").trim();
        if (name.isEmpty()) return ToolValidation.failure("Missing function name in tool call");

        JSONObject argsObj;
        Object rawArgs = fn.opt("arguments");
        if (rawArgs instanceof JSONObject) {
            argsObj = (JSONObject) rawArgs;
        } else if (rawArgs instanceof String) {
            String str = ((String) rawArgs).trim();
            if (str.isEmpty()) {
                argsObj = new JSONObject();
            } else {
                try {
                    argsObj = new JSONObject(str);
                } catch (JSONException e) {
                    return ToolValidation.failure("Malformed JSON arguments: " + e.getMessage());
                }
            }
        } else {
            argsObj = new JSONObject();
        }

        return ToolValidation.success(name, argsObj);
    }

    /**
     * Bounds tool output size to prevent context bloat.
     */
    public String boundToolOutput(String output) {
        if (output == null) return "";
        if (output.length() <= maxOutputChars) return output;

        int half = maxOutputChars / 2 - 100;
        String head = output.substring(0, half);
        String tail = output.substring(output.length() - half);
        return head + "\n\n[... output truncated: " + output.length() + " chars exceeds limit of "
                + maxOutputChars + " chars ...]\n\n" + tail;
    }

    /**
     * Evaluates budget transitions for the loop.
     */
    public LoopTransition checkBudgetTransition(long nowMs, int currentContextChars, boolean userStopped) {
        if (userStopped) return LoopTransition.CANCEL;
        if (startedAtMs > 0 && (nowMs - startedAtMs) >= maxWallTimeMs) {
            return LoopTransition.FINISH; // Triggers final report turn
        }
        if (modelTurn >= maxIterations) {
            return LoopTransition.FINISH; // Iteration budget reached
        }
        return LoopTransition.CONTINUE;
    }

    public boolean isContextCompactionNeeded(int currentContextChars) {
        return currentContextChars >= contextCharBudget;
    }

    /**
     * Filters tool calls to the configured batch limit.
     */
    public List<JSONObject> planToolBatch(JSONArray toolCalls) {
        List<JSONObject> batch = new ArrayList<>();
        if (toolCalls == null) return batch;
        int count = Math.min(toolCalls.length(), maxToolBatch);
        for (int i = 0; i < count; i++) {
            JSONObject c = toolCalls.optJSONObject(i);
            if (c != null) batch.add(c);
        }
        return batch;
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
        Phase detected = phaseFor(toolName, action);
        boolean ran = executed(result);
        boolean failed = TaskRunPolicy.failed(result);
        boolean effectful = mayHaveSideEffect(toolName, action);
        Phase next = lifecyclePhase(detected, ran);

        if (ran) toolStep++;
        boolean changed = ran && next != phase;

        observeRuntimeRedirect(result, ran, detected);

        if (effectful && failed) effectStateUncertain = true;

        if (ran && (next == Phase.BASELINE || next == Phase.INSPECT)) observed = true;
        if (ran && (next == Phase.BASELINE || next == Phase.INSPECT) && effectStateUncertain) {
            effectStateUncertain = false;
        }
        if (ran && next == Phase.ACT) {
            acted = true;
            outcomeCheckRequired = !failed;
        }
        if (ran && "scroll_app".equals(safeToolName(toolName)) && !failed && executedCompletedTimedScroll(result)) {
            verified = true;
            outcomeCheckRequired = false;
            effectStateUncertain = false;
            next = Phase.VERIFY;
        }
        if (ran && next == Phase.VERIFY && !failed) {
            verified = true;
            outcomeCheckRequired = false;
            effectStateUncertain = false;
        }
        if (ran) {
            if (changed && phaseStartedAtMs > 0L) {
                RuntimeDiagnostics.duration("task.phase." + phase.name().toLowerCase(Locale.ROOT),
                        System.currentTimeMillis() - phaseStartedAtMs);
                phaseStartedAtMs = System.currentTimeMillis();
            }
            phase = next;
        }

        return new Outcome(noteFor(next, detected, ran, failed, effectful, changed), changed);
    }

    public String stateSummary() {
        return "RUNTIME TASK STATE: model turn " + modelTurn + "; tool step " + toolStep
                + "; phase " + phase.name() + "; observed=" + observed + "; acted=" + acted
                + "; verified=" + verified + "; outcome_check_required=" + outcomeCheckRequired
                + "; effect_state_uncertain=" + effectStateUncertain + ".";
    }

    public boolean outcomeCheckRequired() { return outcomeCheckRequired; }
    public boolean effectStateUncertain() { return effectStateUncertain; }
    public boolean recoveryMarkerRequired() { return outcomeCheckRequired || effectStateUncertain; }
    public boolean acted() { return acted; }
    public boolean verified() { return verified; }
    public boolean observed() { return observed; }
    public Phase phase() { return phase; }

    /**
     * A redirect is a branch instruction, not evidence. After three identical redirects, only a
     * real action/verification or an explicit plan checkpoint may reopen passive inspection.
     */
    public String replanRedirect(String toolName, String action) {
        if (!replanRequired) return "";
        String name = safeToolName(toolName);
        Phase requested = phaseFor(name, action);
        if ("update_plan".equals(name) || "save_checkpoint".equals(name)
                || requested == Phase.ACT || requested == Phase.VERIFY) {
            clearRuntimeRedirects();
            return "";
        }
        return "[RUNTIME NOT_EXECUTED: REPLAN_REQUIRED. The same runtime route was redirected "
                + repeatedRuntimeRedirects + " times. Passive inspection is locked until you update the plan, "
                + "perform one evidence-backed action, or run an outcome verification.]";
    }

    /** Historical output is for a decision, never an unbounded substitute for a new action. */
    public static final int MAX_HISTORICAL_EVIDENCE_READS = 40;

    public boolean consumeHistoricalEvidence(String toolName) {
        if (!"read_evidence".equals(toolName) && !"list_evidence".equals(toolName)) return true;
        return ++historicalEvidenceReads <= MAX_HISTORICAL_EVIDENCE_READS;
    }

    /** Called only by a runtime outcome matcher backed by a fresh post-effect observation. */
    public Outcome confirmOutcomeVerified() {
        observed = true;
        verified = true;
        outcomeCheckRequired = false;
        effectStateUncertain = false;
        phase = Phase.VERIFY;
        return new Outcome("[RUNTIME STEP: outcome verified from fresh target evidence. Do not repeat the effect; deliver final result.]", true);
    }

    public static boolean mayHaveSideEffect(String toolName, String action) {
        String earlyName = safeToolName(toolName);
        if ("read_file".equals(earlyName) || "glob_files".equals(earlyName)
                || "grep_files".equals(earlyName) || "delegate_explore".equals(earlyName)
                || "team_board_read".equals(earlyName) || "team_wait".equals(earlyName)) {
            return false;
        }
        if (AissistantCoreNative.canUseNative(toolName, action)) {
            return AissistantCoreNative.callBoolean(
                    "runtime-step-rs", "mayHaveSideEffect", toolName, action);
        }
        String name = safeToolName(toolName);
        if ("rea_dispatch".equals(name)) {
            return ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(
                    ReaToolRegistry.effectClassFor(action));
        }
        if ("run_shell".equals(name)) {
            String phase = TaskRunPolicy.shellPhase(action);
            return !("observe".equals(phase) || "inspect".equals(phase)
                    || "verify".equals(phase) || "toolchain".equals(phase));
        }
        return !("observe_app".equals(name) || "list_skills".equals(name)
                || "list_capabilities".equals(name)
                || "read_skill".equals(name) || "read_reference".equals(name)
                || "search_reference".equals(name) || "read_evidence".equals(name)
                || "list_evidence".equals(name) || "read_learnings".equals(name)
                || "save_checkpoint".equals(name) || "save_learning".equals(name)
                || "read_file".equals(name) || "glob_files".equals(name)
                || "grep_files".equals(name) || "delegate_explore".equals(name)
                || "team_board_read".equals(name) || "team_wait".equals(name));
    }

    private String noteFor(Phase next, Phase detected, boolean ran, boolean failed, boolean effectful, boolean changed) {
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
        } else if (detected == Phase.ACT) {
            note.append("This may have changed target state. Verify requested outcome before another state-changing action or a completion claim.");
        } else if (detected == Phase.VERIFY) {
            note.append("Use this outcome to conclude only what it proves, or choose one evidence-backed next action.");
        } else if (detected == Phase.BASELINE || detected == Phase.INSPECT) {
            if (toolStep >= 8 && !acted) {
                note.append("Multiple inspection steps completed. Do not repeat passive reads or formatting variants. Move to ACTION: apply the targeted patch, hook, or state change now.");
            } else {
                note.append("Use this evidence for the next decision. If it resolves current uncertainty, prepare, act, or verify; do not repeat equivalent inspection.");
            }
        } else if (detected == Phase.PREPARE) {
            note.append("Prepared capability or reference is available. Use it for the smallest decision-changing action; do not repeat setup without new evidence.");
        } else {
            note.append("Use result to select the smallest next step.");
        }
        if (replanRequired) {
            note.append(" Same runtime redirect repeated; update plan or change lifecycle phase before another passive probe.");
        }
        if (changed) note.append(" Phase changed.");
        return note.append("]").toString();
    }

    private static Phase phaseFor(String toolName, String action) {
        String name = safeToolName(toolName);
        if ("read_file".equals(name) || "glob_files".equals(name)
                || "grep_files".equals(name) || "delegate_explore".equals(name)
                || "team_board_read".equals(name) || "team_wait".equals(name)) {
            return Phase.INSPECT;
        }
        if ("team_task_create".equals(name) || "team_task_update".equals(name)
                || "team_message".equals(name) || "spawn_teammate".equals(name)
                || "team_interrupt".equals(name)) {
            return Phase.PREPARE;
        }
        if ("edit_file".equals(name) || "write_file".equals(name) || "revert_file".equals(name)) {
            return Phase.ACT;
        }
        String raw = "run_shell".equals(name) ? TaskRunPolicy.shellPhase(action) : TaskRunPolicy.toolPhase(name);
        if ("observe".equals(raw)) return Phase.BASELINE;
        if ("inspect".equals(raw)) return Phase.INSPECT;
        if ("reference".equals(raw) || "guidance".equals(raw) || "toolchain".equals(raw)) return Phase.PREPARE;
        if ("operate".equals(raw) || "transform".equals(raw) || "change".equals(raw)) return Phase.ACT;
        if ("verify".equals(raw)) return Phase.VERIFY;
        return Phase.PREPARE;
    }

    /** Keep durable lifecycle at its furthest meaningful phase; a later read must not erase ACT. */
    private Phase lifecyclePhase(Phase detected, boolean ran) {
        if (!ran) return phase;
        if (verified || phase == Phase.VERIFY) return Phase.VERIFY;
        if (phase == Phase.ACT && (detected == Phase.BASELINE || detected == Phase.INSPECT
                || detected == Phase.PREPARE)) return Phase.ACT;
        return detected;
    }

    private void observeRuntimeRedirect(String result, boolean ran, Phase detected) {
        if (ran) {
            if (detected == Phase.ACT || detected == Phase.VERIFY) clearRuntimeRedirects();
            return;
        }
        String key = runtimeRedirectKey(result);
        if (key.isEmpty()) return;
        if (key.equals(lastRuntimeRedirect)) repeatedRuntimeRedirects++;
        else {
            lastRuntimeRedirect = key;
            repeatedRuntimeRedirects = 1;
        }
        if (repeatedRuntimeRedirects >= 3) replanRequired = true;
    }

    private static String runtimeRedirectKey(String result) {
        if (result == null) return "";
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?i)^\\[runtime\\s+not[_ ]executed:\\s*([a-z0-9_]+)").matcher(result.trim());
        return matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : "";
    }

    private void clearRuntimeRedirects() {
        lastRuntimeRedirect = "";
        repeatedRuntimeRedirects = 0;
        replanRequired = false;
    }

    private static boolean executedCompletedTimedScroll(String result) {
        if (result == null || result.isEmpty()) return false;
        return result.contains("\"timed_duration\":true")
                && !result.contains("\"blocked_by_protection\":true");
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

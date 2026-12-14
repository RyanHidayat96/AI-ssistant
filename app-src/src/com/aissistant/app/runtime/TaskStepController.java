package com.aissistant.app.runtime;

import com.aissistant.core.NativeCore;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Deterministic state machine around one agent run backed by {@code runtime.step}.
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
    public static final long DEFAULT_MAX_WALL_TIME_MS = 15 * 60 * 1000L;
    public static final int DEFAULT_MAX_OUTPUT_CHARS = 32_000;
    public static final int DEFAULT_CONTEXT_CHAR_BUDGET = 95_000;
    public static final int MAX_HISTORICAL_EVIDENCE_READS = 40;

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

    private final long handle;

    public TaskStepController() {
        this(DEFAULT_MAX_ITERATIONS, DEFAULT_MAX_TOOL_BATCH, DEFAULT_MAX_WALL_TIME_MS,
                DEFAULT_MAX_OUTPUT_CHARS, DEFAULT_CONTEXT_CHAR_BUDGET);
    }

    public TaskStepController(int maxIterations, int maxToolBatch, long maxWallTimeMs,
                              int maxOutputChars, int contextCharBudget) {
        this.handle = NativeCore.callLong(
                "runtime.step", "stepNew",
                maxIterations, maxToolBatch, maxWallTimeMs, maxOutputChars, contextCharBudget);
    }

    private TaskStepController(long handle) {
        this.handle = handle;
    }

    private JSONObject snapshot() {
        try {
            return new JSONObject(NativeCore.callString("runtime.step", "stepSnapshot", handle));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void beginTurn(int turn) {
        NativeCore.invoke(
                "runtime.step", "stepBeginTurn", void.class,
                handle, turn, System.currentTimeMillis());
    }

    public int modelTurn() { return snapshot().optInt("modelTurn", 0); }
    public int toolStep() { return snapshot().optInt("toolStep", 0); }
    public int maxIterations() { return snapshot().optInt("maxIterations", DEFAULT_MAX_ITERATIONS); }
    public int maxToolBatch() { return snapshot().optInt("maxToolBatch", DEFAULT_MAX_TOOL_BATCH); }
    public int maxOutputChars() { return snapshot().optInt("maxOutputChars", DEFAULT_MAX_OUTPUT_CHARS); }

    public JSONObject toJson() {
        try {
            return new JSONObject(NativeCore.callString("runtime.step", "stepToJson", handle));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public static TaskStepController fromJson(JSONObject json) {
        long restoredHandle = NativeCore.callLong(
                "runtime.step", "stepFromJson", json == null ? null : json.toString());
        return new TaskStepController(restoredHandle);
    }

    public static ToolValidation validateToolCall(JSONObject call) {
        String raw = NativeCore.callString(
                "runtime.step", "stepValidateToolCall", call == null ? null : call.toString());
        try {
            JSONObject obj = new JSONObject(raw);
            return new ToolValidation(
                    obj.optBoolean("valid", false),
                    obj.optString("name", ""),
                    obj.optJSONObject("arguments"),
                    obj.optString("error", ""));
        } catch (Exception e) {
            return ToolValidation.failure(e.getMessage());
        }
    }

    public String boundToolOutput(String output) {
        if (output == null) return "";
        return NativeCore.callString("runtime.step", "stepBoundToolOutput", handle, output);
    }

    public LoopTransition checkBudgetTransition(long nowMs, int currentContextChars, boolean userStopped) {
        return LoopTransition.valueOf(NativeCore.callString(
                "runtime.step", "stepCheckBudgetTransition",
                handle, nowMs, currentContextChars, userStopped));
    }

    public boolean isContextCompactionNeeded(int currentContextChars) {
        return NativeCore.callBoolean(
                "runtime.step", "stepIsContextCompactionNeeded", handle, currentContextChars);
    }

    public List<JSONObject> planToolBatch(JSONArray toolCalls) {
        List<JSONObject> batch = new ArrayList<>();
        if (toolCalls == null) return batch;
        int count = Math.min(toolCalls.length(), maxToolBatch());
        for (int i = 0; i < count; i++) {
            JSONObject c = toolCalls.optJSONObject(i);
            if (c != null) batch.add(c);
        }
        return batch;
    }

    public String pendingEffectState(String toolName, String action) {
        return NativeCore.callString(
                "runtime.step", "stepPendingEffectState", handle, toolName, action);
    }

    public Outcome record(String toolName, String action, String result) {
        String raw = NativeCore.callString(
                "runtime.step", "stepRecord",
                handle, toolName, action, result, System.currentTimeMillis());
        try {
            JSONObject obj = new JSONObject(raw);
            return new Outcome(obj.optString("note", ""), obj.optBoolean("changedPhase", false));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String stateSummary() {
        return NativeCore.callString("runtime.step", "stepStateSummary", handle);
    }

    public boolean outcomeCheckRequired() { return snapshot().optBoolean("outcomeCheckRequired", false); }
    public boolean effectStateUncertain() { return snapshot().optBoolean("effectStateUncertain", false); }
    public boolean recoveryMarkerRequired() { return snapshot().optBoolean("recoveryMarkerRequired", false); }
    public boolean acted() { return snapshot().optBoolean("acted", false); }
    public boolean verified() { return snapshot().optBoolean("verified", false); }
    public boolean observed() { return snapshot().optBoolean("observed", false); }
    public Phase phase() { return Phase.valueOf(snapshot().optString("phase", Phase.START.name())); }

    public String replanRedirect(String toolName, String action) {
        return NativeCore.callString("runtime.step", "stepReplanRedirect", handle, toolName, action);
    }

    public boolean consumeHistoricalEvidence(String toolName) {
        return NativeCore.callBoolean(
                "runtime.step", "stepConsumeHistoricalEvidence", handle, toolName);
    }

    public Outcome confirmOutcomeVerified() {
        String raw = NativeCore.callString("runtime.step", "stepConfirmOutcomeVerified", handle);
        try {
            JSONObject obj = new JSONObject(raw);
            return new Outcome(obj.optString("note", ""), obj.optBoolean("changedPhase", true));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean mayHaveSideEffect(String toolName, String action) {
        return NativeCore.callBoolean(
                "runtime.step", "mayHaveSideEffect",
                toolName == null ? "" : toolName,
                action == null ? "" : action);
    }
}

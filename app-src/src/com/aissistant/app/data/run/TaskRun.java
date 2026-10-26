package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

/**
 * Immutable metadata representing a single task run lifecycle.
 */
public final class TaskRun {

    public static final String MODE_INFO = "INFORMATION";
    public static final String MODE_DIAGNOSIS = "DIAGNOSIS";
    public static final String MODE_REPAIR = "REPAIR";

    public static final String OUTCOME_RUNNING = "RUNNING";
    public static final String OUTCOME_COMPLETED = "COMPLETED";
    public static final String OUTCOME_STOPPED = "STOPPED";
    /** Work ended without a verified outcome; keep it distinct from execution failure. */
    public static final String OUTCOME_PAUSED = "PAUSED";
    public static final String OUTCOME_FAILED = "FAILED";
    public static final String OUTCOME_BLOCKED = "BLOCKED";

    private final String runId;
    private final String sessionId;
    private final String parentMessage;
    private final String taskMode;
    private final long startedAtMs;
    private final long endedAtMs;
    private final String outcome;

    public TaskRun(String runId, String sessionId, String parentMessage, String taskMode,
                   long startedAtMs, long endedAtMs, String outcome) {
        this.runId = runId == null ? "" : runId;
        this.sessionId = sessionId == null ? "" : sessionId;
        this.parentMessage = UntrustedDataBoundary.redactSensitiveData(parentMessage);
        this.taskMode = taskMode == null ? MODE_INFO : taskMode;
        this.startedAtMs = startedAtMs > 0 ? startedAtMs : System.currentTimeMillis();
        this.endedAtMs = endedAtMs;
        this.outcome = outcome == null ? OUTCOME_RUNNING : outcome;
    }

    public String runId() { return runId; }
    public String sessionId() { return sessionId; }
    public String parentMessage() { return parentMessage; }
    public String taskMode() { return taskMode; }
    public long startedAtMs() { return startedAtMs; }
    public long endedAtMs() { return endedAtMs; }
    public String outcome() { return outcome; }

    public boolean isTerminal() {
        return !OUTCOME_RUNNING.equals(outcome);
    }

    public TaskRun withOutcome(String newOutcome, long endedAtMs) {
        return new TaskRun(this.runId, this.sessionId, this.parentMessage, this.taskMode,
                this.startedAtMs, endedAtMs, newOutcome);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("run_id", runId);
            json.put("session_id", sessionId);
            json.put("parent_message", parentMessage);
            json.put("task_mode", taskMode);
            json.put("started_at_ms", startedAtMs);
            json.put("ended_at_ms", endedAtMs);
            json.put("outcome", outcome);
        } catch (JSONException ignored) { }
        return json;
    }

    public static TaskRun fromJson(JSONObject json) {
        if (json == null) return new TaskRun("", "", "", MODE_INFO, System.currentTimeMillis(), 0L, OUTCOME_FAILED);
        return new TaskRun(
                json.optString("run_id", ""),
                json.optString("session_id", ""),
                json.optString("parent_message", ""),
                json.optString("task_mode", MODE_INFO),
                json.optLong("started_at_ms", System.currentTimeMillis()),
                json.optLong("ended_at_ms", 0L),
                json.optString("outcome", OUTCOME_RUNNING)
        );
    }
}

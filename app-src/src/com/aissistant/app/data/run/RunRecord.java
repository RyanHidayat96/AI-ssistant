package com.aissistant.app.data.run;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;

/**
 * Aggregate root for a complete, durable agent task run.
 */
public final class RunRecord {

    /** v3 adds event ownership scope and opaque payload references; v1/v2 remain readable. */
    public static final int CURRENT_SCHEMA_VERSION = 3;

    private final int schemaVersion;
    private TaskRun run;
    private Plan plan;
    private final List<RunEvent> events;
    private final List<ToolInvocation> toolInvocations;
    private final List<Evidence> evidenceList;
    private RecoveryState recoveryState;

    public RunRecord(int schemaVersion, TaskRun run, Plan plan,
                     List<RunEvent> events, List<ToolInvocation> toolInvocations,
                     List<Evidence> evidenceList, RecoveryState recoveryState) {
        this.schemaVersion = Math.max(CURRENT_SCHEMA_VERSION, schemaVersion);
        this.run = run != null ? run : new TaskRun("", "", "", TaskRun.MODE_INFO, System.currentTimeMillis(), 0L, TaskRun.OUTCOME_FAILED);
        this.plan = plan != null ? plan : Plan.empty();
        this.events = events != null ? new ArrayList<>(events) : new ArrayList<>();
        this.toolInvocations = toolInvocations != null ? new ArrayList<>(toolInvocations) : new ArrayList<>();
        this.evidenceList = evidenceList != null ? new ArrayList<>(evidenceList) : new ArrayList<>();
        this.recoveryState = recoveryState != null ? recoveryState : RecoveryState.empty();
    }

    public static RunRecord createNew(String runId, String sessionId, String parentMessage, String mode) {
        TaskRun run = new TaskRun(runId, sessionId, parentMessage, mode, System.currentTimeMillis(), 0L, TaskRun.OUTCOME_RUNNING);
        return new RunRecord(CURRENT_SCHEMA_VERSION, run, Plan.empty(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), RecoveryState.empty());
    }

    public int schemaVersion() { return schemaVersion; }
    public TaskRun run() { return run; }
    public Plan plan() { return plan; }
    public List<RunEvent> events() { return Collections.unmodifiableList(events); }
    public List<ToolInvocation> toolInvocations() { return Collections.unmodifiableList(toolInvocations); }
    public List<Evidence> evidenceList() { return Collections.unmodifiableList(evidenceList); }
    public RecoveryState recoveryState() { return recoveryState; }

    public synchronized void setRun(TaskRun run) {
        if (run == null) return;
        if (this.run != null && this.run.isTerminal() && !this.run.outcome().equals(run.outcome())) return;
        this.run = run;
    }

    public synchronized void setPlan(Plan plan) {
        if (plan != null) this.plan = plan;
    }

    public synchronized void setRecoveryState(RecoveryState recoveryState) {
        if (recoveryState != null) this.recoveryState = recoveryState;
    }

    /**
     * Appends one immutable event exactly once. Terminal history is monotonic: a late stream
     * update cannot add any new event after the first durable terminal event.
     */
    public synchronized boolean addEvent(RunEvent event) {
        if (event == null || hasEventId(event.eventId()) || hasTerminalEvent()) return false;
        events.add(event);
        events.sort(Comparator.comparingLong(RunEvent::epoch)
                .thenComparingLong(RunEvent::sequence)
                .thenComparingLong(RunEvent::timestampMs)
                .thenComparing(RunEvent::eventId));
        return true;
    }

    public synchronized boolean hasEventId(String eventId) {
        if (eventId == null || eventId.isEmpty()) return false;
        for (RunEvent event : events) {
            if (eventId.equals(event.eventId())) return true;
        }
        return false;
    }

    public synchronized boolean hasTerminalEvent() {
        for (RunEvent event : events) {
            if (event.isTerminal()) return true;
        }
        return false;
    }

    public synchronized long highestEpoch() {
        long highest = 0L;
        for (RunEvent event : events) highest = Math.max(highest, event.epoch());
        return highest;
    }

    public synchronized long highestSequenceForEpoch(long epoch) {
        long highest = 0L;
        for (RunEvent event : events) {
            if (event.epoch() == epoch) highest = Math.max(highest, event.sequence());
        }
        return highest;
    }

    public synchronized void addToolInvocation(ToolInvocation invocation) {
        if (invocation != null) toolInvocations.add(invocation);
    }

    /** Replaces a pre-effect attempt with its result while keeping one invocation per call id. */
    public synchronized void upsertToolInvocation(ToolInvocation invocation) {
        if (invocation == null) return;
        for (int i = 0; i < toolInvocations.size(); i++) {
            if (invocation.invocationId().equals(toolInvocations.get(i).invocationId())) {
                toolInvocations.set(i, invocation);
                return;
            }
        }
        toolInvocations.add(invocation);
    }

    public synchronized void addEvidence(Evidence evidence) {
        if (evidence != null) evidenceList.add(evidence);
    }

    /** True only for evidence durably owned by this run. */
    public synchronized boolean hasEvidence(String evidenceId) {
        if (evidenceId == null || evidenceId.trim().isEmpty()) return false;
        for (Evidence evidence : evidenceList) {
            if (evidenceId.equals(evidence.evidenceId())) return true;
        }
        return false;
    }

    /**
     * Checks if a tool with this idempotency key has already completed successfully.
     * Prevents duplicate tool execution when resuming or recovering after process restarts.
     */
    public synchronized boolean hasExecutedIdempotentTool(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isEmpty()) return false;
        for (ToolInvocation inv : toolInvocations) {
            if (idempotencyKey.equals(inv.idempotencyKey())
                    && (ToolInvocation.STATE_VERIFIED.equals(inv.verificationState())
                    || ToolInvocation.STATE_UNVERIFIED.equals(inv.verificationState()))) {
                return true;
            }
        }
        return false;
    }

    public synchronized JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("schema_version", schemaVersion);
            json.put("task_run", run.toJson());
            json.put("plan", plan.toJson());
            json.put("recovery_state", recoveryState.toJson());

            JSONArray evArr = new JSONArray();
            for (RunEvent e : events) evArr.put(e.toJson());
            json.put("events", evArr);

            JSONArray toolArr = new JSONArray();
            for (ToolInvocation t : toolInvocations) toolArr.put(t.toJson());
            json.put("tool_invocations", toolArr);

            JSONArray evdArr = new JSONArray();
            for (Evidence ev : evidenceList) evdArr.put(ev.toJson());
            json.put("evidence", evdArr);
        } catch (JSONException ignored) { }
        return json;
    }

    public static RunRecord fromJson(JSONObject json) {
        if (json == null) return createNew("", "", "", TaskRun.MODE_INFO);
        int ver = json.optInt("schema_version", CURRENT_SCHEMA_VERSION);
        TaskRun run = TaskRun.fromJson(json.optJSONObject("task_run"));
        Plan plan = Plan.fromJson(json.optJSONObject("plan"));
        RecoveryState rec = RecoveryState.fromJson(json.optJSONObject("recovery_state"));

        List<RunEvent> events = new ArrayList<>();
        JSONArray evArr = json.optJSONArray("events");
        if (evArr != null) {
            for (int i = 0; i < evArr.length(); i++) {
                JSONObject o = evArr.optJSONObject(i);
                if (o != null) events.add(RunEvent.fromJson(o));
            }
        }

        List<ToolInvocation> tools = new ArrayList<>();
        JSONArray toolArr = json.optJSONArray("tool_invocations");
        if (toolArr != null) {
            for (int i = 0; i < toolArr.length(); i++) {
                JSONObject o = toolArr.optJSONObject(i);
                if (o != null) tools.add(ToolInvocation.fromJson(o));
            }
        }

        List<Evidence> evidence = new ArrayList<>();
        JSONArray evdArr = json.optJSONArray("evidence");
        if (evdArr != null) {
            for (int i = 0; i < evdArr.length(); i++) {
                JSONObject o = evdArr.optJSONObject(i);
                if (o != null) evidence.add(Evidence.fromJson(o));
            }
        }

        return new RunRecord(ver, run, plan, events, tools, evidence, rec);
    }
}

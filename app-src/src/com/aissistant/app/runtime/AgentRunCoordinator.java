package com.aissistant.app.runtime;

import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TargetOperationLease;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Owns lifecycle state shared by an agent run and its continuation,
 * backed by Rust {@code runtime.orchestrator} coordinator state.
 */
public final class AgentRunCoordinator {
    private final long handle = NativeCore.callLong("runtime.orchestrator", "coordNew");
    private final RunActivityTracker activity = new RunActivityTracker();
    private TaskStepController steps = new TaskStepController();
    private DurableRunRepository repository;

    public synchronized void attachRepository(DurableRunRepository repo) {
        this.repository = repo;
        NativeCore.callString("runtime.orchestrator", "coordAttachRepo",
                handle,
                repo == null || repo.baseDir() == null ? "" : repo.baseDir().getAbsolutePath(),
                repo == null ? DurableRunRepository.DEFAULT_MAX_RETAINED_RUNS : repo.maxRetainedRuns());
    }

    public synchronized DurableRunRepository repository() {
        return repository;
    }

    /** Rollback stops writing v2 events without deleting retained durable records. */
    public synchronized void setLedgerEnabled(boolean enabled) {
        NativeCore.callString("runtime.orchestrator", "coordSetLedgerEnabled", handle, enabled);
    }

    /** Rollback uses immediate in-memory control delivery; v2 queue remains untouched on disk. */
    public synchronized void setQueueEnabled(boolean enabled) {
        NativeCore.callString("runtime.orchestrator", "coordSetQueueEnabled", handle, enabled);
    }

    public synchronized RunRecord currentRecord() {
        String raw = NativeCore.callString("runtime.orchestrator", "coordCurrentRecord", handle);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return RunRecord.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Starts a new logical task. It must be called after its user bubble is appended. */
    public synchronized void begin(int bubbleCount) {
        begin("run_" + System.currentTimeMillis(), "", "", TaskRun.MODE_INFO, bubbleCount);
    }

    public synchronized void begin(String runId, String sessionId, String prompt, String mode, int bubbleCount) {
        activity.begin(bubbleCount);
        steps = new TaskStepController();
        NativeCore.callBoolean("runtime.orchestrator", "coordBegin",
                handle,
                runId == null ? "" : runId,
                sessionId == null ? "" : sessionId,
                prompt == null ? "" : prompt,
                mode == null ? TaskRun.MODE_INFO : mode,
                System.currentTimeMillis(),
                steps.toJson().toString());
    }

    /** Restores an existing run record after process restart or activity recreation. */
    public synchronized void restore(RunRecord record, int bubbleCount) {
        if (record == null) return;
        activity.begin(bubbleCount);
        String ctrlState = NativeCore.callString("runtime.orchestrator", "coordRestore",
                handle, record.toJson().toString());
        if (ctrlState != null && !ctrlState.isEmpty()) {
            try { steps = TaskStepController.fromJson(new JSONObject(ctrlState)); }
            catch (Exception ignored) { steps = new TaskStepController(); }
        } else {
            steps = new TaskStepController();
        }
    }

    /** Reuses one logical task across a short in-run user steering continuation. */
    public synchronized boolean resume() {
        return active();
    }

    /** Begins one model turn without exposing mutable lifecycle internals to UI code. */
    public synchronized TaskStepController beginTurn(int turn) {
        steps.beginTurn(turn);
        NativeCore.callString("runtime.orchestrator", "coordBeginTurn",
                handle, turn, steps.toJson().toString());
        return steps;
    }

    /** Saves controller counters/phase after each durable state transition. */
    public synchronized void persistStepState() {
        NativeCore.callString("runtime.orchestrator", "coordPersistStepState",
                handle, steps.toJson().toString());
    }

    /** Marks an in-flight state-changing effect before execution, so a resume must reconcile it. */
    public synchronized void markEffectPending() {
        NativeCore.callString("runtime.orchestrator", "coordMarkEffectPending",
                handle, steps.toJson().toString());
    }

    /** Result was durably recorded, so only controller uncertainty remains for later reconciliation. */
    public synchronized void completeEffectAttempt() {
        NativeCore.callString("runtime.orchestrator", "coordCompleteEffectAttempt",
                handle, steps.toJson().toString());
    }

    public synchronized void updatePlan(Plan plan) {
        if (plan == null) return;
        NativeCore.callString("runtime.orchestrator", "coordUpdatePlan",
                handle, plan.toJson().toString(), System.currentTimeMillis(), steps.toJson().toString());
    }

    public synchronized boolean completeActivePlanStepFromEvidence(String evidenceId) {
        if (evidenceId == null || evidenceId.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.orchestrator", "coordCompleteActivePlanStepFromEvidence",
                handle, evidenceId, System.currentTimeMillis(), steps.toJson().toString());
    }

    public synchronized void recordEvent(String type, String source, String payload, String evidenceHandle) {
        NativeCore.callString("runtime.orchestrator", "coordRecordEvent",
                handle,
                type == null ? "" : type,
                source == null ? "" : source,
                payload == null ? "" : payload,
                evidenceHandle == null ? "" : evidenceHandle,
                RunEvent.EFFECT_NONE,
                "",
                "",
                System.currentTimeMillis(),
                steps.toJson().toString());
    }

    public synchronized void recordToolInvocation(ToolInvocation invocation) {
        if (invocation == null) return;
        NativeCore.callString("runtime.orchestrator", "coordRecordToolInvocation",
                handle, invocation.toJson().toString(), false,
                System.currentTimeMillis(), steps.toJson().toString());
    }

    /** Persists intent before an effect can occur; result later replaces this same invocation. */
    public synchronized void recordToolAttempt(ToolInvocation invocation) {
        if (invocation == null) return;
        NativeCore.callString("runtime.orchestrator", "coordRecordToolInvocation",
                handle, invocation.toJson().toString(), true,
                System.currentTimeMillis(), steps.toJson().toString());
    }

    public synchronized boolean hasExecutedIdempotentTool(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isEmpty()) return false;
        return NativeCore.callBoolean("runtime.orchestrator", "coordHasExecutedIdempotentTool",
                handle, idempotencyKey);
    }

    /** View submits control intent; coordinator owns durable dispatch state. */
    public synchronized boolean enqueueComposerIntent(JSONObject session, ComposerIntent intent) {
        if (!queueEnabled()) {
            if (intent == null) return false;
            return NativeCore.callBoolean("runtime.orchestrator", "coordDirectEnqueue",
                    handle, intent.intentId(), intent.toJson().toString());
        }
        boolean accepted = ComposerIntentQueue.enqueue(session, intent);
        if (accepted) recordEvent(RunEvent.TYPE_INTENT_ENQUEUED, "user",
                intent.type() + " " + intent.clientMessageId(), "");
        return accepted;
    }

    public synchronized ComposerIntent dispatchComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled()) {
            return parseIntent(NativeCore.callString("runtime.orchestrator", "coordDirectGet",
                    handle, intentId == null ? "" : intentId));
        }
        ComposerIntent intent = ComposerIntentQueue.dispatch(session, intentId);
        if (intent != null) recordEvent(RunEvent.TYPE_INTENT_DISPATCHED, "runtime",
                intent.type() + " " + intent.clientMessageId(), "");
        return intent;
    }

    public synchronized ComposerIntent dispatchNextComposerIntent(JSONObject session) {
        if (!queueEnabled()) {
            return parseIntent(NativeCore.callString("runtime.orchestrator", "coordDirectFirst", handle));
        }
        ComposerIntent intent = ComposerIntentQueue.dispatchNext(session);
        if (intent != null) recordEvent(RunEvent.TYPE_INTENT_DISPATCHED, "runtime",
                intent.type() + " " + intent.clientMessageId(), "");
        return intent;
    }

    public synchronized boolean acknowledgeComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled()) {
            return NativeCore.callBoolean("runtime.orchestrator", "coordDirectContains",
                    handle, intentId == null ? "" : intentId);
        }
        boolean changed = ComposerIntentQueue.acknowledge(session, intentId);
        if (changed) recordEvent(RunEvent.TYPE_INTENT_ACKNOWLEDGED, "runtime", intentId, "");
        return changed;
    }

    public synchronized boolean completeComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled()) {
            return NativeCore.callBoolean("runtime.orchestrator", "coordDirectRemove",
                    handle, intentId == null ? "" : intentId);
        }
        return ComposerIntentQueue.complete(session, intentId);
    }

    public synchronized boolean cancelComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled()) {
            return NativeCore.callBoolean("runtime.orchestrator", "coordDirectRemove",
                    handle, intentId == null ? "" : intentId);
        }
        boolean changed = ComposerIntentQueue.cancel(session, intentId);
        if (changed) recordEvent(RunEvent.TYPE_INTENT_CANCELLED, "user", intentId, "");
        return changed;
    }

    public synchronized int recoverComposerIntents(JSONObject session) {
        if (!queueEnabled()) return 0;
        return ComposerIntentQueue.recoverInFlight(session);
    }

    public synchronized int cancelQueuedComposerIntents(JSONObject session) {
        if (!queueEnabled()) {
            return NativeCore.callInt("runtime.orchestrator", "coordDirectClear", handle);
        }
        return ComposerIntentQueue.cancelPending(session);
    }

    public synchronized void recordEvidence(Evidence evidence) {
        if (evidence == null) return;
        NativeCore.callString("runtime.orchestrator", "coordRecordEvidence",
                handle, evidence.toJson().toString(), System.currentTimeMillis(), steps.toJson().toString());
    }

    public synchronized void updateRecovery(RecoveryState recovery) {
        if (recovery == null) return;
        NativeCore.callString("runtime.orchestrator", "coordUpdateRecovery",
                handle, recovery.toJson().toString(), System.currentTimeMillis(), steps.toJson().toString());
    }

    /** Persist target ownership independently from transient border rendering. */
    public synchronized void updateTargetOperationLease(TargetOperationLease lease) {
        NativeCore.callString("runtime.orchestrator", "coordUpdateTargetLease",
                handle, lease == null ? "" : lease.toJson().toString(),
                System.currentTimeMillis(), steps.toJson().toString());
    }

    /** Ingests a reconnecting provider/runtime event. Gaps move the run into RECOVERING. */
    public synchronized RunStreamCursor.Disposition ingestStreamEvent(RunEvent event) {
        if (event == null) return RunStreamCursor.Disposition.STALE_EPOCH;
        String disp = NativeCore.callString("runtime.orchestrator", "coordIngestStreamEvent",
                handle, event.toJson().toString(), steps.toJson().toString());
        try {
            return RunStreamCursor.Disposition.valueOf(disp);
        } catch (Throwable ignored) {
            return RunStreamCursor.Disposition.STALE_EPOCH;
        }
    }

    public synchronized TaskStepController steps() { return steps; }

    public synchronized boolean active() {
        return NativeCore.callBoolean("runtime.orchestrator", "coordActive", handle);
    }

    public synchronized String lifecycleState() {
        return NativeCore.callString("runtime.orchestrator", "coordLifecycleState", handle);
    }

    public synchronized long expectedStreamSequence() {
        return NativeCore.callLong("runtime.orchestrator", "coordExpectedStreamSequence", handle);
    }

    public synchronized int activityStart() { return active() ? activity.start() : -1; }

    /** Ends once; the returned range lets the renderer hide only transient activity. */
    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles) {
        return finish(bubbles, TaskRun.OUTCOME_COMPLETED);
    }

    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles, String outcome) {
        NativeCore.callString("runtime.orchestrator", "coordFinish",
                handle, outcome == null ? TaskRun.OUTCOME_FAILED : outcome,
                System.currentTimeMillis(), steps.toJson().toString());
        return activity.finish(bubbles);
    }

    /** Clears all task-local lifecycle state after branch replacement or session reset. */
    public synchronized void reset() {
        activity.reset();
        steps = new TaskStepController();
        NativeCore.callString("runtime.orchestrator", "coordReset", handle);
    }

    private boolean queueEnabled() {
        return NativeCore.callBoolean("runtime.orchestrator", "coordQueueEnabled", handle);
    }

    private static ComposerIntent parseIntent(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return ComposerIntent.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }
}

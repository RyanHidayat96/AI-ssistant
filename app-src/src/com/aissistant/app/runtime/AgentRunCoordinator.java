package com.aissistant.app.runtime;

import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.data.run.TargetOperationLease;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Owns lifecycle state shared by an agent run and its continuation.
 *
 * <p>Coordinates the transient transcript span, ordered task-step controller, and the
 * durable RunRecord (plan, events, tool invocations, and recovery state).</p>
 */
public final class AgentRunCoordinator {
    private final RunActivityTracker activity = new RunActivityTracker();
    private TaskStepController steps = new TaskStepController();
    private boolean active;
    private DurableRunRepository repository;
    private RunRecord currentRecord;
    private long eventSequence = 1;
    private long eventEpoch = 1;
    private long terminalRevision;
    private String currentTurnId = "turn_0";
    private RunStreamCursor streamCursor = new RunStreamCursor(1L, 0L);
    private String lifecycleState = RecoveryState.RUN_STATE_RUNNING;
    private String checkpoint = "";
    private boolean ledgerEnabled = true;
    private boolean queueEnabled = true;
    /** Compatibility-only pending controls. Never persisted; old queue behavior had no recovery. */
    private final java.util.LinkedHashMap<String, ComposerIntent> directIntents = new java.util.LinkedHashMap<>();

    public synchronized void attachRepository(DurableRunRepository repo) {
        this.repository = repo;
    }

    public synchronized DurableRunRepository repository() {
        return repository;
    }

    /** Rollback stops writing v2 events without deleting retained durable records. */
    public synchronized void setLedgerEnabled(boolean enabled) { ledgerEnabled = enabled; }

    /** Rollback uses immediate in-memory control delivery; v2 queue remains untouched on disk. */
    public synchronized void setQueueEnabled(boolean enabled) {
        queueEnabled = enabled;
        if (enabled) directIntents.clear();
    }

    public synchronized RunRecord currentRecord() {
        return currentRecord;
    }

    /** Starts a new logical task. It must be called after its user bubble is appended. */
    public synchronized void begin(int bubbleCount) {
        begin("run_" + System.currentTimeMillis(), "", "", TaskRun.MODE_INFO, bubbleCount);
    }

    public synchronized void begin(String runId, String sessionId, String prompt, String mode, int bubbleCount) {
        if (currentRecord != null && !currentRecord.run().isTerminal()) {
            currentRecord.setRun(currentRecord.run().withOutcome(TaskRun.OUTCOME_STOPPED, System.currentTimeMillis()));
            recordEvent(RunEvent.TYPE_RUN_STOPPED, "runtime", "Superseded by a new task run", "");
        }
        activity.begin(bubbleCount);
        steps = new TaskStepController();
        active = true;
        eventSequence = 1;
        eventEpoch = 1;
        terminalRevision = 0L;
        currentTurnId = "turn_0";
        streamCursor = new RunStreamCursor(eventEpoch, 0L);
        lifecycleState = RecoveryState.RUN_STATE_RUNNING;
        checkpoint = "run_started";
        String safePrompt = UntrustedDataBoundary.redactSensitiveData(prompt);
        currentRecord = RunRecord.createNew(runId, sessionId, safePrompt, mode);
        recordEvent(RunEvent.TYPE_RUN_STARTED, "user", safePrompt, "");
    }

    /** Restores an existing run record after process restart or activity recreation. */
    public synchronized void restore(RunRecord record, int bubbleCount) {
        if (record == null) return;
        this.currentRecord = record;
        activity.begin(bubbleCount);
        steps = restoreSteps(record.recoveryState());
        active = !record.run().isTerminal();
        eventEpoch = Math.max(1L, record.highestEpoch());
        eventSequence = record.highestSequenceForEpoch(eventEpoch) + 1L;
        terminalRevision = 0L;
        currentTurnId = "turn_0";
        for (RunEvent event : record.events()) {
            terminalRevision = Math.max(terminalRevision, event.terminalRevision());
            if (!event.turnId().isEmpty()) currentTurnId = event.turnId();
        }
        long restoredEpoch = Math.max(eventEpoch, record.recoveryState().streamEpoch());
        long restoredAcknowledged = record.recoveryState().streamEpoch() == restoredEpoch
                ? Math.max(record.highestSequenceForEpoch(restoredEpoch), record.recoveryState().lastAcknowledgedSequence())
                : record.highestSequenceForEpoch(restoredEpoch);
        streamCursor = new RunStreamCursor(restoredEpoch, restoredAcknowledged);
        lifecycleState = record.recoveryState().runState();
        checkpoint = record.recoveryState().checkpoint();
    }

    /** Reuses one logical task across a short in-run user steering continuation. */
    public synchronized boolean resume() {
        return active;
    }

    /** Begins one model turn without exposing mutable lifecycle internals to UI code. */
    public synchronized TaskStepController beginTurn(int turn) {
        currentTurnId = "turn_" + Math.max(0, turn);
        steps.beginTurn(turn);
        persistStepState();
        return steps;
    }

    /** Saves controller counters/phase after each durable state transition. */
    public synchronized void persistStepState() {
        if (currentRecord == null) return;
        RecoveryState previous = currentRecord.recoveryState();
        currentRecord.setRecoveryState(withControllerState(previous));
        persistCurrent();
    }

    /** Marks an in-flight state-changing effect before execution, so a resume must reconcile it. */
    public synchronized void markEffectPending() {
        if (currentRecord == null) return;
        RecoveryState previous = currentRecord.recoveryState();
        checkpoint = "before_effect";
        currentRecord.setRecoveryState(withControllerState(previous.withPartialToolEffect(true)));
        persistCurrent();
    }

    /** Result was durably recorded, so only controller uncertainty remains for later reconciliation. */
    public synchronized void completeEffectAttempt() {
        if (currentRecord == null) return;
        RecoveryState previous = currentRecord.recoveryState();
        checkpoint = "after_effect";
        currentRecord.setRecoveryState(withControllerState(previous.withPartialToolEffect(false)));
        persistCurrent();
    }

    public synchronized void updatePlan(Plan plan) {
        if (currentRecord != null && plan != null) {
            currentRecord.setPlan(plan);
            recordEvent(RunEvent.TYPE_PLAN_UPDATED, "agent", "Plan updated to version " + plan.version(), "");
        }
    }

    /**
     * Completes current action-contract step only after its verification evidence was persisted.
     * Model text cannot complete a plan by itself; this is called from a fresh observation path.
     */
    public synchronized boolean completeActivePlanStepFromEvidence(String evidenceId) {
        if (currentRecord == null || !currentRecord.hasEvidence(evidenceId)) return false;
        Plan plan = currentRecord.plan();
        com.aissistant.app.data.run.PlanStep active = plan.activeStep();
        if (active == null || active.successPredicate().isEmpty()) return false;
        Plan completed = plan.completeStep(active.id(), evidenceId, System.currentTimeMillis());
        currentRecord.setPlan(completed);
        recordEvent(RunEvent.TYPE_PLAN_UPDATED, "runtime",
                "Verified plan step " + active.id() + " from durable evidence", evidenceId);
        return true;
    }

    public synchronized void recordEvent(String type, String source, String payload, String evidenceHandle) {
        recordEvent(type, source, payload, evidenceHandle, RunEvent.EFFECT_NONE, "", "");
    }

    private synchronized void recordEvent(String type, String source, String payload, String evidenceHandle,
                                          String effectClass, String correlationId, String idempotencyKey) {
        if (ledgerEnabled && currentRecord != null) {
            String safeSource = UntrustedDataBoundary.redactSensitiveData(source);
            String safePayload = UntrustedDataBoundary.redactSensitiveData(payload);
            String safeHandle = UntrustedDataBoundary.redactSensitiveData(evidenceHandle);
            boolean redacted = !same(source, safeSource) || !same(payload, safePayload)
                    || !same(evidenceHandle, safeHandle);
            long sequence = eventSequence++;
            String eventId = RunEvent.canonicalEventId(currentRecord.run().runId(), eventEpoch, sequence);
            long nextTerminalRevision = isTerminalType(type) ? terminalRevision + 1L : terminalRevision;
            RunEvent event = new RunEvent(
                    eventId,
                    currentRecord.run().runId(), currentTurnId, eventEpoch, sequence,
                    System.currentTimeMillis(), type, 3, RunEvent.VISIBILITY_VISIBLE,
                    effectClass, correlationId.isEmpty() ? currentTurnId : correlationId,
                    previousEventId(), idempotencyKey, RunEvent.PROFILE_SCOPE_DEVICE_DEFAULT,
                    safeHandle.isEmpty() ? "inline:" + eventId : "evidence:" + safeHandle,
                    nextTerminalRevision,
                    safeSource, safePayload, safeHandle,
                    redacted ? RunEvent.REDACTION_REDACTED : RunEvent.REDACTION_CLEAN);
            if (currentRecord.addEvent(event)) {
                terminalRevision = nextTerminalRevision;
                streamCursor.commitLocal(eventEpoch, sequence);
                checkpoint = event.isTerminal() ? "terminal" : "after_event";
                currentRecord.setRecoveryState(withControllerState(currentRecord.recoveryState()));
                persistCurrent();
            }
        }
    }

    private static boolean isTerminalType(String type) {
        return RunEvent.TYPE_RUN_STOPPED.equals(type) || RunEvent.TYPE_RUN_COMPLETED.equals(type)
                || RunEvent.TYPE_RUN_PAUSED.equals(type) || RunEvent.TYPE_RUN_BLOCKED.equals(type)
                || RunEvent.TYPE_RUN_FAILED.equals(type);
    }

    public synchronized void recordToolInvocation(ToolInvocation invocation) {
        if (currentRecord != null && invocation != null) {
            ToolInvocation safe = redactedInvocation(invocation);
            currentRecord.upsertToolInvocation(safe);
            recordEvent(RunEvent.TYPE_TOOL_RESULT, "tool", safe.toolId() + ": " + safe.resultSummary(), "",
                    safe.effectClass(), safe.invocationId(), safe.idempotencyKey());
        }
    }

    /** Persists intent before an effect can occur; result later replaces this same invocation. */
    public synchronized void recordToolAttempt(ToolInvocation invocation) {
        if (currentRecord != null && invocation != null) {
            ToolInvocation safe = redactedInvocation(invocation);
            currentRecord.upsertToolInvocation(safe);
            recordEvent(RunEvent.TYPE_TOOL_ATTEMPT, "tool", safe.toolId() + ": " + safe.inputsSummary(), "",
                    safe.effectClass(), safe.invocationId(), safe.idempotencyKey());
        }
    }

    public synchronized boolean hasExecutedIdempotentTool(String idempotencyKey) {
        return currentRecord != null && currentRecord.hasExecutedIdempotentTool(idempotencyKey);
    }

    /** View submits control intent; coordinator owns durable dispatch state. */
    public synchronized boolean enqueueComposerIntent(JSONObject session, ComposerIntent intent) {
        if (!queueEnabled) {
            if (intent == null || directIntents.containsKey(intent.intentId())) return false;
            directIntents.put(intent.intentId(), intent);
            return true;
        }
        boolean accepted = ComposerIntentQueue.enqueue(session, intent);
        if (accepted) recordEvent(RunEvent.TYPE_INTENT_ENQUEUED, "user",
                intent.type() + " " + intent.clientMessageId(), "");
        return accepted;
    }

    public synchronized ComposerIntent dispatchComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled) return directIntents.get(intentId);
        ComposerIntent intent = ComposerIntentQueue.dispatch(session, intentId);
        if (intent != null) recordEvent(RunEvent.TYPE_INTENT_DISPATCHED, "runtime",
                intent.type() + " " + intent.clientMessageId(), "");
        return intent;
    }

    public synchronized ComposerIntent dispatchNextComposerIntent(JSONObject session) {
        if (!queueEnabled) {
            for (ComposerIntent intent : directIntents.values()) return intent;
            return null;
        }
        ComposerIntent intent = ComposerIntentQueue.dispatchNext(session);
        if (intent != null) recordEvent(RunEvent.TYPE_INTENT_DISPATCHED, "runtime",
                intent.type() + " " + intent.clientMessageId(), "");
        return intent;
    }

    public synchronized boolean acknowledgeComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled) return directIntents.containsKey(intentId);
        boolean changed = ComposerIntentQueue.acknowledge(session, intentId);
        if (changed) recordEvent(RunEvent.TYPE_INTENT_ACKNOWLEDGED, "runtime", intentId, "");
        return changed;
    }

    public synchronized boolean completeComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled) return directIntents.remove(intentId) != null;
        return ComposerIntentQueue.complete(session, intentId);
    }

    public synchronized boolean cancelComposerIntent(JSONObject session, String intentId) {
        if (!queueEnabled) return directIntents.remove(intentId) != null;
        boolean changed = ComposerIntentQueue.cancel(session, intentId);
        if (changed) recordEvent(RunEvent.TYPE_INTENT_CANCELLED, "user", intentId, "");
        return changed;
    }

    public synchronized int recoverComposerIntents(JSONObject session) {
        if (!queueEnabled) return 0;
        return ComposerIntentQueue.recoverInFlight(session);
    }

    public synchronized int cancelQueuedComposerIntents(JSONObject session) {
        if (!queueEnabled) {
            int count = directIntents.size();
            directIntents.clear();
            return count;
        }
        return ComposerIntentQueue.cancelPending(session);
    }

    public synchronized void recordEvidence(Evidence evidence) {
        if (currentRecord != null && evidence != null) {
            Evidence safe = new Evidence(evidence.evidenceId(),
                    UntrustedDataBoundary.redactSensitiveData(evidence.source()), evidence.captureTimeMs(),
                    evidence.sha256(), evidence.confidence(), evidence.expiryMs(), evidence.relation(),
                    UntrustedDataBoundary.redactSensitiveData(evidence.contentSnippet()), evidence.rawPath());
            currentRecord.addEvidence(safe);
            recordEvent(RunEvent.TYPE_EVIDENCE_CAPTURED, "runtime", safe.source() + ": " + safe.contentSnippet(), safe.evidenceId());
        }
    }

    private static ToolInvocation redactedInvocation(ToolInvocation invocation) {
        return new ToolInvocation(invocation.invocationId(), invocation.toolId(), invocation.effectClass(),
                invocation.idempotencyKey(), UntrustedDataBoundary.redactSensitiveData(invocation.inputsSummary()),
                UntrustedDataBoundary.redactSensitiveData(invocation.resultSummary()), invocation.verificationState(),
                invocation.executedAtMs(), invocation.durationMs(), invocation.contract());
    }

    private static boolean same(String original, String safe) {
        return (original == null ? "" : original).equals(safe == null ? "" : safe);
    }

    public synchronized void updateRecovery(RecoveryState recovery) {
        if (currentRecord != null && recovery != null) {
            lifecycleState = recovery.runState();
            if (recovery.hasPendingWait(System.currentTimeMillis())) lifecycleState = RecoveryState.RUN_STATE_WAITING_PROVIDER;
            if (recovery.isCancelled()) lifecycleState = RecoveryState.RUN_STATE_STOPPED;
            if (!recovery.checkpoint().isEmpty()) checkpoint = recovery.checkpoint();
            currentRecord.setRecoveryState(withControllerState(recovery));
            if (recovery.hasPendingWait(System.currentTimeMillis())) {
                recordEvent(RunEvent.TYPE_RECOVERY_SCHEDULED, "runtime", "Wait until " + recovery.providerWaitUntilMs(), "");
            } else {
                persistCurrent();
            }
        }
    }

    /** Persist target ownership independently from transient border rendering. */
    public synchronized void updateTargetOperationLease(TargetOperationLease lease) {
        if (currentRecord == null) return;
        RecoveryState next = currentRecord.recoveryState().withTargetOperationLease(lease);
        currentRecord.setRecoveryState(withControllerState(next));
        recordEvent(RunEvent.TYPE_TARGET_LEASE, "runtime",
                lease == null ? "Target lease cleared" : lease.state() + " " + lease.packageName(), "");
        persistCurrent();
    }

    /**
     * Ingests a reconnecting provider/runtime event. Gaps move the run into RECOVERING instead
     * of silently applying a later state; callers can then fetch/replay from expected sequence.
     */
    public synchronized RunStreamCursor.Disposition ingestStreamEvent(RunEvent event) {
        if (currentRecord == null || event == null) return RunStreamCursor.Disposition.STALE_EPOCH;
        if (!event.runId().isEmpty() && !event.runId().equals(currentRecord.run().runId())) {
            return RunStreamCursor.Disposition.STALE_EPOCH;
        }
        RunStreamCursor.Disposition disposition = streamCursor.observe(event.epoch(), event.sequence());
        if (disposition == RunStreamCursor.Disposition.GAP) {
            RuntimeDiagnostics.count("stream.gap_recovery");
            lifecycleState = RecoveryState.RUN_STATE_RECOVERING;
            checkpoint = "stream_gap_expected_" + streamCursor.expectedSequence();
            currentRecord.setRecoveryState(withControllerState(currentRecord.recoveryState()));
            persistCurrent();
            return disposition;
        }
        if (disposition != RunStreamCursor.Disposition.ACCEPTED) {
            RuntimeDiagnostics.count(disposition == RunStreamCursor.Disposition.DUPLICATE
                    ? "stream.duplicate" : "stream.stale_epoch");
            return disposition;
        }
        if (currentRecord.addEvent(event)) {
            lifecycleState = RecoveryState.RUN_STATE_RUNNING;
            checkpoint = "after_stream_event";
            currentRecord.setRecoveryState(withControllerState(currentRecord.recoveryState()));
            persistCurrent();
        }
        return disposition;
    }

    private void persistCurrent() {
        if (repository != null && currentRecord != null) {
            repository.save(currentRecord);
        }
    }

    private static TaskStepController restoreSteps(RecoveryState recovery) {
        if (recovery == null || recovery.controllerState().isEmpty()) return new TaskStepController();
        try { return TaskStepController.fromJson(new JSONObject(recovery.controllerState())); }
        catch (Exception ignored) { return new TaskStepController(); }
    }

    private RecoveryState withControllerState(RecoveryState recovery) {
        String providerState = RecoveryState.RUN_STATE_WAITING_PROVIDER.equals(lifecycleState)
                ? RecoveryState.PROVIDER_WAITING : recovery.providerState();
        return recovery.withControllerState(steps.toJson().toString()).withRuntime(lifecycleState,
                providerState, streamCursor.epoch(), streamCursor.acknowledgedSequence(), checkpoint);
    }

    public synchronized TaskStepController steps() { return steps; }
    public synchronized boolean active() { return active; }
    public synchronized String lifecycleState() { return lifecycleState; }
    public synchronized long expectedStreamSequence() { return streamCursor.expectedSequence(); }
    public synchronized int activityStart() { return active ? activity.start() : -1; }

    /** Ends once; the returned range lets the renderer hide only transient activity. */
    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles) {
        return finish(bubbles, TaskRun.OUTCOME_COMPLETED);
    }

    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles, String outcome) {
        active = false;
        if (currentRecord != null) {
            lifecycleState = TaskRun.OUTCOME_COMPLETED.equals(outcome) ? RecoveryState.RUN_STATE_COMPLETED
                    : TaskRun.OUTCOME_STOPPED.equals(outcome) ? RecoveryState.RUN_STATE_STOPPED
                    : (TaskRun.OUTCOME_PAUSED.equals(outcome) || TaskRun.OUTCOME_BLOCKED.equals(outcome))
                    ? RecoveryState.RUN_STATE_PAUSED : RecoveryState.RUN_STATE_FAILED;
            checkpoint = "terminal";
            currentRecord.setRun(currentRecord.run().withOutcome(outcome, System.currentTimeMillis()));
            currentRecord.setRecoveryState(withControllerState(currentRecord.recoveryState()
                    .withTargetOperationLease(currentRecord.recoveryState().targetOperationLease()
                            .release(System.currentTimeMillis()))));
            recordEvent(terminalEventFor(outcome),
                    "runtime", "Run finished with outcome: " + outcome, "");
        }
        return activity.finish(bubbles);
    }

    private static String terminalEventFor(String outcome) {
        if (TaskRun.OUTCOME_STOPPED.equals(outcome)) return RunEvent.TYPE_RUN_STOPPED;
        if (TaskRun.OUTCOME_PAUSED.equals(outcome)) return RunEvent.TYPE_RUN_PAUSED;
        if (TaskRun.OUTCOME_BLOCKED.equals(outcome)) return RunEvent.TYPE_RUN_BLOCKED;
        if (TaskRun.OUTCOME_COMPLETED.equals(outcome)) return RunEvent.TYPE_RUN_COMPLETED;
        return RunEvent.TYPE_RUN_FAILED;
    }

    /** Clears all task-local lifecycle state after branch replacement or session reset. */
    public synchronized void reset() {
        activity.reset();
        steps = new TaskStepController();
        active = false;
        currentRecord = null;
        eventSequence = 1;
        eventEpoch = 1;
        terminalRevision = 0L;
        currentTurnId = "turn_0";
        streamCursor = new RunStreamCursor(1L, 0L);
        lifecycleState = RecoveryState.RUN_STATE_RUNNING;
        checkpoint = "";
        directIntents.clear();
    }

    private String previousEventId() {
        if (currentRecord == null || currentRecord.events().isEmpty()) return "";
        java.util.List<RunEvent> events = currentRecord.events();
        return events.get(events.size() - 1).eventId();
    }
}

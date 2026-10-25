package com.aissistant.app.runtime;

import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.data.run.ToolInvocation;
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

    public synchronized void attachRepository(DurableRunRepository repo) {
        this.repository = repo;
    }

    public synchronized DurableRunRepository repository() {
        return repository;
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
        currentRecord.setRecoveryState(new RecoveryState(previous.providerWaitUntilMs(), previous.backgroundJobPid(),
                previous.backgroundJobPath(), previous.partialToolEffect(), previous.isCancelled(),
                previous.resumePreconditions(), previous.lastError(), steps.toJson().toString()));
        persistCurrent();
    }

    /** Marks an in-flight state-changing effect before execution, so a resume must reconcile it. */
    public synchronized void markEffectPending() {
        if (currentRecord == null) return;
        RecoveryState previous = currentRecord.recoveryState();
        currentRecord.setRecoveryState(new RecoveryState(previous.providerWaitUntilMs(), previous.backgroundJobPid(),
                previous.backgroundJobPath(), true, previous.isCancelled(), previous.resumePreconditions(),
                previous.lastError(), steps.toJson().toString()));
        persistCurrent();
    }

    /** Result was durably recorded, so only controller uncertainty remains for later reconciliation. */
    public synchronized void completeEffectAttempt() {
        if (currentRecord == null) return;
        RecoveryState previous = currentRecord.recoveryState();
        currentRecord.setRecoveryState(new RecoveryState(previous.providerWaitUntilMs(), previous.backgroundJobPid(),
                previous.backgroundJobPath(), false, previous.isCancelled(), previous.resumePreconditions(),
                previous.lastError(), steps.toJson().toString()));
        persistCurrent();
    }

    public synchronized void updatePlan(Plan plan) {
        if (currentRecord != null && plan != null) {
            currentRecord.setPlan(plan);
            recordEvent(RunEvent.TYPE_PLAN_UPDATED, "agent", "Plan updated to version " + plan.version(), "");
        }
    }

    public synchronized void recordEvent(String type, String source, String payload, String evidenceHandle) {
        if (currentRecord != null) {
            String safeSource = UntrustedDataBoundary.redactSensitiveData(source);
            String safePayload = UntrustedDataBoundary.redactSensitiveData(payload);
            String safeHandle = UntrustedDataBoundary.redactSensitiveData(evidenceHandle);
            boolean redacted = !same(source, safeSource) || !same(payload, safePayload)
                    || !same(evidenceHandle, safeHandle);
            long sequence = eventSequence++;
            long nextTerminalRevision = isTerminalType(type) ? terminalRevision + 1L : terminalRevision;
            RunEvent event = new RunEvent(
                    RunEvent.canonicalEventId(currentRecord.run().runId(), eventEpoch, sequence),
                    currentRecord.run().runId(), currentTurnId, eventEpoch, sequence,
                    System.currentTimeMillis(), type, 2, RunEvent.VISIBILITY_VISIBLE,
                    RunEvent.EFFECT_NONE, "", "", "", nextTerminalRevision,
                    safeSource, safePayload, safeHandle,
                    redacted ? RunEvent.REDACTION_REDACTED : RunEvent.REDACTION_CLEAN);
            if (currentRecord.addEvent(event)) {
                terminalRevision = nextTerminalRevision;
                persistCurrent();
            }
        }
    }

    private static boolean isTerminalType(String type) {
        return RunEvent.TYPE_RUN_STOPPED.equals(type) || RunEvent.TYPE_RUN_COMPLETED.equals(type)
                || RunEvent.TYPE_RUN_FAILED.equals(type);
    }

    public synchronized void recordToolInvocation(ToolInvocation invocation) {
        if (currentRecord != null && invocation != null) {
            ToolInvocation safe = redactedInvocation(invocation);
            currentRecord.upsertToolInvocation(safe);
            recordEvent(RunEvent.TYPE_TOOL_RESULT, "tool", safe.toolId() + ": " + safe.resultSummary(), "");
        }
    }

    /** Persists intent before an effect can occur; result later replaces this same invocation. */
    public synchronized void recordToolAttempt(ToolInvocation invocation) {
        if (currentRecord != null && invocation != null) {
            ToolInvocation safe = redactedInvocation(invocation);
            currentRecord.upsertToolInvocation(safe);
            recordEvent(RunEvent.TYPE_TOOL_ATTEMPT, "tool", safe.toolId() + ": " + safe.inputsSummary(), "");
        }
    }

    public synchronized boolean hasExecutedIdempotentTool(String idempotencyKey) {
        return currentRecord != null && currentRecord.hasExecutedIdempotentTool(idempotencyKey);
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
                invocation.executedAtMs(), invocation.durationMs());
    }

    private static boolean same(String original, String safe) {
        return (original == null ? "" : original).equals(safe == null ? "" : safe);
    }

    public synchronized void updateRecovery(RecoveryState recovery) {
        if (currentRecord != null && recovery != null) {
            currentRecord.setRecoveryState(withControllerState(recovery));
            if (recovery.hasPendingWait(System.currentTimeMillis())) {
                recordEvent(RunEvent.TYPE_RECOVERY_SCHEDULED, "runtime", "Wait until " + recovery.providerWaitUntilMs(), "");
            } else {
                persistCurrent();
            }
        }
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
        return new RecoveryState(recovery.providerWaitUntilMs(), recovery.backgroundJobPid(),
                recovery.backgroundJobPath(), recovery.partialToolEffect(), recovery.isCancelled(),
                recovery.resumePreconditions(), recovery.lastError(), steps.toJson().toString());
    }

    public synchronized TaskStepController steps() { return steps; }
    public synchronized boolean active() { return active; }
    public synchronized int activityStart() { return active ? activity.start() : -1; }

    /** Ends once; the returned range lets the renderer hide only transient activity. */
    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles) {
        return finish(bubbles, TaskRun.OUTCOME_COMPLETED);
    }

    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles, String outcome) {
        active = false;
        if (currentRecord != null) {
            currentRecord.setRun(currentRecord.run().withOutcome(outcome, System.currentTimeMillis()));
            recordEvent(TaskRun.OUTCOME_STOPPED.equals(outcome) ? RunEvent.TYPE_RUN_STOPPED : RunEvent.TYPE_RUN_COMPLETED,
                    "runtime", "Run finished with outcome: " + outcome, "");
        }
        return activity.finish(bubbles);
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
    }
}

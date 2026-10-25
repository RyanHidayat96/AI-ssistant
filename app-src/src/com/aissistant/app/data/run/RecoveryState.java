package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Persisted state required to recover from interruptions, rate limits, process kills, or cancellations.
 */
public final class RecoveryState {

    public static final String RUN_STATE_RUNNING = "RUNNING";
    public static final String RUN_STATE_WAITING_PROVIDER = "WAITING_PROVIDER";
    public static final String RUN_STATE_PAUSED = "PAUSED";
    public static final String RUN_STATE_STOPPED = "STOPPED";
    public static final String RUN_STATE_FAILED = "FAILED";
    public static final String RUN_STATE_COMPLETED = "COMPLETED";
    public static final String RUN_STATE_RECOVERING = "RECOVERING";

    public static final String PROVIDER_READY = "READY";
    public static final String PROVIDER_WAITING = "WAITING";

    private final long providerWaitUntilMs;
    private final int backgroundJobPid;
    private final String backgroundJobPath;
    private final boolean partialToolEffect;
    private final boolean isCancelled;
    private final String resumePreconditions;
    private final String lastError;
    private final String controllerState;
    private final String runState;
    private final String providerState;
    private final long streamEpoch;
    private final long lastAcknowledgedSequence;
    private final String checkpoint;
    private final TargetOperationLease targetOperationLease;

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError) {
        this(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, "", RUN_STATE_RUNNING, PROVIDER_READY, 0L, 0L, "");
    }

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError, String controllerState) {
        this(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, controllerState, RUN_STATE_RUNNING, PROVIDER_READY,
                0L, 0L, "", TargetOperationLease.empty());
    }

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError, String controllerState,
                         String runState, String providerState, long streamEpoch,
                         long lastAcknowledgedSequence, String checkpoint) {
        this(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, controllerState, runState, providerState, streamEpoch,
                lastAcknowledgedSequence, checkpoint, TargetOperationLease.empty());
    }

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError, String controllerState,
                         String runState, String providerState, long streamEpoch,
                         long lastAcknowledgedSequence, String checkpoint,
                         TargetOperationLease targetOperationLease) {
        this.providerWaitUntilMs = providerWaitUntilMs;
        this.backgroundJobPid = backgroundJobPid;
        this.backgroundJobPath = UntrustedDataBoundary.redactSensitiveData(backgroundJobPath);
        this.partialToolEffect = partialToolEffect;
        this.isCancelled = isCancelled;
        this.resumePreconditions = UntrustedDataBoundary.redactSensitiveData(resumePreconditions);
        this.lastError = UntrustedDataBoundary.redactSensitiveData(lastError);
        this.controllerState = UntrustedDataBoundary.redactSensitiveData(controllerState);
        this.runState = normalizeRunState(runState);
        this.providerState = PROVIDER_WAITING.equals(providerState) ? PROVIDER_WAITING : PROVIDER_READY;
        this.streamEpoch = Math.max(0L, streamEpoch);
        this.lastAcknowledgedSequence = Math.max(0L, lastAcknowledgedSequence);
        this.checkpoint = UntrustedDataBoundary.redactSensitiveData(checkpoint);
        this.targetOperationLease = targetOperationLease == null ? TargetOperationLease.empty() : targetOperationLease;
    }

    public static RecoveryState empty() {
        return new RecoveryState(0L, 0, "", false, false, "", "");
    }

    public long providerWaitUntilMs() { return providerWaitUntilMs; }
    public int backgroundJobPid() { return backgroundJobPid; }
    public String backgroundJobPath() { return backgroundJobPath; }
    public boolean partialToolEffect() { return partialToolEffect; }
    public boolean isCancelled() { return isCancelled; }
    public String resumePreconditions() { return resumePreconditions; }
    public String lastError() { return lastError; }
    public String controllerState() { return controllerState; }
    public String runState() { return runState; }
    public String providerState() { return providerState; }
    public long streamEpoch() { return streamEpoch; }
    public long lastAcknowledgedSequence() { return lastAcknowledgedSequence; }
    public String checkpoint() { return checkpoint; }
    public TargetOperationLease targetOperationLease() { return targetOperationLease; }

    public boolean hasPendingWait(long nowMs) {
        return providerWaitUntilMs > nowMs;
    }

    public boolean hasTrackedBackgroundJob() {
        return backgroundJobPid > 0;
    }

    public RecoveryState withProviderWait(long untilMs, String error) {
        return copy(untilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, error, controllerState,
                untilMs > 0L ? RUN_STATE_WAITING_PROVIDER : RUN_STATE_RUNNING,
                untilMs > 0L ? PROVIDER_WAITING : PROVIDER_READY,
                streamEpoch, lastAcknowledgedSequence, checkpoint);
    }

    public RecoveryState withCancelled(boolean cancelled) {
        return copy(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, cancelled,
                resumePreconditions, lastError, controllerState,
                cancelled ? RUN_STATE_STOPPED : runState, providerState,
                streamEpoch, lastAcknowledgedSequence, checkpoint);
    }

    public RecoveryState withPartialToolEffect(boolean partial) {
        return copy(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partial, isCancelled,
                resumePreconditions, lastError, controllerState, runState, providerState,
                streamEpoch, lastAcknowledgedSequence, checkpoint);
    }

    public RecoveryState withControllerState(String nextControllerState) {
        return copy(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, nextControllerState, runState, providerState,
                streamEpoch, lastAcknowledgedSequence, checkpoint);
    }

    public RecoveryState withRuntime(String nextRunState, String nextProviderState, long nextEpoch,
                                     long nextAcknowledgedSequence, String nextCheckpoint) {
        return copy(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, controllerState, nextRunState, nextProviderState,
                nextEpoch, nextAcknowledgedSequence, nextCheckpoint);
    }

    public RecoveryState withTargetOperationLease(TargetOperationLease lease) {
        return copy(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, controllerState, runState, providerState,
                streamEpoch, lastAcknowledgedSequence, checkpoint, lease);
    }

    private RecoveryState copy(long wait, int pid, String path, boolean partial, boolean cancelled,
                               String preconditions, String error, String controller, String state,
                               String provider, long epoch, long acknowledged, String checkpoint) {
        return copy(wait, pid, path, partial, cancelled, preconditions, error, controller, state,
                provider, epoch, acknowledged, checkpoint, targetOperationLease);
    }

    private RecoveryState copy(long wait, int pid, String path, boolean partial, boolean cancelled,
                               String preconditions, String error, String controller, String state,
                               String provider, long epoch, long acknowledged, String checkpoint,
                               TargetOperationLease lease) {
        return new RecoveryState(wait, pid, path, partial, cancelled, preconditions, error,
                controller, state, provider, epoch, acknowledged, checkpoint, lease);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("provider_wait_until_ms", providerWaitUntilMs);
            json.put("background_job_pid", backgroundJobPid);
            json.put("background_job_path", backgroundJobPath);
            json.put("partial_tool_effect", partialToolEffect);
            json.put("is_cancelled", isCancelled);
            json.put("resume_preconditions", resumePreconditions);
            json.put("last_error", lastError);
            json.put("controller_state", controllerState);
            json.put("run_state", runState);
            json.put("provider_state", providerState);
            json.put("stream_epoch", streamEpoch);
            json.put("last_acknowledged_sequence", lastAcknowledgedSequence);
            json.put("checkpoint", checkpoint);
            json.put("target_operation_lease", targetOperationLease.toJson());
        } catch (JSONException ignored) { }
        return json;
    }

    public static RecoveryState fromJson(JSONObject json) {
        if (json == null) return empty();
        return new RecoveryState(
                json.optLong("provider_wait_until_ms", 0L),
                json.optInt("background_job_pid", 0),
                json.optString("background_job_path", ""),
                json.optBoolean("partial_tool_effect", false),
                json.optBoolean("is_cancelled", false),
                json.optString("resume_preconditions", ""),
                json.optString("last_error", ""),
                json.optString("controller_state", ""),
                json.optString("run_state", RUN_STATE_RUNNING),
                json.optString("provider_state", PROVIDER_READY),
                json.optLong("stream_epoch", 0L),
                json.optLong("last_acknowledged_sequence", 0L),
                json.optString("checkpoint", ""),
                TargetOperationLease.fromJson(json.optJSONObject("target_operation_lease"))
        );
    }

    private static String normalizeRunState(String state) {
        if (RUN_STATE_WAITING_PROVIDER.equals(state) || RUN_STATE_PAUSED.equals(state)
                || RUN_STATE_STOPPED.equals(state) || RUN_STATE_FAILED.equals(state)
                || RUN_STATE_COMPLETED.equals(state) || RUN_STATE_RECOVERING.equals(state)) return state;
        return RUN_STATE_RUNNING;
    }
}

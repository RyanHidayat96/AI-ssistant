package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Persisted state required to recover from interruptions, rate limits, process kills, or cancellations.
 */
public final class RecoveryState {

    private final long providerWaitUntilMs;
    private final int backgroundJobPid;
    private final String backgroundJobPath;
    private final boolean partialToolEffect;
    private final boolean isCancelled;
    private final String resumePreconditions;
    private final String lastError;
    private final String controllerState;

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError) {
        this(providerWaitUntilMs, backgroundJobPid, backgroundJobPath, partialToolEffect, isCancelled,
                resumePreconditions, lastError, "");
    }

    public RecoveryState(long providerWaitUntilMs, int backgroundJobPid, String backgroundJobPath,
                         boolean partialToolEffect, boolean isCancelled,
                         String resumePreconditions, String lastError, String controllerState) {
        this.providerWaitUntilMs = providerWaitUntilMs;
        this.backgroundJobPid = backgroundJobPid;
        this.backgroundJobPath = UntrustedDataBoundary.redactSensitiveData(backgroundJobPath);
        this.partialToolEffect = partialToolEffect;
        this.isCancelled = isCancelled;
        this.resumePreconditions = UntrustedDataBoundary.redactSensitiveData(resumePreconditions);
        this.lastError = UntrustedDataBoundary.redactSensitiveData(lastError);
        this.controllerState = UntrustedDataBoundary.redactSensitiveData(controllerState);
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

    public boolean hasPendingWait(long nowMs) {
        return providerWaitUntilMs > nowMs;
    }

    public boolean hasTrackedBackgroundJob() {
        return backgroundJobPid > 0;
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
                json.optString("controller_state", "")
        );
    }
}

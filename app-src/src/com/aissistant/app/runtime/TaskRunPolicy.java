package com.aissistant.app.runtime;

import com.aissistant.core.NativeCore;

/** Scope hints and bounded completion review. All policy state lives in {@code runtime.policy}. */
public final class TaskRunPolicy {
    public enum Mode { INFORMATION, DIAGNOSIS, REPAIR }

    private final long handle;

    private TaskRunPolicy(long handle) {
        this.handle = handle;
    }

    public static TaskRunPolicy forTask(String task) {
        return new TaskRunPolicy(NativeCore.callLong(
                "runtime.policy", "policyNew", task == null ? "" : task));
    }

    public static int maxAgentTurns() {
        return NativeCore.callInt("runtime.policy", "maxAgentTurns");
    }

    public static Mode modeOf(String task) {
        return Mode.valueOf(modeNameOf(task));
    }

    public static String modeNameOf(String task) {
        return NativeCore.callString("runtime.policy", "modeNameOf", task == null ? "" : task);
    }

    public static boolean isDiagnosisReport(String task) {
        if (task == null || task.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "isDiagnosisReport", task);
    }

    /** UI baseline is required for UI operations/verification, not artifact-only work. */
    public static boolean requiresUiBaselineForTask(String task) {
        if (task == null || task.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "requiresUiBaselineForTask", task);
    }

    public static boolean shouldRouteUiProbeToAccessibility(String task, boolean accessibilityReady,
                                                            String action) {
        if (!accessibilityReady || task == null || action == null) return false;
        return NativeCore.callBoolean(
                "runtime.policy", "shouldRouteUiProbeToAccessibility", task, true, action);
    }

    /** Explicit refusal/hedge phrasing in the model's own words: the only case a push-back is due. */
    public static boolean looksLikeRefusal(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return NativeCore.looksLikeRefusal(text);
    }

    public static boolean isContinuation(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "isContinuation", text);
    }

    public static boolean isShortFollowup(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "isShortFollowup", text);
    }

    public static boolean looksLikeConfirmationQuestion(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "looksLikeConfirmationQuestion", text);
    }

    public static String followup(String original, String text) {
        if (original == null || original.trim().isEmpty()) return text == null ? "" : text;
        if (text == null) return original;
        return NativeCore.callString("runtime.policy", "followup", original, text);
    }

    /** Called only by worker after consuming user steering, never by UI thread. */
    public void steer(String text) {
        NativeCore.invoke("runtime.policy", "policySteer", void.class, handle, text);
    }

    public Mode mode() {
        return Mode.valueOf(NativeCore.callString("runtime.policy", "policyMode", handle));
    }

    public String catalogDiscoveryRedirect(String toolName) {
        return NativeCore.callString("runtime.policy", "policyCatalogDiscoveryRedirect", handle, toolName);
    }

    public String recordCheckpoint(String summary) {
        return NativeCore.callString(
                "runtime.policy", "policyRecordCheckpoint", handle, summary == null ? "" : summary);
    }

    public boolean hasFocusedPlan() {
        return NativeCore.callBoolean("runtime.policy", "policyHasFocusedPlan", handle);
    }

    public String expensiveWorkRedirect(String action) {
        return NativeCore.callString(
                "runtime.policy", "policyExpensiveWorkRedirect", handle, action);
    }

    public static boolean requiresFocusedPlan(String action) {
        if (action == null || action.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "requiresFocusedPlan", action);
    }

    public static boolean focusedPlanDetails(String summary) {
        if (summary == null || summary.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "focusedPlanDetails", summary);
    }

    public static String focusedPlanMissing(String summary) {
        return NativeCore.callString(
                "runtime.policy", "focusedPlanMissing", summary == null ? "" : summary);
    }

    public String observe(String action, String output) {
        return NativeCore.callString("runtime.policy", "policyObserve", handle, action, output);
    }

    public String observationRedirect(String action) {
        return NativeCore.callString("runtime.policy", "policyObservationRedirect", handle, action);
    }

    public static boolean wasNotExecuted(String output) {
        if (output == null || output.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "wasNotExecuted", output);
    }

    public static boolean failed(String output) {
        if (output == null || output.trim().isEmpty()) return false;
        return NativeCore.callBoolean("runtime.policy", "failed", output);
    }

    public String reviewBeforeFinal() {
        return NativeCore.callString("runtime.policy", "policyReviewBeforeFinal", handle);
    }

    public String systemInstruction() {
        return NativeCore.callString("runtime.policy", "policySystemInstruction", handle);
    }

    public void beginTurn() {
        // Turn-local status is tracked on demand when progress arrives.
    }

    public void modelProgress(long now) {
        NativeCore.invoke("runtime.policy", "policyModelProgress", void.class, handle, now);
    }

    public boolean shouldShowModelProgress(String text, long now) {
        return NativeCore.callBoolean(
                "runtime.policy", "policyShouldShowModelProgress", handle, text, now);
    }

    public boolean shouldShowToolProgress(String phase, long now) {
        return NativeCore.callBoolean(
                "runtime.policy", "policyShouldShowToolProgress", handle, phase, now);
    }

    public boolean progressDue(long now) {
        return NativeCore.callBoolean("runtime.policy", "policyProgressDue", handle, now);
    }

    public static String toolPhase(String name) {
        return NativeCore.callString("runtime.policy", "toolPhase", name == null ? "" : name);
    }

    public static String shellPhase(String command) {
        if (command == null || command.trim().isEmpty()) return "shell";
        return NativeCore.callString("runtime.policy", "shellPhase", command);
    }
}

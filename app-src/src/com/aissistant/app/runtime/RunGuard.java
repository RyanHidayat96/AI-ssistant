package com.aissistant.app.runtime;

import rustanything.AissistantCoreNative;

/**
 * Thin JNI handle facade over Rust {@code runtime-router-rs} RunGuard state machine.
 */
public final class RunGuard {
    private final long nativeHandle = AissistantCoreNative.callLong("runtime-router-rs", "runGuardNew");

    public void reset() {
        AissistantCoreNative.invoke("runtime-router-rs", "runGuardReset", void.class, nativeHandle);
    }

    public boolean reportOnly() {
        return AissistantCoreNative.callBoolean("runtime-router-rs", "runGuardReportOnly", nativeHandle);
    }

    public String observe(String action, String output) {
        return observe(action, output, System.currentTimeMillis());
    }

    /** Package-visible clock seam keeps stall handling deterministic in desktop tests. */
    public String observe(String action, String output, long nowMs) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "runGuardObserve", nativeHandle, action, output, nowMs);
    }

    public String stalledJobWaitRedirect(String action) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "runGuardStalledJobWaitRedirect", nativeHandle, action);
    }

    public String backgroundJobPollRedirect(String action) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "runGuardBackgroundJobPollRedirect", nativeHandle, action);
    }

    public String emptyEvidenceRedirect(String action) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "runGuardEmptyEvidenceRedirect", nativeHandle, action);
    }

    public String reAskRedirect(String action) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "runGuardReAskRedirect", nativeHandle, action);
    }
}

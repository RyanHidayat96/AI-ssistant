package com.aissistant.app.runtime;

import com.aissistant.core.NativeCore;

/**
 * Thin JNI handle facade over Rust {@code aissistant-runtime} RunGuard state machine.
 */
public final class RunGuard {
    private final long nativeHandle = NativeCore.callLong("runtime.router", "runGuardNew");

    public void reset() {
        NativeCore.invoke("runtime.router", "runGuardReset", void.class, nativeHandle);
    }

    public boolean reportOnly() {
        return NativeCore.callBoolean("runtime.router", "runGuardReportOnly", nativeHandle);
    }

    public String observe(String action, String output) {
        return observe(action, output, System.currentTimeMillis());
    }

    /** Package-visible clock seam keeps stall handling deterministic in desktop tests. */
    public String observe(String action, String output, long nowMs) {
        return NativeCore.callString(
                "runtime.router", "runGuardObserve", nativeHandle, action, output, nowMs);
    }

    public String stalledJobWaitRedirect(String action) {
        return NativeCore.callString(
                "runtime.router", "runGuardStalledJobWaitRedirect", nativeHandle, action);
    }

    public String backgroundJobPollRedirect(String action) {
        return NativeCore.callString(
                "runtime.router", "runGuardBackgroundJobPollRedirect", nativeHandle, action);
    }

    public String emptyEvidenceRedirect(String action) {
        return NativeCore.callString(
                "runtime.router", "runGuardEmptyEvidenceRedirect", nativeHandle, action);
    }

    public String reAskRedirect(String action) {
        return NativeCore.callString(
                "runtime.router", "runGuardReAskRedirect", nativeHandle, action);
    }
}

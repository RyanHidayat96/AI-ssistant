package com.aissistant.app;

import com.aissistant.core.NativeCore;

import java.io.File;

/** Thin JNI facade backed by {@code aissistant-execution} for storage accounting & selective cleanup. */
final class StorageMaintenance {
    private StorageMaintenance() { }

    static long managedBytes(File filesDir) {
        if (filesDir == null) return 0L;
        return NativeCore.callLong("execution.storage", "managedBytes", filesDir.getPath());
    }

    /** Keeps active session directory plus durable learnings/tool route records in memory root. */
    static long clearHistoricalEvidence(File filesDir, String activeSessionId) {
        if (filesDir == null) return 0L;
        return NativeCore.callLong(
                "execution.storage", "clearHistoricalEvidence",
                filesDir.getPath(),
                activeSessionId == null ? "" : activeSessionId);
    }

    /** Deletes local renderer/cache material only. Never touches tools or durable run state. */
    static long clearCache(File filesDir) {
        if (filesDir == null) return 0L;
        return NativeCore.callLong("execution.storage", "clearCache", filesDir.getPath());
    }

    /** Export staging is separate from shared tools and from current session evidence. */
    static long clearSessionExports(File filesDir) {
        if (filesDir == null) return 0L;
        return NativeCore.callLong("execution.storage", "clearSessionExports", filesDir.getPath());
    }

    static long sizeOf(File file) {
        if (file == null) return 0L;
        return NativeCore.callLong("execution.storage", "sizeOf", file.getPath());
    }

    static String human(long bytes) {
        return NativeCore.callString("execution.storage", "humanBytes", bytes);
    }
}

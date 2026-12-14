package com.aissistant.app;

import rustanything.AissistantCoreNative;

import java.io.File;

/** Thin JNI facade over Rust {@code agent-domain-rs} device tool-route memory. */
final class ToolMemory {
    private static final int MAX_SUMMARY_ROUTES = 18;
    private static final int MAX_SUMMARY_CHARS = 1800;

    private ToolMemory() { }

    static void recordProbe(File filesDir, String probe) {
        if (filesDir == null || probe == null || probe.trim().isEmpty()) return;
        AissistantCoreNative.invoke(
                "agent-domain-rs", "toolMemoryRecordProbe", void.class,
                filesDir.getAbsolutePath(), probe);
    }

    static String summary(File filesDir) {
        return summaryWithLimits(filesDir, MAX_SUMMARY_ROUTES, MAX_SUMMARY_CHARS,
                "KNOWN TOOL MEMORY (device-scoped routes observed in earlier probes; "
                        + "call agent_tool_require before use and re-probe only if that route fails):");
    }

    static String compactSummary(File filesDir, int maxRoutes, int maxChars) {
        return summaryWithLimits(filesDir, maxRoutes, maxChars, "CACHED TOOLS:");
    }

    private static String summaryWithLimits(File filesDir, int maxRoutes, int maxChars, String header) {
        if (filesDir == null || maxRoutes <= 0 || maxChars <= 0) return "";
        return AissistantCoreNative.callString(
                "agent-domain-rs", "toolMemorySummary",
                filesDir.getAbsolutePath(), maxRoutes, maxChars, header);
    }

    static String list(File filesDir, int page) {
        if (filesDir == null) return "Downloaded tools unavailable.";
        return AissistantCoreNative.callString(
                "agent-domain-rs", "toolMemoryList", filesDir.getAbsolutePath(), page);
    }

    static int count(File filesDir) {
        if (filesDir == null) return 0;
        return AissistantCoreNative.callInt(
                "agent-domain-rs", "toolMemoryCount", filesDir.getAbsolutePath());
    }

    static void clear(File filesDir) {
        if (filesDir == null) return;
        AissistantCoreNative.invoke(
                "agent-domain-rs", "toolMemoryClear", void.class, filesDir.getAbsolutePath());
    }
}

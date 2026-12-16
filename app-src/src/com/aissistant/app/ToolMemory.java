package com.aissistant.app;

import com.aissistant.core.NativeCore;

import java.io.File;

/** Thin JNI facade over Rust {@code aissistant-agent} device tool-route memory. */
final class ToolMemory {
    private static final int MAX_SUMMARY_ROUTES = 18;
    private static final int MAX_SUMMARY_CHARS = 1800;

    private ToolMemory() { }

    static void recordProbe(File filesDir, String probe) {
        if (filesDir == null || probe == null || probe.trim().isEmpty()) return;
        NativeCore.invoke(
                "agent.domain", "toolMemoryRecordProbe", void.class,
                filesDir.getAbsolutePath(), probe);
    }

    static String summary(File filesDir) {
        return summary(filesDir, true);
    }

    static String summary(File filesDir, boolean hasRoot) {
        return summaryWithLimits(filesDir, MAX_SUMMARY_ROUTES, MAX_SUMMARY_CHARS,
                "KNOWN TOOL MEMORY (device-scoped routes observed in earlier probes; "
                        + "call agent_tool_require before use and re-probe only if that route fails):",
                hasRoot);
    }

    static String compactSummary(File filesDir, int maxRoutes, int maxChars) {
        return compactSummary(filesDir, maxRoutes, maxChars, true);
    }

    static String compactSummary(File filesDir, int maxRoutes, int maxChars, boolean hasRoot) {
        return summaryWithLimits(filesDir, maxRoutes, maxChars, "CACHED TOOLS:", hasRoot);
    }

    private static String summaryWithLimits(File filesDir, int maxRoutes, int maxChars,
                                            String header, boolean hasRoot) {
        if (filesDir == null || maxRoutes <= 0 || maxChars <= 0) return "";
        return NativeCore.callString(
                "agent.domain", "toolMemorySummary",
                filesDir.getAbsolutePath(), maxRoutes, maxChars, header, hasRoot);
    }

    static String list(File filesDir, int page) {
        if (filesDir == null) return "Downloaded tools unavailable.";
        return NativeCore.callString(
                "agent.domain", "toolMemoryList", filesDir.getAbsolutePath(), page);
    }

    static int count(File filesDir) {
        if (filesDir == null) return 0;
        return NativeCore.callInt(
                "agent.domain", "toolMemoryCount", filesDir.getAbsolutePath());
    }

    static void clear(File filesDir) {
        if (filesDir == null) return;
        NativeCore.invoke(
                "agent.domain", "toolMemoryClear", void.class, filesDir.getAbsolutePath());
    }
}

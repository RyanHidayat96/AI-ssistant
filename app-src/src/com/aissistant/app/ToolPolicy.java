package com.aissistant.app;

/** Shared, Android-free command policy for persistent tool reuse and artifact routing. */
public final class ToolPolicy {
    private ToolPolicy() { }

    public static boolean usesToolInventory(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean("execution.tool_policy", "usesToolInventory", cmd);
    }

    /**
     * Directly scanning runtime/cache directories to find an executable loses remembered routes,
     * misses wrapper compatibility, and repeatedly burns tool steps. The resolver is generic: it
     * checks remembered, registered and live paths without hard-coding a specific tool name.
     */
    public static boolean manualToolRouteDiscovery(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean("execution.tool_policy", "manualToolRouteDiscovery", cmd);
    }

    public static boolean toolAcquisitionAttempt(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean("execution.tool_policy", "toolAcquisitionAttempt", cmd);
    }

    /** Blocks direct in-place overwrites or deletions of installed APKs under `/data/app/`. */
    public static boolean liveInstalledApkOverwrite(String cmd) {
        return liveInstalledApkOverwrite(cmd, null);
    }

    /** Blocks direct in-place overwrites or deletions of installed APKs under `/data/app/`. */
    public static boolean liveInstalledApkOverwrite(String cmd, java.util.List<String> trackedVars) {
        if (cmd == null || cmd.isEmpty()) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "liveInstalledApkOverwrite", cmd, trackedVars);
    }

    /** Tracks shell variables assigned to `/data/app/` paths across commands in one session shell. */
    public static java.util.List<String> updateLiveApkVars(
            String cmd, java.util.List<String> trackedVars) {
        if (cmd == null || cmd.isEmpty()) {
            return trackedVars == null
                    ? java.util.Collections.emptyList()
                    : new java.util.ArrayList<>(trackedVars);
        }
        return com.aissistant.core.NativeCore.callStringList(
                "execution.tool_policy", "updateLiveApkVars", cmd, trackedVars);
    }

    /**
     * Rejects plainly malformed helper invocations before a shell runs. Quoted or computed values
     * remain checked by the helper itself, which is the authoritative boundary at download time.
     */
    static String toolAcquisitionIntegrityError(String cmd) {
        if (cmd == null || cmd.isEmpty()) return "";
        return com.aissistant.core.NativeCore.callString(
                "execution.tool_policy", "toolAcquisitionIntegrityError", cmd);
    }

    /** Extract only a simple executable name from a shell diagnostic; paths and prose are never commands. */
    public static String unavailableExecutable(String output) {
        if (output == null || output.isEmpty()) return "";
        return com.aissistant.core.NativeCore.callString(
                "execution.tool_policy", "unavailableExecutable", output);
    }

    /** Syntax/argument errors mean the submitted shell unit must be simplified before more work. */
    public static boolean commandProtocolFailure(String command, String output) {
        if (command == null || output == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "commandProtocolFailure", command, output);
    }
    /** After a target UI gate is visible, block metadata/inventory detours but allow source materialization. */
    public static boolean postBaselineArtifactDetour(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "postBaselineArtifactDetour", cmd);
    }

    /** A decompiler/disassembler creates the source branch demanded by the UI gate; it is not inventory. */
    public static boolean directSourceTransformation(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "directSourceTransformation", cmd);
    }

    /** Copying the known APK into the session workspace is staging, not analysis, when it stands alone. */
    public static boolean targetArtifactStagingOnly(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "targetArtifactStagingOnly", cmd);
    }

    /**
     * Extracting only DEX files is bounded source materialization for a following disassembler.
     * A trailing listing on the extracted directory is part of the same step, not inventory detour,
     * so each pipeline segment is judged on its own instead of the whole command string.
     */
    public static boolean directDexExtraction(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "directDexExtraction", cmd);
    }

    /**
     * A broad transformation with a long budget can consume device resources for many minutes.
     * It needs an explicit, evidence-backed decision question before it starts; ordinary builds
     * and small reads remain unaffected.
     */
    public static boolean expensiveArtifactMaterialization(String cmd) {
        if (cmd == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "expensiveArtifactMaterialization", cmd);
    }

    /**
     * A checkpoint is a plan only when it can constrain the next expensive operation.  A bare
     * note such as "investigating" used to satisfy the heavy-job gate while contributing no
     * decision, so the agent could still start a long transformation without a useful stop point.
     */
    public static boolean focusedJobPlanSatisfied(String checkpoint) {
        if (checkpoint == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.tool_policy", "focusedJobPlanSatisfied", checkpoint);
    }
}



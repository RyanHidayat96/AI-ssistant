package com.aissistant.app;

import com.aissistant.app.execution.ToolSourceRegistry;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /**
     * Rejects plainly malformed helper invocations before a shell runs. Quoted or computed values
     * remain checked by the helper itself, which is the authoritative boundary at download time.
     */
    static String toolAcquisitionIntegrityError(String cmd) {
        if (cmd == null) return "";
        Matcher setup = Pattern.compile("(?:^|[;&\\n]\\s*)agent_tool_setup\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)(?:\\s+(\\S+))?")
                .matcher(cmd);
        if (setup.find()) {
            if (setup.group(5) == null) return ToolWorkspaceError.integrityRequired();
            ToolSourceRegistry.Validation result = ToolSourceRegistry.validate(
                    setup.group(1), setup.group(2), setup.group(4), setup.group(5));
            return result.allowed ? "" : ToolWorkspaceError.from(result);
        }
        Matcher known = Pattern.compile("(?:^|[;&\\n]\\s*)agent_tool_acquire_known\\s+(\\S+)(?:\\s+(\\S+))?(?:\\s+(\\S+))?(?:\\s+(\\S+))?")
                .matcher(cmd);
        if (known.find() && known.group(4) == null) return ToolWorkspaceError.integrityRequired();
        Matcher apk = Pattern.compile("(?:^|[;&\\n]\\s*)agent_app_install\\s+(\\S+)\\s+(\\S+)(?:\\s+(\\S+))?")
                .matcher(cmd);
        if (apk.find()) {
            if (apk.group(3) == null) return ToolWorkspaceError.integrityRequired();
            ToolSourceRegistry.Validation result = ToolSourceRegistry.validateApkSource(
                    apk.group(1), apk.group(2), apk.group(3));
            return result.allowed ? "" : ToolWorkspaceError.from(result);
        }
        return "";
    }

    /** Small bridge keeps policy package-local while source registry stays Android-free. */
    private static final class ToolWorkspaceError {
        static String integrityRequired() {
            return "[TOOL ERROR: INTEGRITY_REQUIRED - obtain official SHA-256, then use verified tool setup]";
        }

        static String from(ToolSourceRegistry.Validation result) {
            return "[TOOL ERROR: " + result.code + " - " + result.message + "]";
        }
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



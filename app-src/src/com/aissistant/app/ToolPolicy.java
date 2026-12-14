package com.aissistant.app;

import com.aissistant.app.execution.ShellCommandShape;
import com.aissistant.app.execution.ToolSourceRegistry;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared, Android-free command policy for persistent tool reuse and artifact routing. */
public final class ToolPolicy {
    private static final Pattern MISSING_EXECUTABLE = Pattern.compile(
            "(?im)(?:^|\\s)(?:(?:/bin/)?(?:sh|bash):\\s*)?([A-Za-z][A-Za-z0-9._+-]{0,80}):\\s*"
                    + "(?:not found|inaccessible or not found|command not found)");
    private static final Pattern MISSING_PATH_EXEC = Pattern.compile(
            "(?im)(?:^|\\s)(?:(?:/bin/)?(?:sh|bash):\\s*)(/[^\\s:]+):\\s*(?:not found|no such file or directory|inaccessible or not found)");

    private ToolPolicy() { }

    public static boolean usesToolInventory(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean("app-tool-policy-rs", "usesToolInventory", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        return c.contains("agent_tool_list") || c.contains("agent_tool_find")
                || c.contains("agent_tool_resolve") || c.contains("agent_tool_acquire")
                || c.contains("agent_tool_setup")
                || c.contains("tool-index.tsv") || c.contains("agent-tools.md")
                || c.contains("tool-candidates.tsv");
    }

    /**
     * Directly scanning runtime/cache directories to find an executable loses remembered routes,
     * misses wrapper compatibility, and repeatedly burns tool steps. The resolver is generic: it
     * checks remembered, registered and live paths without hard-coding a specific tool name.
     */
    public static boolean manualToolRouteDiscovery(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean("app-tool-policy-rs", "manualToolRouteDiscovery", cmd);
        }
        if (cmd == null || usesToolInventory(cmd)) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        boolean runtimeOrCache = c.contains("/data_mirror/") || c.contains("/data/data/")
                || c.contains("/data/user/") || c.contains("/files/usr")
                || c.contains("/tools/shared") || c.contains("/tools/bin") || c.contains("$tools/");
        if (!runtimeOrCache) return false;
        boolean discovery = c.matches("(?s).*\\b(?:ls|find|which|whereis|type|command\\s+-v)\\b.*");
        boolean executableRoute = c.contains("/bin/") || c.contains("/lib/jvm")
                || c.contains("/shared/") || c.contains("*.jar") || c.contains("-name '*")
                || c.contains("-iname '*");
        return discovery && executableRoute;
    }

    public static boolean toolAcquisitionAttempt(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean("app-tool-policy-rs", "toolAcquisitionAttempt", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        boolean installer = c.matches("(?s).*\\b(pkg|apt|apt-get|pip|pip3|npm|gem|go)\\s+install\\b.*");
        boolean downloader = c.matches("(?s).*\\b(curl|wget|aria2c)\\b.*");
        if (!installer && !downloader) return false;
        if (installer) return true;
        return c.matches("(?s).*\\b(jdk|java|python|node|apktool|jadx|smali|baksmali|frida|apksigner|zipalign|android-sdk|gradle|nmap|tcpdump)\\b.*");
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
        if (rustanything.AissistantCoreNative.canUseNative(output)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-tool-policy-rs", "unavailableExecutable", output);
        }
        if (output == null || output.isEmpty()) return "";
        Matcher matcher = MISSING_EXECUTABLE.matcher(output);
        if (matcher.find()) {
            String name = matcher.group(1).toLowerCase(Locale.ENGLISH);
            if (!"file".equals(name) && !"directory".equals(name) && !"command".equals(name)
                    && !"target".equals(name) && !name.contains("/")) {
                return name;
            }
        }
        Matcher pathMatcher = MISSING_PATH_EXEC.matcher(output);
        if (pathMatcher.find()) {
            String value = pathMatcher.group(1);
            int slash = value.lastIndexOf('/');
            String name = slash >= 0 ? value.substring(slash + 1).toLowerCase(Locale.ENGLISH) : value.toLowerCase(Locale.ENGLISH);
            if (name.endsWith(".sh")) name = name.substring(0, name.length() - 3);
            if (!"file".equals(name) && !"directory".equals(name) && !"command".equals(name)
                    && !"target".equals(name) && !name.contains("/")) {
                return name;
            }
        }
        return "";
    }

    /** Syntax/argument errors mean the submitted shell unit must be simplified before more work. */
    public static boolean commandProtocolFailure(String command, String output) {
        if (rustanything.AissistantCoreNative.canUseNative(command, output)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "commandProtocolFailure", command, output);
        }
        if (command == null || output == null) return false;
        String low = output.toLowerCase(Locale.ENGLISH);
        if (!(low.contains("unknown option") || low.contains("incorrect arguments")
                || low.contains("please specify input file") || low.contains("bad option"))) return false;
        String script = command.trim();
        return script.indexOf('\n') >= 0 || script.indexOf('\r') >= 0
                || script.contains(";") || script.contains("&&") || script.contains("||");
    }
    /** After a target UI gate is visible, block metadata/inventory detours but allow source materialization. */
    public static boolean postBaselineArtifactDetour(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "postBaselineArtifactDetour", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        if (directSourceTransformation(c) || targetArtifactStagingOnly(c) || directDexExtraction(c)) return false;
        if (isSourceQuery(c)) return false;
        for (String segment : c.split("[;|&\\n]")) {
            String s = segment.trim();
            if (s.isEmpty()) continue;
            if (s.matches("(?s).*\\b(aapt|aapt2|zipinfo|readelf|strings|sha(?:1|256)?sum|md5sum|file)\\b.*")) return true;
            if (s.matches("(?s).*\\bunzip\\s+-l\\b.*")) return true;
            if (s.matches("(?s).*\\bunzip\\b.*\\.apk\\b.*")) return true;
            if (s.matches("(?s).*\\bcp\\b.*\\.apk\\b.*")) return true;
            if ((s.contains("$tools") || s.contains("/tools/")) && s.matches("(?s).*\\b(ls|find|cat)\\b.*")) return true;
        }
        return false;
    }

    /** A bounded query over already-materialized source is the work, not metadata inventory. */
    private static boolean isSourceQuery(String c) {
        boolean source = c.contains("/sources") || c.contains("jadxout") || c.contains("$wd/dec")
                || c.contains(".smali") || c.contains(".java") || c.contains("/smali");
        if (!source) return false;
        return c.matches("(?s).*\\b(grep|rg|sed|awk)\\b.*")
                && !c.matches("(?s).*\\b(aapt|aapt2|zipinfo|readelf|strings\\s+[^;|]*\\.(?:apk|dex|so)|sha(?:1|256)?sum|md5sum)\\b.*");
    }

    /** A decompiler/disassembler creates the source branch demanded by the UI gate; it is not inventory. */
    public static boolean directSourceTransformation(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "directSourceTransformation", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        return c.matches("(?s).*\\b(?:apktool(?:\\.jar)?|baksmali)\\b.*(?:^|\\s)d(?:\\s|$).*")
                || c.matches("(?s).*\\bjadx(?:\\.cli\\.jadxcli)?\\b.*\\s-d(?:\\s|$).*");
    }

    /** Copying the known APK into the session workspace is staging, not analysis, when it stands alone. */
    public static boolean targetArtifactStagingOnly(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "targetArtifactStagingOnly", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        if (!c.matches("(?s).*\\bcp\\b.*\\.apk\\b.*")) return false;
        if (c.matches("(?s).*\\b(unzip|zipinfo|aapt|aapt2|jadx|apktool|baksmali|strings|readelf|objdump|xxd|hexdump|file|sha(?:1|256)?sum|md5sum|grep|rg|find|ls)\\b.*")) return false;
        return c.contains("$wd") || c.matches("(?s).*\\s(?:\\./)?[^\\s;|&]+\\.apk\\b.*")
                || c.contains("/proc/1/root/data/app/") || c.contains("/data/app/");
    }

    /**
     * Extracting only DEX files is bounded source materialization for a following disassembler.
     * A trailing listing on the extracted directory is part of the same step, not inventory detour,
     * so each pipeline segment is judged on its own instead of the whole command string.
     */
    public static boolean directDexExtraction(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "directDexExtraction", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        boolean unzipApk = false;
        for (String segment : c.split("[;|&\\n]")) {
            String s = segment.trim();
            if (s.isEmpty()) continue;
            if (s.matches("(?s).*\\bunzip\\b.*\\.apk\\b.*")) {
                if (s.matches("(?s).*\\bunzip\\s+-l\\b.*") || s.matches("(?s).*\\b(zipinfo|aapt|aapt2|strings|readelf|file|sha(?:1|256)?sum|md5sum)\\b.*"))
                    return false;
                if (!(s.contains("classes.dex") || s.contains("classes*.dex")
                        || s.matches("(?s).*classes[0-9]+\\.dex.*"))) return false;
                unzipApk = true;
                continue;
            }
            // Any segment that leaves the extracted DEX set and inspects something else defeats the route.
            if (s.matches("(?s).*\\b(unzip|zipinfo|aapt|aapt2|strings|readelf|objdump|xxd|hexdump|file|sha(?:1|256)?sum|md5sum)\\b.*")
                    || s.matches("(?s).*\\b(unzip\\s+-l|zipinfo)\\b.*")) return false;
        }
        return unzipApk;
    }

    /**
     * A broad transformation with a long budget can consume device resources for many minutes.
     * It needs an explicit, evidence-backed decision question before it starts; ordinary builds
     * and small reads remain unaffected.
     */
    public static boolean expensiveArtifactMaterialization(String cmd) {
        if (rustanything.AissistantCoreNative.canUseNative(cmd)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "expensiveArtifactMaterialization", cmd);
        }
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ENGLISH);
        boolean transform = directSourceTransformation(c)
                || c.matches("(?s).*\\b(?:decompile|disassembl|decode)\\b.*");
        if (!transform) return false;
        boolean longBudget = c.matches("(?s).*\\btimeout\\s+(?:[6-9]\\d\\d|[1-9]\\d{3,})\\b.*");
        boolean largeHeap = c.matches("(?s).*\\b-xmx(?:[2-9]g|[2-9]\\d{3,}m)\\b.*");
        boolean parallel = c.matches("(?s).*--threads(?:-count)?\\s+[2-9]\\b.*");
        boolean background = ShellCommandShape.hasBackgroundProcess(cmd);
        return longBudget || largeHeap || parallel || background;
    }

    /**
     * A checkpoint is a plan only when it can constrain the next expensive operation.  A bare
     * note such as "investigating" used to satisfy the heavy-job gate while contributing no
     * decision, so the agent could still start a long transformation without a useful stop point.
     */
    public static boolean focusedJobPlanSatisfied(String checkpoint) {
        if (rustanything.AissistantCoreNative.canUseNative(checkpoint)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-tool-policy-rs", "focusedJobPlanSatisfied", checkpoint);
        }
        if (checkpoint == null) return false;
        String c = checkpoint.trim().toLowerCase(Locale.ENGLISH);
        if (c.length() < 100) return false;
        return containsAny(c, "observed", "evidence", "fact", "current state")
                && containsAny(c, "hypothesis", "hypothesize", "suspect")
                && containsAny(c, "decision", "decide", "distinguish")
                && containsAny(c, "completion", "signal", "verify", "verification", "expected result")
                && containsAny(c, "smaller", "bounded", "narrow", "why not", "cannot answer");
    }

    private static boolean containsAny(String text, String... phrases) {
        if (text == null) return false;
        for (String phrase : phrases) if (text.contains(phrase)) return true;
        return false;
    }
}



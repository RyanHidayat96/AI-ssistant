package com.aissistant.app.execution;

import com.aissistant.core.NativeCore;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared shell workspace bootstrap, sandbox checks, background job registry, and tool-resolution contract. */
public final class ToolWorkspace {
    private ToolWorkspace() {}

    public static final int HEAD_TRUNCATION_LIMIT = 1500;
    public static final int TAIL_TRUNCATION_LIMIT = 2500;

    public static String normalizeKnownToolInvocation(String command) {
        if (command == null || command.isEmpty()) return command == null ? "" : command;
        return NativeCore.callString("execution.workspace", "normalizeKnownToolInvocation", command);
    }

    public static String bootstrap(String wd, String tools) {
        return NativeCore.callString(
                "execution.workspace", "bootstrap",
                wd == null ? "" : wd,
                tools == null ? "" : tools);
    }

    /**
     * Definitions appended after the bootstrap replace only resolver helpers. {@code command -v}
     * reports shell functions too; accepting that result made wrappers resolve to themselves and
     * recurse.
     */
    public static String resolverOverrides() {
        return NativeCore.callString("execution.workspace", "resolverOverrides");
    }

    public static String truncateOutput(String text) {
        if (text == null) return "";
        return NativeCore.callString("execution.workspace", "truncateOutput", text);
    }

    public static String truncateOutputWithLimits(String text, int headLimit, int tailLimit) {
        if (text == null) return "";
        return NativeCore.callString(
                "execution.workspace", "truncateOutputWithLimits", text, headLimit, tailLimit);
    }

    /** Preflight validation result for shell commands before execution. */
    public static final class PreflightResult {
        public final boolean allowed;
        public final String reason;

        public PreflightResult(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason == null ? "" : reason;
        }

        public static PreflightResult allow() { return new PreflightResult(true, ""); }
        public static PreflightResult block(String reason) { return new PreflightResult(false, reason); }
    }

    public static PreflightResult validateShellPreflight(String command) {
        String raw = NativeCore.callString("execution.workspace", "validateShellPreflight", command);
        try {
            JSONObject obj = new JSONObject(raw);
            return new PreflightResult(obj.optBoolean("allowed", false), obj.optString("reason", ""));
        } catch (Exception e) {
            return PreflightResult.block("Preflight parse failure: " + e.getMessage());
        }
    }

    public static String formatToolError(String code, String message, String recoveryHint) {
        return NativeCore.callString(
                "execution.workspace", "formatToolError",
                code == null ? "" : code,
                message == null ? "" : message,
                recoveryHint == null ? "" : recoveryHint);
    }

    public static boolean isPathContained(File root, File candidate) {
        if (root == null || candidate == null) return false;
        return NativeCore.callBoolean(
                "execution.workspace", "isPathContained", root.getPath(), candidate.getPath());
    }

    private static IOException unwrapIo(RuntimeException e) throws FileNotFoundException {
        String m = e.getMessage();
        if (m != null && m.startsWith("FileNotFoundException: ")) {
            throw new FileNotFoundException(m.substring("FileNotFoundException: ".length()));
        }
        if (m != null && m.startsWith("IOException: ")) {
            return new IOException(m.substring("IOException: ".length()));
        }
        throw e;
    }

    public static File createScratchDirectory(File baseDir, String runId) throws IOException {
        try {
            String path = NativeCore.callString(
                    "execution.workspace", "createScratchDirectory",
                    baseDir == null ? null : baseDir.getPath(), runId);
            return new File(path);
        } catch (RuntimeException e) {
            throw unwrapIo(e);
        }
    }

    public static File safeResolve(File root, String relativePath) throws IOException {
        try {
            String path = NativeCore.callString(
                    "execution.workspace", "safeResolve",
                    root == null ? null : root.getPath(), relativePath);
            return new File(path);
        } catch (RuntimeException e) {
            throw unwrapIo(e);
        }
    }

    public static byte[] safeReadFile(File root, String relativePath, int maxBytes) throws IOException {
        try {
            String b64 = NativeCore.callString(
                    "execution.workspace", "safeReadFileB64",
                    root == null ? null : root.getPath(), relativePath, maxBytes);
            return Base64.getDecoder().decode(b64);
        } catch (RuntimeException e) {
            throw unwrapIo(e);
        }
    }

    public static void safeWriteFile(File root, String relativePath, byte[] content) throws IOException {
        String b64 = content == null ? "" : Base64.getEncoder().encodeToString(content);
        try {
            NativeCore.invoke(
                    "execution.workspace", "safeWriteFileB64", void.class,
                    root == null ? null : root.getPath(), relativePath, b64);
        } catch (RuntimeException e) {
            throw unwrapIo(e);
        }
    }

    public static boolean safeDelete(File root, String relativePath) throws IOException {
        try {
            return NativeCore.callBoolean(
                    "execution.workspace", "safeDelete",
                    root == null ? null : root.getPath(), relativePath);
        } catch (RuntimeException e) {
            throw unwrapIo(e);
        }
    }

    /** Managed background job tracking. */
    public static final class BackgroundJob {
        public final int pid;
        public final String tag;
        public final long startedAtMs;
        public final String logPath;

        public BackgroundJob(int pid, String tag, long startedAtMs, String logPath, boolean ignoredActive) {
            this.pid = pid;
            this.tag = tag == null ? "" : tag;
            this.startedAtMs = startedAtMs;
            this.logPath = logPath == null ? "" : logPath;
        }

        public boolean isActive() {
            return NativeCore.callBoolean("execution.workspace", "isJobActive", pid);
        }

        public void markTerminated() {
            NativeCore.invoke("execution.workspace", "markJobTerminated", void.class, pid);
        }
    }

    private static BackgroundJob parseJob(JSONObject obj) {
        if (obj == null) return null;
        return new BackgroundJob(
                obj.optInt("pid", 0),
                obj.optString("tag", ""),
                obj.optLong("startedAtMs", 0L),
                obj.optString("logPath", ""),
                obj.optBoolean("active", false));
    }

    public static BackgroundJob registerJob(int pid, String tag, String logPath) {
        String raw = NativeCore.callString(
                "execution.workspace", "registerJob", pid, tag, System.currentTimeMillis(), logPath);
        try {
            return parseJob(new JSONObject(raw));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static BackgroundJob getJob(int pid) {
        String raw = NativeCore.callString("execution.workspace", "getJob", pid);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return parseJob(new JSONObject(raw));
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isJobActive(int pid) {
        return NativeCore.callBoolean("execution.workspace", "isJobActive", pid);
    }

    public static void markJobTerminated(int pid) {
        NativeCore.invoke("execution.workspace", "markJobTerminated", void.class, pid);
    }

    public static List<BackgroundJob> listJobs() {
        List<BackgroundJob> out = new ArrayList<>();
        String raw = NativeCore.callString("execution.workspace", "listJobs");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                BackgroundJob job = parseJob(arr.optJSONObject(i));
                if (job != null) out.add(job);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static void clearJobs() {
        NativeCore.invoke("execution.workspace", "clearJobs", void.class);
    }

    public static String lifecycleExtensions() {
        return NativeCore.callString("execution.workspace", "lifecycleExtensions");
    }
}

package com.aissistant.app.execution;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

/**
 * Thin JNI facade over Rust {@code aissistant-execution} NIO file tools with root ShellBridge support.
 */
public final class LocalFileTools {

    public interface ShellBridge {
        boolean hasRoot();
        String runShell(String command, int timeoutSec);
    }

    public static final int DEFAULT_READ_LIMIT = 200;
    public static final int MAX_READ_LINE_CHARS = 500;
    public static final int MAX_READ_TOTAL_CHARS = 12000;
    public static final int MAX_GLOB_RESULTS = 100;
    public static final int MAX_GREP_MATCHES = 80;
    private static final int DEFAULT_SHELL_TIMEOUT_SEC = 15;

    private LocalFileTools() {}

    public static File resolvePath(String rawPath, File workDir) {
        String resolved = NativeCore.callString(
                "execution.fuzzy", "resolvePath",
                rawPath, workDir == null ? null : workDir.getAbsolutePath());
        return new File(resolved);
    }

    public static String readFile(String rawPath, int offset, int limit,
                                  File workDir, ShellBridge shell) throws IOException {
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        String raw = NativeCore.callString(
                "execution.fuzzy", "readFileDirect", rawPath, offset, limit, wd);
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "invalid argument"));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            int startLine = offset <= 0 ? 1 : offset;
            int maxLines = limit <= 0 ? DEFAULT_READ_LIMIT : Math.min(limit, 500);
            return readViaRootShell(new File(res.optString("resolvedPath", rawPath)), startLine, maxLines, shell);
        }
        throw new IOException(res.optString("error", "Failed to read file"));
    }

    public static String writeFile(String rawPath, String content, File workDir,
                                   FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        long snapH = snapshots != null ? snapshots.nativeHandle() : 0L;
        String safeContent = content == null ? "" : content;
        String raw = NativeCore.callString(
                "execution.fuzzy", "writeFileDirect", rawPath, safeContent, wd, snapH);
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "invalid argument"));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            File target = new File(res.optString("resolvedPath", rawPath));
            String snapId = res.optString("snapId", "");
            boolean existed = res.optBoolean("existed", false);
            if (existed && snapId.isEmpty() && snapshots != null) {
                String b64Prior = shell.runShell("base64 " + shellQuote(target.getAbsolutePath()) + " 2>/dev/null", DEFAULT_SHELL_TIMEOUT_SEC);
                if (b64Prior != null && !b64Prior.trim().isEmpty()) {
                    try {
                        byte[] priorBytes = Base64.getDecoder().decode(b64Prior.replaceAll("\\s+", ""));
                        snapId = snapshots.captureBeforeWrite(target.getAbsolutePath(), true, priorBytes);
                    } catch (Throwable ignored) { }
                }
            }
            byte[] data = safeContent.getBytes(StandardCharsets.UTF_8);
            writeViaRootShell(target, data, shell);
            int lines = safeContent.isEmpty() ? 0 : safeContent.split("\n", -1).length;
            String out = (existed ? "Overwrote " : "Created ") + target.getAbsolutePath()
                    + " (" + lines + " lines, " + data.length + " bytes)";
            return snapId.isEmpty() ? out : out + " [snapshot=" + snapId + "]";
        }
        throw new IOException(res.optString("error", "Failed to write file"));
    }

    public static String editFile(String rawPath, String oldString, String newString,
                                  boolean replaceAll, File workDir,
                                  FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        long snapH = snapshots != null ? snapshots.nativeHandle() : 0L;
        String raw = NativeCore.callString(
                "execution.fuzzy", "editFileDirect",
                rawPath, oldString, newString, replaceAll, wd, snapH);
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "invalid edit"));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            File target = new File(res.optString("resolvedPath", rawPath));
            if (res.has("updatedB64")) {
                writeViaRootShell(target, Base64.getDecoder().decode(res.optString("updatedB64", "")), shell);
                String snapId = res.optString("snapId", "");
                return ("Edited " + target.getAbsolutePath()
                        + " [strategy=" + res.optString("strategy") + ", line=" + res.optInt("matchLine", -1)
                        + (snapId.isEmpty() ? "" : ", snapshot=" + snapId) + "]\n"
                        + res.optString("diffPreview")).trim();
            }
            String current = shell.runShell(
                    "p=" + shellQuote(target.getAbsolutePath()) + "; "
                            + "if [ -d \"$p\" ]; then echo \"__AISS_DIR__\"; "
                            + "elif [ ! -e \"$p\" ]; then echo \"__AISS_MISSING__\"; "
                            + "else cat \"$p\" && echo \"__AISS_CAT_OK__\"; fi",
                    DEFAULT_SHELL_TIMEOUT_SEC);
            if (current == null || current.contains("__AISS_MISSING__")) {
                throw new IOException("File not found: " + target.getAbsolutePath()
                        + ". Use write_file to create it instead of edit_file.");
            }
            if (current.contains("__AISS_DIR__")) {
                throw new IOException("Path is a directory: " + target.getAbsolutePath());
            }
            int okMark = current.lastIndexOf("__AISS_CAT_OK__");
            if (okMark < 0) {
                throw new IOException("Failed to read via root: " + target.getAbsolutePath());
            }
            current = current.substring(0, okMark);
            byte[] rawBytes = current.getBytes(StandardCharsets.UTF_8);
            if (isLikelyBinary(rawBytes)) throw new IOException("Cannot edit binary file: " + target.getAbsolutePath());
            FuzzyEditReplacer.ReplaceResult fr = FuzzyEditReplacer.replace(current, oldString, newString, replaceAll);
            if (!fr.ok) throw new IllegalArgumentException("edit_file failed on " + target.getAbsolutePath() + ": " + fr.error);
            String snapId = snapshots != null ? snapshots.captureBeforeWrite(target.getAbsolutePath(), true, rawBytes) : "";
            writeViaRootShell(target, fr.updatedContent.getBytes(StandardCharsets.UTF_8), shell);
            return ("Edited " + target.getAbsolutePath()
                    + " [strategy=" + fr.strategy + ", line=" + fr.matchLine
                    + (snapId.isEmpty() ? "" : ", snapshot=" + snapId) + "]\n" + fr.diffPreview).trim();
        }
        throw new IOException(res.optString("error", "Failed to edit file"));
    }

    public static String revertFile(String rawPath, File workDir,
                                    FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        if (snapshots == null) throw new IllegalStateException("Snapshot store unavailable.");
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        String raw = NativeCore.callString(
                "execution.fuzzy", "revertFileDirect", rawPath, wd, snapshots.nativeHandle());
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_state".equals(status)) throw new IllegalStateException(res.optString("error", "Snapshot store unavailable."));
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "No snapshot found."));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            String path = res.optString("resolvedPath", "");
            String snapId = res.optString("snapId", "");
            if (!res.optBoolean("existedBefore", false)) {
                shell.runShell("rm -f " + shellQuote(path), DEFAULT_SHELL_TIMEOUT_SEC);
                return "Reverted creation (deleted " + path + ") [snapshot=" + snapId + "]";
            }
            byte[] prior = Base64.getDecoder().decode(res.optString("priorB64", ""));
            writeViaRootShell(new File(path), prior, shell);
            return "Reverted " + path + " (" + prior.length + " bytes restored) [snapshot=" + snapId + "]";
        }
        throw new IOException(res.optString("error", "Failed to revert file"));
    }

    public static JSONObject restoreBatchSnapshots(JSONArray snapshots, ShellBridge shell) {
        String raw = NativeCore.callString(
                "execution.fuzzy", "snapshotRestoreBatch",
                snapshots == null ? "[]" : snapshots.toString());
        JSONObject res;
        try {
            res = new JSONObject(raw);
        } catch (Throwable e) {
            res = new JSONObject();
            try {
                res.put("ok", false);
                res.put("restoredCount", 0);
                res.put("deletedCount", 0);
                res.put("errors", new JSONArray().put("Invalid snapshot restore response: " + e.getMessage()));
            } catch (Throwable ignored) { }
            return res;
        }
        JSONArray needsRoot = res.optJSONArray("needsRoot");
        if (needsRoot == null || needsRoot.length() == 0) return res;

        JSONArray restoredFiles = res.optJSONArray("restoredFiles");
        if (restoredFiles == null) restoredFiles = new JSONArray();
        JSONArray deletedFiles = res.optJSONArray("deletedFiles");
        if (deletedFiles == null) deletedFiles = new JSONArray();
        JSONArray errors = res.optJSONArray("errors");
        if (errors == null) errors = new JSONArray();
        int restoredCount = res.optInt("restoredCount", 0);
        int deletedCount = res.optInt("deletedCount", 0);

        for (int i = 0; i < needsRoot.length(); i++) {
            JSONObject item = needsRoot.optJSONObject(i);
            if (item == null) continue;
            String path = item.optString("normalizedPath", "").trim();
            if (path.isEmpty()) continue;
            if (shell == null || !shell.hasRoot()) {
                errors.put("Root required to restore " + path);
                continue;
            }
            boolean existedBefore = item.optBoolean("existedBefore", false);
            try {
                if (!existedBefore) {
                    shell.runShell("rm -f " + shellQuote(path), DEFAULT_SHELL_TIMEOUT_SEC);
                    deletedFiles.put(path);
                    deletedCount++;
                } else {
                    String snapPath = item.optString("snapshotFilePath", "").trim();
                    if (snapPath.isEmpty()) {
                        errors.put("Missing baseline snapshot path for " + path);
                        continue;
                    }
                    byte[] prior = Files.readAllBytes(new File(snapPath).toPath());
                    writeViaRootShell(new File(path), prior, shell);
                    restoredFiles.put(path);
                    restoredCount++;
                }
            } catch (Throwable e) {
                errors.put("Root restore failed for " + path + ": " + e.getMessage());
            }
        }
        try {
            res.put("restoredCount", restoredCount);
            res.put("deletedCount", deletedCount);
            res.put("restoredFiles", restoredFiles);
            res.put("deletedFiles", deletedFiles);
            res.put("errors", errors);
            res.put("ok", errors.length() == 0);
        } catch (Throwable ignored) { }
        return res;
    }

    public static String globFiles(String pattern, String searchPath, File workDir,
                                   ShellBridge shell) throws IOException {
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        String raw = NativeCore.callString(
                "execution.fuzzy", "globFilesDirect", pattern, searchPath, wd);
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "pattern required"));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            String targetPath = res.optString("resolvedPath");
            String check = shell.runShell(
                    "if [ -e " + shellQuote(targetPath) + " ]; then echo \"__AISS_EXISTS__\"; else echo \"__AISS_MISSING__\"; fi",
                    DEFAULT_SHELL_TIMEOUT_SEC);
            if (check == null || !check.contains("__AISS_EXISTS__")) {
                throw new IOException("Search path not found: " + targetPath);
            }
            String namePat = pattern.contains("/") ? pattern.substring(pattern.lastIndexOf('/') + 1) : pattern;
            String out = shell.runShell(
                    "find " + shellQuote(targetPath) + " -maxdepth 8 -name "
                            + shellQuote(namePat) + " 2>/dev/null | head -n " + MAX_GLOB_RESULTS,
                    DEFAULT_SHELL_TIMEOUT_SEC);
            return (out == null || out.trim().isEmpty()) ? "(no files matched pattern \"" + pattern + "\")" : out.trim();
        }
        throw new IOException(res.optString("error", "Search path not found"));
    }

    public static String grepFiles(String patternStr, String searchPath, String includeGlob,
                                   int maxMatches, File workDir, ShellBridge shell) throws IOException {
        String wd = workDir == null ? null : workDir.getAbsolutePath();
        String raw = NativeCore.callString(
                "execution.fuzzy", "grepFilesDirect", patternStr, searchPath, includeGlob, maxMatches, wd);
        JSONObject res = parseStatus(raw);
        String status = res.optString("status", "io_error");
        if ("ok".equals(status)) return res.optString("output", "");
        if ("illegal_arg".equals(status)) throw new IllegalArgumentException(res.optString("error", "pattern required"));
        if ("needs_root".equals(status) && shell != null && shell.hasRoot()) {
            String targetPath = res.optString("resolvedPath");
            String check = shell.runShell(
                    "if [ -e " + shellQuote(targetPath) + " ]; then echo \"__AISS_EXISTS__\"; else echo \"__AISS_MISSING__\"; fi",
                    DEFAULT_SHELL_TIMEOUT_SEC);
            if (check == null || !check.contains("__AISS_EXISTS__")) {
                throw new IOException("Search path not found: " + targetPath);
            }
            int cap = maxMatches <= 0 ? MAX_GREP_MATCHES : Math.min(maxMatches, 120);
            StringBuilder cmd = new StringBuilder("grep -rnE ");
            if (includeGlob != null && !includeGlob.trim().isEmpty()) {
                cmd.append("--include=").append(shellQuote(includeGlob.trim())).append(' ');
            }
            cmd.append(shellQuote(patternStr)).append(' ').append(shellQuote(targetPath))
                    .append(" 2>/dev/null | head -n ").append(cap);
            String out = shell.runShell(cmd.toString(), DEFAULT_SHELL_TIMEOUT_SEC);
            return (out == null || out.trim().isEmpty()) ? "(no matches for \"" + patternStr + "\")" : out.trim();
        }
        throw new IOException(res.optString("error", "Search path not found"));
    }

    static boolean isLikelyBinary(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return false;
        return NativeCore.callBoolean(
                "execution.fuzzy", "isLikelyBinary",
                Base64.getEncoder().encodeToString(bytes));
    }

    private static void writeViaRootShell(File target, byte[] data, ShellBridge shell) throws IOException {
        String b64 = Base64.getEncoder().encodeToString(data);
        String parentQuoted = target.getParentFile() != null
                ? shellQuote(target.getParentFile().getAbsolutePath()) : "'.'";
        String out = shell.runShell(
                "mkdir -p " + parentQuoted + " && printf '%s' " + shellQuote(b64)
                        + " | base64 -d > " + shellQuote(target.getAbsolutePath())
                        + " && echo \"__AISS_WRITE_OK__\"",
                DEFAULT_SHELL_TIMEOUT_SEC);
        if (out == null || !out.contains("__AISS_WRITE_OK__")) {
            throw new IOException("Root write failed for " + target.getAbsolutePath()
                    + (out == null || out.trim().isEmpty() ? "" : ": " + out.trim()));
        }
    }

    private static String readViaRootShell(File target, int startLine, int maxLines, ShellBridge shell)
            throws IOException {
        int endLine = startLine + maxLines - 1;
        String abs = target.getAbsolutePath();
        String quoted = shellQuote(abs);
        String probe = shell.runShell(
                "p=" + quoted + "; "
                        + "if [ ! -e \"$p\" ]; then echo \"__AISS_MISSING__\"; "
                        + "elif [ -d \"$p\" ]; then echo \"__AISS_DIR__\"; "
                        + "elif head -c 4096 \"$p\" 2>/dev/null | od -An -tu1 2>/dev/null | grep -qw 0; then echo \"__AISS_BIN__\"; "
                        + "else echo \"__AISS_OK__\"; fi",
                DEFAULT_SHELL_TIMEOUT_SEC);
        if (probe == null || probe.contains("__AISS_MISSING__")) {
            throw new IOException("File not found: " + abs + ". Use write_file to create it or glob_files to list existing files.");
        }
        if (probe.contains("__AISS_DIR__")) {
            throw new IOException("Path is a directory: " + abs + ". Use glob_files to list its contents.");
        }
        if (probe.contains("__AISS_BIN__")) {
            throw new IOException("Binary file cannot be read as text: " + abs);
        }
        String totalRaw = shell.runShell("wc -l < " + quoted + " 2>/dev/null || echo 0", DEFAULT_SHELL_TIMEOUT_SEC);
        int totalLines = 0;
        try { totalLines = Integer.parseInt(totalRaw.trim()); } catch (NumberFormatException ignored) {}
        String body = shell.runShell(
                "if body=$(nl -ba -w1 -s': ' " + quoted + " 2>/dev/null); then "
                        + "printf '%s\\n' \"$body\" | sed -n '" + startLine + "," + endLine + "p'; "
                        + "echo \"__AISS_READ_OK__\"; fi",
                DEFAULT_SHELL_TIMEOUT_SEC);
        if (body == null || !body.contains("__AISS_READ_OK__")) {
            throw new IOException("Failed to read file via root: " + abs);
        }
        body = body.replace("__AISS_READ_OK__", "").trim();
        StringBuilder sb = new StringBuilder();
        sb.append("FILE: ").append(abs).append(" [root]\n");
        if (!body.isEmpty()) {
            sb.append(body.length() > MAX_READ_TOTAL_CHARS
                    ? body.substring(0, MAX_READ_TOTAL_CHARS) + "\n... [truncated]" : body);
        } else {
            sb.append("(empty file)");
        }
        if (totalLines > endLine) {
            sb.append("\n[Shown lines ").append(startLine).append('-').append(endLine)
                    .append(" of ").append(totalLines).append(']');
        }
        return sb.toString().trim();
    }

    private static JSONObject parseStatus(String raw) throws IOException {
        try {
            return new JSONObject(raw);
        } catch (Throwable e) {
            throw new IOException("Invalid native response: " + e.getMessage(), e);
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}

package com.aissistant.app.execution;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Structured mobile file tools (read_file, edit_file, write_file, revert_file,
 * glob_files, grep_files) with NIO direct execution and transparent root ShellBridge fallback.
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
    private static final int MAX_WALK_VISITS = 5000;
    private static final long MAX_GREP_FILE_BYTES = 2L * 1024L * 1024L;
    private static final int DEFAULT_SHELL_TIMEOUT_SEC = 15;

    private LocalFileTools() {}

    public static File resolvePath(String rawPath, File workDir) {
        File base = workDir != null ? workDir : new File(".");
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return base;
        }
        String trimmed = rawPath.trim();
        if (trimmed.equals("~")) {
            return base;
        }
        if (trimmed.startsWith("~/")) {
            return new File(base, trimmed.substring(2));
        }
        File candidate = new File(trimmed);
        return candidate.isAbsolute() ? candidate : new File(base, trimmed);
    }

    public static String readFile(String rawPath, int offset, int limit,
                                  File workDir, ShellBridge shell) throws IOException {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IllegalArgumentException("path is required.");
        }
        int startLine = offset <= 0 ? 1 : offset;
        int maxLines = limit <= 0 ? DEFAULT_READ_LIMIT : Math.min(limit, 500);
        File target = resolvePath(rawPath, workDir);

        byte[] rawBytes;
        boolean usedRoot = false;
        if (target.exists() && target.isFile() && target.canRead()) {
            rawBytes = Files.readAllBytes(target.toPath());
        } else if (target.exists() && target.isDirectory()) {
            throw new IllegalArgumentException("Path is a directory: " + target.getAbsolutePath());
        } else if (shell != null && shell.hasRoot()) {
            usedRoot = true;
            return readViaRootShell(target, startLine, maxLines, shell);
        } else if (!target.exists()) {
            throw new IOException("File not found: " + target.getAbsolutePath());
        } else {
            throw new IOException("Permission denied reading file: " + target.getAbsolutePath());
        }

        if (isLikelyBinary(rawBytes)) {
            throw new IOException("Binary file cannot be read as text (" + rawBytes.length + " bytes): "
                    + target.getAbsolutePath());
        }

        StringBuilder out = new StringBuilder();
        out.append("FILE: ").append(target.getAbsolutePath()).append('\n');

        int totalLines = 0;
        int shown = 0;
        int lastShown = startLine - 1;
        boolean truncatedByChars = false;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(rawBytes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                totalLines++;
                if (totalLines < startLine) {
                    continue;
                }
                if (shown >= maxLines) {
                    continue;
                }
                String safeLine = line.length() > MAX_READ_LINE_CHARS
                        ? line.substring(0, MAX_READ_LINE_CHARS) + "... [truncated line]"
                        : line;
                String formatted = totalLines + ": " + safeLine + "\n";
                if (out.length() + formatted.length() > MAX_READ_TOTAL_CHARS) {
                    truncatedByChars = true;
                    break;
                }
                out.append(formatted);
                shown++;
                lastShown = totalLines;
            }
        }

        if (totalLines == 0) {
            out.append("(empty file)\n");
            return out.toString().trim();
        }
        if (startLine > totalLines) {
            out.append("(offset ").append(startLine).append(" past EOF; total lines: ")
                    .append(totalLines).append(")\n");
            return out.toString().trim();
        }
        if (lastShown < totalLines || truncatedByChars) {
            out.append("[Shown lines ").append(startLine).append('-').append(lastShown)
                    .append(" of ").append(totalLines).append(". Call read_file with offset=")
                    .append(lastShown + 1).append(" to continue]");
        } else {
            out.append("[EOF lines ").append(startLine).append('-').append(lastShown)
                    .append(" of ").append(totalLines).append(usedRoot ? " via root]" : "]");
        }
        return out.toString().trim();
    }

    public static String writeFile(String rawPath, String content, File workDir,
                                   FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IllegalArgumentException("path is required.");
        }
        if (content == null) {
            content = "";
        }
        File target = resolvePath(rawPath, workDir);
        String normPath = target.getAbsolutePath();
        byte[] newBytes = content.getBytes(StandardCharsets.UTF_8);

        boolean existed = false;
        byte[] priorBytes = null;
        try {
            if (target.exists() && target.isFile() && target.canRead()) {
                existed = true;
                priorBytes = Files.readAllBytes(target.toPath());
            }
        } catch (IOException ignored) {
            existed = target.exists();
        }

        String snapId = snapshots != null
                ? snapshots.captureBeforeWrite(normPath, existed, priorBytes)
                : "";

        writeBytesWithFallback(target, newBytes, shell);
        int lines = countLines(content);
        StringBuilder sb = new StringBuilder();
        sb.append(existed ? "Overwrote " : "Created ").append(normPath)
                .append(" (").append(lines).append(" lines, ").append(newBytes.length).append(" bytes)");
        if (!snapId.isEmpty()) {
            sb.append(" [snapshot=").append(snapId).append(']');
        }
        return sb.toString();
    }

    public static String editFile(String rawPath, String oldString, String newString,
                                  boolean replaceAll, File workDir,
                                  FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IllegalArgumentException("path is required.");
        }
        File target = resolvePath(rawPath, workDir);
        String normPath = target.getAbsolutePath();
        byte[] rawBytes = readAllBytesWithFallback(target, shell);
        if (isLikelyBinary(rawBytes)) {
            throw new IOException("Cannot edit binary file: " + normPath);
        }
        String current = new String(rawBytes, StandardCharsets.UTF_8);
        FuzzyEditReplacer.ReplaceResult result = FuzzyEditReplacer.replace(
                current, oldString, newString, replaceAll);
        if (!result.ok) {
            throw new IllegalArgumentException("edit_file failed on " + normPath + ": " + result.error);
        }

        String snapId = snapshots != null
                ? snapshots.captureBeforeWrite(normPath, true, rawBytes)
                : "";
        byte[] updatedBytes = result.updatedContent.getBytes(StandardCharsets.UTF_8);
        writeBytesWithFallback(target, updatedBytes, shell);

        StringBuilder sb = new StringBuilder();
        sb.append("Edited ").append(normPath)
                .append(" [strategy=").append(result.strategy)
                .append(", line=").append(result.matchLine);
        if (!snapId.isEmpty()) {
            sb.append(", snapshot=").append(snapId);
        }
        sb.append("]\n").append(result.diffPreview);
        return sb.toString().trim();
    }

    public static String revertFile(String rawPath, File workDir,
                                    FileSnapshotStore snapshots, ShellBridge shell) throws IOException {
        if (snapshots == null) {
            throw new IllegalStateException("Snapshot store unavailable.");
        }
        String optPath = "";
        if (rawPath != null && !rawPath.trim().isEmpty()) {
            optPath = resolvePath(rawPath, workDir).getAbsolutePath();
        }
        FileSnapshotStore.PopResult popped = snapshots.popLatest(optPath);
        if (!popped.found) {
            throw new IllegalArgumentException(popped.error);
        }
        FileSnapshotStore.SnapshotEntry entry = popped.entry;
        File target = new File(entry.normalizedPath);
        if (!entry.existedBefore) {
            deleteWithFallback(target, shell);
            return "Reverted creation (deleted " + entry.normalizedPath + ") [snapshot=" + entry.id + "]";
        }
        writeBytesWithFallback(target, popped.priorBytes, shell);
        return "Reverted " + entry.normalizedPath + " (" + popped.priorBytes.length
                + " bytes restored) [snapshot=" + entry.id + "]";
    }

    public static String globFiles(String pattern, String searchPath, File workDir,
                                   ShellBridge shell) throws IOException {
        if (pattern == null || pattern.trim().isEmpty()) {
            throw new IllegalArgumentException("pattern is required.");
        }
        final File rootDir = resolvePath(searchPath, workDir);
        if (!rootDir.exists()) {
            if (shell != null && shell.hasRoot()) {
                return globViaRootShell(pattern, rootDir, shell);
            }
            throw new IOException("Search path not found: " + rootDir.getAbsolutePath());
        }

        String normPattern = pattern.trim().replace('\\', '/');
        while (normPattern.startsWith("./")) {
            normPattern = normPattern.substring(2);
        }
        final Path rootPath = rootDir.toPath().toAbsolutePath().normalize();
        final PathMatcher relMatcher = FileSystems.getDefault().getPathMatcher("glob:" + normPattern);
        final PathMatcher nameMatcher = normPattern.contains("/")
                ? null
                : FileSystems.getDefault().getPathMatcher("glob:" + normPattern);

        final List<Path> matched = new ArrayList<Path>();
        final int[] visits = new int[]{0};

        Files.walkFileTree(rootPath, EnumSet.noneOf(FileVisitOption.class), 16,
                new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                        if (!dir.equals(rootPath) && isSkippedDir(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        if (++visits[0] > MAX_WALK_VISITS) {
                            return FileVisitResult.TERMINATE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (++visits[0] > MAX_WALK_VISITS) {
                            return FileVisitResult.TERMINATE;
                        }
                        Path rel = rootPath.relativize(file);
                        Path fileName = file.getFileName();
                        if (relMatcher.matches(rel) || (nameMatcher != null && fileName != null && nameMatcher.matches(fileName))) {
                            matched.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });

        if (matched.isEmpty() && !rootDir.canRead() && shell != null && shell.hasRoot()) {
            return globViaRootShell(pattern, rootDir, shell);
        }

        Collections.sort(matched, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                return Long.compare(b.toFile().lastModified(), a.toFile().lastModified());
            }
        });

        StringBuilder sb = new StringBuilder();
        int limit = Math.min(matched.size(), MAX_GLOB_RESULTS);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append('\n');
            sb.append(rootPath.relativize(matched.get(i)).toString().replace('\\', '/'));
        }
        if (matched.isEmpty()) {
            return "(no files matched pattern \"" + pattern + "\" in " + rootPath + ")";
        }
        if (matched.size() > limit) {
            sb.append("\n[Shown ").append(limit).append(" of ").append(matched.size()).append(" matches]");
        }
        return sb.toString();
    }

    public static String grepFiles(String patternStr, String searchPath, String includeGlob,
                                   int maxMatches, File workDir, ShellBridge shell) throws IOException {
        if (patternStr == null || patternStr.isEmpty()) {
            throw new IllegalArgumentException("pattern is required.");
        }
        final int cap = maxMatches <= 0 ? MAX_GREP_MATCHES : Math.min(maxMatches, 120);
        final File targetRoot = resolvePath(searchPath, workDir);
        if (!targetRoot.exists()) {
            if (shell != null && shell.hasRoot()) {
                return grepViaRootShell(patternStr, targetRoot, includeGlob, cap, shell);
            }
            throw new IOException("Search path not found: " + targetRoot.getAbsolutePath());
        }

        final Pattern regex;
        try {
            regex = Pattern.compile(patternStr);
        } catch (PatternSyntaxException err) {
            return grepCompiled(Pattern.compile(patternStr, Pattern.LITERAL), targetRoot, includeGlob, cap);
        }
        String result = grepCompiled(regex, targetRoot, includeGlob, cap);
        if (result.isEmpty() && !targetRoot.canRead() && shell != null && shell.hasRoot()) {
            return grepViaRootShell(patternStr, targetRoot, includeGlob, cap, shell);
        }
        return result.isEmpty() ? "(no matches for \"" + patternStr + "\")" : result;
    }

    private static String grepCompiled(final Pattern regex, File targetRoot,
                                       String includeGlob, final int cap) throws IOException {
        final PathMatcher includeMatcher = (includeGlob != null && !includeGlob.trim().isEmpty())
                ? FileSystems.getDefault().getPathMatcher("glob:" + includeGlob.trim())
                : null;
        final Path rootPath = targetRoot.toPath().toAbsolutePath().normalize();
        final List<String> hits = new ArrayList<String>();
        final int[] visits = new int[]{0};

        if (targetRoot.isFile()) {
            scanSingleFile(rootPath, rootPath, regex, cap, hits);
        } else {
            Files.walkFileTree(rootPath, EnumSet.noneOf(FileVisitOption.class), 16,
                    new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                            if (!dir.equals(rootPath) && isSkippedDir(name)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            if (++visits[0] > MAX_WALK_VISITS || hits.size() >= cap) {
                                return FileVisitResult.TERMINATE;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (++visits[0] > MAX_WALK_VISITS || hits.size() >= cap) {
                                return FileVisitResult.TERMINATE;
                            }
                            if (attrs.size() > MAX_GREP_FILE_BYTES) {
                                return FileVisitResult.CONTINUE;
                            }
                            if (includeMatcher != null) {
                                Path fn = file.getFileName();
                                Path rel = rootPath.relativize(file);
                                if (!includeMatcher.matches(rel) && (fn == null || !includeMatcher.matches(fn))) {
                                    return FileVisitResult.CONTINUE;
                                }
                            }
                            scanSingleFile(file, rootPath, regex, cap, hits);
                            return hits.size() >= cap ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
        }

        if (hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(hits.get(i));
        }
        if (hits.size() >= cap) {
            sb.append("\n[Reached max_matches=").append(cap).append("; narrow path or pattern]");
        }
        return sb.toString();
    }

    private static void scanSingleFile(Path file, Path rootPath, Pattern regex,
                                       int cap, List<String> hits) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (isLikelyBinary(bytes)) {
                return;
            }
            String relLabel = file.equals(rootPath)
                    ? (file.getFileName() != null ? file.getFileName().toString() : file.toString())
                    : rootPath.relativize(file).toString().replace('\\', '/');
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
                String line;
                int lineNo = 0;
                while ((line = reader.readLine()) != null && hits.size() < cap) {
                    lineNo++;
                    Matcher m = regex.matcher(line);
                    if (m.find()) {
                        String clipped = line.length() > 240 ? line.substring(0, 240) + "..." : line;
                        hits.add(relLabel + ":" + lineNo + ": " + clipped);
                    }
                }
            }
        } catch (IOException ignored) {
            // Skip unreadable individual files in directory grep.
        }
    }

    private static byte[] readAllBytesWithFallback(File target, ShellBridge shell) throws IOException {
        if (target.exists() && target.isFile() && target.canRead()) {
            return Files.readAllBytes(target.toPath());
        }
        if (target.exists() && target.isDirectory()) {
            throw new IOException("Path is a directory: " + target.getAbsolutePath());
        }
        if (shell != null && shell.hasRoot()) {
            String quoted = shellQuote(target.getAbsolutePath());
            String res = shell.runShell("cat " + quoted, DEFAULT_SHELL_TIMEOUT_SEC);
            if (res == null) {
                throw new IOException("Failed to read via root: " + target.getAbsolutePath());
            }
            return res.getBytes(StandardCharsets.UTF_8);
        }
        if (!target.exists()) {
            throw new IOException("File not found: " + target.getAbsolutePath());
        }
        throw new IOException("Permission denied reading file: " + target.getAbsolutePath());
    }

    private static void writeBytesWithFallback(File target, byte[] data, ShellBridge shell) throws IOException {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
            }
            return;
        } catch (IOException directErr) {
            if (shell == null || !shell.hasRoot()) {
                throw directErr;
            }
        } catch (SecurityException secErr) {
            if (shell == null || !shell.hasRoot()) {
                throw new IOException("Write permission denied: " + secErr.getMessage(), secErr);
            }
        }
        String b64 = androidBase64OrPureJava(data);
        String quoted = shellQuote(target.getAbsolutePath());
        String parentQuoted = target.getParentFile() != null
                ? shellQuote(target.getParentFile().getAbsolutePath()) : "'.'";
        String cmd = "mkdir -p " + parentQuoted + " && printf '%s' " + shellQuote(b64)
                + " | base64 -d > " + quoted;
        shell.runShell(cmd, DEFAULT_SHELL_TIMEOUT_SEC);
    }

    private static void deleteWithFallback(File target, ShellBridge shell) throws IOException {
        if (!target.exists()) {
            return;
        }
        if (target.delete()) {
            return;
        }
        if (shell != null && shell.hasRoot()) {
            shell.runShell("rm -f " + shellQuote(target.getAbsolutePath()), DEFAULT_SHELL_TIMEOUT_SEC);
            return;
        }
        throw new IOException("Failed to delete file: " + target.getAbsolutePath());
    }

    private static String readViaRootShell(File target, int startLine, int maxLines, ShellBridge shell) {
        int endLine = startLine + maxLines - 1;
        String quoted = shellQuote(target.getAbsolutePath());
        String totalRaw = shell.runShell("wc -l < " + quoted + " 2>/dev/null || echo 0", DEFAULT_SHELL_TIMEOUT_SEC);
        int totalLines = 0;
        try {
            totalLines = Integer.parseInt(totalRaw.trim());
        } catch (NumberFormatException ignored) {}
        String body = shell.runShell(
                "nl -ba -w1 -s': ' " + quoted + " | sed -n '" + startLine + "," + endLine + "p'",
                DEFAULT_SHELL_TIMEOUT_SEC);
        StringBuilder sb = new StringBuilder();
        sb.append("FILE: ").append(target.getAbsolutePath()).append(" [root]\n");
        if (body != null && !body.isEmpty()) {
            sb.append(body.length() > MAX_READ_TOTAL_CHARS
                    ? body.substring(0, MAX_READ_TOTAL_CHARS) + "\n... [truncated]"
                    : body);
        } else {
            sb.append("(empty or unreadable)");
        }
        if (totalLines > endLine) {
            sb.append("\n[Shown lines ").append(startLine).append('-').append(endLine)
                    .append(" of ").append(totalLines).append(']');
        }
        return sb.toString().trim();
    }

    private static String globViaRootShell(String pattern, File rootDir, ShellBridge shell) {
        String namePat = pattern.contains("/")
                ? pattern.substring(pattern.lastIndexOf('/') + 1)
                : pattern;
        String cmd = "find " + shellQuote(rootDir.getAbsolutePath())
                + " -maxdepth 8 -name " + shellQuote(namePat) + " 2>/dev/null | head -n " + MAX_GLOB_RESULTS;
        String out = shell.runShell(cmd, DEFAULT_SHELL_TIMEOUT_SEC);
        return (out == null || out.trim().isEmpty())
                ? "(no files matched pattern \"" + pattern + "\")"
                : out.trim();
    }

    private static String grepViaRootShell(String pattern, File root, String includeGlob,
                                           int cap, ShellBridge shell) {
        StringBuilder cmd = new StringBuilder("grep -rnE ");
        if (includeGlob != null && !includeGlob.trim().isEmpty()) {
            cmd.append("--include=").append(shellQuote(includeGlob.trim())).append(' ');
        }
        cmd.append(shellQuote(pattern)).append(' ')
                .append(shellQuote(root.getAbsolutePath()))
                .append(" 2>/dev/null | head -n ").append(cap);
        String out = shell.runShell(cmd.toString(), DEFAULT_SHELL_TIMEOUT_SEC);
        return (out == null || out.trim().isEmpty())
                ? "(no matches for \"" + pattern + "\")"
                : out.trim();
    }

    private static boolean isSkippedDir(String name) {
        return ".git".equals(name) || ".snapshots".equals(name) || ".gradle".equals(name);
    }

    static boolean isLikelyBinary(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        int limit = Math.min(bytes.length, 4096);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static int countLines(String s) {
        if (s.isEmpty()) return 0;
        int lines = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static String androidBase64OrPureJava(byte[] data) {
        return java.util.Base64.getEncoder().encodeToString(data);
    }
}

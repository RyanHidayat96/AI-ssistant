package com.aissistant.app.execution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Multi-strategy string replacer modeled after OpenCode's cascading edit replacers:
 * 1) exact, 2) line_trimmed, 3) indent_flexible, 4) block_anchor.
 */
public final class FuzzyEditReplacer {

    private FuzzyEditReplacer() {}

    public static final class ReplaceResult {
        public final boolean ok;
        public final String strategy;
        public final String updatedContent;
        public final String diffPreview;
        public final int matchLine;
        public final String error;

        private ReplaceResult(boolean ok, String strategy, String updatedContent,
                              String diffPreview, int matchLine, String error) {
            this.ok = ok;
            this.strategy = strategy == null ? "" : strategy;
            this.updatedContent = updatedContent;
            this.diffPreview = diffPreview == null ? "" : diffPreview;
            this.matchLine = matchLine;
            this.error = error == null ? "" : error;
        }

        public static ReplaceResult success(String strategy, String updatedContent,
                                            String diffPreview, int matchLine) {
            return new ReplaceResult(true, strategy, updatedContent, diffPreview, matchLine, "");
        }

        public static ReplaceResult failure(String error) {
            return new ReplaceResult(false, "", null, "", -1, error);
        }
    }

    public static ReplaceResult replace(String content, String oldString,
                                        String newString, boolean replaceAll) {
        if (content == null) {
            return ReplaceResult.failure("File content is null.");
        }
        if (oldString == null || oldString.isEmpty()) {
            return ReplaceResult.failure("old_string must not be empty.");
        }
        if (newString == null) {
            newString = "";
        }
        boolean hadCrLf = content.contains("\r\n");
        String normContent = normalizeNewlines(content);
        String normOld = normalizeNewlines(oldString);
        String normNew = normalizeNewlines(newString);

        if (normOld.equals(normNew)) {
            return ReplaceResult.failure("old_string and new_string are identical.");
        }

        ReplaceResult exact = tryExact(normContent, normOld, normNew, replaceAll, hadCrLf);
        if (exact != null) {
            return exact;
        }

        if (replaceAll) {
            return ReplaceResult.failure(
                    "old_string not found for replace_all; verify exact text with read_file.");
        }

        String[] contentLines = splitLines(normContent);
        String[] oldLines = splitLines(normOld);

        ReplaceResult trimmed = tryLineTrimmed(
                contentLines, oldLines, normContent, normNew, hadCrLf);
        if (trimmed != null) {
            return trimmed;
        }

        ReplaceResult indent = tryIndentFlexible(
                contentLines, oldLines, normContent, normNew, hadCrLf);
        if (indent != null) {
            return indent;
        }

        ReplaceResult anchor = tryBlockAnchor(
                contentLines, oldLines, normContent, normNew, hadCrLf);
        if (anchor != null) {
            return anchor;
        }

        return ReplaceResult.failure(
                "old_string not found in file (tried exact, line_trimmed, indent_flexible, block_anchor). Call read_file to inspect exact lines.");
    }

    private static ReplaceResult tryExact(String content, String oldStr, String newStr,
                                          boolean replaceAll, boolean restoreCrLf) {
        int firstIdx = content.indexOf(oldStr);
        if (firstIdx < 0) {
            return null;
        }
        int count = 0;
        int idx = 0;
        while ((idx = content.indexOf(oldStr, idx)) >= 0) {
            count++;
            idx += oldStr.length();
        }
        if (count > 1 && !replaceAll) {
            return ReplaceResult.failure(
                    "Multiple exact matches found (" + count + "); include more surrounding lines or set replace_all=true.");
        }
        int matchLine = countLineNumber(content, firstIdx);
        String updated = replaceAll
                ? replaceLiteralAll(content, oldStr, newStr)
                : content.substring(0, firstIdx) + newStr + content.substring(firstIdx + oldStr.length());
        String preview = buildDiffPreview(content, updated, matchLine);
        return ReplaceResult.success(
                "exact", restoreCrLf ? toCrLf(updated) : updated, preview, matchLine);
    }

    private static ReplaceResult tryLineTrimmed(String[] contentLines, String[] oldLines,
                                                String normContent, String normNew,
                                                boolean restoreCrLf) {
        if (oldLines.length == 0 || oldLines.length > contentLines.length) {
            return null;
        }
        List<Integer> matches = new ArrayList<Integer>();
        for (int i = 0; i <= contentLines.length - oldLines.length; i++) {
            boolean ok = true;
            for (int j = 0; j < oldLines.length; j++) {
                if (!contentLines[i + j].trim().equals(oldLines[j].trim())) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                matches.add(Integer.valueOf(i));
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            return ReplaceResult.failure(
                    "Multiple line_trimmed matches (" + matches.size() + "); add more surrounding context.");
        }
        int startLineIdx = matches.get(0).intValue();
        String updated = spliceLines(contentLines, startLineIdx, oldLines.length, splitLines(normNew));
        String preview = buildDiffPreview(normContent, updated, startLineIdx + 1);
        return ReplaceResult.success(
                "line_trimmed", restoreCrLf ? toCrLf(updated) : updated, preview, startLineIdx + 1);
    }

    private static ReplaceResult tryIndentFlexible(String[] contentLines, String[] oldLines,
                                                   String normContent, String normNew,
                                                   boolean restoreCrLf) {
        if (oldLines.length == 0 || oldLines.length > contentLines.length) {
            return null;
        }
        String oldCommon = commonIndent(oldLines);
        String[] dedentedOld = stripIndent(oldLines, oldCommon);

        List<Integer> matches = new ArrayList<Integer>();
        List<String> matchedIndents = new ArrayList<String>();
        for (int i = 0; i <= contentLines.length - oldLines.length; i++) {
            String[] window = Arrays.copyOfRange(contentLines, i, i + oldLines.length);
            String winCommon = commonIndent(window);
            String[] dedentedWin = stripIndent(window, winCommon);
            if (Arrays.equals(dedentedWin, dedentedOld)) {
                matches.add(Integer.valueOf(i));
                matchedIndents.add(winCommon);
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            return ReplaceResult.failure(
                    "Multiple indent_flexible matches (" + matches.size() + "); add more surrounding context.");
        }
        int startLineIdx = matches.get(0).intValue();
        String targetIndent = matchedIndents.get(0);
        String[] newLines = splitLines(normNew);
        String[] adjustedNew;
        if (!oldCommon.equals(targetIndent)) {
            adjustedNew = applyIndent(stripIndent(newLines, oldCommon), targetIndent);
        } else {
            adjustedNew = newLines;
        }
        String updated = spliceLines(contentLines, startLineIdx, oldLines.length, adjustedNew);
        String preview = buildDiffPreview(normContent, updated, startLineIdx + 1);
        return ReplaceResult.success(
                "indent_flexible", restoreCrLf ? toCrLf(updated) : updated, preview, startLineIdx + 1);
    }

    private static ReplaceResult tryBlockAnchor(String[] contentLines, String[] oldLines,
                                                String normContent, String normNew,
                                                boolean restoreCrLf) {
        if (oldLines.length < 3 || oldLines.length > contentLines.length) {
            return null;
        }
        String firstAnchor = oldLines[0].trim();
        String lastAnchor = oldLines[oldLines.length - 1].trim();
        if (firstAnchor.isEmpty() || lastAnchor.isEmpty()) {
            return null;
        }
        int span = oldLines.length - 1;
        int bestStart = -1;
        int bestEnd = -1;
        double bestScore = -1.0;
        double secondScore = -1.0;

        for (int i = 0; i < contentLines.length; i++) {
            if (!contentLines[i].trim().equals(firstAnchor)) {
                continue;
            }
            for (int delta = -2; delta <= 2; delta++) {
                int j = i + span + delta;
                if (j <= i + 1 || j >= contentLines.length) {
                    continue;
                }
                if (!contentLines[j].trim().equals(lastAnchor)) {
                    continue;
                }
                double score = middleSimilarity(contentLines, i + 1, j, oldLines, 1, oldLines.length - 1);
                if (score > bestScore) {
                    secondScore = bestScore;
                    bestScore = score;
                    bestStart = i;
                    bestEnd = j;
                } else if (score > secondScore) {
                    secondScore = score;
                }
            }
        }
        if (bestStart < 0 || bestScore < 0.65) {
            return null;
        }
        if (secondScore >= 0.65 && (bestScore - secondScore) < 0.12) {
            return ReplaceResult.failure(
                    "Multiple similar block_anchor candidates; include more distinctive context lines.");
        }
        int oldSpanCount = (bestEnd - bestStart) + 1;
        String updated = spliceLines(contentLines, bestStart, oldSpanCount, splitLines(normNew));
        String preview = buildDiffPreview(normContent, updated, bestStart + 1);
        return ReplaceResult.success(
                "block_anchor", restoreCrLf ? toCrLf(updated) : updated, preview, bestStart + 1);
    }

    private static double middleSimilarity(String[] a, int aStart, int aEnd,
                                           String[] b, int bStart, int bEnd) {
        int aLen = aEnd - aStart;
        int bLen = bEnd - bStart;
        int count = Math.min(aLen, bLen);
        if (count <= 0) {
            return aLen == bLen ? 1.0 : 0.0;
        }
        double sum = 0.0;
        for (int k = 0; k < count; k++) {
            String left = a[aStart + k].trim();
            String right = b[bStart + k].trim();
            if (left.equals(right)) {
                sum += 1.0;
            } else {
                int maxLen = Math.max(left.length(), right.length());
                if (maxLen == 0) {
                    sum += 1.0;
                } else {
                    int dist = levenshtein(left, right);
                    sum += Math.max(0.0, 1.0 - ((double) dist / (double) maxLen));
                }
            }
        }
        int denom = Math.max(aLen, bLen);
        return sum / (double) Math.max(1, denom);
    }

    private static int levenshtein(String s, String t) {
        int n = Math.min(s.length(), 160);
        int m = Math.min(t.length(), 160);
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            char cs = s.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = (cs == t.charAt(j - 1)) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }

    private static String commonIndent(String[] lines) {
        int minIndent = Integer.MAX_VALUE;
        String sample = "";
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                continue;
            }
            int idx = 0;
            while (idx < line.length() && (line.charAt(idx) == ' ' || line.charAt(idx) == '\t')) {
                idx++;
            }
            if (idx < minIndent) {
                minIndent = idx;
                sample = line.substring(0, idx);
            }
        }
        return minIndent == Integer.MAX_VALUE ? "" : sample;
    }

    private static String[] stripIndent(String[] lines, String indent) {
        String[] out = new String[lines.length];
        int len = indent.length();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (len > 0 && line.startsWith(indent)) {
                out[i] = line.substring(len);
            } else {
                out[i] = line;
            }
        }
        return out;
    }

    private static String[] applyIndent(String[] lines, String indent) {
        if (indent.isEmpty()) {
            return lines;
        }
        String[] out = new String[lines.length];
        for (int i = 0; i < lines.length; i++) {
            out[i] = lines[i].trim().isEmpty() ? "" : (indent + lines[i]);
        }
        return out;
    }

    private static String spliceLines(String[] contentLines, int startIdx,
                                      int replaceCount, String[] newLines) {
        StringBuilder sb = new StringBuilder();
        int lineCount = 0;
        for (int i = 0; i < startIdx; i++) {
            if (lineCount++ > 0) sb.append('\n');
            sb.append(contentLines[i]);
        }
        for (int i = 0; i < newLines.length; i++) {
            if (lineCount++ > 0) sb.append('\n');
            sb.append(newLines[i]);
        }
        for (int i = startIdx + replaceCount; i < contentLines.length; i++) {
            if (lineCount++ > 0) sb.append('\n');
            sb.append(contentLines[i]);
        }
        return sb.toString();
    }

    public static String buildDiffPreview(String before, String after, int hintLine) {
        String[] oldLines = splitLines(normalizeNewlines(before));
        String[] newLines = splitLines(normalizeNewlines(after));
        int prefix = 0;
        int minLen = Math.min(oldLines.length, newLines.length);
        while (prefix < minLen && oldLines[prefix].equals(newLines[prefix])) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < (minLen - prefix)
                && oldLines[oldLines.length - 1 - suffix].equals(newLines[newLines.length - 1 - suffix])) {
            suffix++;
        }
        int ctxStart = Math.max(0, prefix - 2);
        int oldEnd = Math.min(oldLines.length, oldLines.length - suffix + 2);
        int newEnd = Math.min(newLines.length, newLines.length - suffix + 2);

        StringBuilder sb = new StringBuilder();
        sb.append("@@ -").append(ctxStart + 1).append(" +").append(ctxStart + 1).append(" @@\n");
        int emitted = 0;
        int maxEmitted = 36;
        for (int i = ctxStart; i < prefix && emitted < maxEmitted; i++, emitted++) {
            sb.append(' ').append(oldLines[i]).append('\n');
        }
        for (int i = prefix; i < (oldLines.length - suffix) && emitted < maxEmitted; i++, emitted++) {
            sb.append('-').append(oldLines[i]).append('\n');
        }
        for (int i = prefix; i < (newLines.length - suffix) && emitted < maxEmitted; i++, emitted++) {
            sb.append('+').append(newLines[i]).append('\n');
        }
        for (int i = (oldLines.length - suffix); i < oldEnd && emitted < maxEmitted; i++, emitted++) {
            sb.append(' ').append(oldLines[i]).append('\n');
        }
        if (emitted >= maxEmitted || newEnd - prefix > maxEmitted) {
            sb.append("... (diff truncated)\n");
        }
        if (sb.length() > 1600) {
            return sb.substring(0, 1600) + "\n... (diff truncated)";
        }
        return sb.toString().trim();
    }

    private static String normalizeNewlines(String s) {
        return s.replace("\r\n", "\n").replace("\r", "\n");
    }

    private static String toCrLf(String s) {
        return s.replace("\n", "\r\n");
    }

    private static String[] splitLines(String s) {
        return s.split("\n", -1);
    }

    private static String replaceLiteralAll(String content, String oldStr, String newStr) {
        StringBuilder sb = new StringBuilder(content.length());
        int pos = 0;
        int idx;
        while ((idx = content.indexOf(oldStr, pos)) >= 0) {
            sb.append(content, pos, idx).append(newStr);
            pos = idx + oldStr.length();
        }
        sb.append(content, pos, content.length());
        return sb.toString();
    }

    private static int countLineNumber(String s, int charIdx) {
        int line = 1;
        int limit = Math.min(charIdx, s.length());
        for (int i = 0; i < limit; i++) {
            if (s.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }
}

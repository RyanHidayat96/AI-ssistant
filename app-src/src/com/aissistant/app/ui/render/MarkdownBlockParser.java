package com.aissistant.app.ui.render;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java model and native bridge for interleaved Markdown block parsing,
 * UTF-16 syntax highlight spans, and thinking-duration labels.
 * Uses {@code markdown-ast-rs} via JNI when loaded and falls back identically in Java.
 */
public final class MarkdownBlockParser {

    public enum BlockType {
        PROSE,
        HEADING,
        CODE,
        TABLE,
        QUOTE,
        HR
    }

    public static final class Block {
        public final BlockType type;
        public final String text;
        public final int level;
        public final String lang;
        public final String code;
        public final int lineCount;
        public final boolean shell;
        public final List<String> headers;
        public final List<List<String>> rows;

        private Block(BlockType type, String text, int level, String lang, String code,
                      int lineCount, boolean shell, List<String> headers, List<List<String>> rows) {
            this.type = type;
            this.text = text == null ? "" : text;
            this.level = level;
            this.lang = lang == null ? "text" : lang;
            this.code = code == null ? "" : code;
            this.lineCount = lineCount;
            this.shell = shell;
            this.headers = headers == null ? Collections.<String>emptyList() : headers;
            this.rows = rows == null ? Collections.<List<String>>emptyList() : rows;
        }

        public static Block prose(String text) {
            return new Block(BlockType.PROSE, text, 0, "", "", 0, false, null, null);
        }

        public static Block heading(int level, String text) {
            return new Block(BlockType.HEADING, text, level, "", "", 0, false, null, null);
        }

        public static Block code(String lang, String code, int lineCount, boolean shell) {
            String cleanLang = (lang == null || lang.trim().isEmpty())
                    ? "text" : lang.trim().toLowerCase(Locale.ROOT);
            return new Block(BlockType.CODE, "", 0, cleanLang, code, lineCount, shell, null, null);
        }

        public static Block table(List<String> headers, List<List<String>> rows) {
            return new Block(BlockType.TABLE, "", 0, "", "", 0, false,
                    Collections.unmodifiableList(new ArrayList<>(headers)),
                    Collections.unmodifiableList(new ArrayList<>(rows)));
        }

        public static Block quote(String text) {
            return new Block(BlockType.QUOTE, text, 0, "", "", 0, false, null, null);
        }

        public static Block hr() {
            return new Block(BlockType.HR, "", 0, "", "", 0, false, null, null);
        }

        public String headerLabel() {
            String upper = lang.toUpperCase(Locale.ROOT);
            return lineCount > 1 ? (upper + " \u2022 " + lineCount + " lines") : upper;
        }
    }

    public static final class HighlightSpan {
        public final int start;
        public final int end;
        public final String kind;

        public HighlightSpan(int start, int end, String kind) {
            this.start = start;
            this.end = end;
            this.kind = kind == null ? "" : kind;
        }
    }

    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_CACHE_INPUT_CHARS = 24000;

    private static final Map<String, List<Block>> BLOCK_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<Block>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<Block>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    private static final Map<String, List<HighlightSpan>> HIGHLIGHT_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<HighlightSpan>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<HighlightSpan>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    private MarkdownBlockParser() { }

    /** Evicts cached parse/highlight trees under memory pressure. */
    public static void clearCaches() {
        BLOCK_CACHE.clear();
        HIGHLIGHT_CACHE.clear();
    }

    /** Returns current cache entry counts [blocks, highlightSpans]. */
    public static int[] cacheSizes() {
        return new int[] { BLOCK_CACHE.size(), HIGHLIGHT_CACHE.size() };
    }

    public static List<Block> parseBlocks(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return Collections.emptyList();
        }
        boolean cacheable = markdown.length() <= MAX_CACHE_INPUT_CHARS;
        if (cacheable) {
            List<Block> cached = BLOCK_CACHE.get(markdown);
            if (cached != null) return cached;
        }
        List<Block> parsed = null;
        try {
            String json = AissistantCoreNative.parseMarkdownBlocks(markdown);
            parsed = decodeBlocksJson(json);
        } catch (Throwable ignored) {
            // Preserve safe prose rendering if native JSON decode fails
        }
        if (parsed == null) {
            parsed = Collections.singletonList(Block.prose(markdown));
        }
        if (cacheable) {
            BLOCK_CACHE.put(markdown, parsed);
        }
        return parsed;
    }

    public static List<HighlightSpan> highlightCode(String lang, String code) {
        if (code == null || code.isEmpty()) {
            return Collections.emptyList();
        }
        String normLang = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT);
        boolean cacheable = code.length() <= MAX_CACHE_INPUT_CHARS;
        String key = cacheable ? (normLang + "\0" + code) : null;
        if (cacheable) {
            List<HighlightSpan> cached = HIGHLIGHT_CACHE.get(key);
            if (cached != null) return cached;
        }
        List<HighlightSpan> spans = null;
        if (!isExtendedHighlightLang(normLang)) {
            try {
                String json = AissistantCoreNative.highlightCode(lang == null ? "" : lang, code);
                spans = decodeSpansJson(json);
            } catch (Throwable ignored) {
                // Fall back to extended/local span pass
            }
        }
        if (spans == null || (spans.isEmpty() && !normLang.isEmpty())) {
            List<HighlightSpan> javaSpans = highlightCodeJava(normLang, code);
            if (spans == null || !javaSpans.isEmpty()) {
                spans = javaSpans;
            }
        }
        if (cacheable && spans != null) {
            HIGHLIGHT_CACHE.put(key, spans);
        }
        return spans == null ? Collections.<HighlightSpan>emptyList() : spans;
    }

    public static String formatThinkingDuration(long durationMs, boolean active) {
        return AissistantCoreNative.formatThinkingDuration(durationMs, active);
    }

    private static List<Block> decodeBlocksJson(String json) throws Exception {
        if (json == null || json.isEmpty()) return Collections.emptyList();
        JSONArray arr = new JSONArray(json);
        List<Block> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String type = obj.optString("type", "prose");
            switch (type) {
                case "heading":
                    out.add(Block.heading(obj.optInt("level", 1), obj.optString("text", "")));
                    break;
                case "code":
                    out.add(Block.code(
                            obj.optString("lang", "text"),
                            obj.optString("code", ""),
                            obj.optInt("lines", 0),
                            obj.optBoolean("shell", false)));
                    break;
                case "table": {
                    JSONArray h = obj.optJSONArray("headers");
                    List<String> headers = new ArrayList<>();
                    if (h != null) {
                        for (int j = 0; j < h.length(); j++) headers.add(h.optString(j, ""));
                    }
                    JSONArray r = obj.optJSONArray("rows");
                    List<List<String>> rows = new ArrayList<>();
                    if (r != null) {
                        for (int j = 0; j < r.length(); j++) {
                            JSONArray rowArr = r.optJSONArray(j);
                            List<String> row = new ArrayList<>();
                            if (rowArr != null) {
                                for (int k = 0; k < rowArr.length(); k++) row.add(rowArr.optString(k, ""));
                            }
                            rows.add(Collections.unmodifiableList(row));
                        }
                    }
                    out.add(Block.table(headers, rows));
                    break;
                }
                case "quote":
                    out.add(Block.quote(obj.optString("text", "")));
                    break;
                case "hr":
                    out.add(Block.hr());
                    break;
                default:
                    out.add(Block.prose(obj.optString("text", "")));
                    break;
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static List<HighlightSpan> decodeSpansJson(String json) throws Exception {
        if (json == null || json.isEmpty()) return Collections.emptyList();
        JSONArray arr = new JSONArray(json);
        List<HighlightSpan> spans = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONArray item = arr.optJSONArray(i);
            if (item == null || item.length() < 3) continue;
            int start = item.optInt(0, -1);
            int end = item.optInt(1, -1);
            String kind = item.optString(2, "");
            if (start >= 0 && end > start && !kind.isEmpty()) {
                spans.add(new HighlightSpan(start, end, kind));
            }
        }
        return Collections.unmodifiableList(spans);
    }

    // ---- Extended highlight support (diff/log/asm/yaml/sql/go) ----

    private static boolean isExtendedHighlightLang(String lk) {
        return "diff".equals(lk) || "patch".equals(lk)
                || "log".equals(lk) || "logcat".equals(lk) || "stacktrace".equals(lk)
                || "asm".equals(lk) || "arm64".equals(lk) || "aarch64".equals(lk) || "s".equals(lk)
                || "hex".equals(lk) || "yaml".equals(lk) || "yml".equals(lk)
                || "sql".equals(lk) || "go".equals(lk) || "golang".equals(lk);
    }

    static List<HighlightSpan> highlightCodeJava(String lang, String code) {
        String lk = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT);
        if ("diff".equals(lk) || "patch".equals(lk)) {
            return highlightDiff(code);
        }
        if ("log".equals(lk) || "logcat".equals(lk) || "stacktrace".equals(lk)) {
            return highlightLog(code);
        }
        boolean isAsm = "asm".equals(lk) || "arm64".equals(lk) || "aarch64".equals(lk) || "s".equals(lk) || "hex".equals(lk);
        boolean isYaml = "yaml".equals(lk) || "yml".equals(lk);
        boolean isSql = "sql".equals(lk);
        boolean isGo = "go".equals(lk) || "golang".equals(lk);
        boolean isShell = "sh".equals(lk) || "bash".equals(lk) || "zsh".equals(lk) || "shell".equals(lk);
        boolean isJava = "java".equals(lk) || "kotlin".equals(lk) || "kt".equals(lk) || "kts".equals(lk);
        boolean isRust = "rust".equals(lk) || "rs".equals(lk);
        boolean isPy = "python".equals(lk) || "py".equals(lk);
        boolean isJs = "js".equals(lk) || "jsx".equals(lk) || "ts".equals(lk) || "tsx".equals(lk)
                || "javascript".equals(lk) || "typescript".equals(lk);
        boolean isJson = "json".equals(lk) || "jsonc".equals(lk);
        boolean isXml = "xml".equals(lk) || "html".equals(lk) || "smali".equals(lk);
        boolean isC = "c".equals(lk) || "h".equals(lk) || "cpp".equals(lk) || "cc".equals(lk)
                || "cxx".equals(lk) || "hpp".equals(lk);
        if (!isShell && !isJava && !isRust && !isPy && !isJs && !isJson && !isXml && !isC
                && !isAsm && !isYaml && !isSql && !isGo) {
            return Collections.emptyList();
        }

        List<HighlightSpan> spans = new ArrayList<>();
        int n = code.length();
        boolean hashCmt = isShell || isPy || isXml || isYaml || isAsm;
        boolean slashCmt = isJava || isRust || isJs || isC || isGo || isJson;
        boolean dashCmt = isSql;
        int i = 0;
        while (i < n) {
            char c = code.charAt(i);
            if ((hashCmt && c == '#')
                    || (isAsm && c == ';')
                    || (dashCmt && c == '-' && i + 1 < n && code.charAt(i + 1) == '-')
                    || (slashCmt && c == '/' && i + 1 < n && code.charAt(i + 1) == '/')) {
                int s = i;
                while (i < n && code.charAt(i) != '\n') i++;
                spans.add(new HighlightSpan(s, i, "cmt"));
                continue;
            }
            if ((slashCmt || isSql) && c == '/' && i + 1 < n && code.charAt(i + 1) == '*') {
                int s = i;
                i += 2;
                while (i + 1 < n && !(code.charAt(i) == '*' && code.charAt(i + 1) == '/')) i++;
                i = (i + 1 < n) ? i + 2 : n;
                spans.add(new HighlightSpan(s, i, "cmt"));
                continue;
            }
            if (isYaml && (i == 0 || code.charAt(i - 1) == '\n')) {
                int k = i;
                while (k < n && (code.charAt(k) == ' ' || code.charAt(k) == '-')) k++;
                int keyStart = k;
                while (k < n && code.charAt(k) != ':' && code.charAt(k) != '\n' && code.charAt(k) != '#') k++;
                if (k > keyStart && k < n && code.charAt(k) == ':') {
                    spans.add(new HighlightSpan(keyStart, k, "kw"));
                    i = k + 1;
                    continue;
                }
            }
            if (c == '"' || (c == '\'' && !isRust)) {
                char q = c;
                int s = i++;
                while (i < n) {
                    if (code.charAt(i) == '\\' && i + 1 < n) { i += 2; continue; }
                    if (code.charAt(i) == q) { i++; break; }
                    if (code.charAt(i) == '\n') break;
                    i++;
                }
                spans.add(new HighlightSpan(s, i, "str"));
                continue;
            }
            if ((isShell || isAsm) && c == '$' && i + 1 < n) {
                char nx = code.charAt(i + 1);
                if (nx == '{' || Character.isLetterOrDigit(nx) || nx == '_') {
                    int s = i++;
                    if (code.charAt(i) == '{') {
                        i++;
                        while (i < n && code.charAt(i) != '}' && code.charAt(i) != '\n') i++;
                        if (i < n && code.charAt(i) == '}') i++;
                    } else {
                        while (i < n && (Character.isLetterOrDigit(code.charAt(i)) || code.charAt(i) == '_')) i++;
                    }
                    spans.add(new HighlightSpan(s, i, "var"));
                    continue;
                }
            }
            boolean prevId = i > 0 && (Character.isLetterOrDigit(code.charAt(i - 1)) || code.charAt(i - 1) == '_');
            if (!prevId && c >= '0' && c <= '9') {
                int s = i++;
                while (i < n && (Character.isLetterOrDigit(code.charAt(i)) || code.charAt(i) == '_'
                        || (code.charAt(i) == '.' && i + 1 < n && Character.isDigit(code.charAt(i + 1))))) {
                    i++;
                }
                spans.add(new HighlightSpan(s, i, "num"));
                continue;
            }
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_') {
                int s = i++;
                while (i < n && (Character.isLetterOrDigit(code.charAt(i)) || code.charAt(i) == '_')) i++;
                String word = code.substring(s, i);
                if (isJavaFallbackKw(word) || (isSql && isSqlKeyword(word)) || (isGo && isGoKeyword(word))) {
                    spans.add(new HighlightSpan(s, i, "kw"));
                } else if (i < n && code.charAt(i) == '(') {
                    spans.add(new HighlightSpan(s, i, "fn"));
                }
                continue;
            }
            i++;
        }
        return Collections.unmodifiableList(spans);
    }

    private static List<HighlightSpan> highlightDiff(String code) {
        List<HighlightSpan> spans = new ArrayList<>();
        int n = code.length();
        int i = 0;
        while (i < n) {
            int lineStart = i;
            int nl = code.indexOf('\n', i);
            int lineEnd = nl < 0 ? n : nl;
            if (lineEnd > lineStart) {
                char first = code.charAt(lineStart);
                String line = code.substring(lineStart, lineEnd);
                if (line.startsWith("@@") || line.startsWith("diff ") || line.startsWith("index ")) {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "hunk"));
                } else if (line.startsWith("+++") || line.startsWith("---")) {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "cmt"));
                } else if (first == '+') {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "add"));
                } else if (first == '-') {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "del"));
                }
            }
            i = nl < 0 ? n : nl + 1;
        }
        return Collections.unmodifiableList(spans);
    }

    private static List<HighlightSpan> highlightLog(String code) {
        List<HighlightSpan> spans = new ArrayList<>();
        int n = code.length();
        int i = 0;
        while (i < n) {
            int lineStart = i;
            int nl = code.indexOf('\n', i);
            int lineEnd = nl < 0 ? n : nl;
            if (lineEnd > lineStart) {
                String low = code.substring(lineStart, lineEnd).toLowerCase(Locale.ROOT);
                if (low.contains("fatal") || low.contains("exception") || low.contains("error")
                        || low.contains("caused by:") || low.contains("failed") || low.startsWith("e ")) {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "del"));
                } else if (low.contains("warn") || low.startsWith("w ")) {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "num"));
                } else if (low.contains("pass") || low.contains("ok ")) {
                    spans.add(new HighlightSpan(lineStart, lineEnd, "add"));
                }
            }
            i = nl < 0 ? n : nl + 1;
        }
        return Collections.unmodifiableList(spans);
    }

    private static boolean isSqlKeyword(String w) {
        String u = w.toUpperCase(Locale.ROOT);
        return "SELECT".equals(u) || "FROM".equals(u) || "WHERE".equals(u) || "INSERT".equals(u)
                || "INTO".equals(u) || "UPDATE".equals(u) || "SET".equals(u) || "DELETE".equals(u)
                || "CREATE".equals(u) || "TABLE".equals(u) || "JOIN".equals(u) || "ON".equals(u)
                || "GROUP".equals(u) || "ORDER".equals(u) || "BY".equals(u) || "LIMIT".equals(u)
                || "AND".equals(u) || "OR".equals(u) || "NOT".equals(u) || "NULL".equals(u);
    }

    private static boolean isGoKeyword(String w) {
        return "func".equals(w) || "package".equals(w) || "import".equals(w) || "var".equals(w)
                || "type".equals(w) || "struct".equals(w) || "interface".equals(w) || "defer".equals(w)
                || "go".equals(w) || "chan".equals(w) || "range".equals(w) || "err".equals(w) || "nil".equals(w);
    }

    private static boolean isJavaFallbackKw(String w) {
        return "if".equals(w) || "else".equals(w) || "for".equals(w) || "while".equals(w)
                || "return".equals(w) || "fn".equals(w) || "let".equals(w) || "const".equals(w)
                || "def".equals(w) || "class".equals(w) || "public".equals(w) || "private".equals(w)
                || "true".equals(w) || "false".equals(w) || "null".equals(w) || "echo".equals(w)
                || "adb".equals(w) || "pm".equals(w) || "am".equals(w) || "su".equals(w);
    }
}

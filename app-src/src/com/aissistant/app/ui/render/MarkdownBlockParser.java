package com.aissistant.app.ui.render;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java model and native bridge for interleaved Markdown block parsing,
 * UTF-16 syntax highlight spans, and thinking-duration labels.
 * Uses {@code aissistant-ui} via JNI for Markdown AST & highlight spans.
 */
public final class MarkdownBlockParser {

    public enum BlockType {
        PROSE,
        HEADING,
        CODE,
        TABLE,
        QUOTE,
        LIST,
        MATH,
        HR
    }

    public static final class ListItem {
        public final int depth;
        public final String marker;
        public final Boolean checked;
        public final String text;

        public ListItem(int depth, String marker, Boolean checked, String text) {
            this.depth = Math.max(0, depth);
            this.marker = marker == null ? "\u2022" : marker;
            this.checked = checked;
            this.text = text == null ? "" : text;
        }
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
        public final List<String> alignments;
        public final List<List<String>> rows;
        public final String callout;
        public final boolean ordered;
        public final List<ListItem> items;
        public final String tex;

        private Block(BlockType type, String text, int level, String lang, String code,
                      int lineCount, boolean shell, List<String> headers, List<String> alignments,
                      List<List<String>> rows, String callout, boolean ordered,
                      List<ListItem> items, String tex) {
            this.type = type;
            this.text = text == null ? "" : text;
            this.level = level;
            this.lang = lang == null ? "text" : lang;
            this.code = code == null ? "" : code;
            this.lineCount = lineCount;
            this.shell = shell;
            this.headers = headers == null ? Collections.<String>emptyList() : headers;
            this.alignments = alignments == null ? Collections.<String>emptyList() : alignments;
            this.rows = rows == null ? Collections.<List<String>>emptyList() : rows;
            this.callout = callout == null ? "" : callout;
            this.ordered = ordered;
            this.items = items == null ? Collections.<ListItem>emptyList() : items;
            this.tex = tex == null ? "" : tex;
        }

        public static Block prose(String text) {
            return new Block(BlockType.PROSE, text, 0, "", "", 0, false, null, null, null, "", false, null, "");
        }

        public static Block heading(int level, String text) {
            return new Block(BlockType.HEADING, text, level, "", "", 0, false, null, null, null, "", false, null, "");
        }

        public static Block code(String lang, String code, int lineCount, boolean shell) {
            String cleanLang = (lang == null || lang.trim().isEmpty())
                    ? "text" : lang.trim().toLowerCase(Locale.ROOT);
            return new Block(BlockType.CODE, "", 0, cleanLang, code, lineCount, shell, null, null, null, "", false, null, "");
        }

        public static Block table(List<String> headers, List<List<String>> rows) {
            return table(headers, null, rows);
        }

        public static Block table(List<String> headers, List<String> alignments, List<List<String>> rows) {
            return new Block(BlockType.TABLE, "", 0, "", "", 0, false,
                    Collections.unmodifiableList(new ArrayList<>(headers)),
                    alignments == null ? Collections.<String>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(alignments)),
                    Collections.unmodifiableList(new ArrayList<>(rows)), "", false, null, "");
        }

        public static Block quote(String text) {
            return quote(text, "");
        }

        public static Block quote(String text, String callout) {
            return new Block(BlockType.QUOTE, text, 0, "", "", 0, false, null, null, null, callout, false, null, "");
        }

        public static Block list(boolean ordered, List<ListItem> items) {
            return new Block(BlockType.LIST, "", 0, "", "", 0, false, null, null, null, "", ordered,
                    items == null ? Collections.<ListItem>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(items)), "");
        }

        public static Block math(String tex) {
            return new Block(BlockType.MATH, "", 0, "", "", 0, false, null, null, null, "", false, null, tex);
        }

        public static Block hr() {
            return new Block(BlockType.HR, "", 0, "", "", 0, false, null, null, null, "", false, null, "");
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
            String json = NativeCore.parseMarkdownBlocks(markdown);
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
        List<HighlightSpan> spans = Collections.emptyList();
        try {
            String json = NativeCore.highlightCode(lang == null ? "" : lang, code);
            spans = decodeSpansJson(json);
        } catch (Throwable ignored) {
            // Preserve safe unstyled rendering if native JSON decode fails
        }
        if (cacheable) {
            HIGHLIGHT_CACHE.put(key, spans);
        }
        return spans;
    }

    public static String formatThinkingDuration(long durationMs, boolean active) {
        return NativeCore.formatThinkingDuration(durationMs, active);
    }

    public static String parseMathAst(String tex) {
        if (tex == null || tex.trim().isEmpty()) return "";
        return NativeCore.callString("ui.markdown", "parseMathAst", tex);
    }

    public static String formatInlineMath(String tex) {
        if (tex == null || tex.trim().isEmpty()) return "";
        String res = NativeCore.callString("ui.markdown", "formatInlineMath", tex);
        return (res == null || res.isEmpty()) ? tex.trim() : res;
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
                    JSONArray a = obj.optJSONArray("alignments");
                    List<String> alignments = new ArrayList<>();
                    if (a != null) {
                        for (int j = 0; j < a.length(); j++) alignments.add(a.optString(j, "left"));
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
                    out.add(Block.table(headers, alignments, rows));
                    break;
                }
                case "quote":
                    out.add(Block.quote(obj.optString("text", ""), obj.optString("callout", "")));
                    break;
                case "list": {
                    boolean ordered = obj.optBoolean("ordered", false);
                    JSONArray arrItems = obj.optJSONArray("items");
                    List<ListItem> items = new ArrayList<>();
                    if (arrItems != null) {
                        for (int j = 0; j < arrItems.length(); j++) {
                            JSONObject li = arrItems.optJSONObject(j);
                            if (li == null) continue;
                            Boolean checked = li.has("checked") && !li.isNull("checked")
                                    ? Boolean.valueOf(li.optBoolean("checked")) : null;
                            items.add(new ListItem(
                                    li.optInt("depth", 0),
                                    li.optString("marker", "\u2022"),
                                    checked,
                                    li.optString("text", "")));
                        }
                    }
                    out.add(Block.list(ordered, items));
                    break;
                }
                case "math":
                    out.add(Block.math(obj.optString("tex", "")));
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
}

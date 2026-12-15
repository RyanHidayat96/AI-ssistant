package com.aissistant.app.ui.render;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade backed by {@code aissistant-ui} for fenced code block detection & extraction.
 */
public final class CodeBlockCardView {

    public static final class CodeBlock {
        private final String language;
        private final String code;
        private final int lineCount;

        public CodeBlock(String language, String code) {
            this.language = language == null || language.trim().isEmpty() ? "text" : language.trim().toLowerCase();
            this.code = code == null ? "" : code.trim();
            this.lineCount = this.code.isEmpty() ? 0 : this.code.split("\\r?\\n").length;
        }

        private CodeBlock(String language, String code, int lineCount) {
            this.language = language;
            this.code = code;
            this.lineCount = lineCount;
        }

        public String language() { return language; }
        public String code() { return code; }
        public int lineCount() { return lineCount; }

        /** Formats the card header text (e.g. "BASH • 12 lines"). */
        public String headerLabel() {
            String lang = language.toUpperCase();
            return lang + (lineCount > 1 ? (" • " + lineCount + " lines") : "");
        }
    }

    private CodeBlockCardView() { }

    public static boolean containsCodeBlock(String markdown) {
        if (markdown == null || markdown.isEmpty()) return false;
        return NativeCore.callBoolean("ui.code_blocks", "containsCodeBlock", markdown);
    }

    public static List<CodeBlock> extractCodeBlocks(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            String json = NativeCore.callString("ui.code_blocks", "extractCodeBlocks", markdown);
            JSONArray arr = new JSONArray(json);
            List<CodeBlock> blocks = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                blocks.add(new CodeBlock(
                        o.optString("language", "text"),
                        o.optString("code", ""),
                        o.optInt("lineCount", 0)));
            }
            return Collections.unmodifiableList(blocks);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
}

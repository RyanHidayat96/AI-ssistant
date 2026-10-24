package com.aissistant.app.ui.render;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Model and renderer for fenced code blocks (```lang ... ```):
 * Language indicator, clean monospace lines, and copy-action metadata.
 */
public final class CodeBlockCardView {

    private static final Pattern CODE_BLOCK_PATTERN = Pattern.compile("(?s)```([a-zA-Z0-9_-]*)\\r?\\n(.*?)(?:```|$)");

    public static final class CodeBlock {
        private final String language;
        private final String code;
        private final int lineCount;

        public CodeBlock(String language, String code) {
            this.language = language == null || language.trim().isEmpty() ? "text" : language.trim().toLowerCase();
            this.code = code == null ? "" : code.trim();
            this.lineCount = this.code.isEmpty() ? 0 : this.code.split("\\r?\\n").length;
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

    /**
     * Checks whether markdown text contains at least one fenced code block.
     */
    public static boolean containsCodeBlock(String markdown) {
        if (markdown == null || markdown.isEmpty()) return false;
        return CODE_BLOCK_PATTERN.matcher(markdown).find();
    }

    /**
     * Extracts all code blocks found in markdown text.
     */
    public static List<CodeBlock> extractCodeBlocks(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return Collections.emptyList();
        }

        List<CodeBlock> blocks = new ArrayList<>();
        Matcher matcher = CODE_BLOCK_PATTERN.matcher(markdown);
        while (matcher.find()) {
            String lang = matcher.group(1);
            String code = matcher.group(2);
            blocks.add(new CodeBlock(lang, code));
        }
        return Collections.unmodifiableList(blocks);
    }
}

package com.aissistant.app.ui.render;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade + DTO over Rust {@code runtime-orchestrator-rs} thinking block extractor.
 */
public final class CollapsibleThinkingView {

    public static final class ThinkingResult {
        private final String thoughtText;
        private final String cleanedVisibleText;
        private final boolean hasThinking;
        private final int wordCount;

        public ThinkingResult(String thoughtText, String cleanedVisibleText, boolean hasThinking) {
            this.thoughtText = thoughtText == null ? "" : thoughtText.trim();
            this.cleanedVisibleText = cleanedVisibleText == null ? "" : cleanedVisibleText.trim();
            this.hasThinking = hasThinking;
            this.wordCount = this.thoughtText.isEmpty() ? 0 : this.thoughtText.split("\\s+").length;
        }

        private ThinkingResult(String thoughtText, String cleanedVisibleText, boolean hasThinking, int wordCount) {
            this.thoughtText = thoughtText == null ? "" : thoughtText;
            this.cleanedVisibleText = cleanedVisibleText == null ? "" : cleanedVisibleText;
            this.hasThinking = hasThinking;
            this.wordCount = wordCount;
        }

        public String thoughtText() { return thoughtText; }
        public String cleanedVisibleText() { return cleanedVisibleText; }
        public boolean hasThinking() { return hasThinking; }
        public int wordCount() { return wordCount; }

        public String summaryLabel() {
            return "💭 Thought process (" + wordCount + " words)";
        }

        public String toCollapsibleMarkdown() {
            if (!hasThinking || thoughtText.isEmpty()) return cleanedVisibleText;
            return "<details>\n<summary>" + summaryLabel() + "</summary>\n\n> "
                    + thoughtText.replace("\n", "\n> ")
                    + "\n</details>\n\n"
                    + cleanedVisibleText;
        }
    }

    private CollapsibleThinkingView() { }

    public static ThinkingResult extractThinking(String rawText, String standaloneReasoning) {
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "extractThinking", rawText, standaloneReasoning);
        try {
            JSONObject o = new JSONObject(raw);
            return new ThinkingResult(
                    o.optString("thoughtText", ""),
                    o.optString("cleanedVisibleText", ""),
                    o.optBoolean("hasThinking", false),
                    o.optInt("wordCount", 0));
        } catch (Throwable ignored) {
            return new ThinkingResult("", rawText == null ? "" : rawText, false);
        }
    }
}

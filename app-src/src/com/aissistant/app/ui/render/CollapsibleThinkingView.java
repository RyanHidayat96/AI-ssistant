package com.aissistant.app.ui.render;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts, parses, and formats model thinking / reasoning blocks (such as <think>...</think>
 * or reasoning_content field) into clean collapsible mobile view containers.
 */
public final class CollapsibleThinkingView {

    private static final Pattern THINK_TAG_PATTERN = Pattern.compile("(?s)<think>(.*?)(?:</think>|$)");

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

        public String thoughtText() { return thoughtText; }
        public String cleanedVisibleText() { return cleanedVisibleText; }
        public boolean hasThinking() { return hasThinking; }
        public int wordCount() { return wordCount; }

        /** Formats the summary line for the collapsible card. */
        public String summaryLabel() {
            return "💭 Thought process (" + wordCount + " words)";
        }

        /** Formats a mobile-friendly collapsible Markdown container. */
        public String toCollapsibleMarkdown() {
            if (!hasThinking || thoughtText.isEmpty()) return cleanedVisibleText;
            return "<details>\n<summary>" + summaryLabel() + "</summary>\n\n> "
                    + thoughtText.replace("\n", "\n> ")
                    + "\n</details>\n\n"
                    + cleanedVisibleText;
        }
    }

    private CollapsibleThinkingView() { }

    /**
     * Extracts thinking content from raw text containing <think> tags or a standalone reasoning field.
     */
    public static ThinkingResult extractThinking(String rawText, String standaloneReasoning) {
        String thoughts = "";
        String visible = rawText == null ? "" : rawText;

        if (standaloneReasoning != null && !standaloneReasoning.trim().isEmpty()) {
            thoughts = standaloneReasoning.trim();
        }

        Matcher m = THINK_TAG_PATTERN.matcher(visible);
        if (m.find()) {
            String extracted = m.group(1).trim();
            if (thoughts.isEmpty()) {
                thoughts = extracted;
            } else {
                thoughts += "\n\n" + extracted;
            }
            visible = m.replaceAll("").trim();
        }

        boolean has = !thoughts.isEmpty();
        return new ThinkingResult(thoughts, visible, has);
    }
}

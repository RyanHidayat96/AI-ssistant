package com.aissistant.app.ui.format;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rustanything.AissistantCoreNative;

/**
 * Enforces the "Direct Execution, Zero AI Slop, Dense Technical Jaksel" formatting contract:
 * Strips conversational pleasantries and meta-preambles, formats clean actionable responses,
 * and ensures mobile-friendly tables and code blocks.
 */
public final class ResponseStyleFormatter {

    private static final Pattern LEADING_SLOP_PATTERN = Pattern.compile(
            "(?is)^\\s*(?:"
                    + "tentu(?: saja)?,?\\s*(?:saya|aku|gue)?(?:\\s+akan|\\s+bisa)?(?:\\s+bantu|\\s+jelaskan|\\s+kerjakan)?[^\\n]*[.:!]?\\r?\\n+"
                    + "|tentu(?: saja)?,?\\s+"
                    + "|baik(?:lah)?,?\\s*(?:saya|aku|gue)?[^\\n]*[.:!]?\\r?\\n+"
                    + "|baik(?:lah)?,?\\s+"
                    + "|berikut\\s+(?:ini\\s+)?(?:adalah\\s+)?(?:langkah|cara|penjelasan|hasil|perintah|solusi)[^\\n]*[:.]?\\r?\\n+"
                    + "|sebagai\\s+(?:seorang\\s+)?(?:asisten|ai|model)[^\\n]*[.:!]?\\r?\\n+"
                    + "|halo,?|hai,?[^\\n]*\\r?\\n+"
                    + "|sure(?: thing)?,?\\s*(?:i(?:'d| would)?\\s+be\\s+happy\\s+to|i\\s+can|here\\s+is|here's)?[^\\n]*[.:!]?\\r?\\n+"
                    + "|sure(?: thing)?,?\\s+"
                    + "|certainly,?[^\\n]*[.:!]?\\r?\\n+"
                    + "|certainly,?\\s+"
                    + "|as\\s+an\\s+ai(?:\\s+assistant)?[^\\n]*[.:!]?\\r?\\n+"
                    + "|great\\s+question!?[^\\n]*\\r?\\n+"
                    + "|here\\s+(?:is|are)\\s+(?:the|some)[^\\n]*[:.]?\\r?\\n+"
                    + ")+"
    );

    private static final Pattern TRAILING_SLOP_PATTERN = Pattern.compile(
            "(?is)\\r?\\n+\\s*(?:"
                    + "(?:"
                    + "semoga\\s+membantu[.!]*"
                    + "|jika\\s+ada\\s+pertanyaan\\s+(?:lain|lebih\\s+lanjut)[^\\n]*"
                    + "|jangan\\s+ragu\\s+untuk\\s+bertanya[^\\n]*"
                    + "|hope\\s+this\\s+helps[.!]*"
                    + "|let\\s+me\\s+know\\s+if\\s+you\\s+(?:need|have)[^\\n]*"
                    + "|feel\\s+free\\s+to\\s+ask[^\\n]*"
                    + ")[ \\t.!,]*"
                    + ")+\\s*$"
    );

    private ResponseStyleFormatter() { }

    /**
     * Strips common conversational filler phrases from the beginning and end of responses.
     */
    public static String stripAiSlop(String rawText) {
        if (AissistantCoreNative.canUseNative(rawText)) {
            return AissistantCoreNative.callString("format-rs", "stripAiSlop", rawText);
        }
        if (rawText == null || rawText.isEmpty()) return "";

        String cleaned = rawText;
        Matcher leadMatcher = LEADING_SLOP_PATTERN.matcher(cleaned);
        if (leadMatcher.find()) {
            cleaned = leadMatcher.replaceFirst("");
        }

        Matcher trailMatcher = TRAILING_SLOP_PATTERN.matcher(cleaned);
        if (trailMatcher.find()) {
            cleaned = trailMatcher.replaceFirst("");
        }

        return cleaned.trim();
    }

    /**
     * Verifies if a response complies with Zero-Slop requirements (no filler openings or closings).
     */
    public static boolean isZeroSlopCompliant(String text) {
        if (AissistantCoreNative.canUseNative(text)) {
            return AissistantCoreNative.callBoolean("format-rs", "isZeroSlopCompliant", text);
        }
        if (text == null || text.trim().isEmpty()) return true;
        return !LEADING_SLOP_PATTERN.matcher(text).find() && !TRAILING_SLOP_PATTERN.matcher(text).find();
    }

    /**
     * Formats an actionable engineering deliverable directly:
     * Status/Outcome -> Code/Command Block -> Structured Table -> Evidence Note.
     */
    public static String formatActionableReport(String directOutcome, String commandBlock,
                                                String tableBlock, String evidenceNote) {
        if (AissistantCoreNative.canUseNative(directOutcome, commandBlock, tableBlock, evidenceNote)) {
            return AissistantCoreNative.callString(
                    "format-rs", "formatActionableReport", directOutcome, commandBlock, tableBlock, evidenceNote);
        }
        StringBuilder sb = new StringBuilder();

        if (directOutcome != null && !directOutcome.trim().isEmpty()) {
            sb.append(stripAiSlop(directOutcome.trim())).append("\n\n");
        }

        if (commandBlock != null && !commandBlock.trim().isEmpty()) {
            String cb = commandBlock.trim();
            if (!cb.startsWith("```")) {
                sb.append("```sh\n").append(cb).append("\n```\n\n");
            } else {
                sb.append(cb).append("\n\n");
            }
        }

        if (tableBlock != null && !tableBlock.trim().isEmpty()) {
            sb.append(tableBlock.trim()).append("\n\n");
        }

        if (evidenceNote != null && !evidenceNote.trim().isEmpty()) {
            sb.append("> **Bukti & Artefak:** ").append(evidenceNote.trim()).append("\n");
        }

        return sb.toString().trim();
    }
}

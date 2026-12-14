package com.aissistant.app.ui.format;

import rustanything.AissistantCoreNative;

/**
 * Enforces the "Direct Execution, Zero AI Slop, Dense Technical Jaksel" formatting contract:
 * Strips conversational pleasantries and meta-preambles, formats clean actionable responses,
 * and ensures mobile-friendly tables and code blocks.
 */
public final class ResponseStyleFormatter {

    private ResponseStyleFormatter() { }

    /**
     * Strips common conversational filler phrases from the beginning and end of responses.
     */
    public static String stripAiSlop(String rawText) {
        if (rawText == null || rawText.isEmpty()) return "";
        return AissistantCoreNative.callString("format-rs", "stripAiSlop", rawText);
    }

    /**
     * Verifies if a response complies with Zero-Slop requirements (no filler openings or closings).
     */
    public static boolean isZeroSlopCompliant(String text) {
        if (text == null || text.trim().isEmpty()) return true;
        return AissistantCoreNative.callBoolean("format-rs", "isZeroSlopCompliant", text);
    }

    /**
     * Formats an actionable engineering deliverable directly:
     * Status/Outcome -> Code/Command Block -> Structured Table -> Evidence Note.
     */
    public static String formatActionableReport(String directOutcome, String commandBlock,
                                                String tableBlock, String evidenceNote) {
        return AissistantCoreNative.callString(
                "format-rs", "formatActionableReport",
                directOutcome == null ? "" : directOutcome,
                commandBlock == null ? "" : commandBlock,
                tableBlock == null ? "" : tableBlock,
                evidenceNote == null ? "" : evidenceNote);
    }
}

package com.aissistant.app.runtime;

/** Formats bounded, provenance-preserving evidence for the next model turn. */
public final class InvestigationLedger {
    private static final int OBSERVATION_LIMIT = 2100;

    private InvestigationLedger() { }

    /**
     * Labels raw tool output without pretending it proves the requested outcome.
     * Failed or ambiguous output remains UNKNOWN until a fresh check reconciles it.
     */
    public static String modelRecord(String action, String output, String evidenceId) {
        String rawAction = compact(action);
        String rawOutput = output == null || output.trim().isEmpty() ? "(no output)" : output.trim();
        boolean failed = TaskRunPolicy.failed(rawOutput);
        String type = failed ? "UNKNOWN" : "OBSERVATION";
        String limitation = failed
                ? "The operation did not establish the requested fact; use a fresh check to observe the current target before replaying an effect."
                : "Raw tool evidence is scoped to this operation and does not by itself prove the requested outcome.";
        StringBuilder record = new StringBuilder(2600);
        record.append("EVIDENCE RECORD\n")
                .append("TYPE: ").append(type).append('\n')
                .append("SOURCE: ").append(rawAction).append('\n')
                .append("OBSERVATION:\n").append(excerpt(rawOutput, OBSERVATION_LIMIT)).append('\n')
                .append("LIMITATIONS: ").append(limitation).append('\n')
                .append("EVIDENCE ID: ").append(evidenceId == null ? "unavailable" : evidenceId).append('\n')
                .append("NEXT DECISION: distinguish what this record proves from what remains unknown; use the smallest next check.");
        return record.toString();
    }

    public static String historicalRecord(String output) {
        return excerpt(output == null ? "(no output)" : output, 2400)
                + "\n[HISTORICAL EVIDENCE RETRIEVED: this retrieval was not saved again. "
                + "Use its source facts; do not read evidence of this retrieval.]";
    }

    private static String compact(String value) {
        if (value == null || value.trim().isEmpty()) return "tool action";
        return value.replaceAll("\\s+", " ").trim();
    }

    private static String excerpt(String value, int cap) {
        if (value == null) return "";
        if (value.length() <= cap) return value;
        int half = Math.max(1, cap / 2);
        return value.substring(0, half) + "\n[... " + (value.length() - cap)
                + " characters omitted; read saved evidence for the omitted range ...]\n"
                + value.substring(value.length() - half);
    }
}

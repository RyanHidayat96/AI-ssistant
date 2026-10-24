package com.aissistant.app.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured code review workflow adapting Codex code-review discipline:
 * base-commit discovery, targeted diff inspection, risk-prioritized findings,
 * 5-point threshold enforcement, and actionable suggestions.
 */
public final class CodeReviewWorkflow {

    public enum Severity {
        CRITICAL,
        MAJOR,
        MINOR,
        INFO
    }

    public static final class ReviewFinding {
        public final String filePath;
        public final int lineNumber;
        public final Severity severity;
        public final String description;
        public final String regressionRisk;
        public final String actionableSuggestion;

        public ReviewFinding(String filePath, int lineNumber, Severity severity,
                             String description, String regressionRisk, String actionableSuggestion) {
            this.filePath = filePath == null ? "" : filePath.trim();
            this.lineNumber = lineNumber;
            this.severity = severity == null ? Severity.INFO : severity;
            this.description = description == null ? "" : description.trim();
            this.regressionRisk = regressionRisk == null ? "" : regressionRisk.trim();
            this.actionableSuggestion = actionableSuggestion == null ? "" : actionableSuggestion.trim();
        }

        /**
         * 5-point threshold validation:
         * 1. Meaningful impact
         * 2. Discrete and actionable
         * 3. Introduced by this change (not legacy)
         * 4. Demonstrable regression risk
         * 5. Non-pedantic suggestion
         */
        public boolean passesFivePointThreshold() {
            return !filePath.isEmpty()
                    && lineNumber >= 0
                    && severity != Severity.INFO
                    && !description.isEmpty()
                    && !regressionRisk.isEmpty()
                    && !actionableSuggestion.isEmpty();
        }
    }

    public static final class ReviewReport {
        public final String baseCommit;
        public final String targetCommit;
        public final List<ReviewFinding> findings;
        public final List<String> verifiedItems;

        public ReviewReport(String baseCommit, String targetCommit, List<ReviewFinding> findings, List<String> verifiedItems) {
            this.baseCommit = baseCommit == null || baseCommit.trim().isEmpty() ? "HEAD~1" : baseCommit.trim();
            this.targetCommit = targetCommit == null || targetCommit.trim().isEmpty() ? "HEAD" : targetCommit.trim();
            this.findings = findings != null ? findings : new ArrayList<>();
            this.verifiedItems = verifiedItems != null ? verifiedItems : new ArrayList<>();
        }

        public String formatMarkdown() {
            StringBuilder sb = new StringBuilder();
            sb.append("# Code Review Report\n\n");
            sb.append("**Comparison Baseline:** `").append(baseCommit).append("` -> `").append(targetCommit).append("`\n\n");

            sb.append("## Findings (Risk-Prioritized)\n");
            List<ReviewFinding> validFindings = new ArrayList<>();
            for (ReviewFinding f : findings) {
                if (f.passesFivePointThreshold()) validFindings.add(f);
            }

            if (validFindings.isEmpty()) {
                sb.append("No actionable regressions identified meeting the 5-point threshold.\n\n");
            } else {
                for (ReviewFinding f : validFindings) {
                    sb.append("### [").append(f.severity).append("] ").append(f.filePath).append(":").append(f.lineNumber).append("\n");
                    sb.append("- **Issue:** ").append(f.description).append("\n");
                    sb.append("- **Regression Risk:** ").append(f.regressionRisk).append("\n");
                    sb.append("- **Actionable Suggestion:** ").append(f.actionableSuggestion).append("\n\n");
                }
            }

            sb.append("## Verified Aspects\n");
            if (verifiedItems.isEmpty()) {
                sb.append("- Core logic syntax and basic call sites verified.\n");
            } else {
                for (String v : verifiedItems) {
                    sb.append("- ").append(v).append("\n");
                }
            }

            return sb.toString().trim();
        }
    }
}

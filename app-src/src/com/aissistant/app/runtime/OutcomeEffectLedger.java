package com.aissistant.app.runtime;

import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Tracks a short, user-visible effect across tool turns. It is deliberately semantic rather than
 * app-specific: text entry alone is not completion, a recognized commit control is not completion,
 * and only a later target observation containing both the requested payload and a success state is.
 */
public final class OutcomeEffectLedger {
    public static final class Outcome {
        private static final Outcome NONE = new Outcome(false, "");
        private final boolean verified;
        private final String summary;

        private Outcome(boolean verified, String summary) {
            this.verified = verified;
            this.summary = summary;
        }

        public boolean verified() { return verified; }
        public String summary() { return summary; }
    }

    private static final Pattern COMMIT_CONTROL = Pattern.compile(
            "(?i)(?:desc|text)=\"[^\"]*(?:send|submit|save|post|publish|confirm|approve|pay|delete|finish|done)[^\"]*\""
                    + "|(?:id|resource)=?[^\\s\"]*(?:send|submit|save|post|publish|confirm|approve|pay|delete|finish|done)");
    private static final Pattern SUCCESS_STATE = Pattern.compile(
            "(?i)(?:desc|text)=\"[^\"]*(?:delivered|sent|success(?:ful)?|completed|saved|submitted|published|confirmed|approved|done)[^\"]*\"");
    private static final Pattern FAILURE_STATE = Pattern.compile(
            "(?i)(?:not delivered|failed|failure|error|retry|pending|unsent|cancelled)");

    private String goal;
    private String draftPackage = "";
    private String draftPayload = "";
    private String committedPackage = "";
    private String committedPayload = "";
    private boolean verified;

    public OutcomeEffectLedger(String goal) {
        this.goal = goal == null ? "" : goal;
    }

    public void setGoal(String goal) {
        this.goal = goal == null ? "" : goal;
    }

    /** Refuses any later attempt to replay an externally committed, already verified payload. */
    public String blockDuplicate(String toolName, JSONObject args) {
        if (!verified || !"act_app".equals(toolName) || args == null) return "";
        String action = args.optString("action", "").trim().toLowerCase(Locale.US);
        String pkg = args.optString("package", "").trim();
        String payload = args.optString("text", "").trim();
        boolean sameTarget = committedPackage.equals(pkg);
        if (("set_text".equals(action) && sameTarget && committedPayload.equals(payload))
                || ("click".equals(action) && sameTarget)) {
            return "[RUNTIME NOT_EXECUTED: OUTCOME_ALREADY_VERIFIED. A fresh target observation already proved "
                    + "the requested externally visible effect. Do not replay the submission; give the final result.]";
        }
        return "";
    }

    /** Records an action or determines whether a fresh observation proves its outcome. */
    public Outcome record(String toolName, JSONObject args, String result) {
        if (verified) return new Outcome(true, "Outcome was already verified by fresh target evidence.");
        String output = result == null ? "" : result;
        if ("act_app".equals(toolName) && args != null && output.contains("ok=true")) {
            String action = args.optString("action", "").trim().toLowerCase(Locale.US);
            String pkg = args.optString("package", "").trim();
            if ("set_text".equals(action)) {
                String payload = args.optString("text", "").trim();
                if (!payload.isEmpty() && goalContains(payload)) {
                    draftPackage = pkg;
                    draftPayload = payload;
                }
            } else if ("click".equals(action) && !draftPayload.isEmpty()
                    && draftPackage.equals(pkg) && COMMIT_CONTROL.matcher(output).find()) {
                committedPackage = draftPackage;
                committedPayload = draftPayload;
            }
            return Outcome.NONE;
        }
        if (!"observe_app".equals(toolName) || args == null || committedPayload.isEmpty()) return Outcome.NONE;
        String pkg = args.optString("package", "").trim();
        if (!committedPackage.equals(pkg) || FAILURE_STATE.matcher(output).find()) return Outcome.NONE;
        if (containsVisiblePayload(output, committedPayload) && SUCCESS_STATE.matcher(output).find()) {
            verified = true;
            return new Outcome(true, "A post-action target observation contains the requested payload and a success state.");
        }
        return Outcome.NONE;
    }

    private boolean goalContains(String payload) {
        return normalize(goal).contains(normalize(payload));
    }

    private static boolean containsVisiblePayload(String output, String payload) {
        return normalize(output).contains("text=\"" + normalize(payload) + "\"")
                || normalize(output).contains("desc=\"" + normalize(payload) + "\"");
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.US).trim().replaceAll("\\s+", " ");
    }
}

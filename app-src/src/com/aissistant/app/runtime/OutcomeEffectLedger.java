package com.aissistant.app.runtime;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Tracks user-visible effects across tool turns. It keeps exact effect fingerprints so a verified
 * outcome cannot replay the same UI action, shell mutation, installation, or tool dispatch.
 * Completion still needs fresh target evidence; a successful tool return is never enough.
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
    private final HashSet<String> completedEffectFingerprints = new HashSet<>();

    public OutcomeEffectLedger(String goal) {
        this.goal = goal == null ? "" : goal;
    }

    public void setGoal(String goal) {
        this.goal = goal == null ? "" : goal;
    }

    /** Refuses an exact externally visible effect only after a fresh outcome verification. */
    public String blockDuplicate(String toolName, JSONObject args) {
        if (!verified || args == null) return "";
        String fingerprint = effectFingerprint(toolName, args);
        if (!fingerprint.isEmpty() && completedEffectFingerprints.contains(fingerprint)) {
            return "[RUNTIME NOT_EXECUTED: OUTCOME_ALREADY_VERIFIED. Fresh evidence already proved this exact "
                    + "effect. Do not replay it; give the final result.]";
        }
        return "";
    }

    /** Records an action or determines whether a fresh observation proves its outcome. */
    public Outcome record(String toolName, JSONObject args, String result) {
        if (verified) return new Outcome(true, "Outcome was already verified by fresh target evidence.");
        String output = result == null ? "" : result;
        if (isSuccessfulEffect(toolName, args, output)) {
            completedEffectFingerprints.add(effectFingerprint(toolName, args));
        }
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

    private static boolean isSuccessfulEffect(String toolName, JSONObject args, String output) {
        if (args == null || TaskStepController.mayHaveSideEffect(toolName, actionFor(toolName, args))) {
            if (output == null || output.trim().isEmpty()) return false;
            String low = output.toLowerCase(Locale.US);
            return !low.contains("not executed") && !low.contains("tool error")
                    && !low.contains("runtime not_executed") && !FAILURE_STATE.matcher(output).find();
        }
        return false;
    }

    private static String actionFor(String toolName, JSONObject args) {
        if ("run_shell".equals(toolName)) return args.optString("command", "");
        if ("rea_dispatch".equals(toolName)) return args.optString("tool", "");
        return args.toString();
    }

    private static String effectFingerprint(String toolName, JSONObject args) {
        if (toolName == null || toolName.trim().isEmpty() || args == null) return "";
        return toolName.trim().toLowerCase(Locale.US) + "|" + canonicalJson(args);
    }

    private static String canonicalJson(JSONObject json) {
        List<String> keys = new ArrayList<>();
        Iterator<String> iterator = json.keys();
        while (iterator.hasNext()) keys.add(iterator.next());
        Collections.sort(keys);
        StringBuilder out = new StringBuilder();
        for (String key : keys) {
            Object value = json.opt(key);
            out.append(key).append('=').append(value == null ? "" : String.valueOf(value).trim()).append(';');
        }
        return out.toString();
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

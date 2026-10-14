package com.aissistant.app.runtime;

import com.aissistant.app.execution.ShellCommandShape;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bounds only demonstrated stagnation. It never treats a command family, read-only work, or a
 * failed helper as proof that a repair is required or that a task is impossible.
 */
public final class RunGuard {
    private static final int SAME_RESULT_NUDGE = 3;
    private static final int SAME_RESULT_STOP = 12;
    /** Global per-run tool budget. A bounded report follows instead of more model/tool churn. */
    private static final int TOTAL_CALL_STOP = 160;
    private static final int EMPTY_EVIDENCE_PIVOT_LIMIT = 3;
    /** Three unchanged progress samples over this interval mean waiting is no longer evidence. */
    private static final long HEAVY_JOB_STALL_MS = 90_000L;
    private static final int HEAVY_JOB_STALL_SAMPLES = 3;
    private static final Pattern PROGRESS = Pattern.compile(
            "(?i)\\b(?:progress\\s*:\\s*)?(\\d{1,9})\\s*(?:of|/)\\s*(\\d{1,9})\\b");
    private final Map<String, String> latest = new LinkedHashMap<String, String>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> entry) { return size() > 128; }
    };
    private final Map<String, Integer> failureFamilies = new LinkedHashMap<String, Integer>();
    private int calls;
    private int repeatedSameResult;
    private int repeatedEvidenceRead;
    private boolean exhausted;
    /** Karpathy #4: a completion claim recorded while no verification observation followed it. */
    private String pendingClaim = "";
    /** Karpathy #3: target named by the task; mutations outside it are scope drift. */
    private String scopeTarget = "";
    private int scopeDrift;
    /** Last materialized long-job progress marker, kept independently from exact command text. */
    private String heavyProgress = "";
    private long heavyProgressSince = -1L;
    private int heavyProgressSamples;
    private boolean heavyJobStalled;
    /** Polling a background job without fresh progress is evidence-free busy waiting. */
    private String backgroundJob = "";
    private int backgroundJobPolls;
    /** Empty pattern searches need one artifact/selector check before more query variants. */
    private int emptySearches;
    private boolean emptySearchGate;
    private int emptyEvidencePivots;
    /**
     * The same INFORMATION can come back from differently worded checks. Counting per command
     * misses that, so the result itself (normalized) is counted across the whole run. Kept apart
     * from {@link #latest} on purpose: this answers "did I learn anything new?", not "did I repeat
     * a command?". Any run of this kind is a routing problem, never proof about the target.
     */
    private final Map<String, Integer> resultCounts = new LinkedHashMap<String, Integer>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Integer> entry) { return size() > 128; }
    };
    /** Below this many characters a result is treated as an acknowledgement, not information. */
    private static final int SIGNATURE_MIN_CHARS = 12;
    /** No-information results needed before the run is told it is re-asking the same question. */
    private static final int RESULT_REPEAT_NUDGE = 3;
    /** …and before the run is stopped with a report instead of more variants. */
    private static final int RESULT_REPEAT_STOP = 6;
    /** Set while the run is re-asking; blocks another query of the same kind before it executes. */
    private boolean reAskGate;

    public void reset() {
        latest.clear();
        failureFamilies.clear();
        calls = 0;
        repeatedSameResult = 0;
        repeatedEvidenceRead = 0;
        exhausted = false;
        pendingClaim = "";
        scopeTarget = "";
        scopeDrift = 0;
        heavyProgress = "";
        heavyProgressSince = -1L;
        heavyProgressSamples = 0;
        heavyJobStalled = false;
        backgroundJob = "";
        backgroundJobPolls = 0;
        emptySearches = 0;
        emptySearchGate = false;
        emptyEvidencePivots = 0;
        resultCounts.clear();
        reAskGate = false;
    }

    public boolean reportOnly() { return exhausted; }

    public String observe(String action, String output) {
        return observe(action, output, System.currentTimeMillis());
    }

    /** Package-visible clock seam keeps stall handling deterministic in desktop tests. */
    public String observe(String action, String output, long nowMs) {
        // Redirects are advice before execution. They must not consume the call budget, seed
        // repetition detection, or turn into a fake failed observation on the next model turn.
        if (TaskRunPolicy.wasNotExecuted(output)) return "";
        calls++;
        String key = normalize(action);
        String result = output == null ? "" : output;
        String prior = latest.put(key, result);
        repeatedSameResult = result.equals(prior) ? repeatedSameResult + 1 : 0;
        if (startsBackgroundJob(key)) {
            backgroundJob = shortText(key);
            backgroundJobPolls = 0;
        } else if (!backgroundJob.isEmpty() && backgroundJobFinished(key, result)) {
            backgroundJob = "";
            backgroundJobPolls = 0;
        }

        boolean evidenceRead = key.startsWith("read_evidence");
        repeatedEvidenceRead = evidenceRead && result.equals(prior) ? repeatedEvidenceRead + 1 : 0;
        String triage = capabilityTriage(prior == null ? failureFamily(result) : null);
        String stalledJob = observeHeavyJobProgress(result, nowMs);
        String emptyEvidence = observeEmptySearch(key, result);
        String repeatedEvidence = observeRepeatedInformation(result);

        // ---- Karpathy goal + scope checks -------------------------------------------------
        boolean verifies = verifiesOutcome(key);
        if (verifies) pendingClaim = "";
        else if (isSuccessClaim(key)) pendingClaim = key;
        String named = namedTarget(key);
        if (!named.isEmpty() && scopeTarget.isEmpty()) scopeTarget = named;
        if (isMutation(key)) {
            if (!scopeTarget.isEmpty() && !key.contains(scopeTarget)) scopeDrift++;
            else scopeDrift = 0;
        }
        if (!pendingClaim.isEmpty()) {
            String claim = pendingClaim;
            pendingClaim = "";
            return triage + "\n[RUNTIME GOAL CHECK: this run recorded the claim [" + shortText(claim) + "] without a "
                    + "verification observation after it. Show the requested outcome (state, UI, permission, file or log) "
                    + "before reporting success - a command exit code is not the outcome.]";
        }
        if (scopeDrift >= 2) {
            scopeDrift = 0;
            return triage + "\n[RUNTIME SCOPE CHECK: this task's named target is " + scopeTarget
                    + ", but a change was applied outside it. Keep changes surgical: every changed file, package, "
                    + "setting or path must trace to the request. Leave the unrelated change alone and mention it.]";
        }

        if (calls >= TOTAL_CALL_STOP) {
            exhausted = true;
            return triage + "\n[RUNTIME BUDGET: " + calls + " tool calls used. Stop execution and report current evidence, "
                    + "verified results, uncertainty, and one specific resume step. The budget is not proof task is impossible.]";
        }
        if (!stalledJob.isEmpty()) return triage + "\n" + stalledJob;
        if (!repeatedEvidence.isEmpty()) return triage + "\n" + repeatedEvidence;
        if (!emptyEvidence.isEmpty()) return triage + "\n" + emptyEvidence;
        if (repeatedEvidenceRead == 2) {
            return triage + "\n[RUNTIME PIVOT: the same historical evidence was retrieved repeatedly. Use the recorded fact now; "
                    + "do not retrieve it again unless a different offset or source is necessary.]";
        }
        if (repeatedSameResult >= SAME_RESULT_STOP) {
            exhausted = true;
            return triage + "\n[RUNTIME STAGNATION: identical action and result repeated " + repeatedSameResult
                    + " times. Stop this run. Report what this pattern proves and the next meaningfully different check.]";
        }
        if (repeatedSameResult == SAME_RESULT_NUDGE || repeatedSameResult == 6 || repeatedSameResult == 10) {
            return triage + "\n[RUNTIME PIVOT: identical action/result pair is repeating. Do not retry it unchanged. "
                    + "State the current hypothesis, then choose an independent observation, different input, or a concise evidence report.]";
        }
        return triage;
    }

    /** Do not spend another timed wait on a background job whose own marker has stopped moving. */
    public String stalledJobWaitRedirect(String action) {
        if (!heavyJobStalled || action == null) return "";
        String low = normalize(action);
        if (!low.matches("(?s).*\\bsleep\\s+[0-9]+.*")) return "";
        return "[RUNTIME NOT_EXECUTED: STALLED_JOB_WAIT_BLOCKED. Progress " + heavyProgress
                + " did not advance across " + heavyProgressSamples + " observations over at least "
                + (HEAVY_JOB_STALL_MS / 1000L) + "s. Do not wait/poll again. Use materialized partial output, "
                + "cancel only the tracked job if needed, or choose a different bounded method.]";
    }

    /** Allow two useful checks, then require a branch unless progress advances or job finishes. */
    public String backgroundJobPollRedirect(String action) {
        if (backgroundJob.isEmpty() || action == null) return "";
        if (isBlockingBackgroundWait(action)) {
            return "[RUNTIME NOT_EXECUTED: BACKGROUND_WAIT_BLOCKED. " + backgroundJob
                    + " is tracked as a detached job. Timed sleeping, blocking wait, or follow-mode output "
                    + "would freeze this run without new evidence. Make one immediate non-blocking status check; "
                    + "if it is still running, continue an independent bounded step and check again only when a "
                    + "material progress marker is available.]";
        }
        if (!isBackgroundJobPoll(action)) {
            // Real work between checks is progress; only consecutive status checks are the problem.
            backgroundJobPolls = 0;
            return "";
        }
        backgroundJobPolls++;
        if (backgroundJobPolls <= 2) return "";
        return "[RUNTIME NOT_EXECUTED: BACKGROUND_JOB_POLL_BLOCKED. Two checks for " + backgroundJob
                + " completed without a fresh progress marker. Do not keep waiting. Use current partial output, "
                + "cancel the tracked job if it no longer answers the decision, or choose a smaller bounded route.]";
    }

    /** A syntax variation is not a new investigation after repeated empty searches. */
    public String emptyEvidenceRedirect(String action) {
        if (!emptySearchGate || !isSearchAction(action)) return "";
        return "[RUNTIME NOT_EXECUTED: EMPTY_EVIDENCE_SEARCH_BLOCKED. Repeated searches produced no usable match. "
                + "Do not try another query variant yet. First run one bounded artifact/selector validation, "
                + "then use that result to choose a different source, input, or outcome check.]";
    }

    private String observeHeavyJobProgress(String output, long nowMs) {
        Matcher matcher = PROGRESS.matcher(output == null ? "" : output);
        String marker = "";
        while (matcher.find()) {
            try {
                long current = Long.parseLong(matcher.group(1));
                long total = Long.parseLong(matcher.group(2));
                if (total > 0L && current >= 0L && current < total) marker = current + "/" + total;
            } catch (NumberFormatException ignored) { }
        }
        if (marker.isEmpty()) return "";
        if (!marker.equals(heavyProgress)) {
            heavyProgress = marker;
            heavyProgressSince = nowMs;
            heavyProgressSamples = 1;
            heavyJobStalled = false;
            backgroundJobPolls = 0;
            return "";
        }
        heavyProgressSamples++;
        if (!heavyJobStalled && heavyProgressSamples >= HEAVY_JOB_STALL_SAMPLES
                && heavyProgressSince >= 0L && nowMs - heavyProgressSince >= HEAVY_JOB_STALL_MS) {
            heavyJobStalled = true;
            return "[RUNTIME STALLED JOB: background progress stayed at " + heavyProgress + " for at least "
                    + (HEAVY_JOB_STALL_MS / 1000L) + "s across " + heavyProgressSamples + " observations. "
                    + "Blind waits are no longer useful. Preserve usable output, then choose a bounded alternative "
                    + "or report the exact partial state.]";
        }
        return "";
    }

    private static boolean startsBackgroundJob(String action) {
        return ShellCommandShape.hasBackgroundProcess(action);
    }

    private static boolean isBackgroundJobPoll(String action) {
        String low = normalize(action);
        return low.matches("(?s).*\\b(?:kill\\s+-0|ps|pgrep|tail|wait)\\b.*")
                && (low.contains(".log") || low.contains("pid") || low.contains("status"));
    }

    /** Detached work must be checked without occupying the agent turn. */
    private static boolean isBlockingBackgroundWait(String action) {
        String low = normalize(action);
        return low.matches("(?s).*\\bsleep\\s+[0-9]+(?:\\.[0-9]+)?\\b.*")
                || low.matches("(?s).*\\bwait(?:\\s+[^;|&\\r\\n]+)?\\s*(?:;|$).*" )
                || low.matches("(?s).*\\btail\\s+-[^\\r\\n]*f\\b.*")
                || low.matches("(?s).*\\bwhile\\b.*\\b(?:sleep|wait)\\b.*");
    }

    private static boolean backgroundJobFinished(String action, String output) {
        String low = normalize((action == null ? "" : action) + "\n" + (output == null ? "" : output));
        return low.contains("not running") || low.contains("no such process")
                || low.contains("completed") || low.contains("finished") || low.contains("exit status");
    }

    private String observeEmptySearch(String action, String output) {
        if (isEvidenceValidation(action)) {
            emptySearches = 0;
            emptySearchGate = false;
            return "";
        }
        if (!isSearchAction(action)) return "";
        if (!hasNoEvidence(output)) {
            emptySearches = 0;
            emptySearchGate = false;
            return "";
        }
        emptySearches++;
        if (emptySearches < 2) return "";
        if (!emptySearchGate) emptyEvidencePivots++;
        emptySearchGate = true;
        if (emptyEvidencePivots >= EMPTY_EVIDENCE_PIVOT_LIMIT) {
            exhausted = true;
            return "[RUNTIME EMPTY-EVIDENCE LIMIT: " + emptyEvidencePivots
                    + " validated search branches produced no usable match. Stop pattern searching and report the "
                    + "current evidence, attempted branches, uncertainty, and one materially different resume route.]";
        }
        return "[RUNTIME EMPTY-EVIDENCE PIVOT: " + emptySearches
                + " search results contained no usable match. Validate artifact completeness or selector scope once, "
                + "then choose a different source, input, or outcome check. More pattern variants are not new evidence.]";
    }

    private static boolean isSearchAction(String action) {
        String low = normalize(action);
        return low.matches("(?s).*\\b(?:grep|rg|ag|find|strings|readelf|objdump|dexdump)\\b.*");
    }

    /**
     * Counts the same INFORMATION arriving from differently worded checks.
     *
     * Why this exists: a run can ask the same question six different ways and learn nothing, while
     * the per-command repeat counter never fires because every command text is unique. The trigger is
     * the result's own fingerprint, not the command's. A result that carries new content is a normal
     * observation and clears nothing; a result that is empty, an acknowledgement, or a bare failure
     * marker is "no information", and re-asking can never turn it into evidence.
     */
    private String observeRepeatedInformation(String output) {
        String result = output == null ? "" : output;
        String signature = noInformationSignature(result);
        if (signature.isEmpty()) return "";
        Integer prior = resultCounts.get(signature);
        int count = prior == null ? 1 : prior + 1;
        resultCounts.put(signature, count);
        reAskGate = count >= RESULT_REPEAT_NUDGE;
        if (count == RESULT_REPEAT_NUDGE) {
            return "[RUNTIME RE-ASKED: " + count + " consecutive checks returned the same non-information "
                    + "(" + signature + "). Different wording of the same question is not new evidence. Name the exact "
                    + "fact you still lack, then choose a check that can produce a DIFFERENT KIND of answer, or act on "
                    + "what you already have. Never conclude a file, path, or target is absent from a search that "
                    + "returned no match - confirm existence with a check that reports the object itself.]";
        }
        if (count >= RESULT_REPEAT_STOP) {
            exhausted = true;
            return "[RUNTIME RE-ASKED LIMIT: " + count + " consecutive non-informative results. Stop querying. Report "
                    + "the facts you actually hold, the exact unknown, and the single different route that could resolve "
                    + "it - a repeated empty answer is not evidence about the target.]";
        }
        return "";
    }

    /**
     * Blocks another non-informative query before it runs, once the run has already been told it is
     * re-asking. The check exists because advice alone was ignored: a model that has decided a file is
     * missing keeps listing for it. Any check that reports the object itself (existence, size, hash)
     * is still allowed, which is exactly the escape hatch the blocker names.
     */
    public String reAskRedirect(String action) {
        if (!reAskGate || !isNonInformativeQuery(action)) return "";
        return "[RUNTIME NOT_EXECUTED: REASK_BLOCKED. Recent checks returned the same non-information. Another "
                + "listing, search, or same-kind probe would repeat it. Either run a check that reports the object "
                + "itself (existence, size, hash, content) or use the facts you already hold and move to the next "
                + "phase.]";
    }

    /** Queries that can only return another inventory: listing, searching, counting a directory. */
    private static boolean isNonInformativeQuery(String action) {
        String low = normalize(action);
        if (low.isEmpty()) return false;
        if (isEvidenceValidation(low)) return false;   // existence/hash/size checks are the way out
        if (usesToolInventory(low)) return false;
        return low.matches("(?s).*\\b(?:ls|find|locate|tree|du|wc|grep|rg|strings|readelf|objdump)\\b.*")
                || low.matches("(?s).*\\bpm\\s+list\\b.*");
    }

    private static boolean usesToolInventory(String low) {
        return low.contains("agent_tool_find") || low.contains("agent_tool_list")
                || low.contains("agent_tool_resolve") || low.contains("agent_tool_acquire")
                || low.contains("tool-index.tsv") || low.contains("command -v") || low.contains("which ");
    }

    /**
     * Fingerprint of a result that carries no information, else the content's own fingerprint.
     *
     * Length is deliberately NOT the discriminator: two short results with different content are
     * different information. Only genuinely contentless answers collapse to a marker, bare failures
     * collapse to their failure family, and inventories (a listing that prints the same names whatever
     * the query) collapse to a set key. Everything else keys on its own normalized text, so identical
     * content repeated is counted while new content never is.
     */
    private static String noInformationSignature(String output) {
        String normalized = normalize(output);
        if (normalized.isEmpty()) return "empty";
        if (ACK_ONLY.matcher(normalized).matches()) return "ack";
        if (isBareSearchFailure(normalized)) return "no-match";
        String family = failureFamily(normalized);
        if (family != null && normalized.length() < 200) return "fail:" + family;
        java.util.TreeSet<String> names = new java.util.TreeSet<String>();
        int named = 0;
        for (String line : normalized.split("\r?\n")) {
            String value = line.trim();
            if (value.isEmpty()) continue;
            if (++named > 60) return contentKey(normalized);
            if (!INVENTORY_TOKEN.matcher(value).matches()) return contentKey(normalized);
            names.add(value);
        }
        if (names.isEmpty()) return "empty";
        // A single short line is content, not an inventory: two different short facts must not collide.
        if (names.size() < 2) return contentKey(normalized);
        return "inventory:" + names.size() + ":" + Integer.toHexString(names.toString().hashCode());
    }

    /** The result's own text, normalized: identical content collides, different content never does. */
    private static String contentKey(String normalized) {
        return "text:" + Integer.toHexString(normalized.replaceAll("\\s+", " ").hashCode());
    }

    /** Acknowledgement-only answers: a status word, a tick, or a bare exit marker. */
    private static final Pattern ACK_ONLY = Pattern.compile(
            "(?i)(ok|okay|done|success|succeeded|true|yes|none|siap|berhasil|selesai|sukses"
            + "|[\\u2713\\u2714\\u2717\\u2718\\u2610.]+|\\[exit \\d+\\]){1,3}");

    /** A search that simply found nothing: "no match", exit 1, or an empty result marker. */
    private static boolean isBareSearchFailure(String low) {
        return low.contains("no match") || low.contains("no matches") || low.contains("no such file")
                || low.contains("not found") || low.contains("no results") || low.contains("nothing found")
                || low.trim().equals("[exit 1]") || low.contains("[exit 1]\n[exit 1]");
    }

    /** A bare list of names - not evidence content, just a repeated inventory. */
    private static final Pattern INVENTORY_TOKEN =
            Pattern.compile("[\\w.@-]{1,60}(\\.[a-z0-9]{1,8})?(:\\s*\\d+)?");


    private static boolean isEvidenceValidation(String action) {
        String low = normalize(action);
        if (isSearchAction(low)) return false;
        return low.matches("(?s).*\\b(?:test|stat|file|wc|sha(?:1|256)?sum|md5sum|head|tail|"
                + "pm\\s+path|cmd\\s+package\\s+path|dumpsys\\s+package)\\b.*");
    }

    private static boolean hasNoEvidence(String output) {
        String low = normalize(output);
        if (low.isEmpty() || low.contains("no matches") || low.contains("no results")
                || low.contains("not found") || low.contains("[exit 1]")) return true;
        int facts = 0;
        for (String line : low.split("\\r?\\n")) {
            String value = line.trim();
            if (value.isEmpty() || value.matches("[=\\- ]+")
                    || value.matches("(?:[=\\-]{3,}.*|.*[=\\-]{3,})")
                    || value.matches("[a-z][a-z0-9 _-]{0,80}:")) continue;
            facts++;
            if (!"0".equals(value)) return false;
        }
        return facts <= 1;
    }


    private static final java.util.regex.Pattern SUCCESS_CLAIM = java.util.regex.Pattern.compile(
            "(?s).*\\b(sudah|berhasil|sukses|selesai|done|fixed|completed|success|succeeded|terpasang|terverifikasi)\\b.*");
    private static final java.util.regex.Pattern VERIFY_ACTION = java.util.regex.Pattern.compile(
            "(?s).*\\b(cat|ls|stat|dumpsys|logcat|getprop|pidof|ps|pm\\s+(path|list|dump)|uiautomator|"
            + "observe_app|read_evidence|wc|grep|tail|head|md5sum|sha256sum|diff|test|id|date|activity|window)\\b.*");
    private static final java.util.regex.Pattern MUTATION = java.util.regex.Pattern.compile(
            "(?s).*\\b(rm|mv|cp|sed\\s+-i|dd|truncate|chmod|chown|install|uninstall|pm\\s+(install|uninstall|clear|disable)|"
            + "settings\\s+put|setprop|mount|insmod|rmmod|kill|touch|mkdir)\\b.*");
    private static final java.util.regex.Pattern TARGET = java.util.regex.Pattern.compile(
            "\\b(com\\.[A-Za-z0-9_.]+)\\b|(/data/[A-Za-z0-9_./-]+|/system/[A-Za-z0-9_./-]+)");

    /** the model said the work is done (its own words, not the exit code) */
    private static boolean isSuccessClaim(String action) { return SUCCESS_CLAIM.matcher(action == null ? "" : action).matches(); }

    /** the action observes the real outcome rather than assuming it */
    private static boolean verifiesOutcome(String action) {
        if (action == null || action.isEmpty()) return false;
        if (isSuccessClaim(action) && !VERIFY_ACTION.matcher(action).matches()) return false;
        return VERIFY_ACTION.matcher(action).matches();
    }

    /** the action changes device state */
    private static boolean isMutation(String action) {
        if (action == null) return false;
        if (MUTATION.matcher(action).matches()) return true;
        return action.matches("(?s).*[^0-9]>{1,2}\\s*(?!/dev/null\\b).*");
    }

    /** the target identity the task names: a package id or an absolute path */
    private static String namedTarget(String action) {
        if (action == null) return "";
        java.util.regex.Matcher m = TARGET.matcher(action);
        return m.find() ? m.group() : "";
    }

    private static String shortText(String text) {
        String s = text == null ? "" : text.replace('\n', ' ').trim();
        return s.length() > 60 ? s.substring(0, 60) + "..." : s;
    }

    private String capabilityTriage(String family) {
        if (family == null) return "";
        Integer old = failureFamilies.get(family);
        int count = old == null ? 1 : old + 1;
        failureFamilies.put(family, count);
        if (count != 3 && count != 6) return "";
        return "\n[CAPABILITY TRIAGE: " + family + " appeared in " + count + " distinct checks. This is not a blocker by itself. "
                + "Identify the exact prerequisite, test one compatible alternative if available, then report a missing external "
                + "requirement only with the observed evidence and a precise resume step.]";
    }

    private static String failureFamily(String output) {
        String low = normalize(output);
        if (low.contains("no such device") || low.contains("device not present") || low.contains("camera unavailable")
                || low.contains("hardware not supported"))
            return "HARDWARE_OR_INTERFACE";
        if (low.contains("permission denied") || low.contains("unauthorized") || low.contains("forbidden")
                || low.contains("http 401") || low.contains("http 403")) return "ACCESS_OR_ACCOUNT";
        if (low.contains("no space left") || low.contains("out of memory") || low.contains("insufficient storage"))
            return "RESOURCE";
        if (low.contains("network is unreachable") || low.contains("no route to host") || low.contains("connection refused")
                || low.contains("unknown host") || low.contains("dns")) return "REMOTE_OR_NETWORK";
        if (low.contains("command not found") || low.contains("exit 127") || low.contains("not executable")
                || low.contains("exec format error")) return "TOOL_OR_RUNTIME";
        if (low.contains("operation not supported") || low.contains("unsupported")) return "UNSUPPORTED_MECHANISM";
        return null;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.US);
    }
}

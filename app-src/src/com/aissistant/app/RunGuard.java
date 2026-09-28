package com.aissistant.app;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounds repeated work and asks for capability triage before an agent mistakes a recurring failure for progress. */
final class RunGuard {
    private final Map<String, String> observations = new LinkedHashMap<String, String>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> entry) {
            return size() > 128;
        }
    };
    /** Counts one error class across different checks; it nudges triage but never proves a task impossible. */
    private final Map<String, Integer> failureFamilies = new LinkedHashMap<String, Integer>();
    private static final Pattern PAGED_SED = Pattern.compile("\\bsed\\s+-n\\s+['\\\"]?(\\d+(?:,\\d+)?)p['\\\"]?");
    private static final Pattern LITERAL_SEARCH = Pattern.compile("\\b(?:grep|rg)\\b");
    private static final int STATIC_ARTIFACT_NUDGE_AFTER = 8;
    private static final int STATIC_ARTIFACT_PIVOT_AFTER = 16;
    private int repeated, calls, consecutiveEvidenceReads, consecutiveMicroSlices, consecutiveEmptyLiteralSearches;
    private int consecutiveHelperAttempts, sameHelperFailureCount;
    /** repeats of one client-side-tool failure class within the same action family (capability-neutral) */
    private int clientToolFailures;
    private String clientToolFamily = "";
    /** Cumulative read-only artifact work since last target interaction; prevents analysis becoming task avoidance. */
    private int staticArtifactReads;
    private String microSliceFamily = "";
    private String helperFailureFamily = "";
    private boolean exhausted;

    void reset() {
        observations.clear();
        failureFamilies.clear();
        repeated = 0;
        calls = 0;
        consecutiveEvidenceReads = 0;
        consecutiveMicroSlices = 0;
        consecutiveEmptyLiteralSearches = 0;
        consecutiveHelperAttempts = 0;
        sameHelperFailureCount = 0;
        clientToolFailures = 0;
        clientToolFamily = "";
        staticArtifactReads = 0;
        microSliceFamily = "";
        helperFailureFamily = "";
        exhausted = false;
    }

    boolean reportOnly() { return exhausted; }

    String observe(String action, String output) {
        calls++;
        String key = action == null ? "" : action;
        String result = output == null ? "" : output;
        // A quoting/regex slip is a tool-usage mistake, never task evidence: it must not park the run.
        String lowResult = result.toLowerCase(java.util.Locale.ENGLISH);
        boolean toolSlip = lowResult.contains("bad regex") || lowResult.contains("trailing backslash")
                || lowResult.contains("syntax error") || lowResult.contains("unexpected eof")
                || lowResult.contains("command not found");
        String previous = observations.put(key, result);
        repeated = result.equals(previous) ? repeated + 1 : 0;
        boolean evidenceRead = key.trim().startsWith("read_evidence");
        consecutiveEvidenceReads = evidenceRead ? consecutiveEvidenceReads + 1 : 0;
        String microFamily = oneLineSliceFamily(key);
        if (!microFamily.isEmpty() && microFamily.equals(microSliceFamily)) {
            consecutiveMicroSlices++;
        } else {
            microSliceFamily = microFamily;
            consecutiveMicroSlices = microFamily.isEmpty() ? 0 : 1;
        }
        consecutiveEmptyLiteralSearches = emptyLiteralSearch(key, result)
                ? consecutiveEmptyLiteralSearches + 1 : 0;
        boolean targetInteraction = isTargetInteraction(key);
        if (!targetInteraction && !toolSlip && clientSideToolWork(key)) {
            String fam = clientToolFailureFamily(key, result);
            if (!fam.isEmpty()) {
                if (fam.equals(clientToolFamily)) clientToolFailures++;
                else { clientToolFamily = fam; clientToolFailures = 1; }
            }
        } else if (targetInteraction) {
            clientToolFailures = 0;
            clientToolFamily = "";
        }
        if (targetInteraction) {
            staticArtifactReads = 0;
            consecutiveHelperAttempts = 0;
            sameHelperFailureCount = 0;
            helperFailureFamily = "";
        }
        else if (staticArtifactRead(key)) staticArtifactReads++;
        if (!targetInteraction && transformedHelperWork(key) && !toolSlip) {
            consecutiveHelperAttempts++;
            String helperFamily = transformedHelperFailureFamily(key, result);
            if (!helperFamily.isEmpty()) {
                if (helperFamily.equals(helperFailureFamily)) sameHelperFailureCount++;
                else {
                    helperFailureFamily = helperFamily;
                    sameHelperFailureCount = 1;
                }
            }
        } else if (!staticArtifactRead(key)) {
            consecutiveHelperAttempts = 0;
            sameHelperFailureCount = 0;
            helperFailureFamily = "";
        }
        String triage = capabilityTriage(previous == null ? failureFamily(result) : null);
        if (clientToolFailures >= 3) {
            exhausted = true;
            return triage + "\n[RUNTIME: the same client-side tool failure (" + clientToolFamily
                    + ") happened 3 times. Stop rewriting that tool. Run `rt_list`: whatever runtime exists on"
                    + " this device, plus the $TOOLS inventory, is preferred over a custom implementation."
                    + " Only acquire a missing equivalent once, inside finite effort, then continue."
                    + " No further tools this run.]";
        }
        if (clientToolFailures == 2) {
            return triage + "\n[RUNTIME: the same client-side tool failure (" + clientToolFamily
                    + ") happened twice. Before touching that tool again: run `rt_list` and check the $TOOLS"
                    + " inventory - installed capability may already cover this. Change method or use what"
                    + " exists, do not keep patching the same helper.]";
        }
        if (sameHelperFailureCount >= 3) {
            exhausted = true;
            return triage + "\n[RUNTIME: the same transformed-artifact helper failure (" + helperFailureFamily
                    + ") occurred three times. Stop debugging the helper. Do not decode the whole table or "
                    + "rewrite another equivalent helper this run. State the current UI/source anchor, the failed "
                    + "decoder path, and one direct next action: locate the listener/gate near the visible UI id, "
                    + "make one structural query, or perform one runtime observation. No further tools this run.]";
        }
        if (sameHelperFailureCount == 2) {
            return triage + "\n[RUNTIME: the same transformed-artifact helper failure (" + helperFailureFamily
                    + ") happened twice. Treat this decoder/helper branch as failing. Do not keep repairing it "
                    + "unless one tiny valid sample is proven first. Pivot now to the target UI/source anchor, "
                    + "candidate call-site, or runtime behavior test.]";
        }
        if (consecutiveHelperAttempts >= 8) {
            exhausted = true;
            return triage + "\n[RUNTIME: eight consecutive helper/decode attempts occurred without target interaction "
                    + "or a verified action branch. Stop helper work. State verified facts and the smallest direct "
                    + "branch for resume. No further tools this run.]";
        }
        if (consecutiveHelperAttempts == 5) {
            return triage + "\n[RUNTIME: five consecutive helper/decode attempts. A helper is not progress until it "
                    + "yields a decision tied to the requested behavior. Use the current target UI/source anchor "
                    + "or make one runtime observation instead of expanding the helper.]";
        }
        if (staticArtifactReads == STATIC_ARTIFACT_PIVOT_AFTER
                || (staticArtifactReads > STATIC_ARTIFACT_PIVOT_AFTER && staticArtifactReads % 8 == 0)) {
            return triage + "\n[RUNTIME: " + staticArtifactReads
                    + " read-only artifact checks occurred without another target interaction. This is a pivot guard, not a stop. "
                    + "Do not final-report and do not ask the user to continue. "
                    + "The next tool must be one direct progress action: target UI observation, focused listener/gate decompile, "
                    + "smali/resource patch, runtime hook/test, build/install/verify, or a proven concrete blocker.]";
        }
        if (staticArtifactReads == STATIC_ARTIFACT_NUDGE_AFTER) {
            return triage + "\n[RUNTIME: " + STATIC_ARTIFACT_NUDGE_AFTER
                    + " read-only artifact checks occurred. Do not keep inventorying or paging source. "
                    + "Choose one current branch: a writable change location, runtime predicate, configuration condition, "
                    + "or behavior test; execute the bounded action that resolves it.]";
        }
        if (consecutiveEmptyLiteralSearches >= 5) {
            exhausted = true;
            return triage + "\n[RUNTIME: five literal searches produced no match. Stop searching the same representation. "
                    + "State the current facts and use source-to-derived mapping or one structural/runtime observation on resume. "
                    + "No further tools this run.]";
        }
        if (consecutiveEmptyLiteralSearches == 3) {
            return triage + "\n[RUNTIME: three literal searches produced no match. A decoded, indexed, or normalized value "
                    + "may not occur verbatim in the source. Stop literal searching; map the derived value to its source "
                    + "location or make one structural/runtime observation.]";
        }
        if (consecutiveMicroSlices == 5
                || (consecutiveMicroSlices > 5 && consecutiveMicroSlices % 3 == 0)) {
            return triage + "\n[RUNTIME: five sequential paged slices from the same text pipeline produced fragments, not a decision. "
                    + "This is a representation pivot guard, not a stop. Do not final-report and do not ask the user to continue. "
                    + "The next tool must switch representation or resolve the hypothesis directly: use smali/baksmali, a line-number structural query, "
                    + "one coherent excerpt around the exact call-site, or a runtime/UI observation.]";
        }
        if (consecutiveMicroSlices == 3) {
            return triage + "\n[RUNTIME: three sequential paged slices from the same text pipeline. Do not keep paging output. "
                    + "Use a bounded coherent excerpt or a structural query that can resolve the current hypothesis, then synthesize the finding.]";
        }
        if (consecutiveEvidenceReads >= 4) {
            exhausted = true;
            return triage + "\n[RUNTIME: four consecutive historical-evidence retrievals add context but no fresh observation. "
                    + "Stop retrieving evidence, report the facts already extracted, and choose one concrete next action on resume. No further tools this run.]";
        }
        if (consecutiveEvidenceReads == 3) {
            return triage + "\n[RUNTIME: three consecutive historical-evidence retrievals. Do not retrieve evidence of a retrieval or follow a reference chain. "
                    + "Use the source facts now, or make one fresh, task-relevant observation.]";
        }
        if (calls >= 400 || repeated >= 12) {
            exhausted = true;
            return triage + "\n[RUNTIME: execution budget reached (" + calls + " calls, " + repeated
                    + " repeated observations). This is not proof the task is impossible. Report verified "
                    + "results, remaining uncertainty, and the next concrete check. No further tools this run.]";
        }
        if (repeated == 2 || repeated == 6 || repeated == 10) {
            return triage + "\n[RUNTIME: repeated action/result pairs add no new observable evidence. "
                    + "Use an independent observation, revise the hypothesis, or report the remaining question. "
                    + "Do not mutate the device merely to count as progress.]";
        }
        if (calls % 20 == 0) {
            return triage + "\n[RUNTIME CHECKPOINT: use save_checkpoint for goal, sourced facts, failed approaches, "
                    + "changes, verification, rollback and next action. Read-only findings count as progress; "
                    + "command success alone does not verify the outcome.]";
        }
        return triage;
    }

    /** Read-only APK/DEX/native/source inspection is useful only until it yields an action branch. */
    private static boolean staticArtifactRead(String action) {
        if (action == null) return false;
        String low = action.toLowerCase(Locale.US);
        boolean artifact = low.contains(".apk") || low.contains(".dex") || low.contains(".smali")
                || low.contains(".so") || low.contains("jadx") || low.contains("apktool")
                || low.contains("baksmali") || low.contains("/sources") || low.contains("$wd/dec")
                || low.contains("/dec/") || low.contains(" dec/");
        if (!artifact) return false;
        if (low.matches("(?s).*\\b(sed\\s+-i|tee|cp|mv|rm|chmod|chown|zipalign|apksigner|install|uninstall|apktool\\s+b|smali\\s+assemble)\\b.*")
                || low.matches("(?s).*[^0-9]>{1,2}\\s*(?!/dev/null\\b).*")) return false;
        return low.matches("(?s).*\\b(cat|grep|rg|sed|awk|head|tail|strings|readelf|objdump|xxd|hexdump|wc|find|ls|unzip|zipinfo|aapt|aapt2|jadx|baksmali)\\b.*");
    }

    /** Custom decoders are useful only while they resolve a bounded target branch. */
    private static boolean transformedHelperWork(String action) {
        if (action == null) return false;
        String low = action.toLowerCase(Locale.US);
        boolean helper = low.contains("helper") || low.contains("decrypt") || low.contains("decode")
                || low.contains("deobfuscat") || low.contains("stringfog") || low.contains("m3256")
                || low.contains("abstractc") || low.contains("javac") || low.contains("python")
                || low.contains("cat >") || low.contains("tee ");
        if (!helper) return false;
        return low.contains(".apk") || low.contains(".dex") || low.contains(".smali")
                || low.contains("/sources") || low.contains("jadx_out") || low.contains("$wd")
                || low.contains(".java") || low.contains(".py") || low.contains("stringfog")
                || low.contains("m3256") || low.contains("abstractc");
    }

    /** Work on tooling the agent itself is building: it writes code, then acts on a produced
     *  archive, package, signature or device image. This is deliberately capability-neutral -
     *  no specific format, tool or platform is named. */
    private static boolean clientSideToolWork(String action) {
        if (action == null) return false;
        String low = action.toLowerCase(Locale.US);
        boolean writesCode = low.contains("cat >") || low.contains("<<'eof'") || low.contains("<< eof")
                || low.contains("javac") || low.contains("\\.java") || low.contains("\\.py")
                || low.contains("gcc ") || low.contains("clang") || low.contains("makefile");
        if (!writesCode) return false;
        boolean buildsArtifact = low.contains("archive") || low.contains("compress") || low.contains("decompress")
                || low.contains("encode") || low.contains("decode") || low.contains("serialize")
                || low.contains("sign") || low.contains("keystore") || low.contains("certificate")
                || low.contains("package") || low.contains("install") || low.contains("flash")
                || low.contains("mount") || low.contains("image") || low.contains("writer")
                || low.contains("parser") || low.contains("converter");
        return buildsArtifact;
    }

    /** Why a client-side tool failed: neutral failure classes, applicable to any format or tool. */
    private static String clientToolFailureFamily(String action, String output) {
        String low = ((action == null ? "" : action) + "\n" + (output == null ? "" : output))
                .toLowerCase(Locale.US);
        if (low.contains("invalid stored block") || low.contains("incorrect header check")
                || low.contains("unknown compression method") || low.contains("zipexception")
                || low.contains("deflater") || low.contains("inflater")
                || low.contains("invalid base64") || low.contains("incorrect padding")
                || low.contains("malformed") || low.contains("corrupt")
                || low.contains("bad magic") || low.contains("unexpected end of")) return "TOOL_FORMAT_OR_ENCODING";
        if (low.contains("classnotfound") || low.contains("no such file") || low.contains("not found")
                || low.contains("cannot execute") || low.contains("not executable")) return "TOOL_RUNTIME_PATH";
        if (low.contains("verifyerror") || low.contains("classformaterror")
                || low.contains("unsupported class") || low.contains("bad bytecode")) return "TOOL_BYTECODE";
        if (low.contains("signature") || low.contains("certificate") || low.contains("keystore")
                || low.contains("keysigner") || low.contains("sigalg")) return "TOOL_SIGNATURE";
        if (low.contains("permission denied") || low.contains("read-only") || low.contains("operation not permitted")) return "TOOL_PERMISSION";
        return "";
    }

    private static String transformedHelperFailureFamily(String action, String output) {
        String low = ((action == null ? "" : action) + "\n" + (output == null ? "" : output))
                .toLowerCase(Locale.US);
        if (low.contains("arrayindexoutofboundsexception")
                || low.contains("indexoutofboundsexception")
                || low.contains("list index out of range")
                || low.matches("(?s).*index\\s+\\d+\\s+out\\s+of\\s+bounds.*")) {
            return "HELPER_INDEX_BOUNDS";
        }
        if (low.contains("invalid base64") || low.contains("incorrect padding")
                || low.contains("number of data characters")) {
            return "HELPER_ENCODING";
        }
        if (low.contains("syntaxerror") || low.contains("compilation failed")
                || low.contains("error:") && (low.contains("javac") || low.contains(".java"))) {
            return "HELPER_SYNTAX_OR_COMPILE";
        }
        if (low.contains("sockettimeoutexception") || low.contains("timeout")) {
            return "HELPER_TIMEOUT";
        }
        return "";
    }

    /** An Accessibility interaction is a fresh behavior boundary for later artifact work. */
    private static boolean isTargetInteraction(String action) {
        if (action == null) return false;
        String low = action.trim().toLowerCase(Locale.US);
        return low.startsWith("act_app ") || low.startsWith("scroll_app ");
    }

    /** Detect sequential output paging while allowing a bounded source/text excerpt to continue normally. */
    private static String oneLineSliceFamily(String action) {
        if (action == null) return "";
        String low = action.toLowerCase(Locale.US);
        Matcher m = PAGED_SED.matcher(low);
        if (!m.find()) return "";
        // Drop a leading counting/banner clause so `wc -l; producer | sed …` stays in the
        // same family as the producer alone. The selected range is deliberately normalized.
        int boundary = low.lastIndexOf(';', m.start(1));
        String prefix = low.substring(boundary + 1, m.start(1)).trim();
        return prefix + "#" + low.substring(m.end(1));
    }

    /** A sequence of no-match grep/rg searches is usually a representation mistake, not new evidence. */
    private static boolean emptyLiteralSearch(String action, String output) {
        if (action == null || !LITERAL_SEARCH.matcher(action.toLowerCase(Locale.US)).find()) return false;
        String result = output == null ? "" : output.trim();
        if (result.isEmpty()) return true;
        boolean diagnosticsOnly = false;
        for (String line : result.split("\\r?\\n")) {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("===")
                    || value.matches("(?i)\\[exit\\s+1\\]") || value.matches("(?i)exit\\s*=\\s*1")) {
                diagnosticsOnly = true;
                continue;
            }
            return false;
        }
        return diagnosticsOnly;
    }

    private String capabilityTriage(String family) {
        if (family == null) return "";
        Integer old = failureFamilies.get(family);
        int count = old == null ? 1 : old + 1;
        failureFamilies.put(family, count);
        if (count != 4 && count != 8) return "";
        return "\n[CAPABILITY TRIAGE: " + family + " appeared across " + count
                + " distinct checks. This is not proof the task is blocked. Map the requested outcome to its exact "
                + "capability, probe the relevant prerequisite, try a compatible agent-resolvable setup or different path, "
                + "verify it, then report an external requirement only with evidence, ruled-out paths, minimum requirement, "
                + "and a resume step.]";
    }

    private static String failureFamily(String output) {
        String low = output == null ? "" : output.toLowerCase(Locale.US);
        if (low.contains("no such device") || low.contains("device not present") || low.contains("camera unavailable")
                || low.contains("no camera") || low.contains("hardware not supported")) return "HARDWARE_OR_INTERFACE";
        if (low.contains("permission denied") || low.contains("unauthorized") || low.contains("forbidden")
                || low.contains("http 401") || low.contains("http 403")) return "ACCESS_OR_ACCOUNT";
        if (low.contains("no space left") || low.contains("out of memory") || low.contains("insufficient storage")) return "RESOURCE";
        if (low.contains("network is unreachable") || low.contains("no route to host") || low.contains("connection refused")
                || low.contains("unknown host") || low.contains("dns")) return "REMOTE_OR_NETWORK";
        if (low.contains("not found") || low.contains("exit 127") || low.contains("not executable")
                || low.contains("exec format error")) return "TOOL_OR_RUNTIME";
        if (low.contains("operation not supported") || low.contains("unsupported")) return "UNSUPPORTED_MECHANISM";
        return null;
    }
}

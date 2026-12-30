use regex::Regex;
use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::sync::{Mutex, OnceLock};

const SAME_RESULT_NUDGE: i32 = 3;
const SAME_RESULT_STOP: i32 = 12;
const TOTAL_CALL_STOP: i32 = 160;
const EMPTY_EVIDENCE_PIVOT_LIMIT: i32 = 3;
const HEAVY_JOB_STALL_MS: i64 = 90_000;
const HEAVY_JOB_STALL_SAMPLES: i32 = 3;
const RESULT_REPEAT_NUDGE: i32 = 3;
const RESULT_REPEAT_STOP: i32 = 6;
const MAX_GUARDS: usize = 128;

fn progress_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\b(?:progress\s*:\s*)?(\d{1,9})\s*(?:of|/)\s*(\d{1,9})\b").ok()
    })
    .as_ref()
}

fn sleep_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\bsleep\s+[0-9]+.*").ok())
        .as_ref()
}

fn bg_poll_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\b(?:kill\s+-0|ps|pgrep|tail|wait)\b.*").ok())
        .as_ref()
}

fn blocking_sleep_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\bsleep\s+[0-9]+(?:\.[0-9]+)?\b.*").ok())
        .as_ref()
}

fn blocking_wait_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\bwait(?:\s+[^;|& \r\n]+)?\s*(?:;|$).*").ok())
        .as_ref()
}

fn blocking_tail_f_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\btail\s+-[^\r\n]*f\b.*").ok())
        .as_ref()
}

fn blocking_while_wait_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\bwhile\b.*\b(?:sleep|wait)\b.*").ok())
        .as_ref()
}

fn search_action_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:grep|rg|ag|find|strings|readelf|objdump|dexdump|read_file|glob_files|grep_files)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn non_info_query_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:ls|find|locate|tree|du|wc|grep|rg|strings|readelf|objdump|read_file|glob_files|grep_files)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn pm_list_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*\bpm\s+list\b.*").ok())
        .as_ref()
}

fn evidence_val_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s).*\b(?:test|stat|file|wc|sha(?:1|256)?sum|md5sum|head|tail|pm\s+path|cmd\s+package\s+path|dumpsys\s+package)\b.*").ok()
    })
    .as_ref()
}

fn ack_only_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^(?:ok|okay|done|success|succeeded|true|yes|none|siap|berhasil|selesai|sukses|[\u2713\u2714\u2717\u2718\u2610.]+|\[exit \d+\]){1,3}$").ok()
    })
    .as_ref()
}

fn inventory_token_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[\w.@-]{1,60}(\.[a-z0-9]{1,8})?(:\s*\d+)?$").ok())
        .as_ref()
}

fn dash_eq_only_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[=\- ]+$").ok()).as_ref()
}

fn banner_sep_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^(?:[=\-]{3,}.*|.*[=\-]{3,})$").ok())
        .as_ref()
}

fn header_colon_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z][a-z0-9 _-]{0,80}:$").ok())
        .as_ref()
}

fn success_claim_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s).*\b(sudah|berhasil|sukses|selesai|done|fixed|completed|success|succeeded|terpasang|terverifikasi)\b.*").ok()
    })
    .as_ref()
}

fn verify_action_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s).*\b(cat|ls|stat|dumpsys|logcat|getprop|pidof|ps|pm\s+(path|list|dump)|uiautomator|observe_app|read_evidence|wc|grep|tail|head|md5sum|sha256sum|diff|test|id|date|activity|window)\b.*").ok()
    })
    .as_ref()
}

fn mutation_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s).*\b(rm|mv|cp|sed\s+-i|dd|truncate|chmod|chown|install|uninstall|pm\s+(install|uninstall|clear|disable)|settings\s+put|setprop|mount|insmod|rmmod|kill|touch|mkdir)\b.*").ok()
    })
    .as_ref()
}

fn target_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\b(com\.[A-Za-z0-9_.]+)\b|(/data/[A-Za-z0-9_./-]+|/system/[A-Za-z0-9_./-]+)")
            .ok()
    })
    .as_ref()
}

fn ws_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").ok()).as_ref()
}

pub struct RunGuardState {
    latest: Vec<(String, String)>,
    failure_families: BTreeMap<String, i32>,
    calls: i32,
    repeated_same_result: i32,
    repeated_evidence_read: i32,
    exhausted: bool,
    pending_claim: String,
    scope_target: String,
    scope_drift: i32,
    heavy_progress: String,
    heavy_progress_since: i64,
    heavy_progress_samples: i32,
    heavy_job_stalled: bool,
    background_job: String,
    background_job_polls: i32,
    empty_searches: i32,
    empty_search_gate: bool,
    empty_evidence_pivots: i32,
    last_info_sig: String,
    consecutive_info_count: i32,
    re_ask_gate: bool,
}

impl Default for RunGuardState {
    fn default() -> Self {
        Self::new()
    }
}

impl RunGuardState {
    fn new() -> Self {
        Self {
            latest: Vec::new(),
            failure_families: BTreeMap::new(),
            calls: 0,
            repeated_same_result: 0,
            repeated_evidence_read: 0,
            exhausted: false,
            pending_claim: String::new(),
            scope_target: String::new(),
            scope_drift: 0,
            heavy_progress: String::new(),
            heavy_progress_since: -1,
            heavy_progress_samples: 0,
            heavy_job_stalled: false,
            background_job: String::new(),
            background_job_polls: 0,
            empty_searches: 0,
            empty_search_gate: false,
            empty_evidence_pivots: 0,
            last_info_sig: String::new(),
            consecutive_info_count: 0,
            re_ask_gate: false,
        }
    }

    fn reset(&mut self) {
        self.latest.clear();
        self.failure_families.clear();
        self.calls = 0;
        self.repeated_same_result = 0;
        self.repeated_evidence_read = 0;
        self.exhausted = false;
        self.pending_claim.clear();
        self.scope_target.clear();
        self.scope_drift = 0;
        self.heavy_progress.clear();
        self.heavy_progress_since = -1;
        self.heavy_progress_samples = 0;
        self.heavy_job_stalled = false;
        self.background_job.clear();
        self.background_job_polls = 0;
        self.empty_searches = 0;
        self.empty_search_gate = false;
        self.empty_evidence_pivots = 0;
        self.last_info_sig.clear();
        self.consecutive_info_count = 0;
        self.re_ask_gate = false;
    }

    fn put_latest(&mut self, key: String, val: String) -> Option<String> {
        if let Some(pos) = self.latest.iter().position(|(k, _)| k == &key) {
            let old = std::mem::replace(&mut self.latest[pos].1, val);
            return Some(old);
        }
        self.latest.push((key, val));
        if self.latest.len() > 128 {
            self.latest.remove(0);
        }
        None
    }

    pub fn observe(&mut self, action: Option<&str>, output: Option<&str>, now_ms: i64) -> String {
        if crate::policy::was_not_executed(output.map(str::to_string)).unwrap_or(false) {
            return String::new();
        }
        self.calls += 1;
        let key = normalize(action);
        let result = output.unwrap_or("");
        let prior = self.put_latest(key.clone(), result.to_string());
        self.repeated_same_result = if prior.as_deref() == Some(result) {
            self.repeated_same_result + 1
        } else {
            0
        };

        if starts_background_job(&key) {
            self.background_job = short_text(&key);
            self.background_job_polls = 0;
        } else if !self.background_job.is_empty() && background_job_finished(&key, result) {
            self.background_job.clear();
            self.background_job_polls = 0;
        }

        let evidence_read = key.starts_with("read_evidence");
        self.repeated_evidence_read = if evidence_read && prior.as_deref() == Some(result) {
            self.repeated_evidence_read + 1
        } else {
            0
        };

        let family = if prior.is_none() {
            failure_family(result)
        } else {
            None
        };
        let triage = self.capability_triage(family);
        let stalled_job = self.observe_heavy_job_progress(result, now_ms);
        let empty_evidence = self.observe_empty_search(&key, result);
        let repeated_evidence = self.observe_repeated_information(result);

        let verifies = verifies_outcome(&key);
        if verifies {
            self.pending_claim.clear();
        } else if is_success_claim(&key) {
            self.pending_claim = key.clone();
        }
        let named = named_target(&key);
        if !named.is_empty() && self.scope_target.is_empty() {
            self.scope_target = named;
        }
        if is_mutation(&key) {
            if !self.scope_target.is_empty() && !key.contains(&self.scope_target) {
                self.scope_drift += 1;
            } else {
                self.scope_drift = 0;
            }
        }
        if !self.pending_claim.is_empty() {
            let claim = std::mem::take(&mut self.pending_claim);
            return format!(
                "{triage}\n[RUNTIME GOAL CHECK: this run recorded the claim [{}] without a verification observation after it. Show the requested outcome (state, UI, permission, file or log) before reporting success - a command exit code is not the outcome.]",
                short_text(&claim)
            );
        }
        if self.scope_drift >= 2 {
            self.scope_drift = 0;
            return format!(
                "{triage}\n[RUNTIME SCOPE CHECK: this task's named target is {}, but a change was applied outside it. Keep changes surgical: every changed file, package, setting or path must trace to the request. Leave the unrelated change alone and mention it.]",
                self.scope_target
            );
        }

        if self.calls >= TOTAL_CALL_STOP {
            self.exhausted = true;
            return format!(
                "{triage}\n[RUNTIME BUDGET: {} tool calls used. Stop execution and report current evidence, verified results, uncertainty, and one specific resume step. The budget is not proof task is impossible.]",
                self.calls
            );
        }
        if !stalled_job.is_empty() {
            return format!("{triage}\n{stalled_job}");
        }
        if !repeated_evidence.is_empty() {
            return format!("{triage}\n{repeated_evidence}");
        }
        if !empty_evidence.is_empty() {
            return format!("{triage}\n{empty_evidence}");
        }
        if self.repeated_evidence_read == 2 {
            return format!(
                "{triage}\n[RUNTIME PIVOT: the same historical evidence was retrieved repeatedly. Use the recorded fact now; do not retrieve it again unless a different offset or source is necessary.]"
            );
        }
        if self.repeated_same_result >= SAME_RESULT_STOP {
            self.exhausted = true;
            return format!(
                "{triage}\n[RUNTIME STAGNATION: identical action and result repeated {} times. Stop this run. Report what this pattern proves and the next meaningfully different check.]",
                self.repeated_same_result
            );
        }
        if self.repeated_same_result == SAME_RESULT_NUDGE
            || self.repeated_same_result == 6
            || self.repeated_same_result == 10
        {
            return format!(
                "{triage}\n[RUNTIME PIVOT: identical action/result pair is repeating. Do not retry it unchanged. State the current hypothesis, then choose an independent observation, different input, or a concise evidence report.]"
            );
        }
        triage
    }

    pub fn stalled_job_wait_redirect(&self, action: Option<&str>) -> String {
        let Some(act) = action else {
            return String::new();
        };
        if !self.heavy_job_stalled {
            return String::new();
        }
        let low = normalize(Some(act));
        if !sleep_re().is_some_and(|re| re.is_match(&low)) {
            return String::new();
        }
        format!(
            "[RUNTIME NOT_EXECUTED: STALLED_JOB_WAIT_BLOCKED. Progress {} did not advance across {} observations over at least {}s. Do not wait/poll again. Use materialized partial output, cancel only the tracked job if needed, or choose a different bounded method.]",
            self.heavy_progress,
            self.heavy_progress_samples,
            HEAVY_JOB_STALL_MS / 1000
        )
    }

    pub fn background_job_poll_redirect(&mut self, action: Option<&str>) -> String {
        let Some(act) = action else {
            return String::new();
        };
        if self.background_job.is_empty() {
            return String::new();
        }
        if is_blocking_background_wait(act) {
            return format!(
                "[RUNTIME NOT_EXECUTED: BACKGROUND_WAIT_BLOCKED. {} is tracked as a detached job. Timed sleeping, blocking wait, or follow-mode output would freeze this run without new evidence. Make one immediate non-blocking status check; if it is still running, continue an independent bounded step and check again only when a material progress marker is available.]",
                self.background_job
            );
        }
        if !is_background_job_poll(act) {
            self.background_job_polls = 0;
            return String::new();
        }
        self.background_job_polls += 1;
        if self.background_job_polls <= 2 {
            return String::new();
        }
        format!(
            "[RUNTIME NOT_EXECUTED: BACKGROUND_JOB_POLL_BLOCKED. Two checks for {} completed without a fresh progress marker. Do not keep waiting. Use current partial output, cancel the tracked job if it no longer answers the decision, or choose a smaller bounded route.]",
            self.background_job
        )
    }

    pub fn empty_evidence_redirect(&self, action: Option<&str>) -> String {
        let Some(act) = action else {
            return String::new();
        };
        if !self.empty_search_gate || !is_search_action(act) {
            return String::new();
        }
        "[RUNTIME NOT_EXECUTED: EMPTY_EVIDENCE_SEARCH_BLOCKED. Repeated searches produced no usable match. Do not try another query variant yet. First run one bounded artifact/selector validation, then use that result to choose a different source, input, or outcome check.]".to_string()
    }

    pub fn re_ask_redirect(&self, action: Option<&str>) -> String {
        let Some(act) = action else {
            return String::new();
        };
        if !self.re_ask_gate || !is_non_informative_query(act) {
            return String::new();
        }
        "[RUNTIME NOT_EXECUTED: REASK_BLOCKED. Recent checks returned the same non-information. Another listing, search, or same-kind probe would repeat it. Either run a check that reports the object itself (existence, size, hash, content) or use the facts you already hold and move to the next phase.]".to_string()
    }

    fn observe_heavy_job_progress(&mut self, output: &str, now_ms: i64) -> String {
        let mut marker = String::new();
        if let Some(re) = progress_re() {
            for caps in re.captures_iter(output) {
                if let (Some(c1), Some(c2)) = (caps.get(1), caps.get(2))
                    && let (Ok(current), Ok(total)) =
                        (c1.as_str().parse::<i64>(), c2.as_str().parse::<i64>())
                    && total > 0
                    && current >= 0
                    && current < total
                {
                    marker = format!("{current}/{total}");
                }
            }
        }
        if marker.is_empty() {
            return String::new();
        }
        if marker != self.heavy_progress {
            self.heavy_progress = marker;
            self.heavy_progress_since = now_ms;
            self.heavy_progress_samples = 1;
            self.heavy_job_stalled = false;
            self.background_job_polls = 0;
            return String::new();
        }
        self.heavy_progress_samples += 1;
        if !self.heavy_job_stalled
            && self.heavy_progress_samples >= HEAVY_JOB_STALL_SAMPLES
            && self.heavy_progress_since >= 0
            && now_ms - self.heavy_progress_since >= HEAVY_JOB_STALL_MS
        {
            self.heavy_job_stalled = true;
            return format!(
                "[RUNTIME STALLED JOB: background progress stayed at {} for at least {}s across {} observations. Blind waits are no longer useful. Preserve usable output, then choose a bounded alternative or report the exact partial state.]",
                self.heavy_progress,
                HEAVY_JOB_STALL_MS / 1000,
                self.heavy_progress_samples
            );
        }
        String::new()
    }

    fn observe_empty_search(&mut self, action: &str, output: &str) -> String {
        if is_evidence_validation(action) {
            self.empty_searches = 0;
            self.empty_search_gate = false;
            return String::new();
        }
        if !is_search_action(action) {
            return String::new();
        }
        if !has_no_evidence(output) {
            self.empty_searches = 0;
            self.empty_search_gate = false;
            return String::new();
        }
        self.empty_searches += 1;
        if self.empty_searches < 2 {
            return String::new();
        }
        if !self.empty_search_gate {
            self.empty_evidence_pivots += 1;
        }
        self.empty_search_gate = true;
        if self.empty_evidence_pivots >= EMPTY_EVIDENCE_PIVOT_LIMIT {
            self.exhausted = true;
            return format!(
                "[RUNTIME EMPTY-EVIDENCE LIMIT: {} validated search branches produced no usable match. Stop pattern searching and report the current evidence, attempted branches, uncertainty, and one materially different resume route.]",
                self.empty_evidence_pivots
            );
        }
        format!(
            "[RUNTIME EMPTY-EVIDENCE PIVOT: {} search results contained no usable match. Validate artifact completeness or selector scope once, then choose a different source, input, or outcome check. More pattern variants are not new evidence.]",
            self.empty_searches
        )
    }

    fn observe_repeated_information(&mut self, output: &str) -> String {
        let sig = no_information_signature(output);
        if sig.is_empty() {
            self.last_info_sig.clear();
            self.consecutive_info_count = 0;
            self.re_ask_gate = false;
            return String::new();
        }
        let same_streak = !self.last_info_sig.is_empty()
            && (sig == self.last_info_sig
                || (is_bare_non_info_sig(&sig) && is_bare_non_info_sig(&self.last_info_sig)));
        if same_streak {
            self.consecutive_info_count += 1;
        } else {
            self.last_info_sig = sig.clone();
            self.consecutive_info_count = 1;
            self.re_ask_gate = false;
        }
        let count = self.consecutive_info_count;
        self.re_ask_gate = count >= RESULT_REPEAT_NUDGE;
        if count == RESULT_REPEAT_NUDGE {
            return format!(
                "[RUNTIME RE-ASKED: {count} consecutive checks returned the same non-information ({sig}). Different wording of the same question is not new evidence. Name the exact fact you still lack, then choose a check that can produce a DIFFERENT KIND of answer, or act on what you already have. Never conclude a file, path, or target is absent from a search that returned no match - confirm existence with a check that reports the object itself.]"
            );
        }
        if count >= RESULT_REPEAT_STOP {
            self.exhausted = true;
            return format!(
                "[RUNTIME RE-ASKED LIMIT: {count} consecutive non-informative results. Stop querying. Report the facts you actually hold, the exact unknown, and the single different route that could resolve it - a repeated empty answer is not evidence about the target.]"
            );
        }
        String::new()
    }

    fn capability_triage(&mut self, family: Option<&'static str>) -> String {
        let Some(fam) = family else {
            return String::new();
        };
        let count = {
            let entry = self.failure_families.entry(fam.to_string()).or_insert(0);
            *entry += 1;
            *entry
        };
        if count != 3 && count != 6 {
            return String::new();
        }
        format!(
            "\n[CAPABILITY TRIAGE: {fam} appeared in {count} distinct checks. This is not a blocker by itself. Identify the exact prerequisite, test one compatible alternative if available, then report a missing external requirement only with the observed evidence and a precise resume step.]"
        )
    }
}

fn starts_background_job(action: &str) -> bool {
    aissistant_execution::workspace::has_background_process(Some(action.to_string()))
        .unwrap_or(false)
}

fn is_background_job_poll(action: &str) -> bool {
    let low = normalize(Some(action));
    bg_poll_re().is_some_and(|re| re.is_match(&low))
        && (low.contains(".log") || low.contains("pid") || low.contains("status"))
}

fn is_blocking_background_wait(action: &str) -> bool {
    let low = normalize(Some(action));
    blocking_sleep_re().is_some_and(|re| re.is_match(&low))
        || blocking_wait_re().is_some_and(|re| re.is_match(&low))
        || blocking_tail_f_re().is_some_and(|re| re.is_match(&low))
        || blocking_while_wait_re().is_some_and(|re| re.is_match(&low))
}

fn background_job_finished(action: &str, output: &str) -> bool {
    let low = normalize(Some(&format!("{action}\n{output}")));
    low.contains("not running")
        || low.contains("no such process")
        || low.contains("completed")
        || low.contains("finished")
        || low.contains("exit status")
}

fn is_search_action(action: &str) -> bool {
    let low = normalize(Some(action));
    search_action_re().is_some_and(|re| re.is_match(&low))
}

fn is_non_informative_query(action: &str) -> bool {
    let low = normalize(Some(action));
    if low.is_empty() {
        return false;
    }
    if is_evidence_validation(&low) || uses_tool_inventory(&low) {
        return false;
    }
    non_info_query_re().is_some_and(|re| re.is_match(&low))
        || pm_list_re().is_some_and(|re| re.is_match(&low))
}

fn uses_tool_inventory(low: &str) -> bool {
    low.contains("agent_tool_find")
        || low.contains("agent_tool_list")
        || low.contains("agent_tool_resolve")
        || low.contains("agent_tool_acquire")
        || low.contains("tool-index.tsv")
        || low.contains("command -v")
        || low.contains("which ")
}

fn fnv1a_hex(s: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in s.as_bytes() {
        hash ^= u64::from(*b);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{hash:x}")
}

fn no_information_signature(output: &str) -> String {
    let normalized = normalize(Some(output));
    if normalized.is_empty() {
        return "empty".to_string();
    }
    if ack_only_re().is_some_and(|re| re.is_match(&normalized)) {
        return "ack".to_string();
    }
    if is_bare_search_failure(&normalized) {
        return "no-match".to_string();
    }
    if let Some(fam) = failure_family(&normalized)
        && normalized.encode_utf16().count() < 200
    {
        return format!("fail:{fam}");
    }
    let mut names = BTreeSet::new();
    let mut named = 0usize;
    for line in normalized
        .split('\n')
        .map(|l| l.strip_suffix('\r').unwrap_or(l))
    {
        let value = line.trim();
        if value.is_empty() {
            continue;
        }
        named += 1;
        if named > 60 {
            return content_key(&normalized);
        }
        if !inventory_token_re().is_some_and(|re| re.is_match(value)) {
            return content_key(&normalized);
        }
        names.insert(value.to_string());
    }
    if names.is_empty() {
        return "empty".to_string();
    }
    if names.len() < 2 {
        return content_key(&normalized);
    }
    let joined: Vec<String> = names.into_iter().collect();
    format!(
        "inventory:{}:{}",
        joined.len(),
        fnv1a_hex(&joined.join(", "))
    )
}

fn content_key(normalized: &str) -> String {
    let compact = if let Some(re) = ws_re() {
        re.replace_all(normalized, " ")
    } else {
        std::borrow::Cow::Borrowed(normalized)
    };
    format!("text:{}", fnv1a_hex(&compact))
}

fn is_bare_non_info_sig(sig: &str) -> bool {
    matches!(sig, "empty" | "ack" | "no-match") || sig.starts_with("fail:")
}

fn is_bare_search_failure(low: &str) -> bool {
    let has_marker = low.contains("no match")
        || low.contains("no matches")
        || low.contains("no files matched")
        || low.contains("no such file")
        || low.contains("file not found")
        || low.contains("not found")
        || low.contains("no results")
        || low.contains("nothing found")
        || has_nonzero_exit_marker(low);
    if !has_marker {
        return false;
    }
    let body = low
        .find("\n[recovery hints")
        .or_else(|| low.find("\n[runtime "))
        .map_or(low, |idx| &low[..idx]);
    let mut substantive_lines = 0usize;
    let mut substantive_chars = 0usize;
    for raw_line in body.lines() {
        let line = raw_line.trim();
        if line.is_empty()
            || banner_sep_re().is_some_and(|re| re.is_match(line))
            || dash_eq_only_re().is_some_and(|re| re.is_match(line))
            || line.starts_with("[exit ")
            || line.contains("no such file")
            || line.contains("not found")
            || line.contains("no match")
            || line.contains("permission denied")
            || line.contains("inaccessible")
            || line.contains("run agent_tool_list")
        {
            continue;
        }
        substantive_lines += 1;
        substantive_chars += line.len();
        if substantive_lines >= 3 || substantive_chars >= 240 {
            return false;
        }
    }
    true
}

fn has_nonzero_exit_marker(low: &str) -> bool {
    low.lines().any(|raw_line| {
        let line = raw_line.trim();
        if let Some(rest) = line.strip_prefix("[exit ")
            && let Some(inner) = rest.strip_suffix(']')
        {
            let digits = inner.split(';').next().unwrap_or(inner).trim();
            let mut it = digits.bytes();
            return matches!(it.next(), Some(b'1'..=b'9')) && it.all(|b| b.is_ascii_digit());
        }
        false
    })
}

fn is_evidence_validation(action: &str) -> bool {
    let low = normalize(Some(action));
    if is_search_action(&low) {
        return false;
    }
    evidence_val_re().is_some_and(|re| re.is_match(&low))
}

fn has_no_evidence(output: &str) -> bool {
    let low = normalize(Some(output));
    if low.is_empty()
        || low.contains("no matches")
        || low.contains("no files matched")
        || low.contains("no results")
        || low.contains("file not found")
        || low.contains("not found")
        || has_nonzero_exit_marker(&low)
    {
        return true;
    }
    let mut facts = 0usize;
    for line in low.split('\n').map(|l| l.strip_suffix('\r').unwrap_or(l)) {
        let value = line.trim();
        if value.is_empty()
            || dash_eq_only_re().is_some_and(|re| re.is_match(value))
            || banner_sep_re().is_some_and(|re| re.is_match(value))
            || header_colon_re().is_some_and(|re| re.is_match(value))
        {
            continue;
        }
        facts += 1;
        if value != "0" {
            return false;
        }
    }
    facts <= 1
}

fn is_success_claim(action: &str) -> bool {
    if is_structured_non_shell_action(action) {
        return false;
    }
    let has_shell_loop = (action.contains("for ") || action.contains("while "))
        && (action.contains("; do") || action.contains(" do "));
    if has_shell_loop {
        let stripped = action
            .replace("; done", " ")
            .replace(" done;", " ")
            .replace(" done ", " ");
        let trimmed = stripped.strip_suffix(" done").unwrap_or(&stripped);
        return success_claim_re().is_some_and(|re| re.is_match(trimmed));
    }
    success_claim_re().is_some_and(|re| re.is_match(action))
}

fn verifies_outcome(action: &str) -> bool {
    if action.is_empty() {
        return false;
    }
    let matches_verify = verify_action_re().is_some_and(|re| re.is_match(action));
    if is_success_claim(action) && !matches_verify {
        return false;
    }
    matches_verify
}

fn has_non_devnull_redirect(action: &str) -> bool {
    let bytes = action.as_bytes();
    let n = bytes.len();
    for i in 1..n {
        if bytes[i] == b'>' && !bytes[i - 1].is_ascii_digit() {
            let mut j = i + 1;
            if j < n && bytes[j] == b'>' {
                j += 1;
            }
            while j < n && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            let rest = &action[j..];
            let is_dev_null = rest.starts_with("/dev/null")
                && rest
                    .as_bytes()
                    .get(9)
                    .is_none_or(|b| !b.is_ascii_alphanumeric() && *b != b'_');
            if !is_dev_null {
                return true;
            }
        }
    }
    false
}

fn is_file_tool_action(action: &str) -> bool {
    action.starts_with("write_file ")
        || action.starts_with("edit_file ")
        || action.starts_with("read_file ")
        || action.starts_with("grep_files ")
        || action.starts_with("glob_files ")
}

fn is_structured_non_shell_action(action: &str) -> bool {
    is_file_tool_action(action)
        || action.starts_with("search_reference ")
        || action.starts_with("read_reference ")
        || action.starts_with("read_evidence ")
        || action.starts_with("list_evidence ")
        || action.starts_with("save_checkpoint ")
}

fn is_non_target_match(m: &str) -> bool {
    m == "com.termux"
        || m.starts_with("com.termux.")
        || m == "com.aissistant.app"
        || m.starts_with("com.aissistant.")
        || m.starts_with("/data/data/com.termux")
        || m.starts_with("/data/user/0/com.termux")
        || m.starts_with("/data_mirror/")
        || m.starts_with("/data/local/ai-ssistant")
        || m.starts_with("/data/adb/ai-ssistant")
        || m.starts_with("/data/data/com.aissistant.app")
        || m.starts_with("/data/user/0/com.aissistant.app")
        || m.starts_with("/data/local/tmp/ai-ssistant")
        || m.starts_with("/system/bin")
        || m.starts_with("/system/xbin")
        || m.starts_with("/system_ext/bin")
        || m.starts_with("/product/bin")
        || m.starts_with("/vendor/bin")
        || m.starts_with("/apex/")
        || m.starts_with("/data/local/bin")
        || m.starts_with("/data/adb/modules/")
}

fn is_mutation(action: &str) -> bool {
    if action.is_empty() || is_structured_non_shell_action(action) {
        return false;
    }
    if mutation_re().is_some_and(|re| re.is_match(action)) {
        return true;
    }
    has_non_devnull_redirect(action)
}

fn named_target(action: &str) -> String {
    if is_file_tool_action(action) {
        return String::new();
    }
    let Some(re) = target_re() else {
        return String::new();
    };
    for m in re.find_iter(action) {
        let s = m.as_str();
        if !is_non_target_match(s) {
            return s.to_string();
        }
    }
    String::new()
}

fn short_text(text: &str) -> String {
    let flat = text.replace('\n', " ");
    let trimmed = flat.trim();
    if trimmed.chars().count() > 60 {
        let prefix: String = trimmed.chars().take(60).collect();
        format!("{prefix}...")
    } else {
        trimmed.to_string()
    }
}

fn failure_family(output: &str) -> Option<&'static str> {
    let low = normalize(Some(output));
    if low.contains("no such device")
        || low.contains("device not present")
        || low.contains("camera unavailable")
        || low.contains("hardware not supported")
    {
        return Some("HARDWARE_OR_INTERFACE");
    }
    if low.contains("permission denied")
        || low.contains("unauthorized")
        || low.contains("forbidden")
        || low.contains("http 401")
        || low.contains("http 403")
    {
        return Some("ACCESS_OR_ACCOUNT");
    }
    if low.contains("no space left")
        || low.contains("out of memory")
        || low.contains("insufficient storage")
    {
        return Some("RESOURCE");
    }
    if low.contains("network is unreachable")
        || low.contains("no route to host")
        || low.contains("connection refused")
        || low.contains("unknown host")
        || low.contains("dns")
    {
        return Some("REMOTE_OR_NETWORK");
    }
    if low.contains("command not found")
        || low.contains("exit 127")
        || low.contains("not executable")
        || low.contains("exec format error")
    {
        return Some("TOOL_OR_RUNTIME");
    }
    if low.contains("operation not supported") || low.contains("unsupported") {
        return Some("UNSUPPORTED_MECHANISM");
    }
    None
}

fn normalize(text: Option<&str>) -> String {
    text.unwrap_or("").trim().to_lowercase()
}

struct GuardTable {
    next_id: i64,
    order: VecDeque<i64>,
    map: HashMap<i64, RunGuardState>,
}

impl Default for GuardTable {
    fn default() -> Self {
        Self {
            next_id: 1,
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }
}

fn table() -> &'static Mutex<GuardTable> {
    static LOCK: OnceLock<Mutex<GuardTable>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(GuardTable::default()))
}

pub fn guard_new() -> i64 {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    let id = t.next_id;
    t.next_id += 1;
    t.order.push_back(id);
    t.map.insert(id, RunGuardState::new());
    while t.order.len() > MAX_GUARDS {
        if let Some(evict) = t.order.pop_front() {
            t.map.remove(&evict);
        }
    }
    id
}

pub fn guard_reset(handle: i64) {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(g) = t.map.get_mut(&handle) {
        g.reset();
    }
}

pub fn guard_report_only(handle: i64) -> bool {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map.get(&handle).is_some_and(|g| g.exhausted)
}

pub fn guard_observe(
    handle: i64,
    action: Option<String>,
    output: Option<String>,
    now_ms: i64,
) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .entry(handle)
        .or_default()
        .observe(action.as_deref(), output.as_deref(), now_ms)
}

pub fn guard_stalled_job_wait_redirect(handle: i64, action: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|g| g.stalled_job_wait_redirect(action.as_deref()))
        .unwrap_or_default()
}

pub fn guard_background_job_poll_redirect(handle: i64, action: Option<String>) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|g| g.background_job_poll_redirect(action.as_deref()))
        .unwrap_or_default()
}

pub fn guard_empty_evidence_redirect(handle: i64, action: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|g| g.empty_evidence_redirect(action.as_deref()))
        .unwrap_or_default()
}

pub fn guard_re_ask_redirect(handle: i64, action: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|g| g.re_ask_redirect(action.as_deref()))
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn re_ask_stall_and_goal_checks() {
        let h = guard_new();
        for _ in 0..3 {
            let msg = guard_observe(
                h,
                Some("find /data -name foo".into()),
                Some("no match".into()),
                1000,
            );
            if msg.contains("RE-ASKED") {
                assert!(!guard_re_ask_redirect(h, Some("ls /sdcard".into())).is_empty());
                assert!(guard_re_ask_redirect(h, Some("stat /sdcard/a".into())).is_empty());
                return;
            }
        }
        panic!("expected RE-ASKED nudge after 3 empty searches");
    }

    #[test]
    fn non_devnull_redirect_detection() {
        assert!(has_non_devnull_redirect("echo hi > /tmp/out"));
        assert!(!has_non_devnull_redirect("ls 2>/dev/null"));
        assert!(!has_non_devnull_redirect("cat foo > /dev/null"));
    }

    #[test]
    fn scope_check_ignores_termux_probes_and_structured_code_writes() {
        let h = guard_new();
        assert!(
            guard_observe(
                h,
                Some("ls /data/data/com.termux/files/usr/bin/javac".into()),
                Some("No such file".into()),
                1000,
            )
            .is_empty()
        );
        assert!(
            guard_observe(
                h,
                Some("ls /data/user/0/com.aissistant.app/files/agent-work/123".into()),
                Some("ok".into()),
                1050,
            )
            .is_empty()
        );
        for name in ["Engine.java", "Main.java", "SelfCheck.java"] {
            let note = guard_observe(
                h,
                Some(format!(
                    "write_file {{\"path\":\"/storage/emulated/0/MT2/fizzbuzz/{name}\",\"content\":\"if (divisor > 0) {{ List<String> out = new ArrayList<>(); }}\"}}"
                )),
                Some("Created".into()),
                1100,
            );
            assert!(
                !note.contains("RUNTIME SCOPE CHECK"),
                "unexpected scope check for {name}: {note}"
            );
        }

        let h2 = guard_new();
        let _ = guard_observe(
            h2,
            Some("pull com.example.app apk".into()),
            Some("ok".into()),
            1000,
        );
        let _ = guard_observe(
            h2,
            Some("rm -rf /data/local/tmp/other".into()),
            Some(String::new()),
            1100,
        );
        let note2 = guard_observe(
            h2,
            Some("rm -rf /data/local/tmp/more".into()),
            Some(String::new()),
            1200,
        );
        assert!(note2.contains("RUNTIME SCOPE CHECK"));
    }

    #[test]
    fn goal_check_ignores_shell_loop_done_and_structured_code() {
        let h = guard_new();
        let loop_note = guard_observe(
            h,
            Some("for p in pkg1 pkg2; do echo $p; done".into()),
            Some("pkg1\npkg2".into()),
            1000,
        );
        assert!(!loop_note.contains("RUNTIME GOAL CHECK"));

        let code_note = guard_observe(
            h,
            Some("write_file {\"path\":\"/data/local/tmp/A.java\",\"content\":\"boolean done = true;\"}".into()),
            Some("Created".into()),
            1100,
        );
        assert!(!code_note.contains("RUNTIME GOAL CHECK"));
    }

    #[test]
    fn repeated_information_resets_on_distinct_progress_and_ignores_rich_outputs() {
        // Rich multi-line output containing one "No such file" line + [exit 1] is NOT bare no-match.
        let rich = "== lspd dir ==\ndrwx------ 5 root root 3452 2026-12-19 /data/adb/lspd\nsrwxrwxrwx 1 root root 0 .cli_sock\n-rwx------ 1 root root 676 cli\nls: /data/adb/lspd/missing: No such file or directory\n[exit 1]";
        assert!(!is_bare_search_failure(&rich.to_lowercase()));

        // Scattered failures interleaved with distinct productive outputs must never exhaust the run.
        let h = guard_new();
        for i in 0..8 {
            let f_note = guard_observe(
                h,
                Some(format!("cmd_fail_{i}")),
                Some("[exit 1]".into()),
                1000 + i * 20,
            );
            assert!(
                !f_note.contains("RE-ASKED"),
                "unexpected RE-ASKED at scattered failure {i}: {f_note}"
            );
            assert!(!guard_report_only(h));
            let ok_note = guard_observe(
                h,
                Some(format!("cmd_ok_{i}")),
                Some(format!(
                    "observed unique record #{i} size={} status=verified",
                    100 + i
                )),
                1010 + i * 20,
            );
            assert!(!ok_note.contains("RE-ASKED"));
        }

        // Consecutive bare failures must still trigger RE-ASKED nudge at 3 and stop at 6.
        let h2 = guard_new();
        let mut saw_nudge = false;
        for i in 0..6 {
            let note = guard_observe(
                h2,
                Some(format!("probe_{i}")),
                Some("[exit 1]".into()),
                2000 + i * 10,
            );
            if note.contains("RE-ASKED") {
                saw_nudge = true;
            }
        }
        assert!(saw_nudge);
        assert!(guard_report_only(h2));
    }
}

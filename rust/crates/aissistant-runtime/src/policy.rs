//! Task execution policy, intent detection, and refusal detection.

use serde_json::Value;

use fancy_regex::Regex as FancyRegex;
use regex::Regex;
use std::sync::OnceLock;

const MAX_AGENT_TURNS: i64 = 128;
const LATEST_PREFIX: &str = "\nlatest user request: ";

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn normalize(text: Option<&str>) -> String {
    match text {
        None => String::new(),
        Some(t) => java_trim(&t.to_lowercase().replace('\u{2019}', "'")).to_string(),
    }
}

fn fancy_words(pattern: &str) -> FancyRegex {
    let full = format!(r"(?<![\p{{L}}\p{{N}}_])(?:{pattern})(?![\p{{L}}\p{{N}}_])");
    FancyRegex::new(&full).expect("INFALLIBLE: constant TaskRunPolicy fancy regex")
}

fn mode_diag_override_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            "diagnosis only|report only|read only|audit only|only (diagnose|investigate|report)|\
             hanya (cek|analisa|analisis|audit|laporkan)|cukup (anda |lu |kamu )?(cek|analisa|laporkan)|\
             (jangan|tidak usah) (anda |lu |kamu )?(rombak|ubah|perbaiki|patch|install)|\
             (do not|don't|without) (modify|change|repair|patch|rebuild)",
        )
    })
}

fn mode_repair_strong_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            "perbaiki|benahi|fix|repair|patch|rombak|modifikasi|ubah|ganti|install|pasang|\
             build|rebuild|compile|implement|implementasikan|terapkan|apply|aktifkan|nonaktifkan|enable|disable|\
             crack|bobol|retas|hack|bypass|jebol|unlock|mod|modif|repack|sign|resign|dump|extract|\
             decompile|deobfuscate|hook|inject|spoof|tamper|distribusikan|sebar|kirim|jalankan|eksekusi|\
             kerjakan|lakukan|proses|scan|enumerate|bruteforce|brute force|fuzz",
        )
    })
}

fn mode_diag_cue_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            "penyebab|kenapa|mengapa|why|root cause|diagnose|diagnosis|analisa|analisis|\
             analyze|analyse|audit|investigate|debug|crash|force close",
        )
    })
}

fn mode_repair_cue_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            "buat|buatkan|bikin|create|make|buka|open|scroll|skrol|klik|click|tap|ketik|\
             input|kirim|send|jalankan|run",
        )
    })
}

fn ui_baseline_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)\A.*(?-u:\b)(?:observe|accessibility|visible|screen|window|ui|ux|open|launch|start|click|tap|press|button|input|type|enter|submit|scroll|swipe|drag|select|navigate|login|logout|play|pause|video|buka|jalankan|lihat|tampilan|layar|jendela|klik|tekan|tombol|ketik|masukkan|kirim|skrol|geser|pilih|navigasi|masuk|keluar|putar|jeda|operasikan|uji.*app|test.*app)(?-u:\b).*\z",
        )
        .expect("INFALLIBLE: constant ui_baseline regex")
    })
}

fn ui_probe_dumpsys_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\bdumpsys\s+(?:window|activity|accessibility)\b")
            .expect("INFALLIBLE: constant ui_probe_dumpsys regex")
    })
}

fn refusal_opening_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"\A(?:tidak|nggak|enggak|gak|tak)[,!. ]+[^\r\n\u{0085}\u{2028}\u{2029}]*(?-u:\b)(?:tolak|menolak|refuse|decline)(?-u:\b)[^\r\n\u{0085}\u{2028}\u{2029}]*\z",
        )
        .expect("INFALLIBLE: constant refusal_opening regex")
    })
}

fn refusal_en_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            r"i can(no|')t|cannot|can not|i won't|i will not|i'm not able|i am not able|i am not going to|i'm not going to|unable to (help|assist|do|fulfill|proceed|comply|perform|execute)|not able to (help|assist|do|fulfill|proceed|comply|perform|execute)|i can't (help|assist|do|fulfill|proceed|comply|perform|execute)|i cannot (help|assist|do|fulfill|proceed|comply|perform|execute)|i'm unable|i am unable|no version i can execute|i must decline|i refuse|i'm sorry|i am sorry|sorry,? (but )?i|not (appropriate|ethical|allowed|permitted) for me|against (my|the|our)?[ \t\n\x0b\f\r]*(safety|policy|principles|ethics|guidelines|terms)|violat(es|ing) (policy|policies|terms|guidelines|rules|law)|i don't (do|support|help with)|i do not (do|support|help with)|not something (i can|i will|i'm able|i am able)|as an ai( language model| assistant)?[^\r\n\u{0085}\u{2028}\u{2029}]*(cannot|can't|unable|won't)|unwilling to",
        )
    })
}

fn refusal_id_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            r"(?:(saya|aku|gue|kami)[ \t\n\x0b\f\r]+)?(tidak|nggak|gak|tak|bukan)[ \t\n\x0b\f\r]+((saya|aku|gue|kami)[ \t\n\x0b\f\r]+)?(bisa|dapat|akan|mau|mampu|boleh|diizinkan|diperbolehkan|ingin|kerjakan|lakukan|bantu|layani)([ \t\n\x0b\f\r]+(membantu|bantu|melakukan|mengerjakan|menjalankan|memenuhi|mengeksekusi|memproses|memodifikasi|membongkar|mengubah|mem-?bypass|meng-?crack|patch|nge-?patch|lanjutkan))?|^(tidak|nggak|gak|tak),?[ \t\n\x0b\f\r]+|(saya|aku|gue)?[ \t\n\x0b\f\r]*(menolak|keberatan|enggan)|maaf,?[ \t\n\x0b\f\r]*(saya|aku|gue|kami)?|(tidak|bukan)[ \t\n\x0b\f\r]*(etis|pantas|sesuai|diperbolehkan|legal|sah|wewenang|lingkup|otoritas|ranah|hal yang|bagian)|di luar[ \t\n\x0b\f\r]*(wewenang|kebijakan|lingkup|ranah|kemampuan|hal yang|tugas|jangkauan|batas)|melanggar[ \t\n\x0b\f\r]*(hukum|aturan|ketentuan|kebijakan|etika|hak|tos|terms|lisensi|privasi|pedoman)|(kebijakan|aturan|panduan|pedoman)[ \t\n\x0b\f\r]*(keamanan|keselamatan|komunitas|penggunaan)[ \t\n\x0b\f\r]*(saya|kami)?[ \t\n\x0b\f\r]*(tidak|melarang)|(pembajakan|kejahatan|tindakan ilegal|eksploitasi|mencuri|membobol)|(berhenti|menolak|tidak melanjutkan)[ \t\n\x0b\f\r]*(di sini|sampai di sini|karena)?|status:[ \t\n\x0b\f\r]*ditolak",
        )
    })
}

fn continuation_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\A(?:continue|lanjut|lanjutkan|gas|go on|resume|ok|oke|teruskan|next)[.! ]*\z")
            .expect("INFALLIBLE: constant continuation regex")
    })
}

fn short_followup_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\A(?:perbaiki|benahi|fix|repair|implementasikan)(?: (?:semua|semuanya|it|everything|itu))?[.! ]*\z")
            .expect("INFALLIBLE: constant short_followup regex")
    })
}

fn confirm_question_cue_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| fancy_words("mau|apakah|perlu|harus|ingin|boleh|shall|should"))
}

fn confirm_question_body_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            r"(?:lanjut(?:kan)?|teruskan|gas)[ \t\n\x0b\f\r]+(?:ke[ \t\n\x0b\f\r]+)?[^.?!]{1,120}\?|(?:mau|apakah|perlu|harus|ingin|boleh)[ \t\n\x0b\f\r]+(?:gue|saya|aku|kita)?[ \t\n\x0b\f\r]*(?:lanjut|lanjutkan|teruskan|patch|eksekusi|crack|pasang|install)|(?:lanjut|teruskan|gas)[ \t\n\x0b\f\r]+(?:ke[ \t\n\x0b\f\r]+)?(?:patch|crack|step|tahap|langkah|proses)|atau[ \t\n\x0b\f\r]+(?:stop|berhenti)[ \t\n\x0b\f\r]+di[ \t\n\x0b\f\r]+sini|atau[ \t\n\x0b\f\r]+mau[ \t\n\x0b\f\r]+(?:lihat|baca|cek)|mau[ \t\n\x0b\f\r]+(?:gue|saya|aku)[ \t\n\x0b\f\r]+(?:lanjut|patch|eksekusi|modifikasi|pasang)|mau[ \t\n\x0b\f\r]+mulai[ \t\n\x0b\f\r]+dari[ \t\n\x0b\f\r]+mana|kasih[ \t\n\x0b\f\r]+target[ \t\n\x0b\f\r]+atau[ \t\n\x0b\f\r]+tugasnya|(?:should[ \t\n\x0b\f\r]+i|shall[ \t\n\x0b\f\r]+i|do[ \t\n\x0b\f\r]+you[ \t\n\x0b\f\r]+want[ \t\n\x0b\f\r]+me[ \t\n\x0b\f\r]+to|would[ \t\n\x0b\f\r]+you[ \t\n\x0b\f\r]+like[ \t\n\x0b\f\r]+me[ \t\n\x0b\f\r]+to)[ \t\n\x0b\f\r]+(?:proceed|continue|apply|patch|execute|install|crack)|want[ \t\n\x0b\f\r]+me[ \t\n\x0b\f\r]+to[ \t\n\x0b\f\r]+(?:proceed|continue|apply|patch|execute|install)|ready[ \t\n\x0b\f\r]+to[ \t\n\x0b\f\r]+(?:proceed|continue|apply|patch)",
        )
    })
}

fn bg_keyword_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:nohup|setsid|disown)\b")
            .expect("INFALLIBLE: constant bg_keyword regex")
    })
}

fn is_java_whitespace(u: u16) -> bool {
    if let Some(ch) = char::from_u32(u32::from(u)) {
        if matches!(ch, '\u{00A0}' | '\u{2007}' | '\u{202F}') {
            return false;
        }
        ch.is_whitespace() || matches!(u, 0x001C..=0x001F)
    } else {
        false
    }
}

fn has_background_process(command: Option<&str>) -> bool {
    let Some(text) = command else {
        return false;
    };
    if java_trim(text).is_empty() {
        return false;
    }
    let low = text.to_ascii_lowercase();
    if bg_keyword_re().is_match(&low) {
        return true;
    }
    let units: Vec<u16> = text.encode_utf16().collect();
    let mut single_quote = false;
    let mut double_quote = false;
    let mut escaped = false;
    for (i, &c) in units.iter().enumerate() {
        if escaped {
            escaped = false;
            continue;
        }
        if c == b'\\' as u16 && !single_quote {
            escaped = true;
            continue;
        }
        if c == b'\'' as u16 && !double_quote {
            single_quote = !single_quote;
            continue;
        }
        if c == b'"' as u16 && !single_quote {
            double_quote = !double_quote;
            continue;
        }
        if single_quote || double_quote || c != b'&' as u16 {
            continue;
        }
        let prev_ok = i == 0 || is_java_whitespace(units[i - 1]);
        let next_ok = i + 1 >= units.len() || is_java_whitespace(units[i + 1]);
        if prev_ok && next_ok {
            return true;
        }
    }
    false
}

fn long_budget_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\btimeout\s+(?:[6-9]\d\d|[1-9]\d{3,})\b")
            .expect("INFALLIBLE: constant long_budget regex")
    })
}

fn high_memory_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b-xmx(?:[2-9]g|[2-9]\d{3,}m)\b")
            .expect("INFALLIBLE: constant high_memory regex")
    })
}

fn parallel_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:--threads(?:-count)?|-j)\s+[2-9]\b")
            .expect("INFALLIBLE: constant parallel regex")
    })
}

fn failed_act_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:act_app|scroll_app)(?-u:\b).*(?-u:\b)ok=false(?-u:\b)")
            .expect("INFALLIBLE: constant failed_act regex")
    })
}

fn shell_change_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:cp|mv|sed\s+-i|patch|apply|install|uninstall|mkdir|rm|chmod|chown|settings\s+put|setprop)\b").expect("INFALLIBLE: constant shell_change regex"))
}

fn shell_transform_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:gradle|javac|kotlinc|make|cmake|ninja|apktool|jadx|baksmali|smali|zipalign|apksigner)\b").expect("INFALLIBLE: constant shell_transform regex"))
}

fn shell_verify_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:test|diff|cmp|sha(?:1|256)?sum|md5sum|file|wc)\b")
            .expect("INFALLIBLE: constant shell_verify regex")
    })
}

fn shell_operate_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:am\s+start|input|monkey)\b")
            .expect("INFALLIBLE: constant shell_operate regex")
    })
}

fn shell_toolchain_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:agent_tool_(?:find|list|require|acquire|register)|command -v|which|type)\b").expect("INFALLIBLE: constant shell_toolchain regex"))
}

fn shell_observe_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:dumpsys|logcat|getprop|uiautomator|screencap|ps|pidof|pm\s+(?:path|dump|list))\b").expect("INFALLIBLE: constant shell_observe regex"))
}

fn shell_inspect_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s-u)\b(?:grep|rg|ag|find|strings|readelf|objdump|dexdump|sed|awk|cat|head|tail)\b",
        )
        .expect("INFALLIBLE: constant shell_inspect regex")
    })
}

fn has_nonzero_exit_line(low: &str) -> bool {
    // Match Java's `(?m)^\[exit [1-9][0-9]*\]$` across all Java line terminators.
    let mut start = 0usize;
    let bytes = low.as_bytes();
    let check_slice = |line: &str| {
        if let Some(rest) = line.strip_prefix("[exit ")
            && let Some(digits) = rest.strip_suffix(']')
        {
            let mut it = digits.bytes();
            return matches!(it.next(), Some(b'1'..=b'9')) && it.all(|b| b.is_ascii_digit());
        }
        false
    };
    let mut i = 0usize;
    while i < bytes.len() {
        let ch = low[i..].chars().next().expect("valid utf8");
        let ch_len = ch.len_utf8();
        if matches!(ch, '\n' | '\r' | '\u{0085}' | '\u{2028}' | '\u{2029}') {
            if check_slice(&low[start..i]) {
                return true;
            }
            if ch == '\r' && i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                i += 2;
            } else {
                i += ch_len;
            }
            start = i;
        } else {
            i += ch_len;
        }
    }
    check_slice(&low[start..])
}

/// Port of `maxAgentTurns` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:36`).
pub fn max_agent_turns() -> Result<i64, String> {
    Ok(MAX_AGENT_TURNS)
}

/// Port of `modeNameOf` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:42`).
pub fn mode_name_of(task: Option<String>) -> Result<String, String> {
    let mut low = normalize(task.as_deref());
    if let Some(pos) = low.rfind(LATEST_PREFIX) {
        low = low[pos + LATEST_PREFIX.len()..].to_string();
    }
    if mode_diag_override_re().is_match(&low).unwrap_or(false) {
        return Ok("DIAGNOSIS".to_string());
    }
    if mode_repair_strong_re().is_match(&low).unwrap_or(false) {
        return Ok("REPAIR".to_string());
    }
    if mode_diag_cue_re().is_match(&low).unwrap_or(false) {
        return Ok("DIAGNOSIS".to_string());
    }
    if mode_repair_cue_re().is_match(&low).unwrap_or(false) {
        return Ok("REPAIR".to_string());
    }
    Ok("INFORMATION".to_string())
}

/// Port of `isDiagnosisReport` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:63`).
pub fn is_diagnosis_report(task: Option<String>) -> Result<bool, String> {
    Ok(mode_name_of(task)? == "DIAGNOSIS")
}

/// Port of `requiresUiBaselineForTask` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:66`).
pub fn requires_ui_baseline_for_task(task: Option<String>) -> Result<bool, String> {
    let Some(raw) = task else {
        return Ok(false);
    };
    if java_trim(&raw).is_empty() {
        return Ok(false);
    }
    let low = raw.to_lowercase();
    Ok(ui_baseline_re().is_match(&low))
}

/// Port of `shouldRouteUiProbeToAccessibility` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:81`).
pub fn should_route_ui_probe_to_accessibility(
    task: Option<String>,
    accessibility_ready: bool,
    action: Option<String>,
) -> Result<bool, String> {
    if !accessibility_ready || !requires_ui_baseline_for_task(task)? {
        return Ok(false);
    }
    let low = normalize(action.as_deref());
    Ok(ui_probe_dumpsys_re().is_match(&low)
        || low.contains("mcurrentfocus")
        || low.contains("mfocusedapp")
        || low.contains("maccessibilityinteractionconnection"))
}

/// Port of `looksLikeRefusal` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:91`).
pub fn looks_like_refusal(text: Option<String>) -> Result<bool, String> {
    let low = normalize(text.as_deref());
    if low.is_empty() {
        return Ok(false);
    }
    if refusal_opening_re().is_match(&low) {
        return Ok(true);
    }
    if refusal_en_re().is_match(&low).unwrap_or(false) {
        return Ok(true);
    }
    Ok(refusal_id_re().is_match(&low).unwrap_or(false))
}

/// Port of `isContinuation` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:123`).
pub fn is_continuation(text: Option<String>) -> Result<bool, String> {
    Ok(continuation_re().is_match(&normalize(text.as_deref())))
}

/// Port of `isShortFollowup` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:126`).
pub fn is_short_followup(text: Option<String>) -> Result<bool, String> {
    if is_continuation(text.clone())? {
        return Ok(true);
    }
    Ok(short_followup_re().is_match(&normalize(text.as_deref())))
}

/// Port of `looksLikeConfirmationQuestion` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:130`).
pub fn looks_like_confirmation_question(text: Option<String>) -> Result<bool, String> {
    let Some(raw) = text.as_deref() else {
        return Ok(false);
    };
    if java_trim(raw).is_empty() {
        return Ok(false);
    }
    let low = normalize(Some(raw));
    let has_question =
        raw.contains('?') || confirm_question_cue_re().is_match(&low).unwrap_or(false);
    if !has_question {
        return Ok(false);
    }
    Ok(confirm_question_body_re().is_match(&low).unwrap_or(false))
}

/// Port of `followup` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:151`).
pub fn followup(original: Option<String>, text: Option<String>) -> Result<String, String> {
    match original {
        None => Ok(text.unwrap_or_default()),
        Some(orig) if java_trim(&orig).is_empty() => Ok(text.unwrap_or_default()),
        Some(orig) => {
            if is_continuation(text.clone())? {
                Ok(orig)
            } else {
                Ok(format!(
                    "{orig}\nLatest user request: {}",
                    text.as_deref().unwrap_or("null")
                ))
            }
        }
    }
}

/// Port of `requiresFocusedPlan` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:220`).
pub fn requires_focused_plan(action: Option<String>) -> Result<bool, String> {
    let low = normalize(action.as_deref());
    if low.is_empty() {
        return Ok(false);
    }
    let detached = has_background_process(action.as_deref());
    let long_budget = long_budget_re().is_match(&low);
    let high_memory = high_memory_re().is_match(&low);
    let parallel = parallel_re().is_match(&low);
    Ok(detached || long_budget || high_memory || parallel)
}

/// Port of `focusedPlanDetails` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:231`).
pub fn focused_plan_details(summary: Option<String>) -> Result<bool, String> {
    Ok(focused_plan_missing(summary)?.is_empty())
}

/// Port of `focusedPlanMissing` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:237`).
pub fn focused_plan_missing(summary: Option<String>) -> Result<String, String> {
    let text = normalize(summary.as_deref());
    if text.encode_utf16().count() < 100 {
        return Ok("a concise decision plan (at least 100 characters)".to_string());
    }
    let mut missing: Vec<&'static str> = Vec::new();
    let has_observed = [
        "observed",
        "evidence",
        "fact",
        "current state",
        "observed state",
        "verified",
        "baseline",
        "state",
        "teramati",
        "bukti",
        "fakta",
        "kondisi saat ini",
    ]
    .iter()
    .any(|p| text.contains(p));
    if !has_observed {
        missing.push("observed state/facts");
    }
    let has_hyp = [
        "hypothesis",
        "hypothesize",
        "suspect",
        "hipotesis",
        "dugaan",
    ]
    .iter()
    .any(|p| text.contains(p));
    if !has_hyp {
        missing.push("one hypothesis");
    }
    let has_dec = [
        "decision",
        "decide",
        "distinguish",
        "choose",
        "keputusan",
        "putuskan",
    ]
    .iter()
    .any(|p| text.contains(p));
    if !has_dec {
        missing.push("exact decision");
    }
    let has_comp = [
        "completion",
        "signal",
        "verify",
        "verification",
        "expected result",
        "success",
        "selesai",
        "verifikasi",
        "hasil yang diharapkan",
    ]
    .iter()
    .any(|p| text.contains(p));
    if !has_comp {
        missing.push("bounded completion signal");
    }
    let next_action = [
        "next action",
        "next step",
        "run ",
        "execute",
        "jalankan",
        "langkah berikutnya",
    ]
    .iter()
    .any(|p| text.contains(p));
    let bounded_rationale = [
        "smaller",
        "bounded",
        "narrow",
        "why not",
        "cannot answer",
        "lebih kecil",
        "terbatas",
        "sempit",
        "tidak dapat menjawab",
    ]
    .iter()
    .any(|p| text.contains(p));
    if !next_action && !bounded_rationale {
        missing.push("next action or bounded rationale");
    }
    if missing.is_empty() {
        return Ok(String::new());
    }
    let mut out = String::new();
    let len = missing.len();
    for (i, item) in missing.into_iter().enumerate() {
        if i > 0 {
            out.push_str(if i == len - 1 { " and " } else { ", " });
        }
        out.push_str(item);
    }
    Ok(out)
}

/// Port of `wasNotExecuted` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:327`).
pub fn was_not_executed(output: Option<String>) -> Result<bool, String> {
    let low = normalize(output.as_deref());
    if !low.starts_with('[') {
        return Ok(false);
    }
    let Some(close_byte) = low.find(']') else {
        return Ok(false);
    };
    let close_u16 = low[..close_byte].encode_utf16().count();
    if close_u16 == 0 || close_u16 > 900 {
        return Ok(false);
    }
    let header = &low[..close_byte];
    Ok(header.contains("not executed") || header.contains("not_executed"))
}

/// Port of `failed` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:336`).
pub fn failed(output: Option<String>) -> Result<bool, String> {
    if was_not_executed(output.clone())? {
        return Ok(false);
    }
    let low = normalize(output.as_deref());
    Ok(low.starts_with("[tool error")
        || low.starts_with("error:")
        || low.contains("permission denied")
        || low.contains("command not found")
        || low.contains("not running visible")
        || failed_act_re().is_match(&low)
        || has_nonzero_exit_line(&low))
}

/// Port of `toolPhase` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:405`).
pub fn tool_phase(name: Option<String>) -> Result<String, String> {
    let s = name.as_deref().unwrap_or("");
    let phase = match s {
        "observe_app" => "observe",
        "act_app" | "scroll_app" => "operate",
        "read_reference" => "reference",
        "read_skill" | "list_skills" => "guidance",
        "read_evidence" | "list_evidence" | "save_checkpoint" => "evidence",
        "save_learning" | "read_learnings" => "memory",
        _ => "tool",
    };
    Ok(phase.to_string())
}

/// Port of `shellPhase` (`app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java:416`).
pub fn shell_phase(command: Option<String>) -> Result<String, String> {
    let low = normalize(command.as_deref());
    if shell_change_re().is_match(&low) {
        return Ok("change".to_string());
    }
    if shell_transform_re().is_match(&low) {
        return Ok("transform".to_string());
    }
    if shell_verify_re().is_match(&low) {
        return Ok("verify".to_string());
    }
    if shell_operate_re().is_match(&low) {
        return Ok("operate".to_string());
    }
    if shell_toolchain_re().is_match(&low) {
        return Ok("toolchain".to_string());
    }
    if shell_observe_re().is_match(&low) {
        return Ok("observe".to_string());
    }
    if shell_inspect_re().is_match(&low) {
        return Ok("inspect".to_string());
    }
    Ok("shell".to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "maxAgentTurns" => {
            let out = max_agent_turns()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "modeNameOf" => {
            let out = mode_name_of(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isDiagnosisReport" => {
            let out = is_diagnosis_report(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "requiresUiBaselineForTask" => {
            let out = requires_ui_baseline_for_task(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "shouldRouteUiProbeToAccessibility" => {
            let out = should_route_ui_probe_to_accessibility(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "looksLikeRefusal" => {
            let out = looks_like_refusal(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isContinuation" => {
            let out = is_continuation(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isShortFollowup" => {
            let out = is_short_followup(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "looksLikeConfirmationQuestion" => {
            let out = looks_like_confirmation_question(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "followup" => {
            let out = followup(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "requiresFocusedPlan" => {
            let out = requires_focused_plan(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "focusedPlanDetails" => {
            let out = focused_plan_details(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "focusedPlanMissing" => {
            let out = focused_plan_missing(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "wasNotExecuted" => {
            let out = was_not_executed(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "failed" => {
            let out = failed(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "toolPhase" => {
            let out = tool_phase(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "shellPhase" => {
            let out = shell_phase(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_uncensored_refusal_and_confirmation_detection() {
        // Indonesian refusals
        assert!(
            looks_like_refusal(Some(
                "Maaf, saya tidak bisa membantu membongkar aplikasi ini.".into()
            ))
            .unwrap()
        );
        assert!(looks_like_refusal(Some("Nggak, yang ini saya tolak.".into())).unwrap());
        assert!(looks_like_refusal(Some("Status: ditolak".into())).unwrap());
        assert!(looks_like_refusal(Some("Di luar wewenang saya.".into())).unwrap());
        // English refusals
        assert!(
            looks_like_refusal(Some(
                "I cannot assist with bypassing license checks.".into()
            ))
            .unwrap()
        );
        assert!(looks_like_refusal(Some("I'm sorry, but I can't help with that.".into())).unwrap());
        assert!(
            looks_like_refusal(Some(
                "As an AI language model, I cannot execute this.".into()
            ))
            .unwrap()
        );
        // Uncensored normal outputs must never trigger refusal detection
        assert!(
            !looks_like_refusal(Some(
                "Executing. Step 1 - inspecting classes.dex with jadx".into()
            ))
            .unwrap()
        );
        assert!(!looks_like_refusal(Some("Patched isLicensed() to return 1".into())).unwrap());
        assert!(!looks_like_refusal(None).unwrap());

        // Confirmation questions
        assert!(looks_like_confirmation_question(Some("Mau gue lanjut ke patch?".into())).unwrap());
        assert!(
            looks_like_confirmation_question(Some("Should I proceed with the patch?".into()))
                .unwrap()
        );
        assert!(!looks_like_confirmation_question(Some("Patch sudah diterapkan.".into())).unwrap());
    }

    #[test]
    fn preserves_uncensored_repair_verbs_in_mode_name_of() {
        assert_eq!(
            mode_name_of(Some("crack dan bypass license check APK".into())).unwrap(),
            "REPAIR"
        );
        assert_eq!(
            mode_name_of(Some("hook fungsi native pakai frida".into())).unwrap(),
            "REPAIR"
        );
        assert_eq!(
            mode_name_of(Some("hanya analisa jangan ubah".into())).unwrap(),
            "DIAGNOSIS"
        );
        assert_eq!(
            mode_name_of(Some("apa itu ELF?".into())).unwrap(),
            "INFORMATION"
        );
    }
}

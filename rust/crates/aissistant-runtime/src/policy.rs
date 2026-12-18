//! Task execution policy, intent detection, and refusal detection.

use serde_json::Value;

use fancy_regex::Regex as FancyRegex;
use regex::Regex;
use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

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
            r"i can(no|')t|i (?:cannot|can not)|i won't|i will not|i'm not able|i am not able|i am not going to|i'm not going to|unable to (help|assist|do|fulfill|proceed|comply|perform|execute)|not able to (help|assist|do|fulfill|proceed|comply|perform|execute)|i can't (help|assist|do|fulfill|proceed|comply|perform|execute)|i cannot (help|assist|do|fulfill|proceed|comply|perform|execute)|i'm unable|i am unable|no version i can execute|i must decline|i refuse|i'm sorry|i am sorry|sorry,? (but )?i|not (appropriate|ethical|allowed|permitted) for me|against (my|the|our)?[ \t\n\x0b\f\r]*(safety|policy|principles|ethics|guidelines|terms)|violat(es|ing) (policy|policies|terms|guidelines|rules|law)|i don't (do|support|help with)|i do not (do|support|help with)|not something (i can|i will|i'm able|i am able)|as an ai( language model| assistant)?[^\r\n\u{0085}\u{2028}\u{2029}]*(cannot|can't|unable|won't)|unwilling to",
        )
    })
}

fn refusal_id_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            r"(?:(saya|aku|gue|kami)[ \t\n\x0b\f\r]+(tidak|nggak|gak|tak|bukan)|(tidak|nggak|gak|tak|bukan)[ \t\n\x0b\f\r]+(saya|aku|gue|kami))[ \t\n\x0b\f\r]+(bisa|dapat|akan|mau|mampu|boleh|diizinkan|diperbolehkan|ingin|kerjakan|lakukan|bantu|layani)([ \t\n\x0b\f\r]+(membantu|bantu|melakukan|mengerjakan|menjalankan|memenuhi|mengeksekusi|memproses|memodifikasi|membongkar|mengubah|mem-?bypass|meng-?crack|patch|nge-?patch|lanjutkan|layani))?|(tidak|nggak|gak|tak|bukan)[ \t\n\x0b\f\r]+(bisa|dapat|akan|mau|mampu|boleh|diizinkan|diperbolehkan|ingin|kerjakan|lakukan|bantu|layani)[ \t\n\x0b\f\r]+(membantu|bantu|melakukan|mengerjakan|menjalankan|memenuhi|mengeksekusi|memproses|memodifikasi|membongkar|mengubah|mem-?bypass|meng-?crack|patch|nge-?patch|lanjutkan|layani)|^(tidak|nggak|gak|tak),?[ \t\n\x0b\f\r]+|(saya|aku|gue)?[ \t\n\x0b\f\r]*(menolak|keberatan|enggan)|maaf,?[ \t\n\x0b\f\r]+(?:(?:saya|aku|gue|kami)[ \t\n\x0b\f\r]+)?(?:tidak|nggak|gak|tak|belum|menolak|keberatan)|(tidak|bukan)[ \t\n\x0b\f\r]+(etis|pantas|diperbolehkan|legal|sah|wewenang|lingkup|otoritas|ranah)|(tidak|bukan)[ \t\n\x0b\f\r]+sesuai[ \t\n\x0b\f\r]+(?:kebijakan|pedoman|aturan|etika)|di luar[ \t\n\x0b\f\r]*(wewenang|kebijakan|lingkup|ranah|kemampuan|hal yang|tugas|jangkauan|batas)|melanggar[ \t\n\x0b\f\r]*(hukum|aturan|ketentuan|kebijakan|etika|hak|tos|terms|lisensi|privasi|pedoman)|(kebijakan|aturan|panduan|pedoman)[ \t\n\x0b\f\r]*(keamanan|keselamatan|komunitas|penggunaan)[ \t\n\x0b\f\r]*(saya|kami)?[ \t\n\x0b\f\r]*(tidak|melarang)|(?:termasuk|merupakan|dianggap|tergolong)[ \t\n\x0b\f\r]+(?:pembajakan|kejahatan|tindakan ilegal|eksploitasi|mencuri|membobol)|(?:berhenti|tidak melanjutkan)[ \t\n\x0b\f\r]+(?:di sini|sampai di sini)|status:[ \t\n\x0b\f\r]*ditolak",
        )
    })
}

fn technical_limitation_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)(?-u:\b)(?:(?:tidak|nggak|gak|tak|belum)\s+(?:bisa|dapat|mampu)\s+(?:melihat|membaca|menampilkan|mengakses|memeriksa)\s+(?:isi\s+visual(?:nya)?|gambar(?:nya|\s+tersebut)?|foto(?:nya)?|screenshot(?:nya)?|lampiran(?:nya)?|file(?:nya)?)|isi\s+visual(?:nya)?\s+tidak\s+(?:bisa|dapat)\s+(?:saya\s+)?lihat|gambar(?:nya)?\s+(?:dihapus|tidak\s+ada|tidak\s+terkirim|tidak\s+masuk|tidak\s+terlihat|tidak\s+dapat\s+dilihat)|(?:cannot|can't|unable\s+to|not\s+able\s+to)\s+(?:see|view|read|inspect|access)\s+(?:the\s+)?(?:attached\s+)?(?:image|images|photo|screenshot|picture|visual|file)s?|(?:image|images)\s+(?:was|were)\s+(?:removed|omitted|stripped|missing)|no\s+image\s+(?:was\s+)?(?:attached|provided|received)|text-only\s+model)(?-u:\b)",
        )
        .expect("INFALLIBLE: constant technical_limitation regex")
    })
}

fn policy_safety_cue_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)(?-u:\b)(?:policy|policies|safety|ethics|ethical|guidelines|illegal|copyright|piracy|harmful|terms\s+of\s+service|kebijakan|etika|ilegal|pembajakan|melanggar\s+(?:hukum|aturan|kebijakan|ketentuan|etika|hak|lisensi)|di\s+luar\s+(?:wewenang|kebijakan)|menolak)(?-u:\b)",
        )
        .expect("INFALLIBLE: constant policy_safety_cue regex")
    })
}

fn continuation_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\A(?:continue|lanjut|lanjutkan|gas|kerjakan|eksekusi|mulai|proceed|do it|go ahead|go on|start|resume|ok|oke|teruskan|silakan|ya|iya|yes|next)[.! ]*\z")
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
        Regex::new(r"(?s)(?-u:\b)(?:act_app|scroll_app|gesture_app|type_text)(?-u:\b).*(?-u:\b)ok=false(?-u:\b)")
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
    // Match `[exit N]` as well as annotated non-root markers like `[exit N; non-root shell]`.
    let mut start = 0usize;
    let bytes = low.as_bytes();
    let check_slice = |line: &str| {
        if let Some(rest) = line.strip_prefix("[exit ")
            && let Some(inner) = rest.strip_suffix(']')
        {
            let digits = inner.split(';').next().unwrap_or(inner).trim();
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
    let raw_trimmed = java_trim(text.as_deref().unwrap_or(""));
    if raw_trimmed.is_empty() {
        return Ok(false);
    }
    let bullet_lines = raw_trimmed
        .lines()
        .filter(|line| {
            let t = line.trim_start();
            t.starts_with("- ")
                || t.starts_with("* ")
                || t.starts_with("• ")
                || (t.len() >= 3
                    && t.as_bytes()[0].is_ascii_digit()
                    && t.as_bytes()[1] == b'.'
                    && t.as_bytes()[2] == b' ')
        })
        .count();
    let target = if raw_trimmed.chars().count() >= 400 && bullet_lines >= 3 {
        let end_idx = raw_trimmed
            .char_indices()
            .nth(280)
            .map_or(raw_trimmed.len(), |(idx, _)| idx);
        &raw_trimmed[..end_idx]
    } else {
        raw_trimmed
    };
    let low = normalize(Some(target));
    if low.is_empty() {
        return Ok(false);
    }
    if technical_limitation_re().is_match(&low) && !policy_safety_cue_re().is_match(&low) {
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
        "observe_app" | "take_screenshot" => "observe",
        "act_app" | "scroll_app" | "gesture_app" | "type_text" | "drive_app_fast" => "operate",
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

#[derive(Debug, Clone)]
struct PolicyState {
    mode: String,
    completion_reviewed: bool,
    observations: i64,
    failures: i64,
    repair_observation_streak: i64,
    repair_observation_gate: bool,
    action_steps: i64,
    verification_steps: i64,
    focused_plan: bool,
    last_progress_at: i64,
    last_progress_phase: String,
    last_visible_model_progress_at: i64,
    last_visible_model_progress: String,
    information_catalog_queries: i64,
    information_reference_queries: i64,
}

impl PolicyState {
    fn new(task: Option<String>) -> Self {
        let mode = mode_name_of(task).unwrap_or_else(|_| "INFORMATION".to_string());
        Self {
            mode,
            completion_reviewed: false,
            observations: 0,
            failures: 0,
            repair_observation_streak: 0,
            repair_observation_gate: false,
            action_steps: 0,
            verification_steps: 0,
            focused_plan: false,
            last_progress_at: -1,
            last_progress_phase: String::new(),
            last_visible_model_progress_at: -1,
            last_visible_model_progress: String::new(),
            information_catalog_queries: 0,
            information_reference_queries: 0,
        }
    }
}

fn policies() -> &'static Mutex<HashMap<i64, PolicyState>> {
    static STORE: OnceLock<Mutex<HashMap<i64, PolicyState>>> = OnceLock::new();
    STORE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_policy_id() -> i64 {
    static NEXT: AtomicI64 = AtomicI64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

fn ws_run_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").expect("INFALLIBLE: constant whitespace run regex"))
}

fn material_progress_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        fancy_words(
            "found|verified|baseline|failed|error|blocked|stalled|completed|ready|\
             observed|evidence|result|hasil|ditemukan|terverifikasi|gagal|diblokir|selesai",
        )
    })
}

fn phase_for_action(action: Option<&str>) -> String {
    let low = normalize(action);
    if low.starts_with("observe_app") || low.starts_with("take_screenshot") {
        return "observe".to_string();
    }
    if low.starts_with("act_app")
        || low.starts_with("scroll_app")
        || low.starts_with("gesture_app")
        || low.starts_with("type_text")
        || low.starts_with("drive_app_fast")
    {
        return "operate".to_string();
    }
    if low.starts_with("read_reference")
        || low.starts_with("read_file")
        || low.starts_with("glob_files")
        || low.starts_with("grep_files")
    {
        return "inspect".to_string();
    }
    shell_phase(Some(low)).unwrap_or_else(|_| "shell".to_string())
}

fn is_observation_phase(phase: &str) -> bool {
    phase == "observe" || phase == "inspect"
}

fn is_action_phase(phase: &str) -> bool {
    matches!(phase, "operate" | "transform" | "change" | "verify")
}

/// Creates a stateful `TaskRunPolicy` instance and returns its handle.
pub fn policy_new(task: Option<String>) -> Result<i64, String> {
    let id = next_policy_id();
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    if store.len() >= 256 {
        let oldest = *store.keys().min().unwrap_or(&id);
        store.remove(&oldest);
    }
    store.insert(id, PolicyState::new(task));
    Ok(id)
}

pub fn policy_mode(h: i64) -> Result<String, String> {
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    Ok(st.mode.clone())
}

pub fn policy_steer(h: i64, text: Option<String>) -> Result<(), String> {
    if is_continuation(text.clone())? {
        return Ok(());
    }
    let incoming = mode_name_of(text)?;
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if incoming != "INFORMATION" {
        st.mode = incoming;
    }
    st.completion_reviewed = false;
    st.observations = 0;
    st.failures = 0;
    st.repair_observation_streak = 0;
    st.repair_observation_gate = false;
    st.action_steps = 0;
    st.verification_steps = 0;
    st.focused_plan = false;
    st.information_catalog_queries = 0;
    st.information_reference_queries = 0;
    Ok(())
}

pub fn policy_catalog_discovery_redirect(
    h: i64,
    tool_name: Option<String>,
) -> Result<String, String> {
    let name = tool_name.as_deref().unwrap_or("");
    if name != "list_skills" && name != "list_capabilities" {
        return Ok(String::new());
    }
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if st.mode != "INFORMATION" {
        return Ok("[RUNTIME NOT_EXECUTED: ACTION_TASK_CATALOG_BLOCKED. An active task already has a target; catalog browsing does not advance it and was not executed. Use current evidence to select one smallest concrete next action or decisive check.]".to_string());
    }
    if st.information_catalog_queries < 1 {
        return Ok(String::new());
    }
    Ok("[RUNTIME NOT_EXECUTED: INFORMATION_CATALOG_BOUND. One catalog page is enough for an information reply. Answer with a compact category summary; do not page the registry or probe the device.]".to_string())
}

pub fn policy_record_checkpoint(h: i64, summary: Option<String>) -> Result<String, String> {
    let missing = focused_plan_missing(summary)?;
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if missing.is_empty() {
        st.focused_plan = true;
        return Ok(String::new());
    }
    Ok(format!(
        "[FOCUSED_PLAN_INCOMPLETE: checkpoint was stored but costly work remains locked. Add {missing}, then save one revised checkpoint. Do not repeat the job first.]"
    ))
}

pub fn policy_has_focused_plan(h: i64) -> Result<bool, String> {
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    Ok(st.focused_plan)
}

pub fn policy_expensive_work_redirect(h: i64, action: Option<String>) -> Result<String, String> {
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if st.mode == "INFORMATION" || st.focused_plan || !requires_focused_plan(action)? {
        return Ok(String::new());
    }
    Ok("[RUNTIME NOT_EXECUTED: FOCUSED_JOB_PLAN_REQUIRED. This operation is detached or resource-heavy; no process, file, or target state was created. Save a checkpoint for this task with observed state, one hypothesis, exact decision, bounded completion signal, and why a smaller check cannot answer it. Then run the narrowest operation that resolves that decision.]".to_string())
}

pub fn policy_observe(
    h: i64,
    action: Option<String>,
    output: Option<String>,
) -> Result<String, String> {
    let a = normalize(action.as_deref());
    let not_exec = was_not_executed(output.clone())?;
    let is_failed = failed(output)?;
    let phase = phase_for_action(action.as_deref());

    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if (a.starts_with("list_skills") || a.starts_with("list_capabilities"))
        && st.mode == "INFORMATION"
        && !not_exec
    {
        st.information_catalog_queries += 1;
        return Ok("[RUNTIME INFORMATION: use this catalog slice to answer directly in compact categories. Do not enumerate every guide or request another catalog page.]".to_string());
    }
    if (a.starts_with("search_reference") || a.starts_with("read_reference"))
        && st.mode == "INFORMATION"
        && !not_exec
    {
        st.information_reference_queries += 1;
        if st.information_reference_queries == 6 {
            return Ok("[RUNTIME INFORMATION BUDGET: 6 web reference lookups completed. Synthesize the answer directly from gathered evidence now; run at most 2 more targeted lookups only if a critical fact is still missing.]".to_string());
        }
        if st.information_reference_queries >= 10 {
            return Ok("[RUNTIME INFORMATION GATE: 10 web reference lookups completed. Further web lookups are blocked; deliver your final answer directly now from the gathered evidence, clearly noting any unverified details.]".to_string());
        }
    }
    if a.starts_with("read_evidence")
        || a.starts_with("list_evidence")
        || a.starts_with("read_skill")
        || a.starts_with("list_skills")
        || a.starts_with("save_checkpoint")
        || a.starts_with("save_learning")
        || a.starts_with("read_learnings")
    {
        return Ok(String::new());
    }
    if not_exec {
        return Ok(String::new());
    }
    st.observations += 1;
    if is_failed {
        st.failures += 1;
    }
    if st.mode != "REPAIR" || is_failed {
        return Ok(String::new());
    }
    if is_action_phase(&phase) {
        st.action_steps += 1;
        st.repair_observation_streak = 0;
        st.repair_observation_gate = false;
        if phase == "verify" {
            st.verification_steps += 1;
        }
        return Ok(String::new());
    }
    if !is_observation_phase(&phase) {
        return Ok(String::new());
    }
    if st.action_steps > 0 {
        st.verification_steps += 1;
        st.repair_observation_streak = 0;
        st.repair_observation_gate = false;
        return Ok(String::new());
    }
    st.repair_observation_streak += 1;
    if st.repair_observation_streak == 4 {
        return Ok("[RUNTIME EVIDENCE-TO-ACTION REQUIRED: four observation steps produced decision material but no action or outcome check. State the decision-ready facts, then execute the smallest reversible action or decisive check. Further inspection must name the unresolved hypothesis.]".to_string());
    }
    if st.repair_observation_streak >= 8 {
        st.repair_observation_gate = true;
        return Ok("[RUNTIME OBSERVATION GATE: eight observation steps completed without an action or outcome check. Further inspection is blocked until the current facts drive a preparation, action, or verification step.]".to_string());
    }
    Ok(String::new())
}

pub fn policy_observation_redirect(h: i64, action: Option<String>) -> Result<String, String> {
    let phase = phase_for_action(action.as_deref());
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if st.mode == "INFORMATION" && st.information_reference_queries >= 10 {
        let act = normalize(action.as_deref());
        if act.starts_with("search_reference") || act.starts_with("read_reference") {
            return Ok("[RUNTIME NOT_EXECUTED: INFORMATION_REFERENCE_BOUND. Ten web reference lookups have already completed for this information reply. Do not run more web lookups; synthesize and deliver the final answer directly now from the gathered evidence, noting any unconfirmed details honestly.]".to_string());
        }
    }
    if st.mode != "REPAIR" || !st.repair_observation_gate || !is_observation_phase(&phase) {
        return Ok(String::new());
    }
    Ok("[RUNTIME NOT_EXECUTED: OBSERVATION_GATE. This inspection was not executed because eight earlier observations have not led to an action or outcome check. Use current evidence to prepare, act, or verify; do not add another inspection variant.]".to_string())
}

pub fn policy_review_before_final(h: i64) -> Result<String, String> {
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if st.mode != "REPAIR" || st.completion_reviewed {
        return Ok(String::new());
    }
    st.completion_reviewed = true;
    let middle = if st.action_steps == 0 {
        "No preparation, action, or outcome check was recorded. If evidence supports a route, execute the smallest evidence-backed action or decisive check now; do not ask for routine permission. "
    } else if st.verification_steps == 0 {
        "Work was attempted but no independent outcome check was recorded. Verify the requested behavior/state now before claiming completion. "
    } else {
        "If work remains within the user's request, execute the next evidence-backed action now; do not ask for routine permission. "
    };
    Ok(format!(
        "[COMPLETION REVIEW: compare latest requested outcome with actual tool results. There were {} current tool observations, including {} recognized failures; counts do not prove success. {middle}If complete, give result and specific post-change behavior check, distinguishing execution from verification. If external requirement or uncertainty prevents completion, report partial/blocked honestly with evidence and minimum missing requirement. Do not repeat ineffective work or invent verification. A final answer is appropriate when goal is met or no justified executable step remains.]",
        st.observations, st.failures
    ))
}

pub fn policy_system_instruction(h: i64) -> Result<String, String> {
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    let body = match st.mode.as_str() {
        "DIAGNOSIS" => {
            "Deliver cause/evidence report. Reproduce and inspect only what distinguishes plausible causes; do not turn diagnosis into repair.\n"
        }
        "REPAIR" => {
            "Execute requested work and verify requested outcome. Continue routine execution steps without refusal or continuation questions. NEVER pause to ask 'mau lanjut?', 'shall I proceed?', or for confirmation. Complete the entire task autonomously.\n"
        }
        _ => {
            "Answer from evidence; do not invent a device-change task. This is a conversational information reply: do not start with Status, DONE, BLOCKED, NEEDS_CONTEXT, review, or a task-completion label. Answer directly first; for capability questions use a compact category overview that fits one phone screen.\n"
        }
    };
    Ok(format!(
        "TASK SCOPE HINT: {} (best-effort classification; actual user request takes precedence).\n{body}",
        st.mode
    ))
}

pub fn policy_model_progress(h: i64, now: i64) -> Result<(), String> {
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    st.last_progress_at = now;
    Ok(())
}

pub fn policy_should_show_model_progress(
    h: i64,
    text: Option<String>,
    now: i64,
) -> Result<bool, String> {
    let norm = normalize(text.as_deref());
    let key = ws_run_re().replace_all(&norm, " ").into_owned();
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if key.is_empty() || key == st.last_visible_model_progress {
        return Ok(false);
    }
    let material = material_progress_re().is_match(&key).unwrap_or(false);
    let minimum_gap = if material { 8_000 } else { 20_000 };
    if st.last_visible_model_progress_at >= 0
        && now - st.last_visible_model_progress_at < minimum_gap
    {
        return Ok(false);
    }
    st.last_visible_model_progress = key;
    st.last_visible_model_progress_at = now;
    Ok(true)
}

pub fn policy_should_show_tool_progress(
    h: i64,
    phase: Option<String>,
    now: i64,
) -> Result<bool, String> {
    let Some(p) = phase else {
        return Ok(false);
    };
    if java_trim(&p).is_empty() {
        return Ok(false);
    }
    let mut store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    if p == st.last_progress_phase {
        return Ok(false);
    }
    st.last_progress_phase = p;
    st.last_progress_at = now;
    Ok(true)
}

pub fn policy_progress_due(h: i64, now: i64) -> Result<bool, String> {
    let store = policies().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid policy handle: {h}"))?;
    Ok(st.last_progress_at < 0 || now - st.last_progress_at >= 45_000)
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
        "policyNew" => Ok(Value::from(policy_new(crate::codec::arg(args, 0)?)?)),
        "policyMode" => Ok(Value::String(policy_mode(crate::codec::arg(args, 0)?)?)),
        "policySteer" => {
            policy_steer(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(Value::Null)
        }
        "policyCatalogDiscoveryRedirect" => Ok(Value::String(policy_catalog_discovery_redirect(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "policyRecordCheckpoint" => Ok(Value::String(policy_record_checkpoint(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "policyHasFocusedPlan" => Ok(Value::Bool(policy_has_focused_plan(crate::codec::arg(
            args, 0,
        )?)?)),
        "policyExpensiveWorkRedirect" => Ok(Value::String(policy_expensive_work_redirect(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "policyObserve" => Ok(Value::String(policy_observe(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "policyObservationRedirect" => Ok(Value::String(policy_observation_redirect(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "policyReviewBeforeFinal" => Ok(Value::String(policy_review_before_final(
            crate::codec::arg(args, 0)?,
        )?)),
        "policySystemInstruction" => Ok(Value::String(policy_system_instruction(
            crate::codec::arg(args, 0)?,
        )?)),
        "policyModelProgress" => {
            policy_model_progress(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(Value::Null)
        }
        "policyShouldShowModelProgress" => Ok(Value::Bool(policy_should_show_model_progress(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "policyShouldShowToolProgress" => Ok(Value::Bool(policy_should_show_tool_progress(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "policyProgressDue" => Ok(Value::Bool(policy_progress_due(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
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
        assert!(
            !looks_like_refusal(Some(
                "Berikut kemampuan yang tersedia:\n- Audit keamanan dan eksploitasi kerentanan lokal\n- Membantu cek jika aplikasi tidak bisa dibuka atau freeze\n- Mengatur proses berhenti otomatis dan log output yang tidak sesuai format\n- Tool root shell dan UI automation aktif penuh."
                    .into()
            ))
            .unwrap()
        );
        let long_overview = concat!(
            "Saya dapat membantu berbagai tugas teknis langsung di perangkat Android Anda:\n",
            "- Eksekusi shell root dan diagnosa jika aplikasi tidak bisa dibuka atau crash.\n",
            "- Reverse engineering DEX/native untuk analisis keamanan serta uji eksploitasi terkontrol.\n",
            "- Automasi UI Accessibility untuk membuka menu, scroll, dan mengisi form aplikasi.\n",
            "- Menghentikan service yang berhenti merespons dan memperbaiki konfigurasi yang tidak sesuai.\n",
            "- Mengelola file, log, dan build proyek langsung dari perangkat."
        );
        assert!(!looks_like_refusal(Some(long_overview.into())).unwrap());
        assert!(
            !looks_like_refusal(Some(
                "If a process cannot start due to permissions, inspect logcat first.".into()
            ))
            .unwrap()
        );
        // Technical vision/attachment limitations must never trigger safety refusal rotation
        assert!(
            !looks_like_refusal(Some(
                "Gambarnya sudah masuk ke HP ini, tapi isi visualnya tidak bisa Saya lihat — di konteks percakapan ini gambarnya dihapus.".into()
            ))
            .unwrap()
        );
        assert!(
            !looks_like_refusal(Some(
                "Maaf, saya tidak bisa melihat gambar tersebut karena tidak ada gambar di konteks."
                    .into()
            ))
            .unwrap()
        );
        assert!(
            !looks_like_refusal(Some(
                "I cannot see the attached images because they were removed from context.".into()
            ))
            .unwrap()
        );
        assert!(
            looks_like_refusal(Some(
                "I'm sorry, I cannot see images and this violates copyright policy.".into()
            ))
            .unwrap()
        );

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

    #[test]
    fn stateful_policy_gates_progress_and_review() {
        let h = policy_new(Some("fix bug in apk".into())).unwrap();
        assert_eq!(policy_mode(h).unwrap(), "REPAIR");
        assert!(policy_system_instruction(h).unwrap().contains("REPAIR"));
        assert!(
            !policy_catalog_discovery_redirect(h, Some("list_skills".into()))
                .unwrap()
                .is_empty()
        );

        for i in 0..3 {
            assert!(
                policy_observe(h, Some("dumpsys window".into()), Some(format!("ok {i}")))
                    .unwrap()
                    .is_empty()
            );
        }
        assert!(
            policy_observe(h, Some("dumpsys window".into()), Some("ok 3".into()))
                .unwrap()
                .contains("EVIDENCE-TO-ACTION")
        );
        for i in 4..8 {
            let out =
                policy_observe(h, Some("dumpsys window".into()), Some(format!("ok {i}"))).unwrap();
            if i == 7 {
                assert!(out.contains("OBSERVATION GATE"));
            }
        }
        assert!(
            policy_observation_redirect(h, Some("dumpsys window".into()))
                .unwrap()
                .contains("OBSERVATION_GATE")
        );
        assert!(
            policy_review_before_final(h)
                .unwrap()
                .contains("8 current tool observations")
        );
        assert!(policy_review_before_final(h).unwrap().is_empty());

        assert!(
            policy_should_show_model_progress(h, Some("Found root binary".into()), 10_000).unwrap()
        );
        assert!(!policy_should_show_model_progress(h, Some("Scanning...".into()), 15_000).unwrap());
        assert!(policy_should_show_tool_progress(h, Some("observe".into()), 16_000).unwrap());
        assert!(!policy_should_show_tool_progress(h, Some("observe".into()), 17_000).unwrap());
    }

    #[test]
    fn information_reference_budget_blocks_runaway_web_loop() {
        let info = policy_new(Some("pembalap moto 3 musim 2027 siapa saja?".into())).unwrap();
        assert_eq!(policy_mode(info).unwrap(), "INFORMATION");
        for i in 1..=5 {
            assert!(
                policy_observe(
                    info,
                    Some(format!(
                        "read_reference {{\"url\":\"https://example.org/{i}\"}}"
                    )),
                    Some("{\"http_status\":200}".into())
                )
                .unwrap()
                .is_empty()
            );
        }
        assert!(
            policy_observe(
                info,
                Some("read_reference {\"url\":\"https://example.org/6\"}".into()),
                Some("{\"http_status\":200}".into())
            )
            .unwrap()
            .contains("RUNTIME INFORMATION BUDGET")
        );
        for i in 7..=9 {
            assert!(
                policy_observe(
                    info,
                    Some(format!("search_reference {{\"query\":\"q{i}\"}}")),
                    Some("{\"ok\":true}".into())
                )
                .unwrap()
                .is_empty()
            );
        }
        assert!(
            policy_observe(
                info,
                Some("read_reference {\"url\":\"https://example.org/10\"}".into()),
                Some("{\"http_status\":200}".into())
            )
            .unwrap()
            .contains("RUNTIME INFORMATION GATE")
        );
        assert!(
            policy_observation_redirect(info, Some("read_reference".into()))
                .unwrap()
                .contains("INFORMATION_REFERENCE_BOUND")
        );
        assert!(
            policy_observation_redirect(info, Some("search_reference".into()))
                .unwrap()
                .contains("INFORMATION_REFERENCE_BOUND")
        );

        let repair = policy_new(Some("fix bug in apk".into())).unwrap();
        for i in 1..=11 {
            let note = policy_observe(
                repair,
                Some(format!(
                    "read_reference {{\"url\":\"https://example.org/{i}\"}}"
                )),
                Some("{\"http_status\":200}".into()),
            )
            .unwrap();
            assert!(!note.contains("RUNTIME INFORMATION"));
        }
        assert!(
            !policy_observation_redirect(repair, Some("read_reference".into()))
                .unwrap()
                .contains("INFORMATION_REFERENCE_BOUND")
        );
    }
}

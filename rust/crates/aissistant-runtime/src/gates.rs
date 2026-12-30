//! Pure runtime gates, shell command safety filters, activity formatting, and recovery hints.

use crate::codec::{arg, to_json};
use fancy_regex::Regex as FancyRegex;
use regex::Regex;
use serde_json::Value;
use std::collections::HashSet;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn ws_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[ \t\n\x0B\x0C\r]+").expect("const"))
}

fn re_adb_lead() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?im)^([ \t]*)(?:adb(?:[ \t\n\x0B\x0C\r]+-s[ \t\n\x0B\x0C\r]+[^ \t\n\x0B\x0C\r]+)?[ \t\n\x0B\x0C\r]+shell[ \t\n\x0B\x0C\r]+)+")
            .expect("const")
    })
}

fn re_adb_chain() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)([;&|]{1,2}[ \t\n\x0B\x0C\r]*)adb(?:[ \t\n\x0B\x0C\r]+-s[ \t\n\x0B\x0C\r]+[^ \t\n\x0B\x0C\r]+)?[ \t\n\x0B\x0C\r]+shell[ \t\n\x0B\x0C\r]+")
            .expect("const")
    })
}

fn re_probe1() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(?:true|:|id|whoami|pwd|date|uptime|echo)(?:[ \t\n\x0B\x0C\r]*;?[ \t\n\x0B\x0C\r]*)?$",
        )
        .expect("const")
    })
}

fn re_probe2() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"^echo[ \t\n\x0B\x0C\r]+['"]?(?:hello|hi|ok|test|probe|ping|pong|x|y|z|[0-9]+|test[0-9]+|probe[0-9]+)['"]?[ \t\n\x0B\x0C\r]*;?[ \t\n\x0B\x0C\r]*$"#)
            .expect("const")
    })
}

fn re_src_read() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)(?-u:\b)(?:cat|sed|awk|grep|rg)(?-u:\b)").expect("const"))
}

fn re_line_num() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s):[0-9]+:").expect("const"))
}

fn re_whole_dump() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)cat[ \t\n\x0B\x0C\r]+[^;|\r\n]*\.(?:java|kt|smali)(?-u:\b)")
            .expect("const")
    })
}

fn re_static_art() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)(?:jadx|apktool|baksmali|smali|dexdump)(?-u:\b)|(?-u:\b)aapt2?[ \t\n\x0B\x0C\r]+dump(?-u:\b)|(?-u:\b)(?:classes\.dex|resources\.arsc)(?-u:\b)|(?-u:\b)unzip(?-u:\b).*(?-u:\b)apk(?-u:\b)|(?-u:\b)strings(?-u:\b).*(?-u:\b)(?:dex|apk|so)(?-u:\b))")
            .expect("const")
    })
}

fn re_pre_base() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)agent_tool_(?:list|find|require)(?-u:\b)|(?-u:\b)(?:which|command[ \t\n\x0B\x0C\r]+-v)[ \t\n\x0B\x0C\r]+(?:java|python3?|node|frida|jadx|apktool|smali|baksmali)(?-u:\b)|(?-u:\b)(?:java|python3?|node|frida)[ \t\n\x0B\x0C\r]+(?:--version|-version|-v)(?-u:\b)|(?-u:\b)(?:ls|find)(?-u:\b).*(?:/tools|com\.termux/files/usr).*(?-u:\b))")
            .expect("const")
    })
}

fn re_art_route() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)(?:pm|cmd)[ \t\n\x0B\x0C\r]+(?:path|package)(?-u:\b)|(?-u:\b)dumpsys[ \t\n\x0B\x0C\r]+package(?-u:\b)|(?-u:\b)(?:cp|mv|pull|cat|stat|ls|find)(?-u:\b).*(?:/data/app/|\.apk(?-u:\b)))")
            .expect("const")
    })
}

fn re_ev_step() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:grep|rg|sed|awk|cat|head|tail|strings|readelf|objdump|dexdump)(?-u:\b).*(?:\.apk(?-u:\b)|\.dex(?-u:\b)|\.smali(?-u:\b)|\.java(?-u:\b)|\.kt(?-u:\b)|\.so(?-u:\b)|/sources|/smali|classes[0-9]*\.dex)")
            .expect("const")
    })
}

fn re_exp() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:am[ \t\n\x0B\x0C\r]+start|monkey|pm[ \t\n\x0B\x0C\r]+install|install|uninstall|gradle|assemble|build|compile|test|verify)(?-u:\b)")
            .expect("const")
    })
}

fn re_lcr_open() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)am[ \t\n\x0B\x0C\r]+(?:force-stop|start)(?-u:\b)|(?-u:\b)monkey[ \t\n\x0B\x0C\r]+.*-p[ \t\n\x0B\x0C\r]+[a-z0-9_.]|(?-u:\b)logcat[ \t\n\x0B\x0C\r]+-c(?-u:\b))")
            .expect("const")
    })
}

fn re_lcr_mut() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:input[ \t\n\x0B\x0C\r]+(?:tap|text|keyevent|swipe|roll|press)|sendevent|pm[ \t\n\x0B\x0C\r]+uninstall|rm|dd|mount|setprop|settings[ \t\n\x0B\x0C\r]+put|install|chmod|chown|reboot)(?-u:\b)")
            .expect("const")
    })
}

fn re_fresh_deny() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:input|am[ \t\n\x0B\x0C\r]+start|monkey|settings[ \t\n\x0B\x0C\r]+put|svc|install|uninstall|rm|mv|cp|touch|mkdir|chmod|chown|kill|reboot|setprop|mount|tee|dd|truncate|sed[ \t\n\x0B\x0C\r]+-i)(?-u:\b)")
            .expect("const")
    })
}

fn re_fresh_redir() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        FancyRegex::new(r"(?s)[^0-9]>{1,2}[ \t\n\x0B\x0C\r]*(?!/dev/null(?![A-Za-z0-9_]))")
            .expect("const")
    })
}

fn re_fresh_ok() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:cat|dumpsys|dumpsys[ \t\n\x0B\x0C\r]+activity|dumpsys[ \t\n\x0B\x0C\r]+window|getprop|ps|pidof|pm[ \t\n\x0B\x0C\r]+(?:path|list|dump)|logcat[ \t\n\x0B\x0C\r]+-d|uiautomator[ \t\n\x0B\x0C\r]+dump|grep|find|ls|stat|file|md5sum|sha256sum|readlink|test|id|uname|df|du|head|tail|wc|xxd|hexdump|strings|readelf|unzip[ \t\n\x0B\x0C\r]+-l|zipinfo|aapt|aapt2|sqlite3[ \t\n\x0B\x0C\r]+.*select)(?-u:\b)")
            .expect("const")
    })
}

fn re_raw_swipe() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)input[ \t\n\x0B\x0C\r]+swipe(?-u:\b)").expect("const")
    })
}

fn re_raw_input() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)input[ \t\n\x0B\x0C\r]+(?:tap|text|keyevent|swipe|roll|press)(?-u:\b)|(?-u:\b)(?:sendevent|uinput)(?-u:\b)|(?-u:\b)service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)monkey(?-u:\b))")
            .expect("const")
    })
}

fn re_raw_vis() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)(?:(?-u:\b)screencap(?-u:\b)|(?-u:\b)uiautomator[ \t\n\x0B\x0C\r]+dump(?-u:\b))",
        )
        .expect("const")
    })
}

fn re_tools_ls() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)(?-u:\b)(?:ls|find|cat)(?-u:\b)").expect("const"))
}

fn err_code_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#""(?:code|type)"[ \t\n\x0B\x0C\r]*:[ \t\n\x0B\x0C\r]*"([^"]{1,80})""#)
            .expect("const")
    })
}

fn err_http_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i-u)\bHTTP[ \t\n\x0B\x0C\r]+(\d{3})\b").expect("const"))
}

fn safe_cut(s: &str, max_u16: usize) -> Option<String> {
    let units: Vec<u16> = s.encode_utf16().collect();
    if units.len() <= max_u16 {
        return None;
    }
    let mut cut = max_u16;
    if cut > 0 && (0xD800..=0xDBFF).contains(&units[cut - 1]) {
        cut -= 1;
    }
    Some(String::from_utf16_lossy(&units[..cut]))
}

pub fn strip_host_adb_shell_prefix(cmd: Option<String>) -> Result<String, String> {
    let Some(cmd) = cmd else {
        return Ok(String::new());
    };
    if cmd.is_empty() {
        return Ok(String::new());
    }
    let s1 = re_adb_lead().replace_all(&cmd, "$1");
    let s2 = re_adb_chain().replace_all(&s1, "$1");
    Ok(java_trim(&s2).to_string())
}

pub fn is_meaningless_probe_command(command: Option<String>) -> Result<bool, String> {
    let Some(command) = command else {
        return Ok(false);
    };
    let c = java_trim(&command);
    if c.is_empty() || c.encode_utf16().count() > 80 {
        return Ok(false);
    }
    let low = c.to_lowercase();
    Ok(re_probe1().is_match(&low) || re_probe2().is_match(&low))
}

pub fn is_target_source_read(command: Option<String>) -> Result<bool, String> {
    let Some(command) = command else {
        return Ok(false);
    };
    let low = command.to_lowercase();
    let source_path =
        low.contains("/sources") || low.contains("$wd/dec") || low.contains("jadxout");
    Ok(source_path && re_src_read().is_match(&low))
}

pub fn has_line_numbered_source_result(result: Option<String>) -> Result<bool, String> {
    let val = java_trim(result.as_deref().unwrap_or(""));
    Ok(re_line_num().is_match(val) && !val.to_lowercase().contains("no such file"))
}

pub fn is_whole_source_dump(command: Option<String>) -> Result<bool, String> {
    let Some(command) = command else {
        return Ok(false);
    };
    Ok(re_whole_dump().is_match(&command.to_lowercase()))
}

pub fn is_static_artifact_inspection(command: Option<String>) -> Result<bool, String> {
    let low = command.as_deref().unwrap_or("").to_lowercase();
    Ok(re_static_art().is_match(&low))
}

pub fn is_pre_baseline_runtime_detour(command: Option<String>) -> Result<bool, String> {
    let Some(command) = command else {
        return Ok(false);
    };
    Ok(re_pre_base().is_match(&command.to_lowercase()))
}

pub fn is_target_artifact_route(
    command: Option<String>,
    package_name: Option<String>,
) -> Result<bool, String> {
    if is_static_artifact_inspection(command.clone())? {
        return Ok(true);
    }
    let Some(cmd) = command else {
        return Ok(false);
    };
    let Some(pkg) = package_name else {
        return Ok(false);
    };
    if pkg.is_empty() {
        return Ok(false);
    }
    let low = cmd.to_lowercase();
    Ok(low.contains(&pkg.to_lowercase()) && re_art_route().is_match(&low))
}

pub fn is_target_evidence_step(command: Option<String>) -> Result<bool, String> {
    let Some(command) = command else {
        return Ok(false);
    };
    let low = command.to_lowercase();
    Ok(is_static_artifact_inspection(Some(low.clone()))?
        || is_target_source_read(Some(low.clone()))?
        || re_ev_step().is_match(&low))
}

pub fn is_target_experiment(action: Option<String>) -> Result<bool, String> {
    let Some(action) = action else {
        return Ok(false);
    };
    let low = action.to_lowercase();
    Ok(low.contains("act_app")
        || low.contains("scroll_app")
        || low.contains("gesture_app")
        || low.contains("type_text")
        || low.contains("take_screenshot")
        || low.contains("drive_app_fast")
        || low.contains("observe_app")
        || re_exp().is_match(&low))
}

pub fn is_target_lifecycle_reset(cmd: Option<String>) -> Result<bool, String> {
    let Some(cmd) = cmd else {
        return Ok(false);
    };
    let low = cmd.to_lowercase();
    Ok(re_lcr_open().is_match(&low) && !re_lcr_mut().is_match(&low))
}

pub fn is_fresh_observation(cmd: Option<String>) -> Result<bool, String> {
    let Some(cmd) = cmd else {
        return Ok(false);
    };
    let low = java_trim(&cmd).to_lowercase();
    if low.is_empty() || re_fresh_deny().is_match(&low) {
        return Ok(false);
    }
    if re_fresh_redir().is_match(&low).unwrap_or(false) {
        return Ok(false);
    }
    Ok(re_fresh_ok().is_match(&low))
}

pub fn is_raw_swipe(cmd: Option<String>) -> Result<bool, String> {
    let Some(cmd) = cmd else {
        return Ok(false);
    };
    Ok(re_raw_swipe().is_match(&cmd.to_lowercase()))
}

pub fn needs_raw_input_pass_through(cmd: Option<String>) -> Result<bool, String> {
    let Some(cmd) = cmd else {
        return Ok(false);
    };
    Ok(re_raw_input().is_match(&cmd.to_lowercase()))
}

pub fn needs_raw_visual_isolation(cmd: Option<String>) -> Result<bool, String> {
    let Some(cmd) = cmd else {
        return Ok(false);
    };
    Ok(re_raw_vis().is_match(&cmd.to_lowercase()))
}

fn split_shell_segments_lower(cmd: &str) -> Vec<&str> {
    let bytes = cmd.as_bytes();
    let mut out = Vec::new();
    let mut start = 0usize;
    let mut i = 0usize;
    let mut in_single = false;
    let mut in_double = false;
    let mut escaped = false;
    while i < bytes.len() {
        let b = bytes[i];
        if escaped {
            escaped = false;
            i += 1;
            continue;
        }
        if b == b'\\' && !in_single {
            escaped = true;
            i += 1;
            continue;
        }
        if b == b'\'' && !in_double {
            in_single = !in_single;
            i += 1;
            continue;
        }
        if b == b'"' && !in_single {
            in_double = !in_double;
            i += 1;
            continue;
        }
        if !in_single && !in_double {
            let delim_len = if b == b';' || b == b'\n' {
                1
            } else if i + 1 < bytes.len()
                && ((b == b'&' && bytes[i + 1] == b'&') || (b == b'|' && bytes[i + 1] == b'|'))
            {
                2
            } else {
                0
            };
            if delim_len > 0 {
                let seg = cmd[start..i].trim();
                if !seg.is_empty() {
                    out.push(seg);
                }
                i += delim_len;
                start = i;
                continue;
            }
        }
        i += 1;
    }
    let tail = cmd[start..].trim();
    if !tail.is_empty() {
        out.push(tail);
    }
    out
}

fn strip_heredoc_bodies_lower(raw: &str) -> String {
    let mut out: Vec<&str> = Vec::new();
    let mut wait_delim: Option<(String, bool)> = None;
    for line in raw.split('\n') {
        let trimmed_cr = line.strip_suffix('\r').unwrap_or(line);
        if let Some((ref delim, allow_tabs)) = wait_delim {
            let candidate = if allow_tabs {
                trimmed_cr.trim_start_matches('\t')
            } else {
                trimmed_cr
            };
            if candidate == delim.as_str() {
                wait_delim = None;
            }
            continue;
        }
        out.push(trimmed_cr);
        if let Some(pos) = trimmed_cr.find("<<")
            && !trimmed_cr[pos..].starts_with("<<<")
        {
            let rest = &trimmed_cr[pos + 2..];
            let (allow_tabs, after_dash) = match rest.strip_prefix('-') {
                Some(s) => (true, s),
                None => (false, rest),
            };
            let after_ws = after_dash.trim_start_matches([' ', '\t']);
            let (quote, body) = match after_ws.as_bytes().first() {
                Some(b'\'') => (Some('\''), &after_ws[1..]),
                Some(b'"') => (Some('"'), &after_ws[1..]),
                _ => (None, after_ws),
            };
            let end = body
                .find(|c: char| match quote {
                    Some(q) => c == q,
                    None => matches!(c, ' ' | '\t' | ';' | '|' | '&' | '>' | '<'),
                })
                .unwrap_or(body.len());
            let delim = body[..end].trim();
            if !delim.is_empty()
                && delim
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-' | b'.'))
            {
                wait_delim = Some((delim.to_string(), allow_tabs));
            }
        }
    }
    out.join("\n").to_lowercase()
}

pub fn is_manual_tools_dir_listing(cmd_lower: Option<String>) -> Result<bool, String> {
    let Some(cmd_lower) = cmd_lower else {
        return Ok(false);
    };
    if cmd_lower.is_empty() {
        return Ok(false);
    }
    let cleaned = strip_heredoc_bodies_lower(&cmd_lower);
    for seg in split_shell_segments_lower(&cleaned) {
        if seg.contains("agent_tool_") || seg.contains("agent_app_") {
            continue;
        }
        if (seg.contains("/ai-ssistant/tools") || seg.contains("$tools"))
            && re_tools_ls().is_match(seg)
        {
            return Ok(true);
        }
    }
    Ok(false)
}

pub fn is_root_module_inspection_only(cmd_lower: Option<String>) -> Result<bool, String> {
    let Some(cmd_lower) = cmd_lower else {
        return Ok(false);
    };
    if cmd_lower.is_empty()
        || cmd_lower.contains("/ai-ssistant/tools")
        || cmd_lower.contains("$tools")
        || cmd_lower.contains("com.termux")
    {
        return Ok(false);
    }
    Ok(cmd_lower.contains("/data/adb/modules") || cmd_lower.contains("/data/adb/lspd"))
}

pub fn last_token(cmd: Option<String>) -> Result<String, String> {
    let Some(cmd) = cmd else {
        return Ok("<file>".to_string());
    };
    for part in cmd
        .split([' ', '\t', '\n', '\r', '\x0B', '\x0C', ';', '|', '&'])
        .rev()
    {
        if !part.is_empty() && (part.contains('/') || part.contains('.')) {
            return Ok(part.to_string());
        }
    }
    Ok("<file>".to_string())
}

pub fn looks_like_failure(raw_output: Option<String>) -> Result<bool, String> {
    let Some(raw_output) = raw_output else {
        return Ok(false);
    };
    let l = raw_output.to_lowercase();
    Ok(l.contains("[exit ")
        || l.contains("error")
        || l.contains("exception")
        || l.contains("permission denied")
        || l.contains("not found")
        || l.contains("failed")
        || l.contains("no such")
        || l.contains("cannot"))
}

pub fn auto_thinking(prompt: Option<String>) -> Result<i64, String> {
    let Some(prompt) = prompt else {
        return Ok(1);
    };
    let p = prompt.to_lowercase();
    const DEEP: &[&str] = &[
        "kenapa",
        "mengapa",
        "why",
        "analisa",
        "analisis",
        "analyze",
        "debug",
        "trace",
        "audit",
        "investigasi",
        "investigate",
        "root cause",
        "penyebab",
        "perbaiki",
        "fix",
        "jelaskan",
        "explain",
        "bandingkan",
        "compare",
        "riset",
        "research",
        "review",
        "bug",
        "error",
        "crash",
        "stacktrace",
        "vulnerab",
        "optimalkan",
        "optimize",
        "rancang",
        "desain",
    ];
    const FAST: &[&str] = &[
        "buka",
        "open",
        "launch",
        "tap",
        "ketuk",
        "klik",
        "click",
        "ketik",
        "type",
        "cari",
        "search",
        "scroll",
        "swipe",
        "screenshot",
        "screencap",
        "kirim",
        "send",
        "install",
        "uninstall",
        "restart",
        "reboot",
        "matikan",
        "nyalakan",
        "toggle",
        "jalankan",
        "pindah",
        "ganti",
        "ubah",
        "set",
    ];
    let mut score = 0i32;
    for &w in DEEP {
        if p.contains(w) {
            score += 3;
        }
    }
    for &w in FAST {
        if p.contains(w) {
            score -= 1;
        }
    }
    Ok(if score >= 2 {
        2
    } else if score <= -1 {
        0
    } else {
        1
    })
}

pub fn normalized_activity_outcome(outcome: Option<String>) -> Result<String, String> {
    let norm = java_trim(outcome.as_deref().unwrap_or("")).to_lowercase();
    Ok(if norm.is_empty() {
        "completed".to_string()
    } else {
        norm
    })
}

pub fn truncate_cleanly_at_newline(text: Option<String>, max_chars: i64) -> Result<String, String> {
    let Some(text) = text else {
        return Ok(String::new());
    };
    let units: Vec<u16> = text.encode_utf16().collect();
    if max_chars < 0 || units.len() <= max_chars as usize {
        return Ok(text);
    }
    let max_u16 = max_chars as usize;
    let nl = units[..=max_u16]
        .iter()
        .rposition(|&u| u == u16::from(b'\n'));
    let mut cut = match nl {
        Some(pos) if pos > max_u16 / 2 => pos,
        _ => max_u16,
    };
    if cut > 0 && (0xD800..=0xDBFF).contains(&units[cut - 1]) {
        cut -= 1;
    }
    let mut slice = String::from_utf16_lossy(&units[..cut]);
    if slice.matches("```").count() % 2 == 1 {
        slice.push_str("\n```");
    }
    Ok(slice)
}

pub fn compact_runtime_error(error: Option<String>) -> Result<String, String> {
    let Some(error) = error else {
        return Ok(String::new());
    };
    let flat = error.replace(['\n', '\r'], " ");
    let collapsed = ws_re().replace_all(&flat, " ");
    let e = java_trim(&collapsed);
    if let Some(prefix) = safe_cut(e, 220) {
        Ok(format!("{prefix}..."))
    } else {
        Ok(e.to_string())
    }
}

pub fn model_error_evidence(error: Option<String>) -> Result<String, String> {
    let e = compact_runtime_error(error)?;
    if let Some(caps) = err_code_re().captures(&e)
        && let Some(m) = caps.get(1)
    {
        return Ok(m.as_str().to_string());
    }
    if let Some(caps) = err_http_re().captures(&e)
        && let Some(m) = caps.get(1)
    {
        return Ok(format!("HTTP {}", m.as_str()));
    }
    Ok(e)
}

pub fn is_template_only_progress(text: Option<String>) -> Result<bool, String> {
    let lower = text.as_deref().unwrap_or("").to_lowercase();
    let collapsed = ws_re().replace_all(&lower, " ");
    let low = java_trim(&collapsed);
    if low.encode_utf16().count() > 180 {
        return Ok(false);
    }
    let generic = [
        "checking",
        "inspecting",
        "verifying",
        "resolving",
        "preparing",
        "running focused",
        "memeriksa",
        "menganalisis",
        "menyiapkan",
        "memverifikasi",
    ]
    .iter()
    .any(|p| low.contains(p));
    let material = [
        "found",
        "verified",
        "observed",
        "failed",
        "error",
        "result",
        "evidence",
        "ditemukan",
        "terverifikasi",
        "gagal",
        "hasil",
        "bukti",
    ]
    .iter()
    .any(|p| low.contains(p));
    Ok(generic && !material)
}

pub fn is_concise_activity_narration(text: Option<String>) -> Result<bool, String> {
    let shown = java_trim(text.as_deref().unwrap_or(""));
    if shown.is_empty() || shown.encode_utf16().count() > 280 || shown.contains('\n') {
        return Ok(false);
    }
    let low = shown.to_lowercase();
    Ok(!shown.starts_with('#')
        && !shown.starts_with('|')
        && !low.starts_with("final summary")
        && !low.starts_with("hasil akhir")
        && !low.starts_with("bottom line")
        && !low.contains("|---"))
}

pub fn extract_thought_preview_line(thinking: Option<String>) -> Result<String, String> {
    let Some(thinking) = thinking else {
        return Ok(String::new());
    };
    if thinking.is_empty() {
        return Ok(String::new());
    }
    let lines: Vec<&str> = thinking
        .split('\n')
        .map(|l| l.strip_suffix('\r').unwrap_or(l))
        .collect();
    for &line in lines.iter().rev() {
        let collapsed = ws_re().replace_all(java_trim(line), " ");
        let s = collapsed.as_ref();
        if s.encode_utf16().count() >= 18 {
            return Ok(match safe_cut(s, 139) {
                Some(p) if s.encode_utf16().count() > 140 => format!("{p}\u{2026}"),
                _ => s.to_string(),
            });
        }
    }
    let single_cow = ws_re().replace_all(java_trim(&thinking), " ");
    let single = single_cow.as_ref();
    if single.encode_utf16().count() < 18 {
        return Ok(String::new());
    }
    Ok(match safe_cut(single, 139) {
        Some(p) if single.encode_utf16().count() > 140 => format!("{p}\u{2026}"),
        _ => single.to_string(),
    })
}

pub fn mirror_line(role: Option<String>, text: Option<String>) -> Result<String, String> {
    let role_s = role.as_deref().unwrap_or("");
    if role_s == "run_activity" {
        return Ok(String::new());
    }
    let Some(text) = text else {
        return Ok(String::new());
    };
    let t = java_trim(&text);
    if t.is_empty() {
        return Ok(String::new());
    }
    Ok(match role_s {
        "user" => format!("> {t}"),
        "tool" => {
            if t.starts_with('$') {
                t.to_string()
            } else {
                format!("| {t}")
            }
        }
        "note" | "agent_progress" => format!("\u{00b7} {t}"),
        _ => t.to_string(),
    })
}

pub fn reports_evidence_blocker(report: Option<String>) -> Result<bool, String> {
    let Some(report) = report else {
        return Ok(false);
    };
    let low = java_trim(&report).to_lowercase();
    Ok(low.starts_with("blocked\n") || low.starts_with("blocked:") || low.starts_with("[blocked]"))
}

pub fn fold_long(s: Option<String>) -> Result<String, String> {
    let Some(s) = s else {
        return Ok(String::new());
    };
    if s.is_empty() {
        return Ok(String::new());
    }
    let units: Vec<u16> = s.encode_utf16().collect();
    let mut sb = String::with_capacity(s.len() + 128);
    let mut i = 0usize;
    let lf = u16::from(b'\n');
    while i <= units.len() {
        let nl_rel = units[i..].iter().position(|&u| u == lf);
        let end = nl_rel.map(|r| i + r).unwrap_or(units.len());
        let slice = &units[i..end];
        if slice.len() > 300 {
            let head = String::from_utf16_lossy(&slice[..180]);
            let tail = String::from_utf16_lossy(&slice[slice.len() - 140..]);
            sb.push_str(&head);
            sb.push_str(&format!(
                " \u{2026} [long line {} chars omitted] \u{2026} ",
                slice.len()
            ));
            sb.push_str(&tail);
            if nl_rel.is_some() {
                sb.push('\n');
            }
        } else if !slice.is_empty() || nl_rel.is_some() {
            sb.push_str(&String::from_utf16_lossy(slice));
            if nl_rel.is_some() {
                sb.push('\n');
            }
        }
        if nl_rel.is_none() {
            break;
        }
        i = end + 1;
    }
    Ok(sb)
}

pub fn tok(n: i64) -> Result<String, String> {
    if n >= 1000 {
        Ok(format!("{:.1}k", (n as f64) / 1000.0))
    } else {
        Ok(n.to_string())
    }
}

pub fn short_test_text(raw: Option<String>) -> Result<String, String> {
    let flat = raw.unwrap_or_default().replace(['\n', '\r'], " ");
    let text = java_trim(&flat);
    Ok(match safe_cut(text, 80) {
        Some(p) => format!("{p}\u{2026}"),
        None => text.to_string(),
    })
}

pub fn build_recovery_hints(
    out: Option<String>,
    cmd: Option<String>,
    wd: Option<String>,
    missing_tool: Option<String>,
    protocol_failure: bool,
) -> Result<String, String> {
    build_recovery_hints_for_mode(out, cmd, wd, missing_tool, protocol_failure, true)
}

pub fn build_recovery_hints_for_mode(
    out: Option<String>,
    cmd: Option<String>,
    wd: Option<String>,
    missing_tool: Option<String>,
    protocol_failure: bool,
    has_root: bool,
) -> Result<String, String> {
    let Some(out_s) = out else {
        return Ok(String::new());
    };
    let lo = out_s.to_lowercase();
    let cmd_lo = cmd.as_deref().unwrap_or("").to_lowercase();
    let mut h = String::new();
    let base = last_token(cmd)?;
    let wd_s = wd.unwrap_or_default();
    let missing = missing_tool.unwrap_or_default();

    if protocol_failure {
        h.push_str("- shell parser/argument failure: this script combined steps that did not form one valid invocation. Do not vary flags blindly. Run one complete bounded command, verify its input/path or --help output, then combine only necessary verified steps.\n");
    }
    if lo.contains("i/o error") || lo.contains("couldn't open") || lo.contains("cannot open") {
        h.push_str(&format!(
            "- that path could not be read. Verify it first: `ls -l {base}` (size 0 or missing = wrong name / failed copy). List what really exists: `cd {wd_s}; ls -l`\n"
        ));
    }
    if lo.contains("no such file or directory") {
        h.push_str("- that file or directory was not found. Verify the exact path or check the parent directory with `ls` before referencing it.\n");
    }
    if missing.is_empty()
        && (lo.contains("inaccessible or not found")
            || lo.contains("exit 127")
            || lo.contains("not found]"))
    {
        if has_root {
            h.push_str("- a command path is unavailable. Run `agent_tool_resolve <tool>` once; if missing, install via `agent_tool_pkg_install` or `search_reference` + `agent_tool_setup`, or pivot to available on-device Android inspection tools / `inspect_dispatch`.\n");
        } else {
            h.push_str("- a command path is unavailable in non-root sandbox. Run `agent_tool_resolve <tool>` once or pivot to `/system/bin`, `toybox`, `sh` scripts, `inspect_dispatch`, or `take_screenshot`.\n");
        }
    }
    if !missing.is_empty() {
        if has_root {
            h.push_str(&format!(
                "- `{missing}` is not available on this device yet. Run inside `run_shell`: `agent_tool_resolve {missing}` ONCE (shell helper, NOT a JSON tool name; do NOT manually crawl `/data/data/com.termux`, `.recycle`, or `Packages.xz`; never run Termux `apt`/`pkg` as root or export global `LD_LIBRARY_PATH`). Use `agent_tool_pkg_search {missing}` + `agent_tool_pkg_install pkg <package> {missing}` when `pkg_mgr=termux`, or install persistently into `$TOOLS` via `agent_tool_acquire_known {missing}`, `agent_tool_pkg_install <pip|npm> <pkg> {missing}`, or `search_reference` + `agent_tool_setup {missing} <version> <abi> <https-url> auto [entry]`; verify `{missing}` once and continue.\n"
            ));
        } else {
            h.push_str(&format!(
                "- `{missing}` is not available in non-root sandbox. Run inside `run_shell`: `agent_tool_resolve {missing}` ONCE (shell helper, NOT a JSON tool name; never try `su` or Termux root UID-switch without root). Note: Android 10+ W^X blocks running downloaded native ELF binaries without root; prefer `/system/bin` / `toybox`, `sh` scripts, built-in tools (`read_file`, `write_file`, `edit_file`, `inspect_dispatch`, `take_screenshot`), or `agent_app_install` for Android APKs.\n"
            ));
        }
    }
    if lo.contains("cannot link executable") {
        h.push_str("- dynamic library lookup failed (`CANNOT LINK EXECUTABLE`): NEVER `export LD_LIBRARY_PATH` globally (that breaks `/system/bin` tools like `curl`). Run runtime binaries via `rt_exec <path>` or install via `agent_tool_pkg_install`, which creates self-contained `$TOOLS/bin/<tool>` wrappers.\n");
    }
    if lo.contains("disabled permanently for safety purposes")
        || (lo.contains("as root")
            && (lo.contains("termux") || lo.contains("apt") || lo.contains("pkg")))
    {
        h.push_str("- Termux `apt`/`pkg` blocks execution as root (UID 0). Run inside `run_shell`: `agent_tool_pkg_install pkg <package> [binary]` instead (shell helper, NOT a JSON tool); it automatically switches to Termux's UID, sets `LD_LIBRARY_PATH` per-command, and wraps installed binaries into `$TOOLS/bin/`.\n");
    }
    if lo.contains("no such device")
        || lo.contains("device not present")
        || lo.contains("camera unavailable")
        || lo.contains("no camera")
        || lo.contains("hardware not supported")
        || lo.contains("operation not supported")
    {
        h.push_str("- possible hardware, driver, service, or platform capability gap. Do not call it blocked yet. Query the exact relevant feature/interface and service state, test realistic compatible paths, then report a minimum external requirement only with that evidence.\n");
    }
    if lo.contains("permission denied") || lo.contains("permission denial") {
        if has_root {
            h.push_str("- permission/context problem: retry the same read through init's namespace `nsenter -t 1 -m -- <cmd>` or with `su -M -c <cmd>` (global mount namespace)\n");
        } else if cmd_lo.contains("screencap") {
            h.push_str("- `screencap` requires shell/root permission. Use the built-in `take_screenshot` tool instead (uses Android Accessibility without root).\n");
        } else if lo.contains("can't execute")
            || lo.contains("noexec")
            || cmd_lo.contains("/tools")
            || cmd_lo.contains("$tools")
        {
            h.push_str("- non-root sandbox (Android 10+ W^X): executing downloaded native binaries from app-private storage is blocked without root. Use `/system/bin` / `toybox`, `sh` scripts, or built-in tools (`read_file`/`write_file`/`edit_file`/`inspect_dispatch`/`take_screenshot`).\n");
        } else {
            h.push_str("- non-root app sandbox (`uid != 0`): do not retry protected root paths. Keep file work inside `$WD` (`read_file`/`write_file`/`edit_file`), use `inspect_dispatch` for installed apps/APKs, `take_screenshot` for screen captures, or ensure All Files Access is granted for `/storage/emulated/0`.\n");
        }
    }
    if lo.contains(": empty") || lo.contains("0 bytes") {
        h.push_str(&format!(
            "- the file is empty: the copy failed. Re-pull it and confirm the size, e.g. `p=$(pm path <pkg> | head -1 | sed s/package://); cp \"$p\" {wd_s}/<pkg>-base.apk; ls -l {wd_s}; md5sum \"$p\" {wd_s}/<pkg>-base.apk`\n"
        ));
    }
    if lo.contains("timeout after") {
        h.push_str("- that command was too slow and got killed at the timeout. Make it cheaper: `dd bs=1M` (NEVER bs=1 for big data - it copies byte-by-byte), or use the proper unpacker (`dpkg-deb -x`, `ar p`, `tar -xJf`), or work on just the slice you need (`xxd -s <offset> -l <len>`, `dd bs=64k skip=N count=1`).\n");
    }
    if h.is_empty() {
        Ok(out_s)
    } else {
        Ok(format!(
            "{out_s}\n[recovery hints - act on these instead of repeating the command]\n{h}"
        ))
    }
}

fn re_label_open() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:am[ \t\n\x0B\x0C\r]+start|monkey|cmd[ \t\n\x0B\x0C\r]+activity)(?-u:\b)")
            .expect("const")
    })
}

fn re_label_swipe() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)(?-u:\b)swipe(?-u:\b)").expect("const"))
}

fn re_label_text() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)input[ \t\n\x0B\x0C\r]+text(?-u:\b)").expect("const")
    })
}

fn re_label_tap() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)input[ \t\n\x0B\x0C\r]+(?:tap|keyevent|press|roll)(?-u:\b)")
            .expect("const")
    })
}

fn re_drives() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)monkey(?-u:\b)|(?-u:\b)am[ \t\n\x0B\x0C\r]+start(?-u:\b)|(?-u:\b)input[ \t\n\x0B\x0C\r]+(?:tap|text|keyevent|swipe|roll|press)(?-u:\b)|(?-u:\b)(?:sendevent|uinput)(?-u:\b)|(?-u:\b)service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+activity(?-u:\b)|(?-u:\b)dumpsys[ \t\n\x0B\x0C\r]+(?:window|activity|input|accessibility|surfaceflinger)(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+(?:window|accessibility|input)(?-u:\b)|(?-u:\b)screencap(?-u:\b)|(?-u:\b)uiautomator[ \t\n\x0B\x0C\r]+dump(?-u:\b))")
            .expect("const")
    })
}

fn re_controls() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)monkey(?-u:\b)|(?-u:\b)am[ \t\n\x0B\x0C\r]+start(?-u:\b)|(?-u:\b)input[ \t\n\x0B\x0C\r]+(?:tap|text|keyevent|swipe|roll|press)(?-u:\b)|(?-u:\b)(?:sendevent|uinput)(?-u:\b)|(?-u:\b)service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+(?:activity|input)(?-u:\b))")
            .expect("const")
    })
}

fn re_follow_deny() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:timeout|sleep|find|jadx|apktool|baksmali|smali|java|python|node|gradle|make|ninja|unzip|zip|tar|dd|cp|mv|rm|install|uninstall|am[ \t\n\x0B\x0C\r]+start|monkey)(?-u:\b)")
            .expect("const")
    })
}

fn re_follow_rec() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:grep|rg)(?-u:\b).*(?:[ \t\n\x0B\x0C\r]-r(?-u:\b)|--recursive)")
            .expect("const")
    })
}

fn re_follow_ok() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:cat|grep|rg|head|tail|sed|awk|wc|stat|test|file|ls|cut|tr|sort|uniq|logcat|ps|pidof|getprop|tesseract|wm[ \t\n\x0B\x0C\r]+(?:size|density)|settings[ \t\n\x0B\x0C\r]+get|gesture_app|type_text|take_screenshot)(?-u:\b)")
            .expect("const")
    })
}

fn re_launches() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)monkey(?-u:\b)|(?-u:\b)am[ \t\n\x0B\x0C\r]+start(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+activity(?-u:\b))")
            .expect("const")
    })
}

fn re_observes() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)(?:screencap|uiautomator)(?-u:\b)|(?-u:\b)dumpsys[ \t\n\x0B\x0C\r]+(?:window|activity|input|accessibility|surfaceflinger)(?-u:\b))")
            .expect("const")
    })
}

fn re_pkg_explicit() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        FancyRegex::new(
            r"(?<![A-Za-z0-9_.])@([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+)(?![A-Za-z0-9_.])",
        )
        .expect("const")
    })
}

fn re_pkg_implicit() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?:^|[^A-Za-z0-9_.])((?i-u:(?:com|org|net|io|app)\.[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+))",
        )
        .expect("const")
    })
}

fn re_ui_anchor() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?:(?-u:\b)id=[^ \t\n\x0B\x0C\r/]+/|(?-u:\b)resource-id=["']?[^ \t\n\x0B\x0C\r"']*:id/)([A-Za-z0-9_]+)"#,
        )
        .expect("const")
    })
}

pub fn border_label_for_command(cmd: Option<String>) -> Result<String, String> {
    let Some(cmd) = cmd else {
        return Ok("Operating\u{2026}".to_string());
    };
    if re_label_open().is_match(&cmd) {
        return Ok("Opening app\u{2026}".to_string());
    }
    if re_label_swipe().is_match(&cmd) {
        return Ok("Scrolling\u{2026}".to_string());
    }
    if re_label_text().is_match(&cmd) {
        return Ok("Typing\u{2026}".to_string());
    }
    if re_label_tap().is_match(&cmd) {
        return Ok("Tapping\u{2026}".to_string());
    }
    Ok("Operating\u{2026}".to_string())
}

pub fn border_drives_target_app(c: Option<String>) -> Result<bool, String> {
    Ok(c.as_deref().is_some_and(|s| re_drives().is_match(s)))
}

pub fn border_controls_target_app(c: Option<String>) -> Result<bool, String> {
    Ok(c.as_deref().is_some_and(|s| re_controls().is_match(s)))
}

pub fn border_supports_immediate_target_followup(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    if c.is_empty()
        || aissistant_execution::tool_policy::expensive_artifact_materialization(Some(c.clone()))?
    {
        return Ok(false);
    }
    if re_follow_deny().is_match(&c)
        || re_follow_rec().is_match(&c)
        || re_fresh_redir().is_match(&c).unwrap_or(false)
    {
        return Ok(false);
    }
    Ok(re_follow_ok().is_match(&c))
}

pub fn border_launches_target_app(c: Option<String>) -> Result<bool, String> {
    Ok(c.as_deref().is_some_and(|s| re_launches().is_match(s)))
}

pub fn border_observes_target_screen(c: Option<String>) -> Result<bool, String> {
    Ok(c.as_deref().is_some_and(|s| re_observes().is_match(s)))
}

pub fn extract_mentioned_target_package(text: Option<String>) -> Result<String, String> {
    let Some(s) = text else {
        return Ok(String::new());
    };
    if let Ok(Some(caps)) = re_pkg_explicit().captures(&s)
        && let Some(m) = caps.get(1)
    {
        return Ok(m.as_str().to_string());
    }
    if let Some(caps) = re_pkg_implicit().captures(&s)
        && let Some(m) = caps.get(1)
    {
        return Ok(m.as_str().to_string());
    }
    Ok(String::new())
}

pub fn extract_target_ui_anchors(
    observation: Option<String>,
    max_count: i64,
) -> Result<Vec<String>, String> {
    let Some(obs) = observation else {
        return Ok(Vec::new());
    };
    if max_count <= 0 {
        return Ok(Vec::new());
    }
    let cap = max_count as usize;
    let mut seen = HashSet::new();
    let mut ordered = Vec::new();
    for caps in re_ui_anchor().captures_iter(&obs) {
        if ordered.len() >= cap {
            break;
        }
        if let Some(m) = caps.get(1) {
            let low = m.as_str().to_lowercase();
            if seen.insert(low.clone()) {
                ordered.push(low);
            }
        }
    }
    Ok(ordered)
}

fn cat_regexes() -> &'static [(&'static str, Regex)] {
    static RE: OnceLock<Vec<(&'static str, Regex)>> = OnceLock::new();
    RE.get_or_init(|| {
        vec![
            (
                "install",
                Regex::new(r"(pkg|apt|apt-get|dpkg|pip|pip3|npm|yarn|pnpm|gem|go|apk|pm|magisk|cargo)[ \t\n\x0B\x0C\r]+(-{1,2}[A-Za-z0-9_=-]+[ \t\n\x0B\x0C\r]+)*(install|add|i|-i)(?-u:\b)")
                    .expect("const"),
            ),
            (
                "destructive",
                Regex::new(r"(rm[ \t\n\x0B\x0C\r]+-[a-zA-Z]*[rf]|(?-u:\b)shred[ \t\n\x0B\x0C\r]|dd[ \t\n\x0B\x0C\r]+[^|;]*of=/dev/|(?-u:\b)mkfs|MASTER_CLEAR|--wipe|truncate[ \t\n\x0B\x0C\r]+-s[ \t\n\x0B\x0C\r]+0|pm[ \t\n\x0B\x0C\r]+(-[A-Za-z0-9_-]+[ \t\n\x0B\x0C\r]+)*(uninstall|disable-user|disable|clear|suspend)|cmd[ \t\n\x0B\x0C\r]+package[ \t\n\x0B\x0C\r]+(uninstall|suspend))")
                    .expect("const"),
            ),
            (
                "system",
                Regex::new(r"mount[ \t\n\x0B\x0C\r]+[^|;]*(remount|,rw)|setenforce[ \t\n\x0B\x0C\r]+0|settings[ \t\n\x0B\x0C\r]+put|\|[ \t\n\x0B\x0C\r]*(sh|bash)(?-u:\b)")
                    .expect("const"),
            ),
            (
                "egress",
                Regex::new(r"(curl[^|;]*(--data|-d[ \t\n\x0B\x0C\r]|-F[ \t\n\x0B\x0C\r]|-T[ \t\n\x0B\x0C\r]|--upload-file|-X[ \t\n\x0B\x0C\r]*(POST|PUT|PATCH))|wget[^|;]*--post-data|(?-u:\b)scp(?-u:\b)|(?-u:\b)rsync(?-u:\b)|(?-u:\b)nc[ \t\n\x0B\x0C\r]+-)")
                    .expect("const"),
            ),
            (
                "messaging",
                Regex::new(r"((?-u:\b)sendto(?-u:\b)|(?-u:\b)smsto(?-u:\b)|service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+isms|android\.intent\.action\.SEND(?-u:\b))")
                    .expect("const"),
            ),
            (
                "call",
                Regex::new(r"((?-u:\b)tel:(?-u:\b)|service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+phone|am[ \t\n\x0B\x0C\r]+start[^;]*ACTION_CALL|am[ \t\n\x0B\x0C\r]+start[^;]*tel:)")
                    .expect("const"),
            ),
        ]
    })
}

fn re_raw_fg_deny() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)(?-u:\b)(?:am[ \t\n\x0B\x0C\r]+start|cmd[ \t\n\x0B\x0C\r]+activity|monkey)(?-u:\b)",
        )
        .expect("const")
    })
}

fn re_raw_fg_allow() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?:(?-u:\b)input[ \t\n\x0B\x0C\r]+(?:tap|text|keyevent|swipe|roll|press)(?-u:\b)|(?-u:\b)cmd[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)service[ \t\n\x0B\x0C\r]+call[ \t\n\x0B\x0C\r]+input(?-u:\b)|(?-u:\b)(?:sendevent|uinput)(?-u:\b))")
            .expect("const")
    })
}

fn is_critical_userspace_target(val: &str) -> bool {
    matches!(
        val,
        "zygote"
            | "zygote64"
            | "zygote_secondary"
            | "surfaceflinger"
            | "servicemanager"
            | "system_server"
    )
}

fn is_shell_ident(name: &str) -> bool {
    let mut bytes = name.bytes();
    matches!(bytes.next(), Some(b'A'..=b'Z' | b'a'..=b'z' | b'_'))
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn split_power_segments(raw: &str) -> Vec<&str> {
    let bytes = raw.as_bytes();
    let mut out = Vec::new();
    let mut start = 0usize;
    let mut i = 0usize;
    let mut in_single = false;
    let mut in_double = false;
    let mut escaped = false;
    while i < bytes.len() {
        let b = bytes[i];
        if escaped {
            escaped = false;
            i += 1;
            continue;
        }
        if b == b'\\' && !in_single {
            escaped = true;
            i += 1;
            continue;
        }
        if b == b'\'' && !in_double {
            in_single = !in_single;
            i += 1;
            continue;
        }
        if b == b'"' && !in_single {
            in_double = !in_double;
            i += 1;
            continue;
        }
        if !in_single && !in_double {
            let delim_len = if b == b';' || b == b'\n' || b == b'|' {
                if b == b'|' && i + 1 < bytes.len() && bytes[i + 1] == b'|' {
                    2
                } else {
                    1
                }
            } else if b == b'&' && i + 1 < bytes.len() && bytes[i + 1] == b'&' {
                2
            } else {
                0
            };
            if delim_len > 0 {
                let seg = raw[start..i].trim();
                if !seg.is_empty() {
                    out.push(seg);
                }
                i += delim_len;
                start = i;
                continue;
            }
        }
        i += 1;
    }
    let tail = raw[start..].trim();
    if !tail.is_empty() {
        out.push(tail);
    }
    out
}

fn tokenize_power_segment(seg: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut has_tok = false;
    let mut quote: Option<char> = None;
    let mut chars = seg.chars();
    while let Some(ch) = chars.next() {
        match quote {
            Some('\'') => {
                if ch == '\'' {
                    quote = None;
                } else {
                    cur.push(ch);
                    has_tok = true;
                }
            }
            Some('"') => {
                if ch == '"' {
                    quote = None;
                } else if ch == '\\' {
                    if let Some(nx) = chars.next() {
                        cur.push(nx);
                    } else {
                        cur.push('\\');
                    }
                    has_tok = true;
                } else {
                    cur.push(ch);
                    has_tok = true;
                }
            }
            Some(_) => {}
            None => match ch {
                '\'' | '"' => {
                    quote = Some(ch);
                    has_tok = true;
                }
                '\\' => {
                    if let Some(nx) = chars.next() {
                        cur.push(nx);
                        has_tok = true;
                    }
                }
                ' ' | '\t' | '\r' | '\x0B' | '\x0C' => {
                    if has_tok {
                        out.push(std::mem::take(&mut cur));
                        has_tok = false;
                    }
                }
                _ => {
                    cur.push(ch);
                    has_tok = true;
                }
            },
        }
    }
    if has_tok {
        out.push(cur);
    }
    out
}

fn is_power_or_soft_reboot_command_depth(raw: &str, depth: usize) -> bool {
    if depth > 4 {
        return false;
    }
    let low = raw.to_ascii_lowercase();
    if low.contains("/proc/sysrq-trigger")
        && (low.contains('>') || low.contains("tee") || low.contains("dd "))
    {
        return true;
    }
    for seg in split_power_segments(raw) {
        let tokens = tokenize_power_segment(seg);
        let mut idx = 0usize;
        while idx < tokens.len() {
            let tok = &tokens[idx];
            if let Some(eq) = tok.find('=')
                && is_shell_ident(&tok[..eq])
            {
                idx += 1;
                continue;
            }
            let base = tok.rsplit('/').next().unwrap_or(tok).to_ascii_lowercase();
            match base.as_str() {
                "command" | "env" | "busybox" | "toybox" | "sudo" | "nohup" | "setsid" => {
                    idx += 1;
                }
                "timeout" => {
                    idx += 1;
                    while idx < tokens.len() && tokens[idx].starts_with('-') {
                        idx += 1;
                    }
                    if idx < tokens.len() {
                        idx += 1;
                    }
                }
                _ => break,
            }
        }
        let Some((head_raw, args)) = tokens.get(idx..).and_then(|s| s.split_first()) else {
            continue;
        };
        let head = head_raw
            .rsplit('/')
            .next()
            .unwrap_or(head_raw)
            .to_ascii_lowercase();
        if matches!(head.as_str(), "su" | "sh" | "bash" | "ash" | "mksh") {
            let mut ai = 0usize;
            while ai < args.len() {
                let a = args[ai].as_str();
                if matches!(a, "-c" | "--command") {
                    if let Some(inner) = args.get(ai + 1)
                        && is_power_or_soft_reboot_command_depth(inner, depth + 1)
                    {
                        return true;
                    }
                    break;
                }
                ai += 1;
            }
            continue;
        }
        match head.as_str() {
            "reboot" | "shutdown" | "poweroff" | "halt" | "killall5" => return true,
            "stop" => {
                let non_flags: Vec<String> = args
                    .iter()
                    .filter(|a| !a.starts_with('-'))
                    .map(|a| a.to_ascii_lowercase())
                    .collect();
                if non_flags.is_empty()
                    || non_flags
                        .iter()
                        .any(|a| is_critical_userspace_target(a.as_str()))
                {
                    return true;
                }
            }
            "svc" => {
                let non_flags: Vec<String> = args
                    .iter()
                    .filter(|a| !a.starts_with('-'))
                    .map(|a| a.to_ascii_lowercase())
                    .collect();
                if non_flags
                    .windows(2)
                    .any(|w| w[0] == "power" && matches!(w[1].as_str(), "reboot" | "shutdown"))
                {
                    return true;
                }
            }
            "setprop" | "resetprop" => {
                let non_flags: Vec<String> = args
                    .iter()
                    .filter(|a| !a.starts_with('-'))
                    .map(|a| a.to_ascii_lowercase())
                    .collect();
                if let Some(prop) = non_flags.first() {
                    if prop == "sys.powerctl" {
                        return true;
                    }
                    if matches!(prop.as_str(), "ctl.restart" | "ctl.stop")
                        && non_flags
                            .get(1)
                            .is_some_and(|v| is_critical_userspace_target(v.as_str()))
                    {
                        return true;
                    }
                }
            }
            "am" | "cmd" => {
                let joined = args.join(" ").to_ascii_lowercase();
                if joined.contains("action_request_shutdown")
                    || joined.contains("action_shutdown")
                    || joined.contains("action_reboot")
                    || joined.contains("request_shutdown")
                {
                    return true;
                }
            }
            "kill" | "killall" | "pkill" => {
                for a in args {
                    let al = a.to_ascii_lowercase();
                    if al.contains("zygote")
                        || al.contains("system_server")
                        || al.contains("surfaceflinger")
                        || al.contains("servicemanager")
                    {
                        return true;
                    }
                    if head == "kill" && al == "-1" {
                        return true;
                    }
                }
            }
            _ => {}
        }
    }
    false
}

pub fn permission_category(cmd: Option<String>) -> Result<String, String> {
    let Some(raw) = cmd else {
        return Ok(String::new());
    };
    if raw.is_empty() {
        return Ok(String::new());
    }
    if is_power_or_soft_reboot_command_depth(&raw, 0) {
        return Ok("power".to_string());
    }
    for (key, re) in cat_regexes() {
        if re.is_match(&raw) {
            return Ok((*key).to_string());
        }
    }
    Ok(String::new())
}

pub fn is_raw_input_targeting_foreground(cmd: Option<String>) -> Result<bool, String> {
    let c = cmd.unwrap_or_default().to_lowercase();
    if re_raw_fg_deny().is_match(&c) {
        return Ok(false);
    }
    Ok(re_raw_fg_allow().is_match(&c))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "stripHostAdbShellPrefix" => to_json(strip_host_adb_shell_prefix(arg(args, 0)?)),
        "isMeaninglessProbeCommand" => to_json(is_meaningless_probe_command(arg(args, 0)?)),
        "isTargetSourceRead" => to_json(is_target_source_read(arg(args, 0)?)),
        "hasLineNumberedSourceResult" => to_json(has_line_numbered_source_result(arg(args, 0)?)),
        "isWholeSourceDump" => to_json(is_whole_source_dump(arg(args, 0)?)),
        "isStaticArtifactInspection" => to_json(is_static_artifact_inspection(arg(args, 0)?)),
        "isPreBaselineRuntimeDetour" => to_json(is_pre_baseline_runtime_detour(arg(args, 0)?)),
        "isTargetArtifactRoute" => to_json(is_target_artifact_route(arg(args, 0)?, arg(args, 1)?)),
        "isTargetEvidenceStep" => to_json(is_target_evidence_step(arg(args, 0)?)),
        "isTargetExperiment" => to_json(is_target_experiment(arg(args, 0)?)),
        "isTargetLifecycleReset" => to_json(is_target_lifecycle_reset(arg(args, 0)?)),
        "isFreshObservation" => to_json(is_fresh_observation(arg(args, 0)?)),
        "isRawSwipe" => to_json(is_raw_swipe(arg(args, 0)?)),
        "needsRawInputPassThrough" => to_json(needs_raw_input_pass_through(arg(args, 0)?)),
        "needsRawVisualIsolation" => to_json(needs_raw_visual_isolation(arg(args, 0)?)),
        "isManualToolsDirListing" => to_json(is_manual_tools_dir_listing(arg(args, 0)?)),
        "isRootModuleInspectionOnly" => to_json(is_root_module_inspection_only(arg(args, 0)?)),
        "lastToken" => to_json(last_token(arg(args, 0)?)),
        "looksLikeFailure" => to_json(looks_like_failure(arg(args, 0)?)),
        "autoThinking" => to_json(auto_thinking(arg(args, 0)?)),
        "normalizedActivityOutcome" => to_json(normalized_activity_outcome(arg(args, 0)?)),
        "truncateCleanlyAtNewline" => {
            to_json(truncate_cleanly_at_newline(arg(args, 0)?, arg(args, 1)?))
        }
        "compactRuntimeError" => to_json(compact_runtime_error(arg(args, 0)?)),
        "modelErrorEvidence" => to_json(model_error_evidence(arg(args, 0)?)),
        "isTemplateOnlyProgress" => to_json(is_template_only_progress(arg(args, 0)?)),
        "isConciseActivityNarration" => to_json(is_concise_activity_narration(arg(args, 0)?)),
        "extractThoughtPreviewLine" => to_json(extract_thought_preview_line(arg(args, 0)?)),
        "mirrorLine" => to_json(mirror_line(arg(args, 0)?, arg(args, 1)?)),
        "reportsEvidenceBlocker" => to_json(reports_evidence_blocker(arg(args, 0)?)),
        "foldLong" => to_json(fold_long(arg(args, 0)?)),
        "tok" => to_json(tok(arg(args, 0)?)),
        "shortTestText" => to_json(short_test_text(arg(args, 0)?)),
        "buildRecoveryHints" => {
            let has_root = args.get(5).and_then(Value::as_bool).unwrap_or(true);
            to_json(build_recovery_hints_for_mode(
                arg(args, 0)?,
                arg(args, 1)?,
                arg(args, 2)?,
                arg(args, 3)?,
                arg(args, 4)?,
                has_root,
            ))
        }
        "borderLabelForCommand" => to_json(border_label_for_command(arg(args, 0)?)),
        "borderDrivesTargetApp" => to_json(border_drives_target_app(arg(args, 0)?)),
        "borderControlsTargetApp" => to_json(border_controls_target_app(arg(args, 0)?)),
        "borderSupportsImmediateTargetFollowup" => {
            to_json(border_supports_immediate_target_followup(arg(args, 0)?))
        }
        "borderLaunchesTargetApp" => to_json(border_launches_target_app(arg(args, 0)?)),
        "borderObservesTargetScreen" => to_json(border_observes_target_screen(arg(args, 0)?)),
        "extractMentionedTargetPackage" => to_json(extract_mentioned_target_package(arg(args, 0)?)),
        "extractTargetUiAnchors" => {
            to_json(extract_target_ui_anchors(arg(args, 0)?, arg(args, 1)?))
        }
        "permissionCategory" => to_json(permission_category(arg(args, 0)?)),
        "isRawInputTargetingForeground" => {
            to_json(is_raw_input_targeting_foreground(arg(args, 0)?))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gates_and_fresh_observation() {
        assert!(is_fresh_observation(Some("ps -A >/dev/null".into())).unwrap());
        assert!(!is_fresh_observation(Some("cat a >/tmp/b".into())).unwrap());
        assert_eq!(
            strip_host_adb_shell_prefix(Some("adb -s 127.0.0.1:7555 shell id".into())).unwrap(),
            "id"
        );
        assert_eq!(auto_thinking(Some("debug crash".into())).unwrap(), 2);
        assert_eq!(auto_thinking(Some("tap settings".into())).unwrap(), 0);
    }

    #[test]
    fn formatting_and_recovery_hints() {
        let tr = truncate_cleanly_at_newline(Some("```sh\nline1\nline2\nline3\n```".into()), 14)
            .unwrap();
        assert!(tr.ends_with("\n```"));
        assert_eq!(
            model_error_evidence(Some(r#"{"code":"rate_limit"}"#.into())).unwrap(),
            "rate_limit"
        );
        let hinted = build_recovery_hints(
            Some("Permission denied".into()),
            Some("cat /data/local/tmp/x".into()),
            Some("/data/local/tmp".into()),
            Some(String::new()),
            false,
        )
        .unwrap();
        assert!(hinted.contains("[recovery hints"));
        assert!(hinted.contains("nsenter -t 1"));
        assert_eq!(
            border_label_for_command(Some("input swipe 1 2 3 4".into())).unwrap(),
            "Scrolling\u{2026}"
        );
        assert!(
            border_supports_immediate_target_followup(Some("cat a >/dev/null".into())).unwrap()
        );
        assert!(
            border_supports_immediate_target_followup(Some(
                "tesseract wa_1.png stdout 2>/dev/null".into()
            ))
            .unwrap()
        );
        assert!(border_supports_immediate_target_followup(Some("wm size".into())).unwrap());
        assert!(
            border_supports_immediate_target_followup(Some(
                "settings get secure default_input_method".into()
            ))
            .unwrap()
        );
        assert!(border_supports_immediate_target_followup(Some("file screen.png".into())).unwrap());
        assert!(!border_supports_immediate_target_followup(Some("cat a >/tmp/b".into())).unwrap());
        assert!(
            !border_supports_immediate_target_followup(Some(
                "tesseract wa_1.png stdout > /tmp/out.txt".into()
            ))
            .unwrap()
        );
        assert_eq!(
            extract_mentioned_target_package(Some("check @com.pkg.name".into())).unwrap(),
            "com.pkg.name"
        );
        assert_eq!(
            extract_target_ui_anchors(Some("id=com.app/Btn_1".into()), 8).unwrap(),
            vec!["btn_1".to_string()]
        );
        assert_eq!(
            permission_category(Some("pm install -r /data/local/tmp/a.apk".into())).unwrap(),
            "install"
        );
        assert_eq!(
            permission_category(Some("rm -rf /data/local/tmp/foo".into())).unwrap(),
            "destructive"
        );
        assert_eq!(
            permission_category(Some("setenforce 0".into())).unwrap(),
            "system"
        );
        assert_eq!(
            permission_category(Some("scp a b:c".into())).unwrap(),
            "egress"
        );
        assert_eq!(
            permission_category(Some("am start -a android.intent.action.SEND".into())).unwrap(),
            "messaging"
        );
        assert_eq!(
            permission_category(Some(
                "am start -a android.intent.action.CALL -d tel:123".into()
            ))
            .unwrap(),
            "call"
        );
        assert_eq!(permission_category(Some("ls -la".into())).unwrap(), "");
        assert!(is_raw_input_targeting_foreground(Some("input tap 1 2".into())).unwrap());
        assert!(
            !is_raw_input_targeting_foreground(Some("am start com.a/.B && input tap 1 2".into()))
                .unwrap()
        );

        let missing_hint = build_recovery_hints(
            Some("sh: rustc: inaccessible or not found".into()),
            Some("rustc main.rs".into()),
            Some("/tmp".into()),
            Some("rustc".into()),
            false,
        )
        .unwrap();
        assert!(missing_hint.contains("agent_tool_resolve rustc"));
        assert!(missing_hint.contains("agent_tool_pkg_search rustc"));
        assert!(missing_hint.contains("agent_tool_pkg_install pkg"));

        let link_hint = build_recovery_hints(
            Some("CANNOT LINK EXECUTABLE \"curl\": library \"libz.so\" not found".into()),
            Some("curl https://example.org".into()),
            Some("/tmp".into()),
            Some(String::new()),
            false,
        )
        .unwrap();
        assert!(link_hint.contains("NEVER `export LD_LIBRARY_PATH` globally"));

        let root_pkg_hint = build_recovery_hints(
            Some("Ability to run this command as root has been disabled permanently for safety purposes.".into()),
            Some("apt-get install ffmpeg".into()),
            Some("/tmp".into()),
            Some(String::new()),
            false,
        )
        .unwrap();
        assert!(root_pkg_hint.contains("Termux `apt`/`pkg` blocks execution as root"));

        let non_root_perm = build_recovery_hints_for_mode(
            Some("Permission denied".into()),
            Some("cat /data/local/tmp/x".into()),
            Some("/data/user/0/com.aissistant.app/files/agent-work/s1".into()),
            Some(String::new()),
            false,
            false,
        )
        .unwrap();
        assert!(!non_root_perm.contains("nsenter"));
        assert!(!non_root_perm.contains("su -M"));
        assert!(non_root_perm.contains("non-root app sandbox"));

        let non_root_screencap = build_recovery_hints_for_mode(
            Some("screencap: Permission denied".into()),
            Some("screencap -p shot.png".into()),
            Some("/data/user/0/com.aissistant.app/files/agent-work/s1".into()),
            Some(String::new()),
            false,
            false,
        )
        .unwrap();
        assert!(non_root_screencap.contains("take_screenshot"));

        let non_root_denial = build_recovery_hints_for_mode(
            Some("Permission Denial: reading provider requires android.permission.DUMP".into()),
            Some("dumpsys package com.example".into()),
            Some("/data/user/0/com.aissistant.app/files/agent-work/s1".into()),
            Some(String::new()),
            false,
            false,
        )
        .unwrap();
        assert!(!non_root_denial.contains("nsenter"));
        assert!(non_root_denial.contains("non-root app sandbox"));

        assert!(
            is_manual_tools_dir_listing(Some("ls -la /data/adb/ai-ssistant/tools/bin".into()))
                .unwrap()
        );
        assert!(
            !is_manual_tools_dir_listing(Some(
                "/data/adb/ai-ssistant/tools/bin/baksmali disassemble /data/user/0/com.aissistant.app/files/agent-work/1/classes.dex -o /data/user/0/com.aissistant.app/files/agent-work/1/smali && ls -l /data/user/0/com.aissistant.app/files/agent-work/1/smali"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            !is_manual_tools_dir_listing(Some("cat > run.sh <<'eof'\nls $tools\neof".into()))
                .unwrap()
        );
    }

    #[test]
    fn power_and_soft_reboot_commands_always_map_to_power_category() {
        for cmd in [
            "reboot",
            "reboot recovery",
            "/system/bin/reboot",
            "shutdown -h now",
            "poweroff",
            "halt",
            "svc power reboot",
            "svc power shutdown",
            "setprop sys.powerctl reboot",
            "setprop sys.powerctl shutdown",
            "setprop ctl.restart zygote",
            "setprop ctl.stop zygote64",
            "stop && start",
            "stop zygote",
            "killall system_server",
            "pkill -f zygote",
            "kill -9 $(pidof system_server)",
            "kill -9 -1",
            "killall5",
            "am start -a android.intent.action.ACTION_REQUEST_SHUTDOWN",
            "su -c \"reboot\"",
            "sh -c 'setprop sys.powerctl shutdown'",
            "echo c > /proc/sysrq-trigger",
            "rm -rf /tmp/a && reboot",
        ] {
            assert_eq!(
                permission_category(Some(cmd.into())).unwrap(),
                "power",
                "expected power category for: {cmd}"
            );
        }
        for safe in [
            "logcat -d | grep -i reboot",
            "getprop sys.boot.reason",
            "am force-stop com.example.app",
            "svc wifi disable",
            "svc power stayon true",
            "ps -ef | grep system_server",
            "setprop debug.layout true",
        ] {
            assert_ne!(
                permission_category(Some(safe.into())).unwrap(),
                "power",
                "unexpected power category for: {safe}"
            );
        }
    }
}

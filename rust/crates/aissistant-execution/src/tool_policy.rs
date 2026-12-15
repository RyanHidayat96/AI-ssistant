//! Shell invocation policy and privileged command checks.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn missing_executable_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?im)(?:\A|(?-u:\s))(?:(?:/bin/)?(?i-u:sh|bash):(?-u:\s)*)?([A-Za-z][A-Za-z0-9._+-]{0,80}):(?-u:\s)*(?i-u:not found|inaccessible or not found|command not found)",
        )
        .unwrap()
    })
}

fn missing_path_exec_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?im)(?:\A|(?-u:\s))(?:(?:/bin/)?(?i-u:sh|bash):(?-u:\s)*)(/[^ \t\n\x0B\f\r:]+):(?-u:\s)*(?i-u:not found|no such file or directory|inaccessible or not found)",
        )
        .unwrap()
    })
}

fn discovery_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:ls|find|which|whereis|type|command\s+-v)\b").unwrap())
}

fn installer_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:pkg|apt|apt-get|pip|pip3|npm|gem|go)\s+install\b").unwrap()
    })
}

fn downloader_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:curl|wget|aria2c)\b").unwrap())
}

fn acq_tool_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s-u)\b(?:jdk|java|python3?|node|apktool|jadx|smali|baksmali|frida|apksigner|zipalign|android-sdk|gradle|nmap|tcpdump)\b",
        )
        .unwrap()
    })
}

fn raw_which_probe_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:command\s+-v|which|type)\b").unwrap())
}

fn detour_tools_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:aapt|aapt2|zipinfo|readelf|strings|sha(?:1|256)?sum|md5sum|file)\b")
            .unwrap()
    })
}
fn unzip_list_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\bunzip\s+-l\b").unwrap())
}
fn unzip_apk_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)(?-u:\b)unzip(?-u:\b).*\.apk(?-u:\b)").unwrap())
}
fn cp_apk_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)(?-u:\b)cp(?-u:\b).*\.apk(?-u:\b)").unwrap())
}
fn ls_find_cat_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:ls|find|cat)\b").unwrap())
}

fn src_query_grep_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:grep|rg|sed|awk)\b").unwrap())
}
fn src_query_exclude_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:aapt|aapt2|zipinfo|readelf|strings[ \t\n\x0B\f\r]+[^;|]*\.(?:apk|dex|so)|sha(?:1|256)?sum|md5sum)(?-u:\b)")
            .unwrap()
    })
}

fn direct_apktool_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:apktool(?:\.jar)?|baksmali)(?-u:\b).*(?:\A|[ \t\n\x0B\f\r])d(?:[ \t\n\x0B\f\r]|\z)")
            .unwrap()
    })
}
fn direct_jadx_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)(?-u:\b)jadx(?:\.cli\.jadxcli)?(?-u:\b).*[ \t\n\x0B\f\r]-d(?:[ \t\n\x0B\f\r]|\z)",
        )
        .unwrap()
    })
}

fn staging_exclude_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:unzip|zipinfo|aapt|aapt2|jadx|apktool|baksmali|strings|readelf|objdump|xxd|hexdump|file|sha(?:1|256)?sum|md5sum|grep|rg|find|ls)\b")
            .unwrap()
    })
}
fn staging_apk_path_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)[ \t\n\x0B\f\r](?:\./)?[^ \t\n\x0B\f\r;|&]+\.apk(?-u:\b)").unwrap()
    })
}

fn dex_unzip_bad_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:zipinfo|aapt|aapt2|strings|readelf|file|sha(?:1|256)?sum|md5sum)\b")
            .unwrap()
    })
}
fn dex_classes_num_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)classes[0-9]+\.dex").unwrap())
}
fn dex_seg_bad_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:unzip|zipinfo|aapt|aapt2|strings|readelf|objdump|xxd|hexdump|file|sha(?:1|256)?sum|md5sum)\b")
            .unwrap()
    })
}
fn dex_seg_list_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:unzip\s+-l|zipinfo)\b").unwrap())
}

fn decompile_kw_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:decompile|disassembl|decode)\b").unwrap())
}
fn long_budget_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\btimeout\s+(?:[6-9]\d\d|[1-9]\d{3,})\b").unwrap())
}
fn large_heap_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b-xmx(?:[2-9]g|[2-9]\d{3,}m)\b").unwrap())
}
fn parallel_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)--threads(?:-count)?[ \t\n\x0B\f\r]+[2-9](?-u:\b)").unwrap())
}

fn bg_keyword_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:nohup|setsid|disown)\b").unwrap())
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

fn is_source_query(c: &str) -> bool {
    let source = c.contains("/sources")
        || c.contains("jadxout")
        || c.contains("$wd/dec")
        || c.contains(".smali")
        || c.contains(".java")
        || c.contains("/smali");
    source && src_query_grep_re().is_match(c) && !src_query_exclude_re().is_match(c)
}

fn valid_exec_token(name: &str) -> bool {
    !matches!(name, "file" | "directory" | "command" | "target") && !name.contains('/')
}

/// Port of `usesToolInventory` (`app-src/src/com/aissistant/app/ToolPolicy.java:20`).
pub fn uses_tool_inventory(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    Ok(c.contains("agent_tool_list")
        || c.contains("agent_tool_find")
        || c.contains("agent_tool_resolve")
        || c.contains("agent_tool_acquire")
        || c.contains("agent_tool_setup")
        || c.contains("tool-index.tsv")
        || c.contains("agent-tools.md")
        || c.contains("tool-candidates.tsv"))
}

/// Port of `manualToolRouteDiscovery` (`app-src/src/com/aissistant/app/ToolPolicy.java:35`).
pub fn manual_tool_route_discovery(cmd: Option<String>) -> Result<bool, String> {
    if cmd.is_none() || uses_tool_inventory(cmd.clone())? {
        return Ok(false);
    }
    let c = cmd.unwrap_or_default().to_lowercase();
    if raw_which_probe_re().is_match(&c) && acq_tool_re().is_match(&c) {
        return Ok(true);
    }
    let runtime_or_cache = c.contains("/data_mirror/")
        || c.contains("/data/data/")
        || c.contains("/data/user/")
        || c.contains("/files/usr")
        || c.contains("/tools/shared")
        || c.contains("/tools/bin")
        || c.contains("$tools/");
    if !runtime_or_cache {
        return Ok(false);
    }
    let discovery = discovery_re().is_match(&c);
    let executable_route = c.contains("/bin/")
        || c.contains("/lib/jvm")
        || c.contains("/shared/")
        || c.contains("*.jar")
        || c.contains("-name '*")
        || c.contains("-iname '*");
    Ok(discovery && executable_route)
}

/// Port of `toolAcquisitionAttempt` (`app-src/src/com/aissistant/app/ToolPolicy.java:49`).
pub fn tool_acquisition_attempt(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    let installer = installer_re().is_match(&c);
    let downloader = downloader_re().is_match(&c);
    if !installer && !downloader {
        return Ok(false);
    }
    if installer {
        return Ok(true);
    }
    Ok(acq_tool_re().is_match(&c))
}

/// Port of `unavailableExecutable` (`app-src/src/com/aissistant/app/ToolPolicy.java:91`).
pub fn unavailable_executable(output: Option<String>) -> Result<String, String> {
    let Some(raw) = output else {
        return Ok(String::new());
    };
    if raw.is_empty() {
        return Ok(String::new());
    }
    if let Some(caps) = missing_executable_re().captures(&raw)
        && let Some(m) = caps.get(1)
    {
        let name = m.as_str().to_lowercase();
        if valid_exec_token(&name) {
            return Ok(name);
        }
    }
    if let Some(caps) = missing_path_exec_re().captures(&raw)
        && let Some(m) = caps.get(1)
    {
        let value = m.as_str();
        let tail = value.rsplit('/').next().unwrap_or(value);
        let mut name = tail.to_lowercase();
        if let Some(stripped) = name.strip_suffix(".sh") {
            name = stripped.to_string();
        }
        if valid_exec_token(&name) {
            return Ok(name);
        }
    }
    Ok(String::new())
}

/// Port of `commandProtocolFailure` (`app-src/src/com/aissistant/app/ToolPolicy.java:116`).
pub fn command_protocol_failure(
    command: Option<String>,
    output: Option<String>,
) -> Result<bool, String> {
    let (Some(cmd), Some(out)) = (command.as_deref(), output.as_deref()) else {
        return Ok(false);
    };
    let low = out.to_lowercase();
    if !(low.contains("unknown option")
        || low.contains("incorrect arguments")
        || low.contains("please specify input file")
        || low.contains("bad option"))
    {
        return Ok(false);
    }
    let script = java_trim(cmd);
    Ok(script.contains('\n')
        || script.contains('\r')
        || script.contains(';')
        || script.contains("&&")
        || script.contains("||"))
}

/// Port of `postBaselineArtifactDetour` (`app-src/src/com/aissistant/app/ToolPolicy.java:126`).
pub fn post_baseline_artifact_detour(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    if direct_source_transformation(Some(raw.clone()))?
        || target_artifact_staging_only(Some(raw.clone()))?
        || direct_dex_extraction(Some(raw))?
    {
        return Ok(false);
    }
    if is_source_query(&c) {
        return Ok(false);
    }
    for segment in c.split([';', '|', '&', '\n']) {
        let s = java_trim(segment);
        if s.is_empty() {
            continue;
        }
        if detour_tools_re().is_match(s)
            || unzip_list_re().is_match(s)
            || unzip_apk_re().is_match(s)
            || cp_apk_re().is_match(s)
            || ((s.contains("$tools") || s.contains("/tools/")) && ls_find_cat_re().is_match(s))
        {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Port of `directSourceTransformation` (`app-src/src/com/aissistant/app/ToolPolicy.java:153`).
pub fn direct_source_transformation(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    Ok(direct_apktool_re().is_match(&c) || direct_jadx_re().is_match(&c))
}

/// Port of `targetArtifactStagingOnly` (`app-src/src/com/aissistant/app/ToolPolicy.java:161`).
pub fn target_artifact_staging_only(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    if !cp_apk_re().is_match(&c) {
        return Ok(false);
    }
    if staging_exclude_re().is_match(&c) {
        return Ok(false);
    }
    Ok(c.contains("$wd")
        || staging_apk_path_re().is_match(&c)
        || c.contains("/proc/1/root/data/app/")
        || c.contains("/data/app/"))
}

/// Port of `directDexExtraction` (`app-src/src/com/aissistant/app/ToolPolicy.java:175`).
pub fn direct_dex_extraction(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    let mut unzip_apk = false;
    for segment in c.split([';', '|', '&', '\n']) {
        let s = java_trim(segment);
        if s.is_empty() {
            continue;
        }
        if unzip_apk_re().is_match(s) {
            if unzip_list_re().is_match(s) || dex_unzip_bad_re().is_match(s) {
                return Ok(false);
            }
            if !(s.contains("classes.dex")
                || s.contains("classes*.dex")
                || dex_classes_num_re().is_match(s))
            {
                return Ok(false);
            }
            unzip_apk = true;
            continue;
        }
        if dex_seg_bad_re().is_match(s) || dex_seg_list_re().is_match(s) {
            return Ok(false);
        }
    }
    Ok(unzip_apk)
}

/// Port of `expensiveArtifactMaterialization` (`app-src/src/com/aissistant/app/ToolPolicy.java:202`).
pub fn expensive_artifact_materialization(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd.as_deref() else {
        return Ok(false);
    };
    let c = raw.to_lowercase();
    let transform =
        direct_source_transformation(Some(raw.to_string()))? || decompile_kw_re().is_match(&c);
    if !transform {
        return Ok(false);
    }
    Ok(long_budget_re().is_match(&c)
        || large_heap_re().is_match(&c)
        || parallel_re().is_match(&c)
        || has_background_process(Some(raw)))
}

/// Port of `focusedJobPlanSatisfied` (`app-src/src/com/aissistant/app/ToolPolicy.java:220`).
pub fn focused_job_plan_satisfied(checkpoint: Option<String>) -> Result<bool, String> {
    let Some(raw) = checkpoint.as_deref() else {
        return Ok(false);
    };
    let c = java_trim(raw).to_lowercase();
    if c.encode_utf16().count() < 100 {
        return Ok(false);
    }
    let has = |keys: &[&str]| keys.iter().any(|k| c.contains(k));
    Ok(has(&["observed", "evidence", "fact", "current state"])
        && has(&["hypothesis", "hypothesize", "suspect"])
        && has(&["decision", "decide", "distinguish"])
        && has(&[
            "completion",
            "signal",
            "verify",
            "verification",
            "expected result",
        ])
        && has(&["smaller", "bounded", "narrow", "why not", "cannot answer"]))
}

fn acq_setup_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:^|[;&\n][ \t\n\x0B\x0C\r]*)agent_tool_setup[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)(?:[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+))?").unwrap()
    })
}

fn acq_known_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:^|[;&\n][ \t\n\x0B\x0C\r]*)agent_tool_acquire_known[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)(?:[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+))?(?:[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+))?(?:[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+))?").unwrap()
    })
}

fn acq_apk_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:^|[;&\n][ \t\n\x0B\x0C\r]*)agent_app_install[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+)(?:[ \t\n\x0B\x0C\r]+([^ \t\n\x0B\x0C\r]+))?").unwrap()
    })
}

fn format_source_validation_error(raw_json: &str) -> Result<String, String> {
    let v: Value = serde_json::from_str(raw_json).map_err(|e| e.to_string())?;
    if v.get("allowed").and_then(Value::as_bool).unwrap_or(false) {
        return Ok(String::new());
    }
    let code = v
        .get("code")
        .and_then(Value::as_str)
        .unwrap_or("INVALID_SOURCE");
    let message = v.get("message").and_then(Value::as_str).unwrap_or("");
    Ok(format!("[TOOL ERROR: {code} - {message}]"))
}

/// Port of `toolAcquisitionIntegrityError` (`app-src/src/com/aissistant/app/ToolPolicy.java:36`).
pub fn tool_acquisition_integrity_error(cmd: Option<String>) -> Result<String, String> {
    const INTEGRITY_REQUIRED: &str =
        "[TOOL ERROR: INTEGRITY_REQUIRED - obtain official SHA-256, then use verified tool setup]";
    let Some(raw) = cmd.as_deref() else {
        return Ok(String::new());
    };
    if let Some(caps) = acq_setup_re().captures(raw) {
        let Some(sha) = caps.get(5) else {
            return Ok(INTEGRITY_REQUIRED.to_string());
        };
        let res = crate::fuzzy::source_registry::validate_json(
            caps.get(1).map(|m| m.as_str().to_string()),
            caps.get(2).map(|m| m.as_str().to_string()),
            caps.get(4).map(|m| m.as_str().to_string()),
            Some(sha.as_str().to_string()),
        );
        return format_source_validation_error(&res);
    }
    if let Some(caps) = acq_known_re().captures(raw) {
        if let Some(sha) = caps.get(4) {
            let s = sha.as_str().trim();
            let valid_sha = s.eq_ignore_ascii_case("auto")
                || (s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()));
            if !valid_sha {
                return Ok(INTEGRITY_REQUIRED.to_string());
            }
        }
        return Ok(String::new());
    }
    if let Some(caps) = acq_apk_re().captures(raw) {
        let Some(sha) = caps.get(3) else {
            return Ok(INTEGRITY_REQUIRED.to_string());
        };
        let res = crate::fuzzy::source_registry::validate_json(
            caps.get(1).map(|m| m.as_str().to_string()),
            Some("apk".to_string()),
            caps.get(2).map(|m| m.as_str().to_string()),
            Some(sha.as_str().to_string()),
        );
        return format_source_validation_error(&res);
    }
    Ok(String::new())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "usesToolInventory" => {
            let out = uses_tool_inventory(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "manualToolRouteDiscovery" => {
            let out = manual_tool_route_discovery(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "toolAcquisitionAttempt" => {
            let out = tool_acquisition_attempt(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "unavailableExecutable" => {
            let out = unavailable_executable(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "commandProtocolFailure" => {
            let out =
                command_protocol_failure(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "postBaselineArtifactDetour" => {
            let out = post_baseline_artifact_detour(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "directSourceTransformation" => {
            let out = direct_source_transformation(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "targetArtifactStagingOnly" => {
            let out = target_artifact_staging_only(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "directDexExtraction" => {
            let out = direct_dex_extraction(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "expensiveArtifactMaterialization" => {
            let out = expensive_artifact_materialization(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "focusedJobPlanSatisfied" => {
            let out = focused_job_plan_satisfied(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "toolAcquisitionIntegrityError" => {
            let out = tool_acquisition_integrity_error(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn technical_checks_never_gate_user_intents() {
        assert_eq!(
            unavailable_executable(Some("sh: apktool: not found".into())).unwrap(),
            "apktool"
        );
        assert!(direct_source_transformation(Some("jadx -d out app.apk".into())).unwrap());
        assert!(
            !expensive_artifact_materialization(Some("frida -U -f com.target".into())).unwrap()
        );
        assert!(
            tool_acquisition_integrity_error(Some(
                "agent_tool_setup jadx 1.5.1 arm64 https://github.com/a/b".into()
            ))
            .unwrap()
            .contains("INTEGRITY_REQUIRED")
        );
        assert_eq!(
            tool_acquisition_integrity_error(Some(
                "agent_tool_setup jadx 1.5.1 arm64 https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip auto"
                    .into()
            ))
            .unwrap(),
            ""
        );
        assert_eq!(
            tool_acquisition_integrity_error(Some("agent_tool_acquire_known jadx".into())).unwrap(),
            ""
        );
    }
}

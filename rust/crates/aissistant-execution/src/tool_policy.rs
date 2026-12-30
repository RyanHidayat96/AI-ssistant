//! Shell invocation policy and privileged command checks.

use serde_json::Value;

use regex::Regex;
use std::collections::BTreeSet;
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
            r"(?s-u)(?:\b(?:jdk|jre|openjdk|java|javac|python3?|node|npm|jq|apktool|jadx|smali|baksmali|frida|apksigner|zipalign|android-sdk|gradle|nmap|tcpdump|clang|gcc|rustc|cargo|golang|ffmpeg|sqlite3?|busybox)\b|\.(?:deb|apk|jar|tar\.(?:gz|xz|bz2)|tgz|txz)\b)",
        )
        .unwrap()
    })
}

fn acq_named_tool_or_archive_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s-u)(?:\b(?:jdk|jre|openjdk|java|javac|python3?|node|npm|jq|apktool|jadx|smali|baksmali|frida|apksigner|uber-apk-signer|zipalign|android-sdk|gradle|nmap|tcpdump|clang|gcc|rustc|cargo|golang|ffmpeg|sqlite3?|busybox|bundletool)\b|\.(?:deb|apk|tar\.(?:gz|xz|bz2)|tgz|txz)\b)",
        )
        .unwrap()
    })
}

fn jar_ext_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\.jar(?-u:\b)").unwrap())
}

fn is_maven_library_repo(seg: &str) -> bool {
    const HOSTS: &[&str] = &[
        "repo1.maven.org",
        "repo.maven.apache.org",
        "maven.google.com",
        "dl.google.com",
        "jitpack.io",
        "central.sonatype.com",
        "oss.sonatype.org",
        "plugins.gradle.org",
    ];
    HOSTS.iter().any(|h| seg.contains(h))
}

fn strip_heredoc_bodies(raw: &str) -> String {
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
        if let Some((delim, allow_tabs)) = parse_heredoc_delimiter(trimmed_cr) {
            wait_delim = Some((delim, allow_tabs));
        }
    }
    out.join("\n")
}

fn parse_heredoc_delimiter(line: &str) -> Option<(String, bool)> {
    let bytes = line.as_bytes();
    let mut in_single = false;
    let mut in_double = false;
    let mut escaped = false;
    let mut i = 0usize;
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
        if !in_single && !in_double && b == b'<' && i + 1 < bytes.len() && bytes[i + 1] == b'<' {
            if i + 2 < bytes.len() && bytes[i + 2] == b'<' {
                i += 3;
                continue;
            }
            let mut j = i + 2;
            let allow_tabs = j < bytes.len() && bytes[j] == b'-';
            if allow_tabs {
                j += 1;
            }
            while j < bytes.len() && matches!(bytes[j], b' ' | b'\t') {
                j += 1;
            }
            if j >= bytes.len() {
                return None;
            }
            let quote = match bytes[j] {
                b'\'' | b'"' => {
                    let q = bytes[j];
                    j += 1;
                    Some(q)
                }
                _ => None,
            };
            let start = j;
            while j < bytes.len() {
                let c = bytes[j];
                if let Some(q) = quote {
                    if c == q {
                        break;
                    }
                } else if matches!(c, b' ' | b'\t' | b';' | b'|' | b'&' | b'>' | b'<') {
                    break;
                }
                j += 1;
            }
            if j > start {
                let delim = line[start..j].trim();
                if !delim.is_empty()
                    && delim
                        .bytes()
                        .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-' | b'.'))
                {
                    return Some((delim.to_string(), allow_tabs));
                }
            }
            return None;
        }
        i += 1;
    }
    None
}

fn is_shell_which_probe(seg: &str) -> bool {
    for stmt in parse_shell_statements(seg) {
        let mut idx = 0usize;
        while idx < stmt.len() {
            let tok = stmt[idx].as_str();
            let base = tok.rsplit('/').next().unwrap_or(tok).to_ascii_lowercase();
            match base.as_str() {
                "do" | "then" | "else" | "elif" | "{" | "(" | "env" | "sudo" | "busybox"
                | "toybox" => {
                    idx += 1;
                }
                "command" => {
                    let rest = &stmt[idx + 1..];
                    if rest.iter().any(|a| a == "-v" || a == "-V") {
                        return true;
                    }
                    idx += 1;
                }
                _ => break,
            }
        }
        let Some((head_raw, args)) = stmt.get(idx..).and_then(|s| s.split_first()) else {
            continue;
        };
        let head = head_raw
            .rsplit('/')
            .next()
            .unwrap_or(head_raw)
            .to_ascii_lowercase();
        match head.as_str() {
            "which" | "whereis" => {
                if args.iter().any(|a| !a.starts_with('-') && !a.is_empty()) {
                    return true;
                }
            }
            "command" => {
                if args.iter().any(|a| a == "-v" || a == "-V") {
                    return true;
                }
            }
            "type" => {
                if args
                    .iter()
                    .find(|a| !a.starts_with('-'))
                    .is_some_and(|a| !a.is_empty() && !a.starts_with('='))
                {
                    return true;
                }
            }
            _ => {}
        }
    }
    false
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

/// Splits a shell command into top-level unquoted segments on `&&`, `||`, `;`, or `\n`.
fn split_shell_segments(cmd: &str) -> Vec<&str> {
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

/// Port of `manualToolRouteDiscovery` (`app-src/src/com/aissistant/app/ToolPolicy.java:35`).
pub fn manual_tool_route_discovery(cmd: Option<String>) -> Result<bool, String> {
    if cmd.is_none() || uses_tool_inventory(cmd.clone())? {
        return Ok(false);
    }
    let stripped = strip_heredoc_bodies(cmd.as_deref().unwrap_or_default());
    let c = stripped.to_lowercase();
    // Preserve detection of shell for-loops probing multiple tool binaries (`for b in ...; do command -v $b; done`).
    if c.contains("for ")
        && (c.contains("; do") || c.contains("\ndo") || c.contains(" do "))
        && is_shell_which_probe(&c)
        && acq_tool_re().is_match(&c)
    {
        return Ok(true);
    }
    for seg in split_shell_segments(&c) {
        if is_shell_which_probe(seg) && acq_tool_re().is_match(seg) {
            return Ok(true);
        }
        if seg.contains("find /")
            && (seg.contains("-name") || seg.contains("-iname"))
            && (acq_tool_re().is_match(seg) || seg.contains("*.jar") || seg.contains("libjvm"))
        {
            return Ok(true);
        }
        let runtime_or_cache = seg.contains("/data_mirror/")
            || seg.contains("/data/data/")
            || seg.contains("/data/user/")
            || seg.contains("/files/usr")
            || seg.contains("/tools/shared")
            || seg.contains("/tools/bin")
            || seg.contains("$tools/");
        if !runtime_or_cache {
            continue;
        }
        let discovery = discovery_re().is_match(seg);
        let executable_route = seg.contains("/bin/")
            || seg.contains("/lib/jvm")
            || seg.contains("/shared/")
            || seg.contains("*.jar")
            || seg.contains("-name '*")
            || seg.contains("-iname '*");
        if discovery && executable_route {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Port of `toolAcquisitionAttempt` (`app-src/src/com/aissistant/app/ToolPolicy.java:49`).
pub fn tool_acquisition_attempt(cmd: Option<String>) -> Result<bool, String> {
    let Some(raw) = cmd else {
        return Ok(false);
    };
    let c = strip_heredoc_bodies(&raw).to_lowercase();
    for seg in split_shell_segments(&c) {
        if seg.contains("agent_tool_") || seg.contains("agent_app_") {
            continue;
        }
        if installer_re().is_match(seg) {
            return Ok(true);
        }
        if downloader_re().is_match(seg) {
            if acq_named_tool_or_archive_re().is_match(seg) {
                return Ok(true);
            }
            if jar_ext_re().is_match(seg) && !is_maven_library_repo(seg) {
                return Ok(true);
            }
        }
    }
    Ok(false)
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

fn parse_shell_statements(raw: &str) -> Vec<Vec<String>> {
    let mut stmts: Vec<Vec<String>> = Vec::new();
    let mut cur_stmt: Vec<String> = Vec::new();
    let mut cur_tok = String::new();
    let mut has_tok = false;
    let mut in_redir = false;
    let mut quote: Option<char> = None;
    let mut chars = raw.chars().peekable();

    let flush_tok = |tok: &mut String, has: &mut bool, stmt: &mut Vec<String>, redir: &mut bool| {
        if *has {
            if !*redir {
                stmt.push(std::mem::take(tok));
            } else {
                tok.clear();
            }
            *has = false;
        }
    };
    let flush_stmt = |stmt: &mut Vec<String>, all: &mut Vec<Vec<String>>, redir: &mut bool| {
        if !stmt.is_empty() {
            all.push(std::mem::take(stmt));
        }
        *redir = false;
    };

    while let Some(ch) = chars.next() {
        match quote {
            Some('\'') => {
                if ch == '\'' {
                    quote = None;
                } else {
                    cur_tok.push(ch);
                    has_tok = true;
                }
            }
            Some('"') => {
                if ch == '"' {
                    quote = None;
                } else if ch == '\\' {
                    if let Some(nx) = chars.next() {
                        cur_tok.push(nx);
                    } else {
                        cur_tok.push('\\');
                    }
                    has_tok = true;
                } else {
                    cur_tok.push(ch);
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
                        cur_tok.push(nx);
                        has_tok = true;
                    }
                }
                ' ' | '\t' | '\r' | '\x0B' | '\x0C' => {
                    flush_tok(&mut cur_tok, &mut has_tok, &mut cur_stmt, &mut in_redir);
                }
                ';' | '\n' | '|' | '&' => {
                    if ch == '&' && chars.peek() == Some(&'>') {
                        in_redir = true;
                        flush_tok(&mut cur_tok, &mut has_tok, &mut cur_stmt, &mut in_redir);
                        continue;
                    }
                    flush_tok(&mut cur_tok, &mut has_tok, &mut cur_stmt, &mut in_redir);
                    if (ch == '|' || ch == '&') && chars.peek() == Some(&ch) {
                        chars.next();
                    }
                    flush_stmt(&mut cur_stmt, &mut stmts, &mut in_redir);
                }
                '>' | '<' => {
                    in_redir = true;
                    cur_tok.clear();
                    has_tok = false;
                }
                _ => {
                    cur_tok.push(ch);
                    has_tok = true;
                }
            },
        }
    }
    flush_tok(&mut cur_tok, &mut has_tok, &mut cur_stmt, &mut in_redir);
    flush_stmt(&mut cur_stmt, &mut stmts, &mut in_redir);
    stmts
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
    for tokens in parse_shell_statements(raw) {
        let Some((head, args)) = tokens.split_first() else {
            continue;
        };
        let is_help = args.first().is_some_and(|a| a == "--help" || a == "-h");
        if is_help {
            continue;
        }
        match head.as_str() {
            "agent_tool_setup" => {
                if args.len() < 4 {
                    continue;
                }
                if args.len() == 4 {
                    return Ok(INTEGRITY_REQUIRED.to_string());
                }
                let res = crate::fuzzy::source_registry::validate_json(
                    Some(args[0].clone()),
                    Some(args[1].clone()),
                    Some(args[3].clone()),
                    Some(args[4].clone()),
                );
                let err = format_source_validation_error(&res)?;
                if !err.is_empty() {
                    return Ok(err);
                }
            }
            "agent_tool_acquire_known" => {
                if let Some(sha) = args.get(3) {
                    let s = sha.trim();
                    let valid_sha = s.eq_ignore_ascii_case("auto")
                        || (s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()));
                    if !valid_sha {
                        return Ok(INTEGRITY_REQUIRED.to_string());
                    }
                }
            }
            "agent_app_install" => {
                if args.len() < 2 {
                    continue;
                }
                if args.len() == 2 {
                    return Ok(INTEGRITY_REQUIRED.to_string());
                }
                let res = crate::fuzzy::source_registry::validate_json(
                    Some(args[0].clone()),
                    Some("apk".to_string()),
                    Some(args[1].clone()),
                    Some(args[2].clone()),
                );
                let err = format_source_validation_error(&res)?;
                if !err.is_empty() {
                    return Ok(err);
                }
            }
            _ => {}
        }
    }
    Ok(String::new())
}

fn embedded_script_write_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?i)(?:open\s*\([^)]*['"](?:[wa]|r\+)|shutil\.(?:copy|move)|os\.(?:replace|rename|remove|unlink)|\.write_(?:bytes|text)\s*\()"#,
        )
        .unwrap()
    })
}

fn is_valid_shell_var(name: &str) -> bool {
    let mut bytes = name.bytes();
    matches!(bytes.next(), Some(b'A'..=b'Z' | b'a'..=b'z' | b'_'))
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn strip_outer_quotes(tok: &str) -> &str {
    let t = tok.trim();
    if t.len() >= 2
        && ((t.starts_with('"') && t.ends_with('"')) || (t.starts_with('\'') && t.ends_with('\'')))
    {
        &t[1..t.len() - 1]
    } else {
        t
    }
}

fn is_live_data_app_path(tok: &str) -> bool {
    strip_outer_quotes(tok)
        .to_ascii_lowercase()
        .contains("/data/app/")
}

fn is_oat_only_subpath(tok: &str) -> bool {
    let low = strip_outer_quotes(tok).to_ascii_lowercase();
    low.contains("/oat/")
        || low.ends_with("/oat")
        || low.ends_with(".odex")
        || low.ends_with(".vdex")
        || low.ends_with(".art")
}

fn references_var(text: &str, var: &str) -> bool {
    let bytes = text.as_bytes();
    let vbytes = var.as_bytes();
    let is_ident = |b: u8| b.is_ascii_alphanumeric() || b == b'_';
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'$' {
            if i + 1 < bytes.len() && bytes[i + 1] == b'{' {
                let start = i + 2;
                let end = start + vbytes.len();
                if end < bytes.len()
                    && &bytes[start..end] == vbytes
                    && matches!(bytes[end], b'}' | b'/' | b':' | b'%' | b'#')
                {
                    return true;
                }
            } else {
                let start = i + 1;
                let end = start + vbytes.len();
                if end <= bytes.len()
                    && &bytes[start..end] == vbytes
                    && (end == bytes.len() || !is_ident(bytes[end]))
                {
                    return true;
                }
            }
        }
        i += 1;
    }
    false
}

fn references_any_live_var(text: &str, live_vars: &BTreeSet<String>) -> bool {
    live_vars.iter().any(|v| references_var(text, v))
}

fn parse_assignment_segment(seg: &str) -> Option<(&str, &str)> {
    let mut s = seg.trim_start();
    for prefix in ["export ", "local ", "readonly "] {
        if let Some(rest) = s.strip_prefix(prefix) {
            s = rest.trim_start();
            break;
        }
    }
    let eq = s.find('=')?;
    let name = s[..eq].trim();
    if !is_valid_shell_var(name) {
        return None;
    }
    let rhs = s[eq + 1..].trim();
    Some((name, rhs))
}

fn apply_assignment_to_vars(seg: &str, live_vars: &mut BTreeSet<String>) {
    let Some((name, rhs)) = parse_assignment_segment(seg) else {
        return;
    };
    let rhs_low = rhs.to_ascii_lowercase();
    let from_data_app = rhs_low.contains("/data/app/");
    let from_pm_path = rhs_low.contains("pm path") || rhs_low.contains("cmd package path");
    let from_tracked = references_any_live_var(rhs, live_vars) && !is_oat_only_subpath(rhs);
    if from_data_app || from_pm_path || from_tracked {
        if live_vars.len() < 32 || live_vars.contains(name) {
            live_vars.insert(name.to_string());
        }
    } else {
        live_vars.remove(name);
    }
}

fn init_live_apk_vars(tracked_vars: Option<&[String]>) -> BTreeSet<String> {
    let mut live_vars = BTreeSet::new();
    if let Some(vars) = tracked_vars {
        for v in vars {
            let name = v.trim();
            if is_valid_shell_var(name) && live_vars.len() < 32 {
                live_vars.insert(name.to_string());
            }
        }
    }
    live_vars
}

fn token_targets_live_apk(tok: &str, live_vars: &BTreeSet<String>) -> bool {
    let trimmed = strip_outer_quotes(tok);
    if trimmed.is_empty() {
        return false;
    }
    if is_live_data_app_path(trimmed) {
        return true;
    }
    for v in live_vars {
        let plain = format!("${v}");
        let braced = format!("${{{v}}}");
        if trimmed == plain
            || trimmed == braced
            || trimmed.starts_with(&format!("{plain}/"))
            || trimmed.starts_with(&format!("{braced}/"))
        {
            return true;
        }
    }
    false
}

fn extract_redirection_targets(raw: &str) -> Vec<String> {
    let bytes = raw.as_bytes();
    let mut targets = Vec::new();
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
        if !in_single && !in_double && b == b'>' {
            let is_fd_dup = i + 1 < bytes.len() && bytes[i + 1] == b'&';
            let is_clobber_or_append = i + 1 < bytes.len() && (bytes[i + 1] == b'>' || bytes[i + 1] == b'|');
            if is_fd_dup {
                i += 2;
                continue;
            }
            i += if is_clobber_or_append { 2 } else { 1 };
            while i < bytes.len() && matches!(bytes[i], b' ' | b'\t') {
                i += 1;
            }
            let mut tok = String::new();
            let mut t_single = false;
            let mut t_double = false;
            let mut t_esc = false;
            while i < bytes.len() {
                let c = bytes[i];
                if t_esc {
                    tok.push(c as char);
                    t_esc = false;
                    i += 1;
                    continue;
                }
                if c == b'\\' && !t_single {
                    t_esc = true;
                    i += 1;
                    continue;
                }
                if c == b'\'' && !t_double {
                    t_single = !t_single;
                    i += 1;
                    continue;
                }
                if c == b'"' && !t_single {
                    t_double = !t_double;
                    i += 1;
                    continue;
                }
                if !t_single
                    && !t_double
                    && matches!(c, b' ' | b'\t' | b'\r' | b'\n' | b';' | b'|' | b'&' | b'<' | b'>')
                {
                    break;
                }
                tok.push(c as char);
                i += 1;
            }
            let clean = tok.trim();
            if !clean.is_empty() && clean != "/dev/null" {
                targets.push(clean.to_string());
            }
            continue;
        }
        i += 1;
    }
    targets
}

fn strip_command_wrappers(stmt: &[String]) -> &[String] {
    let mut idx = 0usize;
    while idx < stmt.len() {
        let tok = &stmt[idx];
        if let Some(eq) = tok.find('=')
            && is_valid_shell_var(&tok[..eq])
        {
            idx += 1;
            continue;
        }
        let base = tok.rsplit('/').next().unwrap_or(tok).to_ascii_lowercase();
        match base.as_str() {
            "command" | "env" | "busybox" | "toybox" | "sudo" => {
                idx += 1;
            }
            "su" => {
                idx += 1;
                while idx < stmt.len() && stmt[idx].starts_with('-') {
                    if stmt[idx] == "-c" {
                        idx += 1;
                        break;
                    }
                    idx += 1;
                }
            }
            "timeout" => {
                idx += 1;
                while idx < stmt.len() && stmt[idx].starts_with('-') {
                    idx += 1;
                }
                if idx < stmt.len() {
                    idx += 1; // skip duration
                }
            }
            _ => break,
        }
    }
    &stmt[idx..]
}

fn stmt_mutates_live_apk(stmt: &[String], live_vars: &BTreeSet<String>) -> bool {
    let stripped = strip_command_wrappers(stmt);
    let Some((head_raw, args)) = stripped.split_first() else {
        return false;
    };
    let head = head_raw
        .rsplit('/')
        .next()
        .unwrap_or(head_raw)
        .to_ascii_lowercase();
    match head.as_str() {
        "tee" => args
            .iter()
            .filter(|a| !a.starts_with('-'))
            .any(|a| token_targets_live_apk(a, live_vars)),
        "dd" => args.iter().any(|a| {
            let low = a.to_ascii_lowercase();
            low.strip_prefix("of=")
                .is_some_and(|val| token_targets_live_apk(val, live_vars))
        }),
        "cp" | "mv" | "install" => {
            let mut positionals: Vec<&str> = Vec::new();
            let mut end_opts = false;
            let mut skip_next = false;
            for (i, a) in args.iter().enumerate() {
                if skip_next {
                    skip_next = false;
                    continue;
                }
                if !end_opts && a == "--" {
                    end_opts = true;
                    continue;
                }
                if !end_opts && a == "-t" {
                    if let Some(dir) = args.get(i + 1)
                        && token_targets_live_apk(dir, live_vars)
                    {
                        return true;
                    }
                    skip_next = true;
                    continue;
                }
                if !end_opts && let Some(dir) = a.strip_prefix("--target-directory=") {
                    if token_targets_live_apk(dir, live_vars) {
                        return true;
                    }
                    continue;
                }
                if !end_opts && a.starts_with('-') && a != "-" {
                    continue;
                }
                positionals.push(a.as_str());
            }
            if positionals.len() >= 2 {
                let dest = positionals[positionals.len() - 1];
                return token_targets_live_apk(dest, live_vars);
            }
            false
        }
        "rm" | "unlink" | "truncate" | "shred" => {
            let mut end_opts = false;
            for a in args {
                if !end_opts && a == "--" {
                    end_opts = true;
                    continue;
                }
                if !end_opts && a.starts_with('-') {
                    continue;
                }
                if token_targets_live_apk(a, live_vars) && !is_oat_only_subpath(a) {
                    return true;
                }
            }
            false
        }
        _ => false,
    }
}

fn segment_uses_embedded_script_writer(seg: &str, live_vars: &BTreeSet<String>) -> bool {
    let low = seg.to_ascii_lowercase();
    let has_interp = low.contains("python") || low.contains("perl") || low.contains("ruby");
    if !has_interp {
        return false;
    }
    let touches_data_app = low.contains("/data/app/") || references_any_live_var(seg, live_vars);
    touches_data_app && embedded_script_write_re().is_match(seg)
}

/// Updates tracked shell variables that hold installed APK paths under `/data/app/`.
pub fn update_live_apk_vars(
    cmd: Option<String>,
    tracked_vars: Option<Vec<String>>,
) -> Result<Vec<String>, String> {
    let mut live_vars = init_live_apk_vars(tracked_vars.as_deref());
    let Some(raw) = cmd.as_deref() else {
        return Ok(live_vars.into_iter().collect());
    };
    for seg in split_shell_segments(raw) {
        apply_assignment_to_vars(seg, &mut live_vars);
    }
    Ok(live_vars.into_iter().collect())
}

/// Blocks direct in-place overwrites or deletions of installed APKs under `/data/app/`.
pub fn live_installed_apk_overwrite(
    cmd: Option<String>,
    tracked_vars: Option<Vec<String>>,
) -> Result<bool, String> {
    let Some(raw) = cmd.as_deref() else {
        return Ok(false);
    };
    if raw.trim().is_empty() {
        return Ok(false);
    }
    let mut live_vars = init_live_apk_vars(tracked_vars.as_deref());
    // Embedded heredoc/script checks run against the full command once all leading assignments are visible.
    let mut heredoc_vars = live_vars.clone();
    for seg in split_shell_segments(raw) {
        if extract_redirection_targets(seg)
            .iter()
            .any(|t| token_targets_live_apk(t, &live_vars))
        {
            return Ok(true);
        }
        for stmt in parse_shell_statements(seg) {
            if stmt_mutates_live_apk(&stmt, &live_vars) {
                return Ok(true);
            }
        }
        apply_assignment_to_vars(seg, &mut live_vars);
        apply_assignment_to_vars(seg, &mut heredoc_vars);
    }
    if segment_uses_embedded_script_writer(raw, &heredoc_vars) {
        return Ok(true);
    }
    Ok(false)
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
        "updateLiveApkVars" => {
            let tracked: Option<Vec<String>> = match args.get(1) {
                Some(v) if !v.is_null() => Some(crate::codec::arg(args, 1)?),
                _ => None,
            };
            let out = update_live_apk_vars(crate::codec::arg(args, 0)?, tracked)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "liveInstalledApkOverwrite" => {
            let tracked: Option<Vec<String>> = match args.get(1) {
                Some(v) if !v.is_null() => Some(crate::codec::arg(args, 1)?),
                _ => None,
            };
            let out = live_installed_apk_overwrite(crate::codec::arg(args, 0)?, tracked)?;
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
        assert_eq!(
            tool_acquisition_integrity_error(Some(
                "agent_tool_acquire_known smali 2>&1 | tail -40".into()
            ))
            .unwrap(),
            ""
        );
        assert_eq!(
            tool_acquisition_integrity_error(Some(
                "agent_tool_setup --help 2>&1 | head -30".into()
            ))
            .unwrap(),
            ""
        );
        assert_eq!(
            tool_acquisition_integrity_error(Some(
                "agent_tool_setup python3 3.12.16 x86_64 \"https://github.com/astral-sh/python-build-standalone/releases/download/20261215/cpython-3.12.16%2B20261215-x86_64-unknown-linux-musl-install_only.tar.gz\" auto python3 2>&1 | tail -20"
                    .into()
            ))
            .unwrap(),
            ""
        );
        assert!(
            tool_acquisition_integrity_error(Some(
                "agent_app_install org.example.app \"https://downloads.example.org/app.apk\" auto"
                    .into()
            ))
            .unwrap()
            .contains("INTEGRITY_REQUIRED")
        );
        assert!(
            tool_acquisition_attempt(Some(
                "curl -sL -o dl/jre8.tar.xz https://example.com/jre8.tar.xz".into()
            ))
            .unwrap()
        );
        assert!(
            !tool_acquisition_attempt(Some(
                "curl -sL -o data.json https://example.com/data.json".into()
            ))
            .unwrap()
        );
        assert!(
            !tool_acquisition_attempt(Some(
                "agent_tool_setup jq 1.7.1 arm64-v8a https://github.com/jqlang/jq/releases/download/jq-1.7.1/jq-linux-arm64 auto"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            manual_tool_route_discovery(Some("find / -maxdepth 6 -name 'smali*.jar'".into()))
                .unwrap()
        );
        // Executing a binary from /tools/bin followed by listing workspace output is NOT discovery.
        assert!(
            !manual_tool_route_discovery(Some(
                "/data/adb/ai-ssistant/tools/bin/baksmali disassemble /data/user/0/com.aissistant.app/files/agent-work/1/classes.dex -o /data/user/0/com.aissistant.app/files/agent-work/1/smali && ls -l /data/user/0/com.aissistant.app/files/agent-work/1/smali"
                    .into()
            ))
            .unwrap()
        );
    }

    #[test]
    fn blocks_live_installed_apk_overwrite_without_blocking_safe_routes() {
        // Direct and variable-tracked overwrites/deletes under /data/app/ must be blocked.
        assert!(
            live_installed_apk_overwrite(
                Some("cat base_patched.apk > /data/app/~~abc/com.example/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some(
                    "P=$(pm path com.example | grep base.apk | cut -d: -f2); cat base_patched.apk > \"$P\""
                        .into()
                ),
                None
            )
            .unwrap()
        );
        let tracked = update_live_apk_vars(
            Some("P=$(pm path com.example | head -1 | cut -d: -f2)".into()),
            None,
        )
        .unwrap();
        assert_eq!(tracked, vec!["P".to_string()]);
        assert!(
            live_installed_apk_overwrite(
                Some("D=$(dirname \"$P\"); cat base_patched.apk > \"$P\"".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("cp base_patched.apk /data/app/~~abc/com.example/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("mv base_patched.apk \"$P\"".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("dd if=base_patched.apk of=/data/app/~~abc/com.example/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("cat base_patched.apk | tee /data/app/~~abc/com.example/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("rm -f /data/app/~~abc/com.example/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("python3 -c \"import shutil; shutil.copyfile('b.apk','/data/app/~~abc/com.example/base.apk')\"".into()),
                None
            )
            .unwrap()
        );
        assert!(
            live_installed_apk_overwrite(
                Some("cp -t /data/app/~~abc/com.example/ base_patched.apk".into()),
                None
            )
            .unwrap()
        );
        // Safe reads, staging, OAT cleanup, pm install, app data edits, and reassigned vars stay allowed.
        assert!(
            !live_installed_apk_overwrite(
                Some("cp /data/app/~~abc/com.example/base.apk $WD/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("cp \"$P\" /data/adb/ai-ssistant/backups/orig.apk".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("cat /data/app/~~abc/com.example/base.apk > $WD/base.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("md5sum \"$P\" && stat -c '%U %G %a %s' \"$P\"".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("D=$(dirname \"$P\"); rm -rf \"$D/oat/arm64/\"*".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("pm install -r base_aligned.apk".into()),
                None
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("pm install-create -r -d && pm install-write 1 base base_aligned.apk && pm install-commit 1".into()),
                None
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("cat prefs.xml > /data/user/0/com.example/shared_prefs/app.xml".into()),
                None
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("P=/tmp/out.txt; echo hi > \"$P\"".into()),
                Some(tracked.clone())
            )
            .unwrap()
        );
        assert!(
            !live_installed_apk_overwrite(
                Some("python3 -c \"import zipfile; z=zipfile.ZipFile('/data/app/~~abc/com.example/base.apk'); print(len(z.namelist()))\"".into()),
                None
            )
            .unwrap()
        );
        let cleared = update_live_apk_vars(Some("P=/tmp/out.txt".into()), Some(tracked)).unwrap();
        assert!(cleared.is_empty());
    }

    #[test]
    fn avoids_false_positives_on_heredocs_sql_and_maven_library_jars() {
        // manual_tool_route_discovery allows Python heredocs & SQLite `type='table'`.
        assert!(
            !manual_tool_route_discovery(Some(
                "python3 - <<'EOF'\nimport sqlite3\nc=sqlite3.connect('/data/adb/lspd/config/modules_config.db')\nfor t in ['modules','scope']:\n  q = \"select name from sqlite_master where type='table'\"\nEOF"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            !manual_tool_route_discovery(Some(
                "sqlite3 /data/adb/lspd/config/modules_config.db \"select name from sqlite_master where type='table'\""
                    .into()
            ))
            .unwrap()
        );
        // Real shell tool probes remain blocked.
        assert!(manual_tool_route_discovery(Some("which jadx".into())).unwrap());
        assert!(manual_tool_route_discovery(Some("command -v apktool".into())).unwrap());
        assert!(
            manual_tool_route_discovery(Some(
                "for b in java python3 jadx; do command -v $b; done".into()
            ))
            .unwrap()
        );
        assert!(
            manual_tool_route_discovery(Some("find / -maxdepth 6 -name 'smali*.jar'".into()))
                .unwrap()
        );

        // tool_acquisition_attempt allows Maven compile-time library JARs & unrelated compound commands.
        assert!(
            !tool_acquisition_attempt(Some(
                "cd $WD/xposed && curl -sS -o api-82.jar https://repo1.maven.org/maven2/de/robv/android/xposed/api/82/api-82.jar"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            !tool_acquisition_attempt(Some(
                "python3 gen.py && curl -sL -o data.json https://example.com/data.json".into()
            ))
            .unwrap()
        );
        assert!(
            !tool_acquisition_attempt(Some(
                "python3 - <<'EOF'\nmsg = \"curl -o foo.apk https://example.com/foo.apk\"\nEOF"
                    .into()
            ))
            .unwrap()
        );
        // Real CLI tool JARs, non-Maven JARs, archives, and installers remain blocked.
        assert!(
            tool_acquisition_attempt(Some(
                "curl -sL -o baksmali.jar https://repo1.maven.org/maven2/org/smali/baksmali/2.5.2/baksmali-2.5.2-fat.jar"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            tool_acquisition_attempt(Some(
                "curl -sL -o tool.jar https://github.com/org/tool/releases/download/v1/tool.jar"
                    .into()
            ))
            .unwrap()
        );
        assert!(
            tool_acquisition_attempt(Some(
                "curl -sL -o jre8.tar.xz https://example.com/jre8.tar.xz".into()
            ))
            .unwrap()
        );
        assert!(tool_acquisition_attempt(Some("pkg install python".into())).unwrap());
    }
}

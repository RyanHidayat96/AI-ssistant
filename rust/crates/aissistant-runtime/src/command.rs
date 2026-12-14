//! Command text formatting and line helpers.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn utf16_slice(s: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().collect();
    let s_idx = start.min(units.len());
    let e_idx = end.min(units.len()).max(s_idx);
    String::from_utf16_lossy(&units[s_idx..e_idx])
}

fn fenced_shell_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"```(?:sh|shell|bash)[ \t\n\x0B\f\r]*\n((?s:.)*?)```").unwrap())
}

fn dsml_shell_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            "(?s)<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke[^>]*name=[\"'](?:shell|run_shell)[\"'][^>]*>[ \\t\\n\\x0B\\f\\r]*<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*parameter[^>]*name=[\"']command[\"'][^>]*>((?s:.)*?)</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*parameter>[ \\t\\n\\x0B\\f\\r]*</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke>",
        )
        .unwrap()
    })
}

fn xml_invoke_shell_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?s)<invoke[^>]*name=["'](?:shell|run_shell)["'][^>]*>[ \t\n\x0B\f\r]*<parameter[^>]*name=["']command["'][^>]*>((?s:.)*?)</parameter>[ \t\n\x0B\f\r]*</invoke>"#,
        )
        .unwrap()
    })
}

fn all_dsml_blocks_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            "(?s)<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*calls>(?s:.)*?</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*calls>",
        )
        .unwrap()
    })
}

fn all_invoke_blocks_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            "(?s)<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke[^>]*>(?s:.)*?</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke>",
        )
        .unwrap()
    })
}

fn residual_dsml_tags_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new("(?s)</?(?:[\u{FF5C}|]{2})?(?:DSML(?:[\u{FF5C}|]{2})?)?[ \\t\\n\\x0B\\f\\r]*(?:calls|invoke|parameter)[^>]*>")
            .unwrap()
    })
}

fn runtime_assignment_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?m)^[ \t\n\x0B\f\r]*(?:export[ \t\n\x0B\f\r]+)?(?:PATH|LD_LIBRARY_PATH|TMPDIR|JAVA_HOME|ANDROID_HOME|ANDROID_SDK_ROOT|TERMUX|PREFIX|WD|P|RT|TOOLS)=[^;\r\n]*(?:;[ \t\n\x0B\f\r]*|\r?\n)")
            .unwrap()
    })
}

fn source_reference_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\A(?:(?i-u:[a-z]):)?[^ \t\n\x0B\f\r:]+\.(?i-u:smali|java|kt|xml|c|cc|cpp|h|py|js|ts|json):[0-9]+(?::[^\r\n\u{0085}\u{2028}\u{2029}]*)?\z")
            .unwrap()
    })
}

fn disp_cd_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"(?m)^[ \t\n\x0B\f\r]*cd[ \t\n\x0B\f\r]+(?:"[^"]+"|'[^']+'|[^;&\r\n]+)[ \t\n\x0B\f\r]*&&[ \t\n\x0B\f\r]*"#).unwrap())
}
fn disp_env_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?-u:\b)(?i-u:(?:export\s+)?(?:PATH|LD_LIBRARY_PATH|TMPDIR|JAVA_HOME|ANDROID_HOME|ANDROID_SDK_ROOT|TERMUX|PREFIX|WD|P|RT|TOOLS))=[^;\r\n]*(?:;[ \t\n\x0B\f\r]*)?").unwrap())
}
fn disp_unset_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i-u)\bunset\s+(?:LD_PRELOAD|LD_LIBRARY_PATH)(?:;\s*)?").unwrap()
    })
}
fn disp_comment_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?m)^[ \t\n\x0B\f\r]*#[^\n]*(?:\n|$)").unwrap())
}
fn disp_sep_start_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?m)^[ \t\n\x0B\f\r]*(?:&&|;)+[ \t\n\x0B\f\r]*").unwrap())
}
fn disp_sep_multi_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?:[ \t\n\x0B\f\r]*(?:&&|;)[ \t\n\x0B\f\r]*){2,}").unwrap())
}
fn disp_spaces_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[ \t\x0B\f]+").unwrap())
}
fn disp_newline_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r" *\n *").unwrap())
}

/// Port of `extractCommands` (`app-src/src/com/aissistant/app/runtime/CommandText.java:36`).
pub fn extract_commands(text: Option<String>) -> Result<Vec<String>, String> {
    let mut commands: Vec<String> = Vec::new();
    let Some(raw) = text else {
        return Ok(commands);
    };

    for caps in fenced_shell_re().captures_iter(&raw) {
        if let Some(m) = caps.get(1) {
            let cmd = java_trim(m.as_str());
            if !cmd.is_empty() {
                commands.push(cmd.to_string());
            }
        }
    }

    for caps in dsml_shell_re().captures_iter(&raw) {
        if let Some(m) = caps.get(1) {
            let cmd = java_trim(m.as_str());
            if !cmd.is_empty() && !commands.iter().any(|c| c == cmd) {
                commands.push(cmd.to_string());
            }
        }
    }

    for caps in xml_invoke_shell_re().captures_iter(&raw) {
        if let Some(m) = caps.get(1) {
            let cmd = java_trim(m.as_str());
            if !cmd.is_empty() && !commands.iter().any(|c| c == cmd) {
                commands.push(cmd.to_string());
            }
        }
    }

    if !commands.is_empty() {
        return Ok(commands);
    }

    for line in raw.split('\n') {
        let value = java_trim(line);
        if let Some(rest) = value.strip_prefix("RUN:") {
            let cmd = java_trim(rest);
            if !cmd.is_empty() && !source_reference_re().is_match(cmd) {
                commands.push(cmd.to_string());
            }
        }
    }
    Ok(commands)
}

/// Port of `stripFences` (`app-src/src/com/aissistant/app/runtime/CommandText.java:74`).
pub fn strip_fences(text: Option<String>) -> Result<String, String> {
    let Some(raw) = text else {
        return Ok(String::new());
    };
    let s = fenced_shell_re().replace_all(&raw, "");
    let s = all_dsml_blocks_re().replace_all(&s, "");
    let s = dsml_shell_re().replace_all(&s, "");
    let s = all_invoke_blocks_re().replace_all(&s, "");
    let s = residual_dsml_tags_re().replace_all(&s, "");
    Ok(java_trim(&s).to_string())
}

/// Port of `display` (`app-src/src/com/aissistant/app/runtime/CommandText.java:85`).
pub fn display(command: Option<String>) -> Result<String, String> {
    let Some(raw) = command.as_deref() else {
        return Ok(String::new());
    };
    let normalized = raw.replace("\r\n", "\n").replace('\r', "\n");
    let mut shown = java_trim(&normalized).to_string();
    shown = disp_cd_re().replace_all(&shown, "").into_owned();
    shown = disp_env_re().replace_all(&shown, "").into_owned();
    shown = disp_unset_re().replace_all(&shown, "").into_owned();
    shown = runtime_assignment_re().replace_all(&shown, "").into_owned();
    shown = disp_comment_re().replace_all(&shown, "").into_owned();
    shown = disp_sep_start_re().replace_all(&shown, "").into_owned();
    shown = disp_sep_multi_re().replace_all(&shown, " ; ").into_owned();
    shown = disp_spaces_re().replace_all(&shown, " ").into_owned();
    let shown = disp_newline_re().replace_all(&shown, "  \u{00b7}  ");
    let mut shown = java_trim(&shown).to_string();
    let len = shown.encode_utf16().count();
    if len > 280 {
        let head = utf16_slice(&shown, 0, 220);
        let tail = utf16_slice(&shown, len - 52, len);
        shown = format!("{} ... {}", java_trim(&head), java_trim(&tail));
    }
    if shown.is_empty() {
        first_line(command)
    } else {
        Ok(shown)
    }
}

/// Port of `firstLine` (`app-src/src/com/aissistant/app/runtime/CommandText.java:112`).
pub fn first_line(text: Option<String>) -> Result<String, String> {
    let Some(raw) = text else {
        return Ok(String::new());
    };
    let first = raw.split('\n').next().unwrap_or("");
    let line = java_trim(first);
    if line.encode_utf16().count() > 60 {
        Ok(format!("{}\u{2026}", utf16_slice(line, 0, 60)))
    } else {
        Ok(line.to_string())
    }
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "extractCommands" => {
            let out = extract_commands(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "stripFences" => {
            let out = strip_fences(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "display" => {
            let out = display(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "firstLine" => {
            let out = first_line(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

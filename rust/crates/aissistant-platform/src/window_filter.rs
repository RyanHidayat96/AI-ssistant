//! Accessibility dump self-overlay filtering.

use serde_json::Value;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn split_crlf(raw: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let bytes = raw.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\r' && i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
            out.push(&raw[start..i]);
            i += 2;
            start = i;
        } else if bytes[i] == b'\n' {
            out.push(&raw[start..i]);
            i += 1;
            start = i;
        } else {
            i += 1;
        }
    }
    out.push(&raw[start..]);
    out
}

fn is_window_header(line: &str) -> bool {
    let t = java_trim(line).to_lowercase();
    t.starts_with("window #")
        || t.starts_with("window{")
        || t.starts_with("windowhandle")
        || t.starts_with("window handle")
        || t.starts_with("input window")
}

fn is_own_surface_line(lower: &str, package_marker: &str) -> bool {
    if !lower.contains(package_marker) {
        return false;
    }
    lower.contains("sys2038")
        || lower.contains("window")
        || lower.contains("overlay")
        || lower.contains("touchable")
        || lower.contains("focus")
        || lower.contains("input")
}

fn is_surface_detail(lower: &str) -> bool {
    lower.contains("touchableregion")
        || lower.contains("frame=")
        || lower.contains("alpha=")
        || lower.contains("owneruid")
        || lower.contains("visible")
        || lower.contains("focus")
        || lower.contains("inputconfig")
        || lower.contains("layoutparams")
        || lower.contains("type=")
}

fn starts_indented(line: &str) -> bool {
    line.starts_with(' ') || line.starts_with('\t')
}

fn append_block(kept: &mut String, block: &str, discard: bool) {
    if !discard && !block.is_empty() {
        if !kept.is_empty() {
            kept.push('\n');
        }
        kept.push_str(block);
    }
}

fn append_line(out: &mut String, line: &str) {
    if !out.is_empty() {
        out.push('\n');
    }
    out.push_str(line);
}

/// Port of `hideSelfOverlays` (`app-src/src/com/aissistant/app/AgentWindowFilter.java:13`).
pub fn hide_self_overlays(
    raw: Option<String>,
    package_name: Option<String>,
) -> Result<String, String> {
    let (Some(raw_str), Some(pkg)) = (raw.as_deref(), package_name.as_deref()) else {
        return Ok(raw.unwrap_or_default());
    };
    if raw_str.is_empty() || pkg.is_empty() {
        return Ok(raw_str.to_string());
    }
    let package_marker = pkg.to_lowercase();
    let mut kept = String::with_capacity(raw_str.len());
    let mut window_block = String::new();
    let mut in_window_block = false;
    let mut own_window_block = false;
    let mut loose_surface_fields = 0usize;

    for line in split_crlf(raw_str) {
        if is_window_header(line) {
            append_block(&mut kept, &window_block, own_window_block);
            window_block.clear();
            in_window_block = true;
            own_window_block = false;
        }

        let lower = line.to_lowercase();
        if in_window_block {
            if lower.contains(&package_marker) {
                own_window_block = true;
            }
            append_line(&mut window_block, line);
            continue;
        }

        if is_own_surface_line(&lower, &package_marker) {
            loose_surface_fields = 12;
            continue;
        }
        if loose_surface_fields > 0 && starts_indented(line) && is_surface_detail(&lower) {
            loose_surface_fields -= 1;
            continue;
        }
        loose_surface_fields = 0;
        append_line(&mut kept, line);
    }
    append_block(&mut kept, &window_block, own_window_block);
    Ok(kept)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "hideSelfOverlays" => {
            let out = hide_self_overlays(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strips_self_windows_keeps_target() {
        let dump = "Window #1 Window{abc u0 com.aissistant.app}\n  type=2038\nWindow #2 Window{def u0 com.target.app}\n  mCurrentFocus=true";
        let filtered =
            hide_self_overlays(Some(dump.into()), Some("com.aissistant.app".into())).unwrap();
        assert!(!filtered.contains("com.aissistant.app"));
        assert!(filtered.contains("com.target.app"));
    }
}

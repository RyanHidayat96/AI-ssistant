//! The Rust port of `app-src/src/com/aissistant/app/RootShell.java`.

#![forbid(unsafe_code)]

const MAX_OUT: usize = 48 * 1024;

fn utf16_slice(s: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().collect();
    let s_idx = start.min(units.len());
    let e_idx = end.min(units.len()).max(s_idx);
    String::from_utf16_lossy(&units[s_idx..e_idx])
}

/// Port of `posixQuote` (`app-src/src/com/aissistant/app/RootShell.java:67`).
pub fn posix_quote(s: Option<String>) -> Result<String, String> {
    let body = s.as_deref().unwrap_or("").replace('\'', "'\\''");
    Ok(format!("'{body}'"))
}

/// Port of `wrapSpawnCommand` (`app-src/src/com/aissistant/app/RootShell.java:71`).
pub fn wrap_spawn_command(
    pg_file: Option<String>,
    script: Option<String>,
) -> Result<String, String> {
    let inner = format!(
        "echo $$ > {}; {}",
        pg_file.as_deref().unwrap_or(""),
        script.as_deref().unwrap_or("")
    );
    Ok(format!("setsid sh -c {}", posix_quote(Some(inner))?))
}

/// Port of `wrapPersistentCommand` (`app-src/src/com/aissistant/app/RootShell.java:75`).
pub fn wrap_persistent_command(
    script: Option<String>,
    marker: Option<String>,
    id: Option<String>,
) -> Result<String, String> {
    Ok(format!(
        "(\n{}\n) < /dev/null 2>&1; printf '\\n{}{}_%s\\n' \"$?\"\n",
        script.as_deref().unwrap_or(""),
        marker.as_deref().unwrap_or(""),
        id.as_deref().unwrap_or("")
    ))
}

/// Port of `parseExitMarkerCode` (`app-src/src/com/aissistant/app/RootShell.java:80`).
pub fn parse_exit_marker_code(
    line: Option<String>,
    marker_prefix: Option<String>,
) -> Result<i64, String> {
    let (Some(l), Some(prefix)) = (line.as_deref(), marker_prefix.as_deref()) else {
        return Ok(-1);
    };
    let Some(rest) = l.strip_prefix(prefix) else {
        return Ok(-1);
    };
    let trimmed = rest.trim_matches(|c: char| c <= '\u{0020}');
    Ok(trimmed.parse::<i32>().map(i64::from).unwrap_or(-1))
}

/// Port of `isRootUnavailableOutput` (`app-src/src/com/aissistant/app/RootShell.java:257`).
pub fn is_root_unavailable_output(output: Option<String>) -> Result<bool, String> {
    let Some(raw) = output else {
        return Ok(true);
    };
    let low = raw.to_lowercase();
    Ok(low.contains("root shell unavailable")
        || low.contains("su: not found")
        || (low.contains("permission denied") && low.contains("su")))
}

/// Port of `trimOutput` (`app-src/src/com/aissistant/app/RootShell.java:382`).
pub fn trim_output(s: Option<String>) -> Result<String, String> {
    let Some(raw) = s else {
        return Ok(String::new());
    };
    if raw.encode_utf16().count() <= MAX_OUT {
        Ok(raw)
    } else {
        Ok(format!(
            "{}\n[output truncated]",
            utf16_slice(&raw, 0, MAX_OUT)
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn root_shell_wrappers_match_java() {
        assert_eq!(posix_quote(Some("a'b".into())).unwrap(), "'a'\\''b'");
        assert_eq!(
            parse_exit_marker_code(Some("__AISS_RC_1_0  ".into()), Some("__AISS_RC_1_".into()))
                .unwrap(),
            0
        );
        assert_eq!(
            parse_exit_marker_code(Some("bad".into()), Some("__AISS_RC_1_".into())).unwrap(),
            -1
        );
        assert!(is_root_unavailable_output(Some("su: not found".into())).unwrap());
    }
}

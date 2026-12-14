//! REA target invocation adapter helpers.

use serde_json::Value;

/// Port of `launchesTargetApp` (`app-src/src/com/aissistant/app/rea/adapter/ReaToolAdapter.java:99`).
pub fn launches_target_app(raw_tool: Option<String>) -> Result<bool, String> {
    let Some(raw) = raw_tool else {
        return Ok(false);
    };
    let s = raw.trim_matches(|c: char| c <= '\u{0020}');
    let norm = if let Some(rest) = s.strip_prefix("mcp__rea__") {
        rest
    } else if let Some(rest) = s.strip_prefix("rea_") {
        rest
    } else {
        s
    };
    Ok(norm == "start_adb_activity")
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "launchesTargetApp" => {
            let out = launches_target_app(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn launches_target_app_variants() {
        assert!(launches_target_app(Some("start_adb_activity".to_string())).unwrap());
        assert!(launches_target_app(Some("rea_start_adb_activity".to_string())).unwrap());
        assert!(launches_target_app(Some("  mcp__rea__start_adb_activity ".to_string())).unwrap());
        assert!(!launches_target_app(Some("stop_adb_app".to_string())).unwrap());
        assert!(!launches_target_app(None).unwrap());
    }
}

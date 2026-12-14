//! Unified dispatcher entry for `ui-markdown-inline-rs`.

use serde_json::{Value, json};

pub mod port;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "parseInline" => {
            let line: Option<String> = arg(args, 0)?;
            Ok(Value::String(port::parse_inline_markdown(line)?))
        }
        "categorizeWithOffsets" => {
            let session_ms: i64 = arg(args, 0)?;
            let session_off: i32 = arg(args, 1)?;
            let ref_ms: i64 = arg(args, 2)?;
            let ref_off: i32 = arg(args, 3)?;
            Ok(Value::String(port::categorize_with_offsets(
                session_ms,
                session_off,
                ref_ms,
                ref_off,
            )?))
        }
        "groupSessions" => {
            let sessions_json: Option<String> = arg(args, 0)?;
            let ref_ms: i64 = arg(args, 1)?;
            let ref_off: i32 = arg(args, 2)?;
            Ok(Value::String(port::group_sessions_json(
                sessions_json,
                ref_ms,
                ref_off,
            )?))
        }
        "filterSessions" => {
            let sessions_json: Option<String> = arg(args, 0)?;
            let query: Option<String> = arg(args, 1)?;
            Ok(Value::String(port::filter_sessions_json(
                sessions_json,
                query,
            )?))
        }
        "parseSessionItem" => {
            let session_json: Option<String> = arg(args, 0)?;
            let active_id: Option<String> = arg(args, 1)?;
            Ok(Value::String(port::parse_session_item_json(
                session_json,
                active_id,
            )?))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

/// Runs `name` on the JSON array `args`; never unwinds into the caller.
pub fn call_json(name: &str, args: &str) -> String {
    let result = std::panic::catch_unwind(|| {
        let args: Vec<Value> = serde_json::from_str(args).map_err(|e| e.to_string())?;
        dispatch(name, &args)
    });
    match result {
        Ok(Ok(value)) => json!({"ok": value}),
        Ok(Err(message)) => json!({"error": message}),
        Err(panic) => {
            let message = panic
                .downcast_ref::<&str>()
                .map(ToString::to_string)
                .or_else(|| panic.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "panic".into());
            json!({"panic": message})
        }
    }
    .to_string()
}

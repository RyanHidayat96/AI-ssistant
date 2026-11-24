//! Crate entrypoint & JSON dispatcher for `markdown-ast-rs`.

use serde_json::{Value, json};

pub mod port;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "parseBlocksJson" => {
            let out = port::parse_blocks_json(arg(args, 0)?)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
        }
        "highlightCodeJson" => {
            let out = port::highlight_code_json(arg(args, 0)?, arg(args, 1)?)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
        }
        "formatThinkingDuration" => {
            let out = port::format_thinking_duration(arg(args, 0)?, arg(args, 1)?)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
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

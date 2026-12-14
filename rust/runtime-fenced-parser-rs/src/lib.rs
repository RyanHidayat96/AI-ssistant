//! Unified dispatcher entry for `runtime-fenced-parser-rs`.

use serde_json::{Value, json};

pub mod fenced;
pub mod presentation;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "isKnownTool" => {
            let tool: Option<String> = arg(args, 0)?;
            Ok(Value::Bool(fenced::is_known_tool(tool)))
        }
        "extractToolCalls" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::String(fenced::extract_tool_calls(text)?))
        }
        "stripToolFences" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::String(fenced::strip_tool_fences(text)?))
        }
        "isInternalRuntimeDirective" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::Bool(presentation::is_internal_runtime_directive(
                text,
            )))
        }
        "looksLikeUnifiedDiff" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::Bool(presentation::looks_like_unified_diff(text)))
        }
        "countDiffLines" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::count_diff_lines_json(text)))
        }
        "extractDiffBody" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::extract_diff_body(text)))
        }
        "basenameOf" => {
            let path: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::basename_of(path)))
        }
        "shortenAndroidPaths" => {
            let text: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::shorten_android_paths(text)))
        }
        "summarizeShell" => {
            let cmd: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::summarize_shell_json(cmd)))
        }
        "humanizeReaOp" => {
            let op: Option<String> = arg(args, 0)?;
            let prog: bool = arg(args, 1)?;
            Ok(Value::String(presentation::humanize_rea_op(op, prog)))
        }
        "inFlightLabel" => {
            let tool_name: Option<String> = arg(args, 0)?;
            let args_json: Option<String> = arg(args, 1)?;
            Ok(Value::String(presentation::in_flight_label(
                tool_name, args_json,
            )))
        }
        "fromToolCall" => {
            let tool_name: Option<String> = arg(args, 0)?;
            let args_json: Option<String> = arg(args, 1)?;
            let raw_result: Option<String> = arg(args, 2)?;
            let duration_ms: i64 = arg(args, 3)?;
            Ok(Value::String(presentation::from_tool_call_json(
                tool_name,
                args_json,
                raw_result,
                duration_ms,
            )?))
        }
        "fromBubbleJson" => {
            let bubble_json: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::from_bubble_json(bubble_json)?))
        }
        "durationLabel" => {
            let duration_ms: i64 = arg(args, 0)?;
            Ok(Value::String(presentation::format_duration_label(
                duration_ms,
            )))
        }
        "inlineOutputSnippet" => {
            let raw: Option<String> = arg(args, 0)?;
            let max_lines: i32 = arg(args, 1)?;
            let max_chars: i32 = arg(args, 2)?;
            Ok(Value::String(presentation::inline_output_snippet(
                raw, max_lines, max_chars,
            )))
        }
        "inspectBody" => {
            let entry_json: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::inspect_body_from_entry(
                entry_json,
            )?))
        }
        "compactRowLabel" => {
            let entry_json: Option<String> = arg(args, 0)?;
            Ok(Value::String(presentation::compact_row_label_from_entry(
                entry_json,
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

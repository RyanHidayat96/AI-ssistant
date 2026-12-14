//! Unified dispatcher entry for `runtime-router-rs`.

use serde_json::{Value, json};

pub mod compactor;
pub mod doom_loop;
pub mod router;
pub mod run_guard;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "classifyTier" => {
            let m: Option<String> = arg(args, 0)?;
            let p: Option<String> = arg(args, 1)?;
            Ok(Value::String(router::classify_tier(m, p)))
        }
        "classifyIntent" => {
            let t: Option<String> = arg(args, 0)?;
            let mode: Option<String> = arg(args, 1)?;
            let att: bool = arg(args, 2)?;
            Ok(Value::String(router::classify_intent(t, mode, att)))
        }
        "classifyAgentMode" => {
            let t: Option<String> = arg(args, 0)?;
            let mode: Option<String> = arg(args, 1)?;
            Ok(Value::String(router::classify_agent_mode(t, mode)))
        }
        "classifyFamily" => {
            let m: Option<String> = arg(args, 0)?;
            Ok(Value::String(router::classify_family(m)))
        }
        "familyCalibrationHint" => {
            let f: Option<String> = arg(args, 0)?;
            Ok(Value::String(router::family_calibration_hint(f)))
        }
        "resolve" => {
            let m: Option<String> = arg(args, 0)?;
            let p: Option<String> = arg(args, 1)?;
            let t: Option<String> = arg(args, 2)?;
            let mode: Option<String> = arg(args, 3)?;
            let att: bool = arg(args, 4)?;
            let warm: bool = arg(args, 5)?;
            let ctx: i32 = arg(args, 6)?;
            Ok(Value::String(router::resolve_json(
                m, p, t, mode, att, warm, ctx,
            )))
        }
        "doomLoopSignature" => {
            let tool: Option<String> = arg(args, 0)?;
            let a: Option<String> = arg(args, 1)?;
            Ok(Value::String(doom_loop::signature(tool, a)))
        }
        "doomLoopRecord" => {
            let thr: i32 = arg(args, 0)?;
            let last_sig: Option<String> = arg(args, 1)?;
            let count: i32 = arg(args, 2)?;
            let tool: Option<String> = arg(args, 3)?;
            let a: Option<String> = arg(args, 4)?;
            Ok(Value::String(doom_loop::record_step(
                thr, last_sig, count, tool, a,
            )))
        }
        "compactorCharCount" => {
            let msgs: Option<String> = arg(args, 0)?;
            Ok(Value::from(compactor::calculate_char_count(msgs)))
        }
        "compactorPrune" => {
            let msgs: Option<String> = arg(args, 0)?;
            let protect: i32 = arg(args, 1)?;
            Ok(Value::String(compactor::prune_old_tool_outputs(
                msgs, protect,
            )?))
        }
        "compactorCompact" => {
            let payload: Option<String> = arg(args, 0)?;
            Ok(Value::String(compactor::compact_json(payload)?))
        }
        "runGuardNew" => Ok(Value::from(run_guard::guard_new())),
        "runGuardReset" => {
            let h: i64 = arg(args, 0)?;
            run_guard::guard_reset(h);
            Ok(Value::Null)
        }
        "runGuardReportOnly" => {
            let h: i64 = arg(args, 0)?;
            Ok(Value::Bool(run_guard::guard_report_only(h)))
        }
        "runGuardObserve" => {
            let h: i64 = arg(args, 0)?;
            let act: Option<String> = arg(args, 1)?;
            let out: Option<String> = arg(args, 2)?;
            let now: i64 = arg(args, 3)?;
            Ok(Value::String(run_guard::guard_observe(h, act, out, now)))
        }
        "runGuardStalledJobWaitRedirect" => {
            let h: i64 = arg(args, 0)?;
            let act: Option<String> = arg(args, 1)?;
            Ok(Value::String(run_guard::guard_stalled_job_wait_redirect(
                h, act,
            )))
        }
        "runGuardBackgroundJobPollRedirect" => {
            let h: i64 = arg(args, 0)?;
            let act: Option<String> = arg(args, 1)?;
            Ok(Value::String(
                run_guard::guard_background_job_poll_redirect(h, act),
            ))
        }
        "runGuardEmptyEvidenceRedirect" => {
            let h: i64 = arg(args, 0)?;
            let act: Option<String> = arg(args, 1)?;
            Ok(Value::String(run_guard::guard_empty_evidence_redirect(
                h, act,
            )))
        }
        "runGuardReAskRedirect" => {
            let h: i64 = arg(args, 0)?;
            let act: Option<String> = arg(args, 1)?;
            Ok(Value::String(run_guard::guard_re_ask_redirect(h, act)))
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

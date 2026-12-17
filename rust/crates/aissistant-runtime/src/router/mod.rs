//! Execution routing, context compaction, doom-loop detection, and run guards.

use serde_json::Value;

pub mod compactor;
pub mod doom_loop;
pub mod engine;
pub mod run_guard;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "classifyTier" => {
            let m: Option<String> = crate::codec::arg(args, 0)?;
            let p: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(engine::classify_tier(m, p)))
        }
        "classifyIntent" => {
            let t: Option<String> = crate::codec::arg(args, 0)?;
            let mode: Option<String> = crate::codec::arg(args, 1)?;
            let att: bool = crate::codec::arg(args, 2)?;
            let has_ws = args.get(3).and_then(Value::as_bool).unwrap_or(false);
            Ok(Value::String(engine::classify_intent_with_workspace(
                t, mode, att, has_ws,
            )))
        }
        "classifyAgentMode" => {
            let t: Option<String> = crate::codec::arg(args, 0)?;
            let mode: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(engine::classify_agent_mode(t, mode)))
        }
        "classifyFamily" => {
            let m: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(engine::classify_family(m)))
        }
        "familyCalibrationHint" => {
            let f: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(engine::family_calibration_hint(f)))
        }
        "resolve" => {
            let m: Option<String> = crate::codec::arg(args, 0)?;
            let p: Option<String> = crate::codec::arg(args, 1)?;
            let t: Option<String> = crate::codec::arg(args, 2)?;
            let mode: Option<String> = crate::codec::arg(args, 3)?;
            let att: bool = crate::codec::arg(args, 4)?;
            let warm: bool = crate::codec::arg(args, 5)?;
            let ctx: i32 = crate::codec::arg(args, 6)?;
            let has_ws = args.get(7).and_then(Value::as_bool).unwrap_or(false);
            Ok(Value::String(engine::resolve_json_with_workspace(
                m, p, t, mode, att, warm, ctx, has_ws,
            )))
        }
        "doomLoopSignature" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let a: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(doom_loop::signature(tool, a)))
        }
        "doomLoopRecord" => {
            let thr: i32 = crate::codec::arg(args, 0)?;
            let last_sig: Option<String> = crate::codec::arg(args, 1)?;
            let count: i32 = crate::codec::arg(args, 2)?;
            let tool: Option<String> = crate::codec::arg(args, 3)?;
            let a: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(doom_loop::record_step(
                thr, last_sig, count, tool, a,
            )))
        }
        "doomLoopRecordHistory" => {
            let thr: i32 = crate::codec::arg(args, 0)?;
            let hist: Option<String> = crate::codec::arg(args, 1)?;
            let tool: Option<String> = crate::codec::arg(args, 2)?;
            let a: Option<String> = crate::codec::arg(args, 3)?;
            let kind: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(doom_loop::record_history_step(
                thr, hist, tool, a, kind,
            )))
        }
        "compactorCharCount" => {
            let msgs: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(compactor::calculate_char_count(msgs)))
        }
        "compactorPrune" => {
            let msgs: Option<String> = crate::codec::arg(args, 0)?;
            let protect: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(compactor::prune_old_tool_outputs(
                msgs, protect,
            )?))
        }
        "compactorCompact" => {
            let payload: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(compactor::compact_json(payload)?))
        }
        "runGuardNew" => Ok(Value::from(run_guard::guard_new())),
        "runGuardReset" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            run_guard::guard_reset(h);
            Ok(Value::Null)
        }
        "runGuardReportOnly" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(run_guard::guard_report_only(h)))
        }
        "runGuardObserve" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let act: Option<String> = crate::codec::arg(args, 1)?;
            let out: Option<String> = crate::codec::arg(args, 2)?;
            let now: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(run_guard::guard_observe(h, act, out, now)))
        }
        "runGuardStalledJobWaitRedirect" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let act: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(run_guard::guard_stalled_job_wait_redirect(
                h, act,
            )))
        }
        "runGuardBackgroundJobPollRedirect" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let act: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                run_guard::guard_background_job_poll_redirect(h, act),
            ))
        }
        "runGuardEmptyEvidenceRedirect" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let act: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(run_guard::guard_empty_evidence_redirect(
                h, act,
            )))
        }
        "runGuardReAskRedirect" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let act: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(run_guard::guard_re_ask_redirect(h, act)))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

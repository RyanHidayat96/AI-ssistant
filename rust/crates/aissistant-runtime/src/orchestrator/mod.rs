//! Run activity summaries, stream cursor, composer intent queue, outcome ledger, and live stream buffering.

use serde_json::Value;

pub mod activity;
pub mod cursor;
pub mod intent_queue;
pub mod outcome;
pub mod stream;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "activityCount" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(activity::count(b, from, to)))
        }
        "activityRecentProgress" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            let max: i32 = crate::codec::arg(args, 3)?;
            Ok(Value::String(activity::recent_progress_texts(
                b, from, to, max,
            )))
        }
        "activityRecentDistinctProgress" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            let max: i32 = crate::codec::arg(args, 3)?;
            Ok(Value::String(activity::recent_distinct_progress_texts(
                b, from, to, max,
            )))
        }
        "activityLastCommand" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(activity::last_command_text(b, from, to)))
        }
        "activityFinalResponseIndex" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::from(activity::final_response_index(b, from, to)))
        }
        "activityChangedFiles" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            let max: i32 = crate::codec::arg(args, 3)?;
            Ok(Value::String(activity::changed_files(b, from, to, max)))
        }
        "activityToolGroup" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let cnt: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(activity::tool_group(b, from, cnt)))
        }
        "activityWarningCount" => {
            let b: Option<String> = crate::codec::arg(args, 0)?;
            let from: i32 = crate::codec::arg(args, 1)?;
            let to: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::from(activity::warning_count(b, from, to)))
        }
        "activityElapsedLabel" => {
            let s: i64 = crate::codec::arg(args, 0)?;
            let e: i64 = crate::codec::arg(args, 1)?;
            let n: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(activity::elapsed_label(s, e, n)))
        }
        "activityIsCollapsedRole" => {
            let role: Option<String> = crate::codec::arg(args, 0)?;
            let outcome: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::Bool(activity::is_collapsed_activity_role(
                role, outcome,
            )))
        }
        "outcomeLedgerNew" => {
            let goal: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(outcome::ledger_new(goal)))
        }
        "outcomeLedgerSetGoal" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let goal: Option<String> = crate::codec::arg(args, 1)?;
            outcome::ledger_set_goal(h, goal);
            Ok(Value::Null)
        }
        "outcomeLedgerBlockDuplicate" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tname: Option<String> = crate::codec::arg(args, 1)?;
            let ajson: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(outcome::ledger_block_duplicate(
                h, tname, ajson,
            )))
        }
        "outcomeLedgerRecord" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tname: Option<String> = crate::codec::arg(args, 1)?;
            let ajson: Option<String> = crate::codec::arg(args, 2)?;
            let res: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(outcome::ledger_record(h, tname, ajson, res)))
        }
        "extractThinking" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let standalone: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(stream::extract_thinking_json(
                raw, standalone,
            )))
        }
        "streamBufferNew" => Ok(Value::from(stream::buffer_new())),
        "streamBufferBeginAttempt" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let now: i64 = crate::codec::arg(args, 1)?;
            stream::buffer_begin_attempt(h, now);
            Ok(Value::Null)
        }
        "streamBufferOnDelta" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let content: Option<String> = crate::codec::arg(args, 1)?;
            let reasoning: Option<String> = crate::codec::arg(args, 2)?;
            let now: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(stream::buffer_on_delta(
                h, content, reasoning, now,
            )))
        }
        "streamBufferRawContent" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(stream::buffer_raw_content(h)))
        }
        "streamBufferIsRefusalSuspected" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(stream::buffer_is_refusal_suspected(h)))
        }
        "streamBufferFinish" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let now: i64 = crate::codec::arg(args, 1)?;
            Ok(Value::String(stream::buffer_finish(h, now)))
        }
        "cursorObserve" => {
            let ep: i64 = crate::codec::arg(args, 0)?;
            let ack: i64 = crate::codec::arg(args, 1)?;
            let iep: i64 = crate::codec::arg(args, 2)?;
            let iseq: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(cursor::observe(ep, ack, iep, iseq)))
        }
        "cursorCommitLocal" => {
            let ep: i64 = crate::codec::arg(args, 0)?;
            let ack: i64 = crate::codec::arg(args, 1)?;
            let lep: i64 = crate::codec::arg(args, 2)?;
            let lseq: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(cursor::commit_local(ep, ack, lep, lseq)))
        }
        "queueEnqueue" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            let intent: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(intent_queue::enqueue(ent, intent)))
        }
        "queueDispatch" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            let iid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(intent_queue::dispatch(ent, iid)))
        }
        "queueDispatchNext" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(intent_queue::dispatch_next(ent)))
        }
        "queueTransition" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            let iid: Option<String> = crate::codec::arg(args, 1)?;
            let st: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(intent_queue::transition(ent, iid, st)))
        }
        "queueRecoverInFlight" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(intent_queue::recover_in_flight(ent)))
        }
        "queueQueuedCount" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(intent_queue::queued_count(ent)))
        }
        "queueCancelPending" => {
            let ent: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(intent_queue::cancel_pending(ent)))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

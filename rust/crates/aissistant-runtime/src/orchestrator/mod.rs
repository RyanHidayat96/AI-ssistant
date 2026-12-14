//! Run activity summaries, stream cursor, composer intent queue, outcome ledger, and live stream buffering.

use serde_json::Value;

pub mod activity;
pub mod coordinator;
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
        "coordNew" => Ok(Value::from(coordinator::coord_new())),
        "coordAttachRepo" => {
            coordinator::coord_attach_repo(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            );
            Ok(Value::Null)
        }
        "coordSetLedgerEnabled" => {
            coordinator::coord_set_ledger_enabled(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            );
            Ok(Value::Null)
        }
        "coordSetQueueEnabled" => {
            coordinator::coord_set_queue_enabled(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            );
            Ok(Value::Null)
        }
        "coordQueueEnabled" => Ok(Value::Bool(coordinator::coord_queue_enabled(
            crate::codec::arg(args, 0)?,
        ))),
        "coordCurrentRecord" => Ok(Value::String(coordinator::coord_current_record(
            crate::codec::arg(args, 0)?,
        ))),
        "coordBegin" => Ok(Value::Bool(coordinator::coord_begin(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
            crate::codec::arg(args, 5)?,
            crate::codec::arg(args, 6)?,
        ))),
        "coordRestore" => Ok(Value::String(coordinator::coord_restore(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "coordBeginTurn" => {
            coordinator::coord_begin_turn(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            );
            Ok(Value::Null)
        }
        "coordPersistStepState" => {
            coordinator::coord_persist_step_state(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            );
            Ok(Value::Null)
        }
        "coordMarkEffectPending" => {
            coordinator::coord_mark_effect_pending(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            );
            Ok(Value::Null)
        }
        "coordCompleteEffectAttempt" => {
            coordinator::coord_complete_effect_attempt(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            );
            Ok(Value::Null)
        }
        "coordUpdatePlan" => {
            coordinator::coord_update_plan(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            );
            Ok(Value::Null)
        }
        "coordCompleteActivePlanStepFromEvidence" => Ok(Value::Bool(
            coordinator::coord_complete_active_plan_step_from_evidence(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            ),
        )),
        "coordRecordEvent" => {
            coordinator::coord_record_event(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
                crate::codec::arg(args, 4)?,
                crate::codec::arg(args, 5)?,
                crate::codec::arg(args, 6)?,
                crate::codec::arg(args, 7)?,
                crate::codec::arg(args, 8)?,
                crate::codec::arg(args, 9)?,
            );
            Ok(Value::Null)
        }
        "coordRecordToolInvocation" => {
            coordinator::coord_record_tool_invocation(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
                crate::codec::arg(args, 4)?,
            );
            Ok(Value::Null)
        }
        "coordHasExecutedIdempotentTool" => Ok(Value::Bool(
            coordinator::coord_has_executed_idempotent_tool(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            ),
        )),
        "coordRecordEvidence" => {
            coordinator::coord_record_evidence(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            );
            Ok(Value::Null)
        }
        "coordUpdateRecovery" => {
            coordinator::coord_update_recovery(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            );
            Ok(Value::Null)
        }
        "coordUpdateTargetLease" => {
            coordinator::coord_update_target_lease(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            );
            Ok(Value::Null)
        }
        "coordIngestStreamEvent" => Ok(Value::String(coordinator::coord_ingest_stream_event(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        ))),
        "coordFinish" => {
            coordinator::coord_finish(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            );
            Ok(Value::Null)
        }
        "coordReset" => {
            coordinator::coord_reset(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "coordActive" => Ok(Value::Bool(coordinator::coord_active(crate::codec::arg(
            args, 0,
        )?))),
        "coordLifecycleState" => Ok(Value::String(coordinator::coord_lifecycle_state(
            crate::codec::arg(args, 0)?,
        ))),
        "coordExpectedStreamSequence" => Ok(Value::from(
            coordinator::coord_expected_stream_sequence(crate::codec::arg(args, 0)?),
        )),
        "coordDirectEnqueue" => Ok(Value::Bool(coordinator::coord_direct_enqueue(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        ))),
        "coordDirectGet" => Ok(Value::String(coordinator::coord_direct_get(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "coordDirectFirst" => Ok(Value::String(coordinator::coord_direct_first(
            crate::codec::arg(args, 0)?,
        ))),
        "coordDirectContains" => Ok(Value::Bool(coordinator::coord_direct_contains(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "coordDirectRemove" => Ok(Value::Bool(coordinator::coord_direct_remove(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "coordDirectClear" => Ok(Value::from(coordinator::coord_direct_clear(
            crate::codec::arg(args, 0)?,
        ))),
        _ => Err(format!("no function `{name}`")),
    }
}

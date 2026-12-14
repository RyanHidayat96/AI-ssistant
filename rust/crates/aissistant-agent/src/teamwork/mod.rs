//! Multi-agent teamwork board, role policy, and teammate prompt builders.

use serde_json::Value;

pub mod board;
pub mod policy;
pub mod prompts;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "buildExplorePrompt" => {
            let hint: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(prompts::build_explore_prompt(hint)))
        }
        "buildTeammateSystemPrompt" => {
            let ro: bool = crate::codec::arg(args, 0)?;
            Ok(Value::String(prompts::build_teammate_system_prompt(ro)))
        }
        "buildTeammateInitialUserMessage" => {
            let n: Option<String> = crate::codec::arg(args, 0)?;
            let r: Option<String> = crate::codec::arg(args, 1)?;
            let b: Option<String> = crate::codec::arg(args, 2)?;
            let bs: Option<String> = crate::codec::arg(args, 3)?;
            let ic: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(prompts::build_teammate_initial_user_message(
                n, r, b, bs, ic,
            )))
        }
        "buildTeammatePrompt" => {
            let n: Option<String> = crate::codec::arg(args, 0)?;
            let r: Option<String> = crate::codec::arg(args, 1)?;
            let b: Option<String> = crate::codec::arg(args, 2)?;
            let bs: Option<String> = crate::codec::arg(args, 3)?;
            let ro: bool = crate::codec::arg(args, 4)?;
            Ok(Value::String(prompts::build_teammate_prompt(
                n, r, b, bs, ro,
            )))
        }
        "boardNew" => {
            let wd: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(board::board_new(wd)))
        }
        "boardCreateTask" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let title: Option<String> = crate::codec::arg(args, 1)?;
            let desc: Option<String> = crate::codec::arg(args, 2)?;
            let deps: Option<String> = crate::codec::arg(args, 3)?;
            let scopes: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(board::board_create_task(
                h, title, desc, deps, scopes,
            )))
        }
        "boardUpdateTask" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tid: Option<String> = crate::codec::arg(args, 1)?;
            let owner: Option<String> = crate::codec::arg(args, 2)?;
            let status: Option<String> = crate::codec::arg(args, 3)?;
            let res: Option<String> = crate::codec::arg(args, 4)?;
            let exp_ver: i32 = crate::codec::arg(args, 5)?;
            Ok(Value::String(board::board_update_task(
                h, tid, owner, status, res, exp_ver,
            )))
        }
        "boardApplyAction" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let payload: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(board::board_apply_action(h, payload)))
        }
        "boardGetTask" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(board::board_get_task(h, tid)))
        }
        "boardIsTaskReady" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::Bool(board::board_is_task_ready(h, tid)))
        }
        "boardWriteScopeWarnings" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let tid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(board::board_write_scope_warnings(h, tid)))
        }
        "boardPostMessage" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let from: Option<String> = crate::codec::arg(args, 1)?;
            let to: Option<String> = crate::codec::arg(args, 2)?;
            let body: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(board::board_post_message(h, from, to, body)))
        }
        "boardReadMessages" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let rec: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(board::board_read_messages(h, rec)))
        }
        "boardListTasks" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(board::board_list_tasks(h)))
        }
        "boardRenderFilteredSummary" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let payload: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(board::board_render_filtered_summary(
                h, payload,
            )))
        }
        "normalizeRole" => {
            let r: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(policy::normalize_role(r)))
        }
        "validateSpawnArgs" => {
            let n: Option<String> = crate::codec::arg(args, 0)?;
            let b: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(policy::validate_spawn_args(n, b)))
        }
        "isBenignReadOnlyShell" => {
            let cmd: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(policy::is_benign_read_only_shell(cmd)))
        }
        "checkTeammateToolGuard" => {
            let ro: bool = crate::codec::arg(args, 0)?;
            let role: Option<String> = crate::codec::arg(args, 1)?;
            let tname: Option<String> = crate::codec::arg(args, 2)?;
            let ajson: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(policy::check_teammate_tool_guard(
                ro, role, tname, ajson,
            )))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

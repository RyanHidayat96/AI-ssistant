//! Session persistence, search, exports, run state, plan state, and model catalog data logic.

#![forbid(unsafe_code)]

pub mod attachments;
mod codec;
pub mod documents;
pub mod domain;
pub mod evidence;
pub mod local_models;
pub mod plan_step;
pub mod run_repo;
pub mod session_export;
pub mod session_log;
pub mod session_search;
pub mod workspace;

/// Dispatches `(module, fn_name, args_json)` to a data module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "attachments" => attachments::dispatch(fn_name, args),
        "documents" => documents::dispatch(fn_name, args),
        "evidence" => evidence::dispatch(fn_name, args),
        "plan_step" => plan_step::dispatch(fn_name, args),
        "run_repo" => run_repo::dispatch(fn_name, args),
        "session_export" => session_export::dispatch(fn_name, args),
        "session_log" => session_log::dispatch(fn_name, args),
        "session_search" => session_search::dispatch(fn_name, args),
        "domain" => domain::dispatch(fn_name, args),
        "local_models" => local_models::dispatch(fn_name, args),
        "workspace" => workspace::dispatch(fn_name, args),
        _ => Err(format!("unknown data module: {module}")),
    })
}

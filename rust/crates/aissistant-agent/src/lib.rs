//! Agent domain capabilities: tool definitions, memory, skills, prompts, branching, and teamwork.

#![forbid(unsafe_code)]

pub mod capability;
mod codec;
pub mod domain;
pub mod fast_ui;
pub mod teamwork;
pub mod ui_resolver;
pub mod ui_verify;

/// Dispatches `(module, fn_name, args_json)` to an agent module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "domain" => domain::dispatch(fn_name, args),
        "capability" => capability::dispatch(fn_name, args),
        "fast_ui" => fast_ui::dispatch(fn_name, args),
        "teamwork" => teamwork::dispatch(fn_name, args),
        "ui_resolver" => ui_resolver::dispatch(fn_name, args),
        "ui_verify" => ui_verify::dispatch(fn_name, args),
        _ => Err(format!("unknown agent module: {module}")),
    })
}

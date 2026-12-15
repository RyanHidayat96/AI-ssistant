//! Agent runtime orchestration: policy, boundaries, refusal controller, fenced calls, routing, and streaming.

#![forbid(unsafe_code)]

pub mod boundary;
mod codec;
pub mod command;
pub mod diagnostics;
pub mod fenced;
pub mod gates;
pub mod investigation;
pub mod orchestrator;
pub mod plan_card;
pub mod policy;
pub mod presentation;
pub mod refusal;
pub mod router;
pub mod step;

/// Dispatches `(module, fn_name, args_json)` to a runtime module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "boundary" => boundary::dispatch(fn_name, args),
        "policy" => policy::dispatch(fn_name, args),
        "refusal" => refusal::dispatch(fn_name, args),
        "command" => command::dispatch(fn_name, args),
        "step" => step::dispatch(fn_name, args),
        "investigation" => investigation::dispatch(fn_name, args),
        "plan_card" => plan_card::dispatch(fn_name, args),
        "diagnostics" => diagnostics::dispatch(fn_name, args),
        "fenced" => fenced::dispatch(fn_name, args),
        "presentation" => presentation::dispatch(fn_name, args),
        "router" => router::dispatch(fn_name, args),
        "orchestrator" => orchestrator::dispatch(fn_name, args),
        "gates" => gates::dispatch(fn_name, args),
        _ => Err(format!("unknown runtime module: {module}")),
    })
}

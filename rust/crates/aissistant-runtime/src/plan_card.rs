//! Plan and inspection summary card rendering.

use serde_json::Value;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

/// Port of `renderInspectCard` (`app-src/src/com/aissistant/app/runtime/PlanCardRenderer.java`).
pub fn render_inspect_card(
    tool_name: Option<String>,
    target: Option<String>,
    summary: Option<String>,
) -> Result<String, String> {
    let mut sb = String::new();
    let label = match tool_name.as_deref() {
        Some(t) => t.to_uppercase(),
        None => "TOOL".to_string(),
    };
    sb.push_str("🔬 **Inspect [");
    sb.push_str(&label);
    sb.push_str("]**");
    if let Some(t) = target.as_deref()
        && !t.is_empty()
    {
        sb.push_str(" `");
        sb.push_str(t);
        sb.push('`');
    }
    sb.push('\n');
    if let Some(s) = summary.as_deref()
        && !s.is_empty()
    {
        sb.push_str("> ");
        sb.push_str(&s.replace('\n', "\n> "));
    }
    Ok(java_trim(&sb).to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "renderInspectCard" => {
            let out = render_inspect_card(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

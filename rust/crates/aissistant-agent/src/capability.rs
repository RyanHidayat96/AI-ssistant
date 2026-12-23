//! Domain module `capability`.

use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;

const PAGE_SIZE: usize = 12;

fn ws_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").expect("valid whitespace regex"))
}

pub fn cap_overview(
    skill_count: i32,
    tool_count: i32,
    inspect_count: i32,
    downloaded_count: i32,
    has_root: bool,
    accessibility_ready: bool,
) -> Result<String, String> {
    let root_state = if has_root { "available" } else { "unavailable" };
    let a11y_state = if accessibility_ready {
        "ready"
    } else {
        "unavailable"
    };
    Ok(format!(
        "Capability catalog:\n\
         - skills: {skill_count} bundled guides, paged\n\
         - tools: {tool_count} built-in tool contracts, paged\n\
         - inspect: {inspect_count} registered inspection operations, paged\n\
         - downloaded: {downloaded_count} reusable local tool routes, paged\n\
         - device: root={root_state}, accessibility={a11y_state}\n\
         Core domains:\n\
         - UI Automation: Accessibility tree, fast multi-step driver, gestures, Unicode input, screenshots\n\
         - Android Shell & System: package lifecycle, logcat, dumpsys, settings, storage, root/sandbox shell\n\
         - Coding & Build: file editing, grep/glob search, testing, git diff/review, APK build/sign/install\n\
         - Package & Binary Inspection: APK/DEX metadata, class/method tracing, ELF/native disassembly, dynamic hooks\n\
         - Web & Research: search, documentation fetching, API/network diagnostics, source-linked synthesis\n\
         - Local GGUF & Multimodal: on-device CPU/OpenCL/Vulkan inference, vision screenshots, voice/STT\n\
         - Agent Teamwork: task board, parallel specialists, progress verification, checkpoints\n\
         Use list_capabilities with category and page. Example: {{\"category\":\"inspect\",\"page\":1}}."
    ))
}

pub fn cap_device(has_root: bool, accessibility_ready: bool) -> Result<String, String> {
    let root_state = if has_root { "available" } else { "unavailable" };
    let a11y_state = if accessibility_ready {
        "available"
    } else {
        "unavailable"
    };
    Ok(format!(
        "Device capabilities:\n\
         - root_shell: {root_state}\n\
         - accessibility_service: {a11y_state}\n\
         - local_storage: available\n\
         - network_reference: runtime-dependent\n\
         Availability is a current probe, not permission to assume an action succeeded."
    ))
}

pub fn cap_legacy_header(has_root: bool, accessibility_ready: bool) -> Result<String, String> {
    let root_state = if has_root { "available" } else { "unavailable" };
    let a11y_state = if accessibility_ready {
        "available"
    } else {
        "unavailable"
    };
    Ok(format!(
        "Capability catalog compatibility mode.\n\
         - root_shell: {root_state}\n\
         - accessibility_service: {a11y_state}\n\n"
    ))
}

pub fn cap_tool_rows(definitions_json: String) -> Result<Vec<String>, String> {
    let arr: Vec<Value> =
        serde_json::from_str(&definitions_json).map_err(|e| format!("definitionsJson: {e}"))?;
    let ws = ws_regex();
    let mut rows = Vec::with_capacity(arr.len());
    for item in arr {
        let Some(fn_obj) = item.get("function").and_then(Value::as_object) else {
            continue;
        };
        let name = fn_obj.get("name").and_then(Value::as_str).unwrap_or("tool");
        let raw_desc = fn_obj
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or("");
        let mut desc = ws.replace_all(raw_desc, " ").trim().to_string();
        if desc.chars().count() > 130 {
            let prefix: String = desc.chars().take(127).collect();
            desc = format!("{prefix}...");
        }
        rows.push(format!("- {name}: {desc}"));
    }
    rows.sort();
    Ok(rows)
}

pub fn cap_page(title: String, rows_json: String, page: i32) -> Result<String, String> {
    if page < 1 {
        return Err("IllegalArgumentException: Capability page must be at least 1".to_string());
    }
    let rows: Vec<String> =
        serde_json::from_str(&rows_json).map_err(|e| format!("rowsJson: {e}"))?;
    let pages = rows.len().div_ceil(PAGE_SIZE).max(1);
    let page_usize = usize::try_from(page).unwrap_or(1);
    if page_usize > pages {
        return Err(format!(
            "IllegalArgumentException: {title} page out of range; choose 1 through {pages}"
        ));
    }
    let start = (page_usize - 1) * PAGE_SIZE;
    let end = rows.len().min(start + PAGE_SIZE);
    let mut out = format!(
        "{title} {}-{} of {} (page {page_usize}/{pages}):\n",
        start + 1,
        end,
        rows.len()
    );
    for row in &rows[start..end] {
        out.push_str(row);
        out.push('\n');
    }
    if page_usize < pages {
        let cat = if title.starts_with("Inspect") {
            "inspect"
        } else {
            "tools"
        };
        out.push_str(&format!(
            "Next page: call list_capabilities with {{\"category\":\"{cat}\",\"page\":{}}}.",
            page_usize + 1
        ));
    }
    Ok(out.trim().to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "capOverview" => crate::codec::to_json(cap_overview(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
            crate::codec::arg(args, 5)?,
        )),
        "capDevice" => crate::codec::to_json(cap_device(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "capLegacyHeader" => crate::codec::to_json(cap_legacy_header(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "capToolRows" => crate::codec::to_json(cap_tool_rows(crate::codec::arg(args, 0)?)),
        "capPage" => crate::codec::to_json(cap_page(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paginates_capabilities() {
        let page = cap_page(
            "Built-in tools".to_string(),
            r#"["- a: one","- b: two"]"#.to_string(),
            1,
        )
        .unwrap();
        assert!(page.contains("Built-in tools 1-2 of 2"));
        assert!(cap_page("Built-in tools".to_string(), "[]".to_string(), 2).is_err());
    }
}

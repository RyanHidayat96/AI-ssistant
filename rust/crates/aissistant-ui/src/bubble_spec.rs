//! Asymmetrical mobile chat bubble layout specification engine (`BubbleViewFactory`).

use crate::code_blocks::extract_code_blocks;
use crate::table::{contains_table, parse_table};
use regex::Regex;
use serde_json::{Map, Value};
use std::sync::OnceLock;

const COLOR_SURFACE_USER: i32 = 0xFF262626_u32 as i32;
const COLOR_SURFACE_ASSISTANT: i32 = 0;
const COLOR_SURFACE_CARD: i32 = 0xFF1E1E1E_u32 as i32;
const COLOR_TEXT_PRIMARY: i32 = 0xFFECECEC_u32 as i32;
const COLOR_TEXT_MUTED: i32 = 0xFF9E9E9E_u32 as i32;
const RADIUS_BUBBLE_DP: i32 = 18;
const RADIUS_BUBBLE_TAIL_DP: i32 = 4;
const RADIUS_CARD_DP: i32 = 12;

fn think_tag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)<think>(.*?)(?:</think>|$)").expect("valid think regex"))
}

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn extract_thinking(raw_text: &str, standalone_reasoning: &str) -> (String, String, bool, i32) {
    let mut thoughts = java_trim(standalone_reasoning).to_string();
    let mut visible = raw_text.to_string();

    if let Some(caps) = think_tag_re().captures(&visible) {
        let extracted = java_trim(caps.get(1).map_or("", |m| m.as_str()));
        if thoughts.is_empty() {
            thoughts = extracted.to_string();
        } else if !extracted.is_empty() {
            thoughts.push_str("\n\n");
            thoughts.push_str(extracted);
        }
        visible = java_trim(&think_tag_re().replace_all(&visible, "")).to_string();
    }

    let clean_thoughts = java_trim(&thoughts).to_string();
    let clean_visible = java_trim(&visible).to_string();
    let has_thinking = !clean_thoughts.is_empty();
    let word_count = if clean_thoughts.is_empty() {
        0
    } else {
        clean_thoughts.split_whitespace().count() as i32
    };
    (clean_thoughts, clean_visible, has_thinking, word_count)
}

#[allow(clippy::too_many_arguments)]
fn build_spec_obj(
    role: &str,
    formatted_text: &str,
    bg: i32,
    fg: i32,
    tl: i32,
    tr: i32,
    bl: i32,
    br: i32,
    is_right_aligned: bool,
    is_card_container: bool,
    code_blocks: Value,
    table_model: Value,
    thinking: Value,
) -> Value {
    let mut m = Map::new();
    m.insert("role".into(), Value::String(role.into()));
    m.insert("formattedText".into(), Value::String(formatted_text.into()));
    m.insert("backgroundColor".into(), Value::from(bg));
    m.insert("textColor".into(), Value::from(fg));
    m.insert("cornerRadiusTopLeft".into(), Value::from(tl));
    m.insert("cornerRadiusTopRight".into(), Value::from(tr));
    m.insert("cornerRadiusBottomLeft".into(), Value::from(bl));
    m.insert("cornerRadiusBottomRight".into(), Value::from(br));
    m.insert("isRightAligned".into(), Value::Bool(is_right_aligned));
    m.insert("isCardContainer".into(), Value::Bool(is_card_container));
    m.insert("codeBlocks".into(), code_blocks);
    m.insert("tableModel".into(), table_model);
    m.insert("thinkingResult".into(), thinking);
    Value::Object(m)
}

/// Computes the complete layout and content specification for a single bubble.
pub fn create_spec(
    is_null_item: bool,
    role: Option<String>,
    raw_text: Option<String>,
    thinking_content: Option<String>,
    lightweight: bool,
) -> Result<String, String> {
    if is_null_item {
        return serde_json::to_string(&build_spec_obj(
            "note",
            "",
            COLOR_SURFACE_CARD,
            COLOR_TEXT_PRIMARY,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            false,
            true,
            Value::Null,
            Value::Null,
            Value::Null,
        ))
        .map_err(|e| e.to_string());
    }
    let norm_role = role
        .as_deref()
        .map(|s| java_trim(s).to_ascii_lowercase())
        .unwrap_or_else(|| "note".into());
    let text = raw_text.unwrap_or_default();
    let obj = match norm_role.as_str() {
        "user" => build_spec_obj(
            "user",
            &text,
            COLOR_SURFACE_USER,
            COLOR_TEXT_PRIMARY,
            RADIUS_BUBBLE_DP,
            RADIUS_BUBBLE_DP,
            RADIUS_BUBBLE_DP,
            RADIUS_BUBBLE_TAIL_DP,
            true,
            false,
            Value::Null,
            Value::Null,
            Value::Null,
        ),
        "assistant" => {
            let (thoughts, visible, has_thinking, word_count) =
                extract_thinking(&text, thinking_content.as_deref().unwrap_or(""));
            let mut th = Map::new();
            th.insert("thoughtText".into(), Value::String(thoughts));
            th.insert("cleanedVisibleText".into(), Value::String(visible.clone()));
            th.insert("hasThinking".into(), Value::Bool(has_thinking));
            th.insert("wordCount".into(), Value::from(word_count));

            let (code_blocks, table_model) = if lightweight {
                (Value::Null, Value::Null)
            } else {
                let cb_json = extract_code_blocks(Some(visible.clone()))?;
                let cb = serde_json::from_str::<Value>(&cb_json).unwrap_or(Value::Null);
                let tm = if contains_table(Some(visible.clone()))? {
                    let tm_json = parse_table(Some(visible.clone()))?;
                    serde_json::from_str::<Value>(&tm_json).unwrap_or(Value::Null)
                } else {
                    Value::Null
                };
                (cb, tm)
            };

            build_spec_obj(
                "assistant",
                &visible,
                COLOR_SURFACE_ASSISTANT,
                COLOR_TEXT_PRIMARY,
                RADIUS_BUBBLE_DP,
                RADIUS_BUBBLE_DP,
                RADIUS_BUBBLE_DP,
                RADIUS_BUBBLE_DP,
                false,
                false,
                code_blocks,
                table_model,
                Value::Object(th),
            )
        }
        "tool" | "agent_progress" => build_spec_obj(
            &norm_role,
            &text,
            COLOR_SURFACE_CARD,
            COLOR_TEXT_PRIMARY,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            false,
            true,
            Value::Null,
            Value::Null,
            Value::Null,
        ),
        _ => build_spec_obj(
            "note",
            &text,
            COLOR_SURFACE_CARD,
            COLOR_TEXT_MUTED,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            RADIUS_CARD_DP,
            false,
            true,
            Value::Null,
            Value::Null,
            Value::Null,
        ),
    };
    serde_json::to_string(&obj).map_err(|e| e.to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "createSpec" => crate::codec::to_json(create_spec(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_user_assistant_and_tool_specs() {
        let user: Value = serde_json::from_str(
            &create_spec(false, Some("user".into()), Some("hi".into()), None, false).unwrap(),
        )
        .unwrap();
        assert_eq!(user["isRightAligned"], true);
        assert_eq!(user["cornerRadiusBottomRight"], 4);

        let md = "<think>Check</think>\nDone.\n```sh\nid\n```\n| A | B |\n|---|---|\n| 1 | 2 |\n";
        let full: Value = serde_json::from_str(
            &create_spec(
                false,
                Some("assistant".into()),
                Some(md.into()),
                None,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(full["thinkingResult"]["hasThinking"], true);
        assert_eq!(full["codeBlocks"].as_array().unwrap().len(), 1);
        assert_eq!(full["tableModel"]["headers"].as_array().unwrap().len(), 2);

        let light: Value = serde_json::from_str(
            &create_spec(false, Some("assistant".into()), Some(md.into()), None, true).unwrap(),
        )
        .unwrap();
        assert!(light["codeBlocks"].is_null());
        assert!(light["tableModel"].is_null());
        assert_eq!(light["thinkingResult"]["hasThinking"], true);

        let tool: Value = serde_json::from_str(
            &create_spec(
                false,
                Some("agent_progress".into()),
                Some("Step 1".into()),
                None,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(tool["isCardContainer"], true);
    }
}

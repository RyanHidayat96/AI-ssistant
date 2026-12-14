//! Port of `AgentSkills.java`: catalog parsing, skill keyword scoring/ranking,
//! pagination, and bounded prompt context formatting.

use regex::Regex;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::sync::OnceLock;

const SKILLS_PER_PAGE: usize = 12;
const MAX_CONTEXT_CHARS: usize = 6000;
const MAX_ROUTING_SKILLS: usize = 8;
const MAX_AUTO_GUIDES: usize = 2;
const MAX_AUTO_GUIDE_CHARS: usize = 1800;

fn skill_id_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z][a-z0-9-]*$").unwrap())
}

fn is_foundation_guide(id: &str) -> bool {
    matches!(
        id,
        "task-triage"
            | "karpathy-guide"
            | "evidence-report"
            | "response-and-formatting"
            | "operating-contract"
    )
}

pub fn skills_parse_catalog(catalog_tsv: &str) -> Value {
    let mut parsed = Vec::new();
    let mut ids = HashSet::new();
    for raw in catalog_tsv.split('\n') {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let fields: Vec<&str> = raw.split('\t').collect();
        let id = fields.first().map(|s| s.trim()).unwrap_or("");
        let desc = fields.get(1).map(|s| s.trim()).unwrap_or("");
        let keywords = fields.get(2).map(|s| s.trim()).unwrap_or("");
        if fields.len() != 3
            || !skill_id_re().is_match(id)
            || desc.is_empty()
            || keywords.is_empty()
        {
            return json!({
                "ok": false,
                "error": format!("Invalid agent skill catalog row: {raw}")
            });
        }
        if !ids.insert(id.to_string()) {
            return json!({
                "ok": false,
                "error": format!("Duplicate agent skill id: {id}")
            });
        }
        parsed.push(json!({
            "id": id,
            "description": desc,
            "keywords": keywords,
        }));
    }
    if parsed.is_empty() {
        return json!({
            "ok": false,
            "error": "Agent skill catalog is empty"
        });
    }
    json!({
        "ok": true,
        "skills": parsed,
    })
}

pub fn skills_list_page(skills_json: &str, page: i32) -> Value {
    let Ok(Value::Array(catalog)) = serde_json::from_str::<Value>(skills_json) else {
        return json!({ "ok": false, "iae": "Skill page out of range; choose 1 through 1" });
    };
    let page_count = catalog.len().div_ceil(SKILLS_PER_PAGE).max(1) as i32;
    if page < 1 || page > page_count {
        return json!({
            "ok": false,
            "iae": format!("Skill page out of range; choose 1 through {page_count}")
        });
    }
    let start = (page as usize - 1) * SKILLS_PER_PAGE;
    let end = (start + SKILLS_PER_PAGE).min(catalog.len());
    let mut out = format!(
        "Skills {}-{} of {} (page {}/{}):\n",
        start + 1,
        end,
        catalog.len(),
        page,
        page_count
    );
    for item in &catalog[start..end] {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        let desc = item
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or("");
        out.push_str(&format!("- {id}: {desc}\n"));
    }
    if page < page_count {
        out.push_str(&format!(
            "\nNext page: call list_skills with {{\"page\": {}}}.",
            page + 1
        ));
    } else {
        out.push_str(
            "\nEnd of skill list. Name target/task; agent selects relevant guide and executes.",
        );
    }
    json!({ "ok": true, "text": out })
}

pub fn skills_rank_for_task(
    skills_json: &str,
    task: Option<&str>,
    include_foundation_boosts: bool,
) -> Value {
    let Ok(Value::Array(catalog)) = serde_json::from_str::<Value>(skills_json) else {
        return Value::Array(Vec::new());
    };
    let norm_task = normalize(task.unwrap_or(""));
    let mut ranked = Vec::with_capacity(catalog.len());
    for (idx, item) in catalog.iter().enumerate() {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        let desc = item
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or("");
        let keywords = item.get("keywords").and_then(Value::as_str).unwrap_or("");
        let mut s = score(&norm_task, keywords);
        if include_foundation_boosts {
            if id == "task-triage" || id == "karpathy-guide" {
                s += 3;
            }
            if id == "evidence-report" || id == "response-and-formatting" {
                s += 2;
            }
            if norm_task.is_empty() && id == "information-answering" {
                s += 3;
            }
        }
        ranked.push((
            s,
            idx,
            json!({
                "id": id,
                "description": desc,
                "score": s,
                "is_foundation": is_foundation_guide(id),
            }),
        ));
    }
    ranked.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    Value::Array(ranked.into_iter().map(|x| x.2).collect())
}

pub fn skills_selected_ids(skills_json: &str, task: Option<&str>) -> Value {
    let Value::Array(ranked) = skills_rank_for_task(skills_json, task, false) else {
        return json!(["information-answering"]);
    };
    let mut out = Vec::new();
    for item in ranked {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        let s = item.get("score").and_then(Value::as_i64).unwrap_or(0);
        if out.len() >= 8 || is_foundation_guide(id) {
            continue;
        }
        if !out.is_empty() && s <= 0 {
            break;
        }
        out.push(Value::String(id.to_string()));
    }
    if out.is_empty() {
        out.push(Value::String("information-answering".into()));
    }
    Value::Array(out)
}

pub fn skills_format_context(ranked_json: &str, guides_json: &str, fallback_guide: &str) -> String {
    let Ok(Value::Array(ranked)) = serde_json::from_str::<Value>(ranked_json) else {
        return String::new();
    };
    let guides_map = serde_json::from_str::<Value>(guides_json)
        .ok()
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();

    let mut out = String::from(
        "SELECTED TASK SKILLS (routing plus up to two relevant operating guides; facts still require fresh evidence)\n",
    );
    let mut added_routing = 0usize;
    for item in &ranked {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        let desc = item
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or("");
        let s = item.get("score").and_then(Value::as_i64).unwrap_or(0);
        if is_foundation_guide(id) {
            continue;
        }
        if added_routing >= MAX_ROUTING_SKILLS || (added_routing > 0 && s <= 0) {
            break;
        }
        let block = format!("- {id}: {desc}\n");
        if out.encode_utf16().count() + block.encode_utf16().count() > MAX_CONTEXT_CHARS {
            break;
        }
        out.push_str(&block);
        added_routing += 1;
    }

    let mut added_guides = 0usize;
    for item in &ranked {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        let s = item.get("score").and_then(Value::as_i64).unwrap_or(0);
        if added_guides >= MAX_AUTO_GUIDES || s <= 0 || is_foundation_guide(id) {
            continue;
        }
        let Some(raw_guide) = guides_map.get(id).and_then(Value::as_str) else {
            continue;
        };
        let guide = truncate_guide(raw_guide);
        let block = format!("\n\nOPERATING GUIDE: {id}\n{guide}");
        if out.encode_utf16().count() + block.encode_utf16().count() > MAX_CONTEXT_CHARS {
            break;
        }
        out.push_str(&block);
        added_guides += 1;
    }

    if added_guides == 0 && !fallback_guide.is_empty() {
        let block = format!("\n\nOPERATING GUIDE: information-answering\n{fallback_guide}");
        if out.encode_utf16().count() + block.encode_utf16().count() <= MAX_CONTEXT_CHARS {
            out.push_str(&block);
        }
    }

    out.trim().to_string()
}

fn truncate_guide(guide: &str) -> String {
    if guide.encode_utf16().count() <= MAX_AUTO_GUIDE_CHARS {
        return guide.to_string();
    }
    let units: Vec<u16> = guide.encode_utf16().take(MAX_AUTO_GUIDE_CHARS).collect();
    let trimmed = String::from_utf16_lossy(&units).trim().to_string();
    format!("{trimmed}\n[Guide truncated; call read_skill for complete detail.]")
}

fn normalize(text: &str) -> String {
    text.to_lowercase()
        .replace('\u{2019}', "'")
        .trim()
        .to_string()
}

fn normalize_for_match(text: &str) -> String {
    let low = normalize(text);
    let mut out = String::with_capacity(low.len());
    let mut prev_space = true;
    for c in low.chars() {
        if c.is_alphanumeric() {
            out.push(c);
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

fn matches_keyword(haystack_norm: &str, keyword: &str) -> bool {
    if keyword.contains(' ') {
        let padded = format!(" {haystack_norm} ");
        let needle = format!(" {keyword} ");
        return padded.contains(&needle);
    }
    let kw_u16_len = keyword.encode_utf16().count();
    for token in haystack_norm.split(' ') {
        if token == keyword {
            return true;
        }
        if kw_u16_len >= 5 && token.starts_with(keyword) {
            return true;
        }
    }
    false
}

fn score(norm_text: &str, keywords: &str) -> i32 {
    if norm_text.is_empty() || keywords.is_empty() {
        return 0;
    }
    let hay = normalize_for_match(norm_text);
    let mut total = 0;
    for raw in keywords.split('|') {
        let word = normalize_for_match(raw);
        if word.is_empty() {
            continue;
        }
        if matches_keyword(&hay, &word) {
            total += if word.contains(' ') { 2 } else { 1 };
        }
    }
    total
}

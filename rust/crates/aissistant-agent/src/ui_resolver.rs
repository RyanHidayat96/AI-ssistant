//! Weighted UI element candidate resolution and tree fingerprinting for Android Accessibility snapshots.

use crate::codec::{arg, to_json};
use serde_json::{Value, json};

#[derive(Debug, Clone, Default)]
struct NodeBounds {
    left: i64,
    top: i64,
    right: i64,
    bottom: i64,
}

impl NodeBounds {
    fn from_value(obj: &serde_json::Map<String, Value>) -> Option<Self> {
        let left = obj.get("left").and_then(Value::as_i64)?;
        let top = obj.get("top").and_then(Value::as_i64)?;
        let right = obj.get("right").and_then(Value::as_i64)?;
        let bottom = obj.get("bottom").and_then(Value::as_i64)?;
        if right <= left || bottom <= top {
            return None;
        }
        Some(Self {
            left,
            top,
            right,
            bottom,
        })
    }

    fn center_x(&self) -> f64 {
        (self.left + self.right) as f64 / 2.0
    }

    fn center_y(&self) -> f64 {
        (self.top + self.bottom) as f64 / 2.0
    }

    fn iou(&self, other: &Self) -> f64 {
        let ix1 = self.left.max(other.left);
        let iy1 = self.top.max(other.top);
        let ix2 = self.right.min(other.right);
        let iy2 = self.bottom.min(other.bottom);
        if ix2 <= ix1 || iy2 <= iy1 {
            return 0.0;
        }
        let inter = (ix2 - ix1) as f64 * (iy2 - iy1) as f64;
        let a1 = (self.right - self.left) as f64 * (self.bottom - self.top) as f64;
        let a2 = (other.right - other.left) as f64 * (other.bottom - other.top) as f64;
        let union = a1 + a2 - inter;
        if union <= 0.0 { 0.0 } else { inter / union }
    }
}

fn clean_str(obj: &serde_json::Map<String, Value>, key: &str) -> String {
    obj.get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("")
        .to_string()
}

fn bool_flag(obj: &serde_json::Map<String, Value>, key: &str) -> bool {
    obj.get(key).and_then(Value::as_bool).unwrap_or(false)
}

fn capability_satisfies(action: &str, node: &serde_json::Map<String, Value>) -> Option<bool> {
    let act = action.trim().to_ascii_lowercase();
    match act.as_str() {
        "click" => {
            Some(bool_flag(node, "click") || bool_flag(node, "check") || bool_flag(node, "edit"))
        }
        "long_click" => Some(bool_flag(node, "longClick") || bool_flag(node, "click")),
        "set_text" | "type_text" | "submit" => Some(bool_flag(node, "edit")),
        "scroll_forward" | "scroll_backward" => Some(bool_flag(node, "scroll")),
        "" | "focus" => None,
        _ => None,
    }
}

fn text_match_score(a: &str, b: &str) -> i32 {
    if a.is_empty() || b.is_empty() {
        return 0;
    }
    let al = a.to_ascii_lowercase();
    let bl = b.to_ascii_lowercase();
    if al == bl {
        return 40;
    }
    if (al.chars().count() >= 3 && bl.contains(&al))
        || (bl.chars().count() >= 3 && al.contains(&bl))
    {
        return 20;
    }
    0
}

fn bounds_proximity_score(a: &Option<NodeBounds>, b: &Option<NodeBounds>) -> i32 {
    let (Some(ba), Some(bb)) = (a, b) else {
        return 0;
    };
    let iou = ba.iou(bb);
    let dx = ba.center_x() - bb.center_x();
    let dy = ba.center_y() - bb.center_y();
    let dist = (dx * dx + dy * dy).sqrt();
    let iou_pts = (iou * 12.0).round() as i32;
    let dist_pts = if dist <= 24.0 {
        8
    } else if dist <= 96.0 {
        5
    } else if dist <= 240.0 {
        2
    } else {
        0
    };
    (iou_pts + dist_pts).min(20)
}

pub fn resolve_candidate(
    target_ref_json: Option<String>,
    live_nodes_json: Option<String>,
    required_action: Option<String>,
) -> Result<Value, String> {
    let Some(Value::Object(target_obj)) = target_ref_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
    else {
        return Ok(json!({
            "matched": false,
            "reason": "invalid_target_ref",
            "bestScore": 0,
            "margin": 0
        }));
    };
    let Some(Value::Array(live_nodes)) = live_nodes_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
    else {
        return Ok(json!({
            "matched": false,
            "reason": "invalid_live_nodes",
            "bestScore": 0,
            "margin": 0
        }));
    };

    let req_act = required_action.unwrap_or_default();
    let ref_view_id = clean_str(&target_obj, "viewId");
    let ref_cls = clean_str(&target_obj, "class");
    let ref_text = clean_str(&target_obj, "text");
    let ref_desc = clean_str(&target_obj, "desc");
    let ref_bounds = NodeBounds::from_value(&target_obj);

    let mut scored: Vec<(i32, String)> = Vec::new();
    for raw in &live_nodes {
        let Some(node) = raw.as_object() else {
            continue;
        };
        let id = clean_str(node, "id");
        if id.is_empty() {
            continue;
        }
        let cap = capability_satisfies(&req_act, node);
        if cap == Some(false) {
            continue;
        }

        let mut score = 0i32;
        if cap == Some(true) {
            score += 25;
        }
        let view_id = clean_str(node, "viewId");
        if !ref_view_id.is_empty() && ref_view_id == view_id {
            score += 50;
        }

        let node_text = clean_str(node, "text");
        let node_desc = clean_str(node, "desc");
        let label_score = [
            text_match_score(&ref_text, &node_text),
            text_match_score(&ref_desc, &node_desc),
            text_match_score(&ref_text, &node_desc),
            text_match_score(&ref_desc, &node_text),
        ]
        .into_iter()
        .max()
        .unwrap_or(0);
        score += label_score;

        let cls = clean_str(node, "class");
        if !ref_cls.is_empty() && ref_cls == cls {
            score += 15;
        }

        let node_bounds = NodeBounds::from_value(node);
        score += bounds_proximity_score(&ref_bounds, &node_bounds);

        if score > 0 {
            scored.push((score, id));
        }
    }

    scored.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    let Some((best_score, best_id)) = scored.first().cloned() else {
        return Ok(json!({
            "matched": false,
            "reason": "ambiguous_or_missing",
            "bestScore": 0,
            "margin": 0
        }));
    };
    let second_score = scored.get(1).map_or(0, |item| item.0);
    let margin = if scored.len() <= 1 {
        best_score
    } else {
        best_score - second_score
    };

    if best_score >= 60 && margin >= 15 {
        Ok(json!({
            "matched": true,
            "id": best_id,
            "score": best_score,
            "margin": margin
        }))
    } else {
        Ok(json!({
            "matched": false,
            "reason": "ambiguous_or_missing",
            "bestScore": best_score,
            "margin": margin
        }))
    }
}

fn fnv1a_update(hash: &mut u64, bytes: &[u8]) {
    const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;
    for &b in bytes {
        *hash ^= u64::from(b);
        *hash = hash.wrapping_mul(FNV_PRIME);
    }
    *hash ^= 0xff;
    *hash = hash.wrapping_mul(FNV_PRIME);
}

pub fn tree_fingerprint(nodes_json: Option<String>) -> Result<String, String> {
    let Some(Value::Array(nodes)) = nodes_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
    else {
        return Ok(String::new());
    };
    if nodes.is_empty() {
        return Ok(String::new());
    }
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    let mut included = 0usize;
    for raw in nodes {
        let Some(node) = raw.as_object() else {
            continue;
        };
        let interactive = bool_flag(node, "click")
            || bool_flag(node, "longClick")
            || bool_flag(node, "edit")
            || bool_flag(node, "scroll")
            || bool_flag(node, "check");
        let view_id = clean_str(node, "viewId");
        let text = clean_str(node, "text");
        let desc = clean_str(node, "desc");
        let cur_val = clean_str(node, "currentValue");
        if !interactive && view_id.is_empty() && text.is_empty() && desc.is_empty() {
            continue;
        }
        included += 1;
        fnv1a_update(&mut hash, view_id.as_bytes());
        fnv1a_update(&mut hash, text.as_bytes());
        fnv1a_update(&mut hash, desc.as_bytes());
        fnv1a_update(&mut hash, cur_val.as_bytes());
        let flags = [
            if bool_flag(node, "checked") {
                b'1'
            } else {
                b'0'
            },
            if bool_flag(node, "selected") {
                b'1'
            } else {
                b'0'
            },
            if bool_flag(node, "focused") {
                b'1'
            } else {
                b'0'
            },
        ];
        fnv1a_update(&mut hash, &flags);
        if let Some(b) = NodeBounds::from_value(node) {
            let quantized = format!(
                "{},{},{},{}",
                b.left / 16,
                b.top / 16,
                b.right / 16,
                b.bottom / 16
            );
            fnv1a_update(&mut hash, quantized.as_bytes());
        }
    }
    if included == 0 {
        return Ok(String::new());
    }
    Ok(format!("{hash:016x}"))
}

pub(crate) fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "resolveCandidate" => resolve_candidate(arg(args, 0)?, arg(args, 1)?, arg(args, 2)?)
            .map(|v| Value::String(v.to_string())),
        "treeFingerprint" => to_json(tree_fingerprint(arg(args, 0)?)),
        _ => Err(format!("no function `{fn_name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recovers_node_by_view_id_after_index_shift() {
        let target = json!({
            "viewId": "com.whatsapp/send",
            "class": "ImageButton",
            "text": "",
            "desc": "Send",
            "left": 960,
            "top": 2100,
            "right": 1060,
            "bottom": 2200
        })
        .to_string();
        let live = json!([
            {
                "id": "n0",
                "viewId": "com.whatsapp/entry",
                "class": "EditText",
                "text": "Halo",
                "desc": "",
                "left": 120,
                "top": 2100,
                "right": 940,
                "bottom": 2200,
                "click": true,
                "edit": true
            },
            {
                "id": "n5",
                "viewId": "com.whatsapp/send",
                "class": "ImageButton",
                "text": "",
                "desc": "Send",
                "left": 960,
                "top": 2100,
                "right": 1060,
                "bottom": 2200,
                "click": true
            }
        ])
        .to_string();

        let res = resolve_candidate(Some(target), Some(live), Some("click".into())).unwrap();
        assert_eq!(res["matched"], true);
        assert_eq!(res["id"], "n5");
        assert!(res["score"].as_i64().unwrap() >= 100);
    }

    #[test]
    fn rejects_ambiguous_identical_neighbors() {
        let target = json!({
            "viewId": "",
            "class": "Button",
            "text": "Follow",
            "desc": "",
            "left": 0,
            "top": 0,
            "right": 0,
            "bottom": 0
        })
        .to_string();
        let live = json!([
            {"id": "n1", "class": "Button", "text": "Follow", "click": true},
            {"id": "n2", "class": "Button", "text": "Follow", "click": true}
        ])
        .to_string();

        let res = resolve_candidate(Some(target), Some(live), Some("click".into())).unwrap();
        assert_eq!(res["matched"], false);
        assert_eq!(res["reason"], "ambiguous_or_missing");
    }

    #[test]
    fn disqualifies_non_editable_for_set_text() {
        let target = json!({
            "viewId": "com.app/search",
            "class": "TextView",
            "text": "Search",
            "left": 100,
            "top": 100,
            "right": 500,
            "bottom": 180
        })
        .to_string();
        let live = json!([
            {
                "id": "n1",
                "viewId": "com.app/search",
                "class": "TextView",
                "text": "Search",
                "left": 100,
                "top": 100,
                "right": 500,
                "bottom": 180,
                "click": true,
                "edit": false
            }
        ])
        .to_string();

        let res = resolve_candidate(Some(target), Some(live), Some("set_text".into())).unwrap();
        assert_eq!(res["matched"], false);
    }

    #[test]
    fn fingerprint_detects_state_changes_only() {
        let a = json!([
            {"id": "n0", "viewId": "x/btn", "text": "Off", "left": 10, "top": 20, "right": 110, "bottom": 70, "click": true, "checked": false}
        ])
        .to_string();
        let b_same = json!([
            {"id": "n4", "viewId": "x/btn", "text": "Off", "left": 12, "top": 22, "right": 111, "bottom": 72, "click": true, "checked": false}
        ])
        .to_string();
        let c_toggled = json!([
            {"id": "n4", "viewId": "x/btn", "text": "Off", "left": 12, "top": 22, "right": 112, "bottom": 72, "click": true, "checked": true}
        ])
        .to_string();

        let fp_a = tree_fingerprint(Some(a)).unwrap();
        let fp_b = tree_fingerprint(Some(b_same)).unwrap();
        let fp_c = tree_fingerprint(Some(c_toggled)).unwrap();
        assert_eq!(fp_a.len(), 16);
        assert_eq!(fp_a, fp_b);
        assert_ne!(fp_a, fp_c);
        assert_eq!(tree_fingerprint(Some("[]".into())).unwrap(), "");
    }

    #[test]
    fn dispatch_resolve_candidate_returns_json_string() {
        let target = json!({
            "viewId": "com.example/btn",
            "class": "Button",
            "text": "Save",
            "left": 100,
            "top": 200,
            "right": 300,
            "bottom": 260
        })
        .to_string();
        let live = json!([
            {
                "id": "n2",
                "viewId": "com.example/btn",
                "class": "Button",
                "text": "Save",
                "left": 100,
                "top": 200,
                "right": 300,
                "bottom": 260,
                "click": true
            }
        ])
        .to_string();
        let out = dispatch(
            "resolveCandidate",
            &[
                Value::String(target),
                Value::String(live),
                Value::String("click".into()),
            ],
        )
        .unwrap();
        let raw = out.as_str().expect("dispatch must return JSON string");
        let parsed: Value = serde_json::from_str(raw).expect("valid JSON");
        assert_eq!(parsed["matched"], true);
        assert_eq!(parsed["id"], "n2");
    }
}

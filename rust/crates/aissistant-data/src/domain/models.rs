use serde_json::{Value, json};
use std::collections::HashSet;

const PROVIDER_TYPE_LOCAL_GGUF: &str = "local_gguf";
const LOCAL_PROVIDER_ID: &str = "local-gguf-provider";
const LOCAL_BASE_URL: &str = "local://gguf";

pub fn model_is_local_provider(provider_json: Option<&str>) -> bool {
    let Some(raw) = provider_json.filter(|s| !s.trim().is_empty()) else {
        return false;
    };
    let Ok(Value::Object(p)) = serde_json::from_str::<Value>(raw) else {
        return false;
    };
    let ty = p.get("type").and_then(Value::as_str).unwrap_or("");
    let base = p
        .get("baseUrl")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let id = p.get("id").and_then(Value::as_str).unwrap_or("");
    ty == PROVIDER_TYPE_LOCAL_GGUF
        || base.eq_ignore_ascii_case(LOCAL_BASE_URL)
        || id == LOCAL_PROVIDER_ID
}

pub fn model_is_local_model(model_json: Option<&str>) -> bool {
    let Some(raw) = model_json.filter(|s| !s.trim().is_empty()) else {
        return false;
    };
    let Ok(Value::Object(m)) = serde_json::from_str::<Value>(raw) else {
        return false;
    };
    let pid = m.get("providerId").and_then(Value::as_str).unwrap_or("");
    let local_path = m
        .get("localPath")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    pid == LOCAL_PROVIDER_ID || !local_path.is_empty()
}

pub fn model_find_by_id(rows_json: &str, id: Option<&str>) -> Value {
    let Some(target) = id else {
        return Value::Null;
    };
    let Ok(Value::Array(rows)) = serde_json::from_str::<Value>(rows_json) else {
        return Value::Null;
    };
    for row in rows {
        if row.is_object() && row.get("id").and_then(Value::as_str) == Some(target) {
            return row;
        }
    }
    Value::Null
}

pub fn model_ensure_local_provider(providers_json: &str, display_name: Option<&str>) -> Value {
    let mut providers = match serde_json::from_str::<Value>(providers_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    for row in &providers {
        if row.is_object() && row.get("id").and_then(Value::as_str) == Some(LOCAL_PROVIDER_ID) {
            return json!({
                "created": false,
                "provider": row,
                "providers": providers,
            });
        }
    }
    let name = display_name
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Local GGUF (On-Device)");
    let provider = json!({
        "id": LOCAL_PROVIDER_ID,
        "type": PROVIDER_TYPE_LOCAL_GGUF,
        "name": name,
        "baseUrl": LOCAL_BASE_URL,
    });
    providers.push(provider.clone());
    json!({
        "created": true,
        "provider": provider,
        "providers": providers,
    })
}

fn java_hash_code(s: &str) -> i32 {
    let mut h: i32 = 0;
    for u in s.encode_utf16() {
        h = h.wrapping_mul(31).wrapping_add(i32::from(u));
    }
    h
}

#[allow(clippy::too_many_arguments)]
pub fn model_upsert_local(
    models_json: &str,
    id: Option<&str>,
    label: Option<&str>,
    filename: Option<&str>,
    local_path: Option<&str>,
    size_bytes: i64,
    ctx_size: i32,
    threads: i32,
    tools_enabled: bool,
    uncensored: bool,
) -> Value {
    let mut models = match serde_json::from_str::<Value>(models_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    let safe_id = match id.map(str::trim).filter(|s| !s.is_empty()) {
        Some(v) => v.to_string(),
        None => {
            let key = local_path.or(label).unwrap_or("");
            let hash = java_hash_code(key).wrapping_abs();
            format!("local-{hash}")
        }
    };
    let idx = models.iter().position(|r| {
        r.is_object() && r.get("id").and_then(Value::as_str) == Some(safe_id.as_str())
    });

    let name_val = filename
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&safe_id);
    let label_val = label
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(name_val);
    let path_val = local_path.map(str::trim).unwrap_or("");

    let mut target = idx
        .and_then(|i| models[i].as_object().cloned())
        .unwrap_or_default();
    let is_new = idx.is_none();
    target.insert("providerId".into(), Value::String(LOCAL_PROVIDER_ID.into()));
    target.insert("name".into(), Value::String(name_val.into()));
    target.insert("label".into(), Value::String(label_val.into()));
    target.insert("id".into(), Value::String(safe_id));
    target.insert("localPath".into(), Value::String(path_val.into()));
    target.insert("sizeBytes".into(), Value::from(size_bytes.max(0)));
    target.insert("ctxSize".into(), Value::from(ctx_size.max(1024)));
    target.insert("threads".into(), Value::from(threads.max(0)));
    target.insert("toolsEnabled".into(), Value::Bool(tools_enabled));
    target.insert("uncensored".into(), Value::Bool(uncensored));
    target.insert("vision".into(), Value::Bool(false));
    if is_new || !target.contains_key("enabled") {
        target.insert("enabled".into(), Value::Bool(true));
    }

    let target_val = Value::Object(target);
    if let Some(i) = idx {
        models[i] = target_val.clone();
    } else {
        models.push(target_val.clone());
    }

    json!({
        "model": target_val,
        "models": models,
    })
}

pub fn model_remove(models_json: &str, id: Option<&str>) -> Value {
    let target = id.map(str::trim).unwrap_or("");
    let models = match serde_json::from_str::<Value>(models_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    if target.is_empty() {
        return json!({ "removed": false, "models": models });
    }
    let mut next = Vec::with_capacity(models.len());
    let mut removed = false;
    for row in models {
        if !row.is_object() {
            continue;
        }
        if row.get("id").and_then(Value::as_str) == Some(target) {
            removed = true;
        } else {
            next.push(row);
        }
    }
    json!({
        "removed": removed,
        "models": next,
    })
}

fn provider_ids_set(providers_json: &str) -> HashSet<String> {
    let Ok(Value::Array(providers)) = serde_json::from_str::<Value>(providers_json) else {
        return HashSet::new();
    };
    providers
        .iter()
        .filter_map(|p| p.get("id").and_then(Value::as_str).map(ToString::to_string))
        .collect()
}

pub fn model_first_enabled(
    models_json: &str,
    providers_json: &str,
    excluded_id: Option<&str>,
) -> Value {
    let Ok(Value::Array(models)) = serde_json::from_str::<Value>(models_json) else {
        return Value::Null;
    };
    let providers = provider_ids_set(providers_json);
    for m in models {
        let Some(obj) = m.as_object() else { continue };
        let id = obj.get("id").and_then(Value::as_str).unwrap_or("");
        if excluded_id.is_some() && excluded_id == Some(id) {
            continue;
        }
        let enabled = obj.get("enabled").and_then(Value::as_bool).unwrap_or(true);
        let pid = obj.get("providerId").and_then(Value::as_str).unwrap_or("");
        if enabled && !pid.is_empty() && providers.contains(pid) {
            return m;
        }
    }
    Value::Null
}

pub fn model_next_enabled_after(
    models_json: &str,
    providers_json: &str,
    after_id: Option<&str>,
    tried_ids_json: Option<&str>,
) -> Value {
    let Ok(Value::Array(models)) = serde_json::from_str::<Value>(models_json) else {
        return Value::Null;
    };
    if models.is_empty() {
        return Value::Null;
    }
    let providers = provider_ids_set(providers_json);
    let tried: HashSet<String> = tried_ids_json
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok())
        .unwrap_or_default()
        .into_iter()
        .collect();

    let mut start = 0usize;
    if let Some(after) = after_id {
        for (i, m) in models.iter().enumerate() {
            if m.get("id").and_then(Value::as_str) == Some(after) {
                start = (i + 1) % models.len();
                break;
            }
        }
    }
    for offset in 0..models.len() {
        let m = &models[(start + offset) % models.len()];
        let Some(obj) = m.as_object() else { continue };
        let id = obj.get("id").and_then(Value::as_str).unwrap_or("");
        if id.is_empty() || tried.contains(id) {
            continue;
        }
        let enabled = obj.get("enabled").and_then(Value::as_bool).unwrap_or(true);
        let pid = obj.get("providerId").and_then(Value::as_str).unwrap_or("");
        if enabled && !pid.is_empty() && providers.contains(pid) {
            return m.clone();
        }
    }
    Value::Null
}

pub fn model_build_legacy_migration(
    base_url: &str,
    api_key: &str,
    model_name: &str,
    now_ms: i64,
) -> Value {
    let provider_id = format!("p{now_ms}");
    let model_id = format!("m{}", now_ms + 1);
    json!({
        "providers": [{
            "id": provider_id,
            "name": "Default",
            "baseUrl": base_url,
            "apiKey": api_key,
        }],
        "models": [{
            "id": model_id,
            "providerId": provider_id,
            "name": model_name,
            "label": model_name,
            "enabled": true,
        }],
        "model_id": model_id,
    })
}

/// Selects a compliant fallback model for refusal rotation while strictly isolating cloud models
/// to `required_provider_id` (so identically named models on other providers never cross-route).
pub fn model_select_compliant_id(
    models_json: &str,
    after_id: Option<&str>,
    required_provider_id: Option<&str>,
    blocked_ids_json: Option<&str>,
    tried_ids_json: Option<&str>,
    allow_local_fallback: bool,
) -> String {
    let Ok(Value::Array(models)) = serde_json::from_str::<Value>(models_json) else {
        return String::new();
    };
    let n = models.len();
    if n == 0 {
        return String::new();
    }
    let blocked: HashSet<String> = blocked_ids_json
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok())
        .unwrap_or_default()
        .into_iter()
        .collect();
    let tried: HashSet<String> = tried_ids_json
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok())
        .unwrap_or_default()
        .into_iter()
        .collect();

    let after = after_id.map(str::trim).unwrap_or("");
    let mut start_idx = 0usize;
    let mut after_name = String::new();
    let mut inferred_prov = String::new();
    if !after.is_empty() {
        for (i, m) in models.iter().enumerate() {
            if m.get("id").and_then(Value::as_str) == Some(after) {
                start_idx = (i + 1) % n;
                after_name = m
                    .get("name")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim()
                    .to_lowercase();
                inferred_prov = m
                    .get("providerId")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim()
                    .to_string();
                break;
            }
        }
    }
    let req_prov = required_provider_id
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&inferred_prov);

    let mut same_prov_diff_name: Option<String> = None;
    let mut same_prov_any: Option<String> = None;
    let mut local_tool: Option<String> = None;
    let mut local_plain: Option<String> = None;

    for offset in 0..n {
        let candidate = &models[(start_idx + offset) % n];
        let Some(obj) = candidate.as_object() else {
            continue;
        };
        if !obj.get("enabled").and_then(Value::as_bool).unwrap_or(true) {
            continue;
        }
        let id = obj.get("id").and_then(Value::as_str).unwrap_or("").trim();
        if id.is_empty() || id == after || blocked.contains(id) || tried.contains(id) {
            continue;
        }
        let pid = obj
            .get("providerId")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        let is_local = pid == LOCAL_PROVIDER_ID
            || !obj
                .get("localPath")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .is_empty();
        if !is_local {
            if req_prov.is_empty() || pid != req_prov {
                continue;
            }
            let cname = obj
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_lowercase();
            if !after_name.is_empty() && cname != after_name && same_prov_diff_name.is_none() {
                same_prov_diff_name = Some(id.to_string());
            }
            if same_prov_any.is_none() {
                same_prov_any = Some(id.to_string());
            }
        } else if allow_local_fallback {
            let tools_on = obj
                .get("toolsEnabled")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            if tools_on && local_tool.is_none() {
                local_tool = Some(id.to_string());
            } else if !tools_on && local_plain.is_none() {
                local_plain = Some(id.to_string());
            }
        }
    }

    same_prov_diff_name
        .or(same_prov_any)
        .or(local_tool)
        .or(local_plain)
        .unwrap_or_default()
}

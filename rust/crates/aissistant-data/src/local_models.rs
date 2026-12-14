//! Domain module `local_models`.

use regex::Regex;
use serde::Serialize;
use serde_json::Value;
use std::fs::{self, File};
use std::io::Read;
use std::path::Path;
use std::sync::OnceLock;

pub const STORAGE_HEADROOM_BYTES: i64 = 256 * 1024 * 1024;
const MIN_GGUF_BYTES: u64 = 24;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CatalogEntryJson {
    id: String,
    name: String,
    filename: String,
    url: String,
    size_bytes: i64,
    min_ram_gb: i32,
    default_ctx: i32,
    supports_tools: bool,
    uncensored: bool,
    badge: String,
    recommended: bool,
}

pub fn parse_catalog(json_raw: Option<String>) -> Result<String, String> {
    let Some(raw) = json_raw else {
        return Ok("[]".to_string());
    };
    if raw.trim().is_empty() {
        return Ok("[]".to_string());
    }
    let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(&raw) else {
        return Ok("[]".to_string());
    };
    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let id = obj
            .get("id")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let filename = obj
            .get("filename")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let url = obj
            .get("url")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        if id.is_empty() || filename.is_empty() || url.is_empty() {
            continue;
        }
        let name = obj
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or(&id)
            .trim()
            .to_string();
        let size_bytes = obj
            .get("sizeBytes")
            .and_then(Value::as_i64)
            .unwrap_or(0)
            .max(0);
        let min_ram_gb = obj
            .get("minRamGb")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(4)
            .max(1);
        let default_ctx = obj
            .get("defaultCtx")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(4096)
            .max(1024);
        let supports_tools = obj
            .get("supportsTools")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let uncensored = obj
            .get("uncensored")
            .and_then(Value::as_bool)
            .unwrap_or(true);
        let badge = obj
            .get("badge")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let recommended = obj
            .get("recommended")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        out.push(CatalogEntryJson {
            id,
            name,
            filename,
            url,
            size_bytes,
            min_ram_gb,
            default_ctx,
            supports_tools,
            uncensored,
            badge,
            recommended,
        });
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

pub fn assess_ram(total_ram_bytes: i64, min_ram_gb: i32) -> Result<String, String> {
    if total_ram_bytes <= 0 || min_ram_gb <= 0 {
        return Ok("OK".to_string());
    }
    let total_gb = total_ram_bytes as f64 / (1024.0 * 1024.0 * 1024.0);
    let min_gb = f64::from(min_ram_gb);
    if total_gb < min_gb * 0.85 {
        Ok("INSUFFICIENT".to_string())
    } else if total_gb < min_gb {
        Ok("TIGHT".to_string())
    } else {
        Ok("OK".to_string())
    }
}

pub fn recommended_threads(available_processors: i32) -> Result<i32, String> {
    let cpus = available_processors.max(1);
    Ok((cpus / 2).clamp(2, 6))
}

pub fn recommended_batch_threads(available_processors: i32) -> Result<i32, String> {
    let cpus = available_processors.max(1);
    let base = recommended_threads(cpus)?;
    Ok(base.max(cpus - 2).min(8))
}

pub fn recommended_ctx_size(total_ram_bytes: i64) -> Result<i32, String> {
    if total_ram_bytes <= 0 {
        return Ok(4096);
    }
    let total_gb = total_ram_bytes as f64 / (1024.0 * 1024.0 * 1024.0);
    if total_gb >= 7.5 {
        Ok(8192)
    } else if total_gb >= 5.0 {
        Ok(4096)
    } else {
        Ok(2048)
    }
}

pub fn format_size_gb(bytes: i64) -> Result<String, String> {
    if bytes <= 0 {
        return Ok("0.0 GB".to_string());
    }
    let gb = bytes as f64 / (1024.0 * 1024.0 * 1024.0);
    if gb >= 0.1 {
        Ok(format!("{gb:.1} GB"))
    } else {
        let mb = (bytes as f64 / (1024.0 * 1024.0)).max(1.0);
        Ok(format!("{mb:.0} MB"))
    }
}

pub fn validate_gguf_header(file_path: Option<String>) -> Result<bool, String> {
    let Some(path_str) = file_path else {
        return Ok(false);
    };
    if path_str.is_empty() {
        return Ok(false);
    }
    let path = Path::new(&path_str);
    let Ok(meta) = fs::metadata(path) else {
        return Ok(false);
    };
    if !meta.is_file() || meta.len() < MIN_GGUF_BYTES {
        return Ok(false);
    }
    let Ok(mut f) = File::open(path) else {
        return Ok(false);
    };
    let mut buf = [0u8; 8];
    if f.read_exact(&mut buf).is_err() {
        return Ok(false);
    }
    if &buf[0..4] != b"GGUF" {
        return Ok(false);
    }
    let version = u32::from_le_bytes([buf[4], buf[5], buf[6], buf[7]]);
    Ok(version == 2 || version == 3)
}

fn sanitize_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[^A-Za-z0-9._-]+").expect("valid sanitize regex"))
}

pub fn sanitize_filename(raw_name: Option<String>, now_ms: i64) -> Result<String, String> {
    let mut s = raw_name.unwrap_or_default().trim().to_string();
    if let Some(pos) = s.rfind(['/', '\\']) {
        s = s[pos + 1..].to_string();
    }
    s = sanitize_re().replace_all(&s, "_").into_owned();
    s = s.trim_matches('_').to_string();
    if s.is_empty() {
        s = format!("local-model-{now_ms}");
    }
    if !s.to_ascii_lowercase().ends_with(".gguf") {
        s.push_str(".gguf");
    }
    Ok(s)
}

pub fn list_gguf_files(dir_path: Option<String>) -> Result<Vec<String>, String> {
    let Some(path_str) = dir_path else {
        return Ok(Vec::new());
    };
    if path_str.is_empty() {
        return Ok(Vec::new());
    }
    let dir = Path::new(&path_str);
    if !dir.is_dir() {
        return Ok(Vec::new());
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return Ok(Vec::new());
    };
    let mut names: Vec<String> = Vec::new();
    for entry in entries.flatten() {
        let p = entry.path();
        if !p.is_file() {
            continue;
        }
        let name = entry.file_name().to_string_lossy().into_owned();
        if name.to_ascii_lowercase().ends_with(".gguf") {
            names.push(name);
        }
    }
    names.sort_by_key(|a| a.to_ascii_lowercase());
    Ok(names)
}

pub fn delete_model_file(
    dir_path: Option<String>,
    filename: Option<String>,
) -> Result<bool, String> {
    let (Some(dir_str), Some(name_raw)) = (dir_path, filename) else {
        return Ok(false);
    };
    if dir_str.is_empty() || name_raw.trim().is_empty() {
        return Ok(false);
    }
    let Some(base_os) = Path::new(&name_raw).file_name() else {
        return Ok(false);
    };
    let safe = base_os.to_string_lossy();
    let dir = Path::new(&dir_str);
    let target = dir.join(safe.as_ref());
    let part = dir.join(format!("{safe}.part"));
    let mut removed = false;
    if part.exists() {
        removed = fs::remove_file(&part).is_ok();
    }
    if target.exists() {
        removed = fs::remove_file(&target).is_ok() || removed;
    }
    Ok(removed)
}

pub fn has_enough_space(free_bytes: i64, required_bytes: i64) -> Result<bool, String> {
    if required_bytes <= 0 {
        Ok(free_bytes > STORAGE_HEADROOM_BYTES)
    } else {
        Ok(free_bytes >= required_bytes.saturating_add(STORAGE_HEADROOM_BYTES))
    }
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "parseCatalog" => crate::codec::to_json(parse_catalog(crate::codec::arg(args, 0)?)),
        "assessRam" => crate::codec::to_json(assess_ram(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "recommendedThreads" => {
            crate::codec::to_json(recommended_threads(crate::codec::arg(args, 0)?))
        }
        "recommendedBatchThreads" => {
            crate::codec::to_json(recommended_batch_threads(crate::codec::arg(args, 0)?))
        }
        "recommendedCtxSize" => {
            crate::codec::to_json(recommended_ctx_size(crate::codec::arg(args, 0)?))
        }
        "formatSizeGb" => crate::codec::to_json(format_size_gb(crate::codec::arg(args, 0)?)),
        "validateGgufHeader" => {
            crate::codec::to_json(validate_gguf_header(crate::codec::arg(args, 0)?))
        }
        "sanitizeFilename" => crate::codec::to_json(sanitize_filename(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "listGgufFiles" => crate::codec::to_json(list_gguf_files(crate::codec::arg(args, 0)?)),
        "deleteModelFile" => crate::codec::to_json(delete_model_file(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "hasEnoughSpace" => crate::codec::to_json(has_enough_space(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn assesses_ram_and_sanitizes_filename() {
        assert_eq!(assess_ram(8 * 1024 * 1024 * 1024, 4).unwrap(), "OK");
        assert_eq!(
            sanitize_filename(Some("/tmp/My Model?.gguf".to_string()), 1).unwrap(),
            "My_Model_.gguf"
        );
    }
}

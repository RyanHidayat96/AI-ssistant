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

#[derive(Serialize, Clone)]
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
    quality_score: i32,
    summary: String,
    summary_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FitAssessmentJson {
    tier: String,
    ram_ratio_pct: i32,
    storage_ok: bool,
    reason_code: String,
    is_top_pick: bool,
    optimal_max_bytes: i64,
    safe_max_bytes: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RankedCatalogEntryJson {
    #[serde(flatten)]
    entry: CatalogEntryJson,
    fit_tier: String,
    ram_ratio_pct: i32,
    storage_ok: bool,
    reason_code: String,
    is_top_pick: bool,
    optimal_max_bytes: i64,
    safe_max_bytes: i64,
}

fn parse_catalog_entries(json_raw: Option<&str>) -> Vec<CatalogEntryJson> {
    let Some(raw) = json_raw else {
        return Vec::new();
    };
    if raw.trim().is_empty() {
        return Vec::new();
    }
    let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(raw) else {
        return Vec::new();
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
        let quality_score = obj
            .get("qualityScore")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(if recommended { 75 } else { 50 })
            .clamp(0, 100);
        let summary = obj
            .get("summary")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let summary_id = obj
            .get("summaryId")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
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
            quality_score,
            summary,
            summary_id,
        });
    }
    out
}

pub fn parse_catalog(json_raw: Option<String>) -> Result<String, String> {
    let out = parse_catalog_entries(json_raw.as_deref());
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

fn evaluate_fit(
    total_ram_bytes: i64,
    avail_ram_bytes: i64,
    free_storage_bytes: i64,
    size_bytes: i64,
    min_ram_gb: i32,
    is_arm64: bool,
    is_downloaded: bool,
) -> FitAssessmentJson {
    let storage_ok = is_downloaded
        || free_storage_bytes <= 0 && size_bytes <= 0
        || has_enough_space(free_storage_bytes, size_bytes).unwrap_or(false);
    let ram_ratio_pct = if total_ram_bytes > 0 && size_bytes > 0 {
        (((size_bytes as f64 / total_ram_bytes as f64) * 100.0).round() as i32).clamp(1, 999)
    } else {
        0
    };
    let optimal_max_bytes = if total_ram_bytes > 0 {
        (total_ram_bytes as f64 * 0.38) as i64
    } else {
        0
    };
    let safe_max_bytes = if total_ram_bytes > 0 {
        (total_ram_bytes as f64 * 0.50) as i64
    } else {
        0
    };

    let (tier, reason_code) = if !is_arm64 {
        ("UNSUPPORTED", "UNSUPPORTED_ABI")
    } else if !storage_ok {
        ("UNSUPPORTED", "LOW_STORAGE")
    } else if total_ram_bytes <= 0 {
        ("BALANCED", "OK")
    } else {
        let total_gb = total_ram_bytes as f64 / (1024.0 * 1024.0 * 1024.0);
        let ratio = if size_bytes > 0 {
            size_bytes as f64 / total_ram_bytes as f64
        } else {
            0.0
        };
        let min_gb = f64::from(min_ram_gb.max(1));
        if ratio > 0.62 || total_gb < min_gb * 0.80 {
            ("UNSUPPORTED", "LOW_RAM")
        } else if ratio > 0.50 || total_gb < min_gb * 0.90 {
            ("HEAVY", "TIGHT_RAM")
        } else if ratio > 0.38 || total_gb < min_gb {
            ("BALANCED", "BALANCED_HEADROOM")
        } else if avail_ram_bytes > 0 && avail_ram_bytes < 900_000_000 {
            ("BALANCED", "LOW_AVAIL_RAM")
        } else {
            ("OPTIMAL", "OK")
        }
    };

    FitAssessmentJson {
        tier: tier.to_string(),
        ram_ratio_pct,
        storage_ok,
        reason_code: reason_code.to_string(),
        is_top_pick: false,
        optimal_max_bytes,
        safe_max_bytes,
    }
}

pub fn assess_model_fit(
    total_ram_bytes: i64,
    avail_ram_bytes: i64,
    free_storage_bytes: i64,
    size_bytes: i64,
    min_ram_gb: i32,
    is_arm64: bool,
    is_downloaded: bool,
) -> Result<String, String> {
    let fit = evaluate_fit(
        total_ram_bytes,
        avail_ram_bytes,
        free_storage_bytes,
        size_bytes,
        min_ram_gb,
        is_arm64,
        is_downloaded,
    );
    serde_json::to_string(&fit).map_err(|e| e.to_string())
}

fn fit_tier_rank(tier: &str) -> i32 {
    match tier {
        "OPTIMAL" => 0,
        "BALANCED" => 1,
        "HEAVY" => 2,
        _ => 3,
    }
}

pub fn rank_catalog_for_device(
    catalog_json: Option<String>,
    total_ram_bytes: i64,
    avail_ram_bytes: i64,
    free_storage_bytes: i64,
    is_arm64: bool,
    downloaded_ids_json: Option<String>,
) -> Result<String, String> {
    let entries = parse_catalog_entries(catalog_json.as_deref());
    let downloaded: Vec<String> = downloaded_ids_json
        .as_deref()
        .and_then(|raw| serde_json::from_str::<Vec<String>>(raw).ok())
        .unwrap_or_default();

    let mut ranked: Vec<RankedCatalogEntryJson> = entries
        .into_iter()
        .map(|entry| {
            let is_dl = downloaded.iter().any(|id| id == &entry.id);
            let fit = evaluate_fit(
                total_ram_bytes,
                avail_ram_bytes,
                free_storage_bytes,
                entry.size_bytes,
                entry.min_ram_gb,
                is_arm64,
                is_dl,
            );
            RankedCatalogEntryJson {
                entry,
                fit_tier: fit.tier,
                ram_ratio_pct: fit.ram_ratio_pct,
                storage_ok: fit.storage_ok,
                reason_code: fit.reason_code,
                is_top_pick: false,
                optimal_max_bytes: fit.optimal_max_bytes,
                safe_max_bytes: fit.safe_max_bytes,
            }
        })
        .collect();

    ranked.sort_by(|a, b| {
        fit_tier_rank(&a.fit_tier)
            .cmp(&fit_tier_rank(&b.fit_tier))
            .then_with(|| b.entry.quality_score.cmp(&a.entry.quality_score))
            .then_with(|| b.entry.recommended.cmp(&a.entry.recommended))
            .then_with(|| a.entry.size_bytes.cmp(&b.entry.size_bytes))
    });

    if let Some(best) = ranked
        .iter_mut()
        .find(|item| item.fit_tier == "OPTIMAL" && item.storage_ok)
    {
        best.is_top_pick = true;
    } else if let Some(best) = ranked
        .iter_mut()
        .find(|item| item.fit_tier == "BALANCED" && item.storage_ok)
    {
        best.is_top_pick = true;
    }

    serde_json::to_string(&ranked).map_err(|e| e.to_string())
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

pub fn compute_cpu_topology_plan(max_khz_json: Option<String>) -> Result<String, String> {
    let parsed: Vec<i64> = max_khz_json
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .and_then(|s| serde_json::from_str::<Vec<i64>>(s).ok())
        .unwrap_or_default();
    let n = parsed.len();
    let positive: Vec<i64> = parsed.iter().copied().filter(|&f| f > 0).collect();
    if n == 0 || positive.is_empty() {
        return Ok(serde_json::json!({
            "decodeThreads": 4,
            "batchThreads": 6,
            "decodeCpuMask": "",
            "batchCpuMask": "",
            "perfCores": 0,
            "totalCores": 0,
            "summary": "auto"
        })
        .to_string());
    }

    let min_f = *positive.iter().min().unwrap_or(&0);
    let max_f = *positive.iter().max().unwrap_or(&0);
    let is_hetero = max_f > min_f && (max_f - min_f) * 100 / max_f >= 10;

    let mut perf_indices: Vec<usize> = parsed
        .iter()
        .enumerate()
        .filter(|(_, f)| **f > min_f && **f > 0)
        .map(|(i, _)| i)
        .collect();

    let is_all_big = is_hetero && perf_indices.len() < 3 && n >= 6 && min_f >= 2_400_000;

    let (decode_threads, batch_threads, decode_cpu_mask, batch_cpu_mask, perf_cores, summary) =
        if is_hetero && !is_all_big && perf_indices.len() >= 2 && perf_indices.len() < n && n <= 64
        {
            perf_indices.sort_by(|&a, &b| parsed[b].cmp(&parsed[a]).then_with(|| b.cmp(&a)));
            let max_decode = (n - 1).max(1).min(6);
            let mut decode_cores: Vec<usize> =
                perf_indices.iter().copied().take(max_decode).collect();
            decode_cores.sort_unstable();
            let mut mask = 0u64;
            for &idx in &decode_cores {
                mask |= 1u64 << idx;
            }
            let mask_hex = format!("{mask:x}");
            let d_threads = (decode_cores.len() as i32).clamp(2, 6);
            let b_threads = recommended_batch_threads(n as i32)?;
            let summary = format!(
                "{}P+{}E cores (mask 0x{mask_hex})",
                perf_indices.len(),
                n - perf_indices.len()
            );
            (
                d_threads,
                b_threads,
                mask_hex,
                String::new(),
                perf_indices.len() as i32,
                summary,
            )
        } else {
            let d_threads = if is_all_big {
                (n as i32 - 2).clamp(2, 6)
            } else {
                recommended_threads(n as i32)?
            };
            let b_threads = recommended_batch_threads(n as i32)?;
            let p_cores = if is_all_big { n as i32 } else { 0 };
            let summary = if is_all_big {
                format!("{n} all-big cores")
            } else {
                format!("{n} cores")
            };
            (
                d_threads,
                b_threads,
                String::new(),
                String::new(),
                p_cores,
                summary,
            )
        };

    Ok(serde_json::json!({
        "decodeThreads": decode_threads,
        "batchThreads": batch_threads,
        "decodeCpuMask": decode_cpu_mask,
        "batchCpuMask": batch_cpu_mask,
        "perfCores": perf_cores,
        "totalCores": n as i32,
        "summary": summary
    })
    .to_string())
}

pub fn recommended_ctx_size(total_ram_bytes: i64) -> Result<i32, String> {
    if total_ram_bytes <= 0 {
        return Ok(4096);
    }
    let total_gb = total_ram_bytes as f64 / (1024.0 * 1024.0 * 1024.0);
    if total_gb >= 10.5 {
        Ok(16384)
    } else if total_gb >= 7.5 {
        Ok(8192)
    } else if total_gb >= 5.0 {
        Ok(4096)
    } else {
        Ok(2048)
    }
}

pub fn safe_max_ctx_for_model(
    filename: Option<String>,
    total_ram_bytes: i64,
) -> Result<i32, String> {
    let base = recommended_ctx_size(total_ram_bytes)?;
    let low = filename.unwrap_or_default().to_lowercase();
    let is_legacy_8k = low.contains("gemma-2")
        || low.contains("gemma2")
        || ((low.contains("llama-3-") || low.contains("llama3-") || low.contains("llama-3.0"))
            && !low.contains("llama-3.1")
            && !low.contains("llama-3.2")
            && !low.contains("llama32"));
    if is_legacy_8k {
        return Ok(base.min(8192));
    }
    let is_8b_or_9b =
        low.contains("-8b") || low.contains("-9b") || low.contains("_8b") || low.contains("_9b");
    let total_gb = if total_ram_bytes > 0 {
        total_ram_bytes as f64 / (1024.0 * 1024.0 * 1024.0)
    } else {
        0.0
    };
    if is_8b_or_9b && total_gb <= 12.5 {
        return Ok(base.min(8192));
    }
    Ok(base)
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
        "assessModelFit" => crate::codec::to_json(assess_model_fit(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
            crate::codec::arg(args, 5)?,
            crate::codec::arg(args, 6)?,
        )),
        "rankCatalogForDevice" => crate::codec::to_json(rank_catalog_for_device(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
            crate::codec::arg(args, 5)?,
        )),
        "recommendedThreads" => {
            crate::codec::to_json(recommended_threads(crate::codec::arg(args, 0)?))
        }
        "recommendedBatchThreads" => {
            crate::codec::to_json(recommended_batch_threads(crate::codec::arg(args, 0)?))
        }
        "computeCpuTopologyPlan" => {
            crate::codec::to_json(compute_cpu_topology_plan(crate::codec::arg(args, 0)?))
        }
        "recommendedCtxSize" => {
            crate::codec::to_json(recommended_ctx_size(crate::codec::arg(args, 0)?))
        }
        "safeMaxCtxForModel" => crate::codec::to_json(safe_max_ctx_for_model(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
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

    #[test]
    fn evaluates_fit_tiers_and_ranks_catalog_for_device() {
        let xiaomi_ram = 11_376_300i64 * 1024; // ~10.85 GiB (12 GB advertised)
        let free_disk = 35i64 * 1024 * 1024 * 1024;
        let qwen4b: Value = serde_json::from_str(
            &assess_model_fit(
                xiaomi_ram,
                2_500_000_000,
                free_disk,
                2_707_514_784,
                6,
                true,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(qwen4b["tier"], "OPTIMAL");
        assert_eq!(qwen4b["storageOk"], true);

        let qwen9b: Value = serde_json::from_str(
            &assess_model_fit(
                xiaomi_ram,
                2_500_000_000,
                free_disk,
                5_227_898_304,
                12,
                true,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(qwen9b["tier"], "BALANCED");

        let phone_4gb = 4i64 * 1024 * 1024 * 1024;
        let heavy_on_4gb: Value = serde_json::from_str(
            &assess_model_fit(
                phone_4gb,
                1_500_000_000,
                free_disk,
                2_707_514_784,
                6,
                true,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(heavy_on_4gb["tier"], "UNSUPPORTED");

        let no_disk: Value = serde_json::from_str(
            &assess_model_fit(
                xiaomi_ram,
                2_500_000_000,
                500_000_000,
                2_707_514_784,
                6,
                true,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(no_disk["tier"], "UNSUPPORTED");
        assert_eq!(no_disk["reasonCode"], "LOW_STORAGE");

        let non_arm64: Value = serde_json::from_str(
            &assess_model_fit(
                xiaomi_ram,
                2_500_000_000,
                free_disk,
                1_708_582_400,
                4,
                false,
                false,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(non_arm64["tier"], "UNSUPPORTED");
        assert_eq!(non_arm64["reasonCode"], "UNSUPPORTED_ABI");

        let catalog_sample = r#"[
          {"id":"gemma-2b","name":"Gemma 2B","filename":"g2.gguf","url":"https://e/g2.gguf","sizeBytes":1708582400,"minRamGb":4,"qualityScore":60},
          {"id":"qwen-4b","name":"Qwen 4B","filename":"q4.gguf","url":"https://e/q4.gguf","sizeBytes":2707514784,"minRamGb":6,"qualityScore":95},
          {"id":"qwen-9b","name":"Qwen 9B","filename":"q9.gguf","url":"https://e/q9.gguf","sizeBytes":5227898304,"minRamGb":12,"qualityScore":98}
        ]"#;
        let ranked: Value = serde_json::from_str(
            &rank_catalog_for_device(
                Some(catalog_sample.into()),
                xiaomi_ram,
                2_500_000_000,
                free_disk,
                true,
                None,
            )
            .unwrap(),
        )
        .unwrap();
        let arr = ranked.as_array().unwrap();
        assert_eq!(arr[0]["id"], "qwen-4b");
        assert_eq!(arr[0]["fitTier"], "OPTIMAL");
        assert_eq!(arr[0]["isTopPick"], true);
        assert_eq!(arr[1]["id"], "gemma-2b");
        assert_eq!(arr[1]["isTopPick"], false);
        assert_eq!(arr[2]["id"], "qwen-9b");
        assert_eq!(arr[2]["fitTier"], "BALANCED");
        assert_eq!(arr[2]["isTopPick"], false);

        assert_eq!(recommended_ctx_size(xiaomi_ram).unwrap(), 16384);
        assert_eq!(recommended_ctx_size(8 * 1024 * 1024 * 1024).unwrap(), 8192);
        assert_eq!(recommended_ctx_size(6 * 1024 * 1024 * 1024).unwrap(), 4096);
        assert_eq!(recommended_ctx_size(4 * 1024 * 1024 * 1024).unwrap(), 2048);

        let low_avail: Value = serde_json::from_str(
            &assess_model_fit(
                xiaomi_ram,
                700_000_000,
                free_disk,
                2_707_514_784,
                6,
                true,
                true,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(low_avail["tier"], "BALANCED");
        assert_eq!(low_avail["reasonCode"], "LOW_AVAIL_RAM");

        assert_eq!(
            safe_max_ctx_for_model(Some("gemma-2-2b-it-Q4_K_M.gguf".into()), xiaomi_ram).unwrap(),
            8192
        );
        assert_eq!(
            safe_max_ctx_for_model(Some("Qwen3-8B-heretic.Q4_K_M.gguf".into()), xiaomi_ram)
                .unwrap(),
            8192
        );
        assert_eq!(
            safe_max_ctx_for_model(Some("Qwen3.5-4B-SOMPOA.Q4_K_M.gguf".into()), xiaomi_ram)
                .unwrap(),
            16384
        );
    }

    #[test]
    fn computes_cpu_topology_plans() {
        let flagship: Value = serde_json::from_str(
            &compute_cpu_topology_plan(Some(
                "[1804800,1804800,1804800,1804800,2803200,2803200,2803200,3302400]".into(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(flagship["decodeThreads"], 4);
        assert_eq!(flagship["batchThreads"], 6);
        assert_eq!(flagship["decodeCpuMask"], "f0");
        assert_eq!(flagship["batchCpuMask"], "");
        assert_eq!(flagship["perfCores"], 4);
        assert_eq!(flagship["totalCores"], 8);

        let all_big: Value = serde_json::from_str(
            &compute_cpu_topology_plan(Some(
                "[3532800,3532800,3532800,3532800,3532800,3532800,4320000,4320000]".into(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(all_big["decodeThreads"], 6);
        assert_eq!(all_big["batchThreads"], 6);
        assert_eq!(all_big["decodeCpuMask"], "");

        let mid_2_6: Value = serde_json::from_str(
            &compute_cpu_topology_plan(Some(
                "[1800000,1800000,1800000,1800000,1800000,1800000,2400000,2400000]".into(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(mid_2_6["decodeThreads"], 2);
        assert_eq!(mid_2_6["batchThreads"], 6);
        assert_eq!(mid_2_6["decodeCpuMask"], "c0");

        let mid_4_4: Value = serde_json::from_str(
            &compute_cpu_topology_plan(Some(
                "[1800000,1800000,1800000,1800000,2600000,2600000,2600000,2600000]".into(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(mid_4_4["decodeThreads"], 4);
        assert_eq!(mid_4_4["batchThreads"], 6);
        assert_eq!(mid_4_4["decodeCpuMask"], "f0");

        let homo_4: Value = serde_json::from_str(
            &compute_cpu_topology_plan(Some("[1500000,1500000,1500000,1500000]".into())).unwrap(),
        )
        .unwrap();
        assert_eq!(homo_4["decodeThreads"], 2);
        assert_eq!(homo_4["batchThreads"], 2);
        assert_eq!(homo_4["decodeCpuMask"], "");

        let empty: Value =
            serde_json::from_str(&compute_cpu_topology_plan(Some("[]".into())).unwrap()).unwrap();
        assert_eq!(empty["decodeThreads"], 4);
        assert_eq!(empty["batchThreads"], 6);
        assert_eq!(empty["decodeCpuMask"], "");
        assert_eq!(empty["summary"], "auto");

        let none_val: Value =
            serde_json::from_str(&compute_cpu_topology_plan(None).unwrap()).unwrap();
        assert_eq!(none_val["decodeCpuMask"], "");
    }
}

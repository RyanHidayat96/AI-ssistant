//! Port of `ReaArtifactEngine.java`: artifact inspection, ASAR manifests,
//! Zip-Slip-safe archive extraction, plist inspection, firmware entropy scanning,
//! and binary/bundle comparison.

use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{BufReader, Read, Seek, SeekFrom};
use std::path::{Component, Path, PathBuf};
use zip::ZipArchive;

pub fn inspect_artifact(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({});
    };
    let file_name = path
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    let sha256 = compute_sha256(path);
    let header = read_header(path, 256);
    let detected_type = detect_file_type(&header, &file_name);
    let entropy_raw = compute_file_entropy(path);
    let entropy = (entropy_raw * 1000.0).round() / 1000.0;

    json!({
        "file_name": file_name,
        "path": trimmed,
        "size_bytes": meta.len(),
        "sha256": sha256,
        "detected_type": detected_type,
        "entropy": entropy,
        "is_packed_or_encrypted": entropy_raw > 7.2,
    })
}

pub fn inspect_asar(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    if !path.exists() {
        return json!({});
    }
    let header_bytes = read_header(path, 16);
    if header_bytes.len() < 16 {
        return json!({});
    }
    let pickle_size = read_u32_le(&header_bytes, 0);
    let header_size = read_u32_le(&header_bytes, 4);
    let _header_string_size = read_u32_le(&header_bytes, 8);
    let json_string_len = read_u32_le(&header_bytes, 12);

    let is_asar = pickle_size == 4
        && header_size > 8
        && json_string_len > 0
        && json_string_len <= header_size;
    if !is_asar {
        return json!({ "valid_asar": false });
    }

    let json_bytes = read_offset_bytes(path, 16, json_string_len as usize);
    let json_str = String::from_utf8_lossy(&json_bytes);
    match serde_json::from_str::<Value>(&json_str) {
        Ok(manifest) => {
            let mut files = Vec::new();
            flatten_asar_files("", manifest.get("files"), &mut files);
            json!({
                "valid_asar": true,
                "path": trimmed,
                "header_size_bytes": u64::from(header_size) + 8,
                "total_files_count": files.len(),
                "files": files,
            })
        }
        Err(e) => json!({
            "valid_asar": true,
            "error": e.to_string(),
        }),
    }
}

pub fn extract_artifact(archive_path: &str, out_dir_str: &str) -> Value {
    let archive_trimmed = archive_path.trim();
    let out_trimmed = out_dir_str.trim();
    if archive_trimmed.is_empty() || out_trimmed.is_empty() {
        return json!({});
    }
    let archive_file = Path::new(archive_trimmed);
    if !archive_file.exists() {
        return json!({});
    }
    let out_dir = Path::new(out_trimmed);
    if let Err(e) = fs::create_dir_all(out_dir) {
        return json!({ "error": e.to_string() });
    }

    let lower = archive_file
        .file_name()
        .map(|s| s.to_string_lossy().to_lowercase())
        .unwrap_or_default();

    let extracted_count =
        if lower.ends_with(".zip") || lower.ends_with(".apk") || lower.ends_with(".jar") {
            match extract_zip(archive_file, out_dir) {
                Ok(n) => n,
                Err(msg) => return json!({ "error": msg }),
            }
        } else {
            // Matching Java: .asar unpack helper is a 0-count stub
            0
        };

    json!({
        "archive": archive_trimmed,
        "destination": out_trimmed,
        "extracted_count": extracted_count,
        "success": true,
    })
}

pub fn inspect_plist(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({});
    };
    let header = read_header(path, 16);
    let is_binary = header.len() >= 8 && header.starts_with(b"bplist00");
    if is_binary {
        json!({
            "is_binary_plist": true,
            "format": "bplist00",
            "size_bytes": meta.len(),
        })
    } else {
        let all = read_header(path, 65536);
        let content = String::from_utf8_lossy(&all);
        let char_count = content.chars().count();
        let snippet = if char_count > 500 {
            let truncated: String = content.chars().take(500).collect();
            format!("{truncated}...")
        } else {
            content.into_owned()
        };
        json!({
            "is_binary_plist": false,
            "format": "xml_plist",
            "content_snippet": snippet,
        })
    }
}

pub fn inspect_firmware_regions(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({});
    };

    let Ok(mut file) = File::open(path) else {
        return json!({});
    };
    let mut buf = vec![0u8; 65536];
    let mut regions = Vec::new();
    let mut signatures = Vec::new();
    let mut offset: u64 = 0;

    while let Ok(r) = file.read(&mut buf) {
        if r == 0 {
            break;
        }
        let ent = compute_buffer_entropy(&buf[..r]);
        regions.push(json!({
            "offset": offset,
            "size": r,
            "entropy": (ent * 100.0).round() / 100.0,
        }));
        scan_firmware_signatures(&buf[..r], offset, &mut signatures);
        offset += r as u64;
        if regions.len() >= 64 {
            break;
        }
    }

    json!({
        "path": trimmed,
        "size_bytes": meta.len(),
        "regions": regions,
        "discovered_signatures": signatures,
    })
}

pub fn compare_artifacts(path_a_str: &str, path_b_str: &str) -> Value {
    let a_trimmed = path_a_str.trim();
    let b_trimmed = path_b_str.trim();
    if a_trimmed.is_empty() || b_trimmed.is_empty() {
        return json!({});
    }
    let path_a = Path::new(a_trimmed);
    let path_b = Path::new(b_trimmed);
    let (Ok(meta_a), Ok(meta_b)) = (fs::metadata(path_a), fs::metadata(path_b)) else {
        return json!({});
    };

    let size_a = meta_a.len();
    let size_b = meta_b.len();
    let sha_a = compute_sha256(path_a);
    let sha_b = compute_sha256(path_b);
    let identical = !sha_a.is_empty() && sha_a == sha_b;

    let mut obj = Map::new();
    obj.insert("file_a".into(), Value::String(a_trimmed.to_string()));
    obj.insert("file_b".into(), Value::String(b_trimmed.to_string()));
    obj.insert("size_a".into(), Value::from(size_a));
    obj.insert("size_b".into(), Value::from(size_b));
    obj.insert("same_size".into(), Value::Bool(size_a == size_b));
    obj.insert("sha256_a".into(), Value::String(sha_a));
    obj.insert("sha256_b".into(), Value::String(sha_b));
    obj.insert("identical".into(), Value::Bool(identical));
    if !identical {
        obj.insert(
            "first_mismatch_offset".into(),
            Value::from(find_first_byte_mismatch(path_a, path_b)),
        );
    }
    Value::Object(obj)
}

pub fn compare_bundles(path_a_str: &str, path_b_str: &str) -> Value {
    let a_trimmed = path_a_str.trim();
    let b_trimmed = path_b_str.trim();
    if a_trimmed.is_empty() || b_trimmed.is_empty() {
        return json!({});
    }
    let path_a = Path::new(a_trimmed);
    let path_b = Path::new(b_trimmed);
    if !path_a.exists() || !path_b.exists() {
        return json!({});
    }

    let map_a = read_zip_entries(path_a);
    let map_b = read_zip_entries(path_b);

    let mut added = Vec::new();
    let mut removed = Vec::new();
    let mut modified = Vec::new();

    for (k, size_new) in &map_b {
        match map_a.get(k) {
            None => added.push(Value::String(k.clone())),
            Some(size_old) if size_old != size_new => {
                modified.push(json!({
                    "file": k,
                    "size_old": size_old,
                    "size_new": size_new,
                }));
            }
            _ => {}
        }
    }
    for k in map_a.keys() {
        if !map_b.contains_key(k) {
            removed.push(Value::String(k.clone()));
        }
    }

    let total_changes = added.len() + removed.len() + modified.len();
    json!({
        "bundle_a": a_trimmed,
        "bundle_b": b_trimmed,
        "added_files": added,
        "removed_files": removed,
        "modified_files": modified,
        "total_changes": total_changes,
    })
}

fn flatten_asar_files(prefix: &str, files_val: Option<&Value>, out: &mut Vec<String>) {
    let Some(Value::Object(map)) = files_val else {
        return;
    };
    for (name, item) in map {
        let Some(item_obj) = item.as_object() else {
            continue;
        };
        let path = if prefix.is_empty() {
            name.clone()
        } else {
            format!("{prefix}/{name}")
        };
        if let Some(sub_files) = item_obj.get("files") {
            flatten_asar_files(&path, Some(sub_files), out);
        } else {
            let size = item_obj.get("size").and_then(Value::as_u64).unwrap_or(0);
            out.push(format!("{path} ({size} bytes)"));
        }
    }
}

fn validate_relative_zip_entry(name: &str) -> Result<PathBuf, String> {
    if name.starts_with('/') || name.starts_with('\\') {
        return Err(format!("Archive entry escapes destination: {name}"));
    }
    let mut rel = PathBuf::new();
    for part in name.split(['/', '\\']) {
        if part.is_empty() || part == "." {
            continue;
        }
        if part == ".." || part.contains(':') {
            return Err(format!("Archive entry escapes destination: {name}"));
        }
        for comp in Path::new(part).components() {
            match comp {
                Component::Normal(s) => rel.push(s),
                Component::CurDir => {}
                Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                    return Err(format!("Archive entry escapes destination: {name}"));
                }
            }
        }
    }
    Ok(rel)
}

fn extract_zip(zip_path: &Path, out_dir: &Path) -> Result<usize, String> {
    let canonical_root = fs::canonicalize(out_dir).map_err(|e| e.to_string())?;
    let file = File::open(zip_path).map_err(|e| e.to_string())?;
    let mut archive = ZipArchive::new(file).map_err(|e| e.to_string())?;
    let mut count = 0usize;

    for i in 0..archive.len() {
        let mut entry = archive.by_index(i).map_err(|e| e.to_string())?;
        let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();
        let rel = validate_relative_zip_entry(&name)?;
        let target = canonical_root.join(&rel);
        if !target.starts_with(&canonical_root) {
            return Err(format!("Archive entry escapes destination: {name}"));
        }
        if entry.is_dir() || name.ends_with('/') || name.ends_with('\\') {
            fs::create_dir_all(&target).map_err(|e| e.to_string())?;
        } else {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent).map_err(|e| e.to_string())?;
                let canon_parent = fs::canonicalize(parent).map_err(|e| e.to_string())?;
                if !canon_parent.starts_with(&canonical_root) {
                    return Err(format!("Archive entry escapes destination: {name}"));
                }
            }
            let mut out = File::create(&target).map_err(|e| e.to_string())?;
            std::io::copy(&mut entry, &mut out).map_err(|e| e.to_string())?;
            count += 1;
        }
    }
    Ok(count)
}

fn read_zip_entries(zip_path: &Path) -> HashMap<String, u64> {
    let mut map = HashMap::new();
    let Ok(file) = File::open(zip_path) else {
        return map;
    };
    let Ok(mut archive) = ZipArchive::new(file) else {
        return map;
    };
    for i in 0..archive.len() {
        let Ok(entry) = archive.by_index(i) else {
            continue;
        };
        if !entry.is_dir() {
            let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();
            map.insert(name, entry.size());
        }
    }
    map
}

fn detect_file_type(header: &[u8], name: &str) -> &'static str {
    if header.len() >= 4 && header[..4] == [0x7F, b'E', b'L', b'F'] {
        return "ELF";
    }
    if header.len() >= 4 && header[..4] == [b'P', b'K', 3, 4] {
        return "ZIP/APK";
    }
    if header.len() >= 4 && header[..4] == *b"dex\n" {
        return "DEX";
    }
    if header.len() >= 16 && &header[..16] == b"SQLite format 3\0" {
        return "SQLITE";
    }
    if header.len() >= 4 && header[..4] == [0x00, b'a', b's', b'm'] {
        return "WASM";
    }
    if name.ends_with(".asar") {
        return "ELECTRON_ASAR";
    }
    "GENERIC_BINARY"
}

fn compute_file_entropy(path: &Path) -> f64 {
    let buf = read_header(path, 65536);
    compute_buffer_entropy(&buf)
}

fn compute_buffer_entropy(data: &[u8]) -> f64 {
    if data.is_empty() {
        return 0.0;
    }
    let mut counts = [0usize; 256];
    for &b in data {
        counts[usize::from(b)] += 1;
    }
    let len = data.len() as f64;
    let mut entropy = 0.0;
    for count in counts {
        if count > 0 {
            let p = (count as f64) / len;
            entropy -= p * p.log2();
        }
    }
    entropy
}

fn scan_firmware_signatures(buf: &[u8], base_offset: u64, out: &mut Vec<Value>) {
    if buf.len() < 2 {
        return;
    }
    for i in 0..=buf.len() - 2 {
        if i + 4 <= buf.len() && &buf[i..i + 4] == b"hsqs" {
            out.push(json!({
                "type": "squashfs",
                "offset": base_offset + i as u64,
            }));
        }
        if buf[i] == 0x1F && buf[i + 1] == 0x8B {
            out.push(json!({
                "type": "gzip",
                "offset": base_offset + i as u64,
            }));
        }
    }
}

fn find_first_byte_mismatch(a: &Path, b: &Path) -> i64 {
    let (Ok(fa), Ok(fb)) = (File::open(a), File::open(b)) else {
        return -1;
    };
    let mut ra = BufReader::new(fa);
    let mut rb = BufReader::new(fb);
    let mut ba = [0u8; 4096];
    let mut bb = [0u8; 4096];
    let mut off = 0i64;
    loop {
        let Ok(na) = ra.read(&mut ba) else {
            return -1;
        };
        let Ok(nb) = rb.read(&mut bb) else {
            return -1;
        };
        let min = na.min(nb);
        for i in 0..min {
            if ba[i] != bb[i] {
                return off + i as i64;
            }
        }
        off += min as i64;
        if min == 0 || na != nb {
            return off;
        }
    }
}

pub(crate) fn read_header(path: &Path, max_len: usize) -> Vec<u8> {
    let Ok(mut file) = File::open(path) else {
        return Vec::new();
    };
    let mut buf = vec![0u8; max_len];
    let Ok(r) = file.read(&mut buf) else {
        return Vec::new();
    };
    buf.truncate(r);
    buf
}

fn read_offset_bytes(path: &Path, offset: u64, max_len: usize) -> Vec<u8> {
    let Ok(mut file) = File::open(path) else {
        return Vec::new();
    };
    if offset > 0 && file.seek(SeekFrom::Start(offset)).is_err() {
        return Vec::new();
    }
    let mut buf = vec![0u8; max_len];
    let Ok(r) = file.read(&mut buf) else {
        return Vec::new();
    };
    buf.truncate(r);
    buf
}

pub(crate) fn compute_sha256(path: &Path) -> String {
    let Ok(mut file) = File::open(path) else {
        return String::new();
    };
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 8192];
    loop {
        let Ok(r) = file.read(&mut buf) else {
            return String::new();
        };
        if r == 0 {
            break;
        }
        hasher.update(&buf[..r]);
    }
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(64);
    for b in digest {
        hex.push_str(&format!("{b:02x}"));
    }
    hex
}

fn read_u32_le(data: &[u8], offset: usize) -> u32 {
    if offset + 4 > data.len() {
        return 0;
    }
    u32::from_le_bytes([
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ])
}

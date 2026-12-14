//! Port of `ReaManagedEngine.java`: Flutter/Dart AOT APK detection, WASM
//! section + export inspection, SQLite header inspection, EVM selector scan, and ELF check.

use serde_json::{Value, json};
use std::collections::BTreeSet;
use std::fs::{self, File};
use std::path::Path;
use zip::ZipArchive;

pub fn managed_identify_flutter(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    if !path.exists() {
        return json!({});
    }

    let mut is_flutter = false;
    let mut has_dart_aot = false;
    let mut abis = BTreeSet::<String>::new();

    if path.is_file() && (trimmed.ends_with(".apk") || trimmed.ends_with(".zip")) {
        if let Ok(file) = File::open(path)
            && let Ok(mut archive) = ZipArchive::new(file)
        {
            for i in 0..archive.len() {
                if let Ok(entry) = archive.by_index(i) {
                    let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();
                    if name.contains("libflutter.so") {
                        is_flutter = true;
                        extract_abi(&name, &mut abis);
                    }
                    if name.contains("libapp.so") {
                        has_dart_aot = true;
                    }
                    if name.contains("flutter_assets/") {
                        is_flutter = true;
                    }
                }
            }
        }
    } else if path.is_dir()
        && let Ok(entries) = fs::read_dir(path)
    {
        for entry in entries.flatten() {
            let name = entry.file_name().to_string_lossy().into_owned();
            if name.contains("flutter") {
                is_flutter = true;
            }
            if name == "libapp.so" {
                has_dart_aot = true;
            }
        }
    }

    let snapshot_type = if has_dart_aot {
        "AOT_COMPILED"
    } else if is_flutter {
        "JIT_OR_UNKNOWN"
    } else {
        "NONE"
    };

    let abi_list: Vec<String> = abis.into_iter().collect();
    json!({
        "is_flutter": is_flutter,
        "has_dart_aot": has_dart_aot,
        "supported_abis": abi_list,
        "snapshot_type": snapshot_type,
    })
}

pub fn managed_inspect_wasm(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    if !path.exists() {
        return json!({});
    }
    let bytes = crate::artifact::read_header(path, 65536);
    let valid_wasm = bytes.len() >= 8 && bytes[..4] == [0x00, b'a', b's', b'm'];
    if !valid_wasm {
        return json!({ "valid_wasm": false });
    }
    let version = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
    let mut pos = 8usize;
    let mut sections = Vec::new();
    let mut exports = Vec::new();

    while pos < bytes.len() {
        let sec_id = bytes[pos];
        pos += 1;
        if pos >= bytes.len() {
            break;
        }
        let (sec_len, var_len) = read_varuint32(&bytes, pos);
        pos += var_len;
        let sec_len = sec_len as usize;

        sections.push(json!({
            "id": sec_id,
            "name": wasm_section_name(sec_id),
            "size_bytes": sec_len,
        }));

        if sec_id == 7 && pos.saturating_add(sec_len) <= bytes.len() {
            parse_wasm_exports(&bytes[pos..pos + sec_len], &mut exports);
        }
        pos = pos.saturating_add(sec_len);
    }

    json!({
        "valid_wasm": true,
        "version": version,
        "sections": sections,
        "exported_functions": exports,
    })
}

pub fn managed_inspect_sqlite_header(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({});
    };
    let header = crate::artifact::read_header(path, 100);
    let valid_sqlite = header.len() >= 18 && &header[..16] == b"SQLite format 3\0";
    if !valid_sqlite {
        return json!({ "valid_sqlite": false });
    }
    let mut page_size = (usize::from(header[16]) << 8) | usize::from(header[17]);
    if page_size == 1 {
        page_size = 65536;
    }
    let is_wal_mode = header[18] == 2;

    json!({
        "valid_sqlite": true,
        "path": trimmed,
        "page_size": page_size,
        "is_wal_mode": is_wal_mode,
        "file_size_bytes": meta.len(),
    })
}

pub fn managed_inspect_evm(bytecode_hex: &str) -> Value {
    let trimmed = bytecode_hex.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let hex = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    let code = hex_to_bytes(hex);
    let mut selectors = Vec::<String>::new();
    if code.len() > 6 {
        for i in 0..code.len() - 6 {
            if code[i] == 0x63
                && (code[i + 5] == 0x14 || (i + 6 < code.len() && code[i + 6] == 0x14))
            {
                let sel = format!(
                    "0x{:02x}{:02x}{:02x}{:02x}",
                    code[i + 1],
                    code[i + 2],
                    code[i + 3],
                    code[i + 4]
                );
                if !selectors.contains(&sel) {
                    selectors.push(sel);
                }
            }
        }
    }

    json!({
        "bytecode_bytes": code.len(),
        "selectors_count": selectors.len(),
        "function_selectors": selectors,
    })
}

pub fn managed_is_elf(path_str: &str) -> bool {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return false;
    }
    let hdr = crate::artifact::read_header(Path::new(trimmed), 4);
    hdr.len() >= 4 && hdr[..4] == [0x7F, b'E', b'L', b'F']
}

fn extract_abi(path: &str, abis: &mut BTreeSet<String>) {
    if path.contains("arm64-v8a") {
        abis.insert("arm64-v8a".to_string());
    } else if path.contains("armeabi-v7a") {
        abis.insert("armeabi-v7a".to_string());
    } else if path.contains("x86_64") {
        abis.insert("x86_64".to_string());
    } else if path.contains("x86") {
        abis.insert("x86".to_string());
    }
}

fn wasm_section_name(id: u8) -> String {
    match id {
        0 => "custom".to_string(),
        1 => "type".to_string(),
        2 => "import".to_string(),
        3 => "function".to_string(),
        4 => "table".to_string(),
        5 => "memory".to_string(),
        6 => "global".to_string(),
        7 => "export".to_string(),
        8 => "start".to_string(),
        9 => "element".to_string(),
        10 => "code".to_string(),
        11 => "data".to_string(),
        other => format!("unknown_{other}"),
    }
}

fn read_varuint32(data: &[u8], offset: usize) -> (u32, usize) {
    let mut result = 0u32;
    let mut shift = 0u32;
    let mut pos = offset;
    let mut size = 0usize;
    while pos < data.len() && shift < 35 {
        let b = data[pos];
        pos += 1;
        size += 1;
        result |= u32::from(b & 0x7F) << shift;
        if (b & 0x80) == 0 {
            break;
        }
        shift += 7;
    }
    (result, size.max(1))
}

fn parse_wasm_exports(sec: &[u8], out: &mut Vec<Value>) {
    let (count, mut pos) = read_varuint32(sec, 0);
    for _ in 0..count {
        if pos >= sec.len() {
            break;
        }
        let (str_len, s_bytes) = read_varuint32(sec, pos);
        pos += s_bytes;
        let str_len = str_len as usize;
        if pos.saturating_add(str_len) >= sec.len() {
            break;
        }
        let name = String::from_utf8_lossy(&sec[pos..pos + str_len]).into_owned();
        pos += str_len;
        let kind = sec[pos];
        pos += 1;
        if pos >= sec.len() {
            break;
        }
        let (index, i_bytes) = read_varuint32(sec, pos);
        pos += i_bytes;

        out.push(json!({
            "name": name,
            "kind": if kind == 0 { "function".to_string() } else { format!("kind_{kind}") },
            "index": index,
        }));
    }
}

fn hex_to_bytes(hex: &str) -> Vec<u8> {
    let bytes = hex.as_bytes();
    let mut out = Vec::with_capacity(bytes.len() / 2);
    let mut i = 0;
    while i + 1 < bytes.len() {
        let hi = (bytes[i] as char).to_digit(16).unwrap_or(0) as u8;
        let lo = (bytes[i + 1] as char).to_digit(16).unwrap_or(0) as u8;
        out.push((hi << 4) | lo);
        i += 2;
    }
    out
}

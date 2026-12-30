//! DEX bytecode class/method parser, disassembler, and JNI binding scanner.

use crate::apk::find_sibling_split_paths;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use zip::ZipArchive;

const ACC_NATIVE: i32 = 0x0100;
const MAX_METHOD_INSNS: usize = 160;
const MAX_ELF_BYTES: u64 = 6 * 1024 * 1024;
const MAX_SO_SCAN: usize = 12;

#[derive(Debug, Clone, Copy)]
struct DexHeader {
    string_ids_size: usize,
    string_ids_off: usize,
    type_ids_size: usize,
    type_ids_off: usize,
    proto_ids_off: usize,
    field_ids_size: usize,
    field_ids_off: usize,
    method_ids_size: usize,
    method_ids_off: usize,
    class_defs_size: usize,
    class_defs_off: usize,
}

impl DexHeader {
    fn parse(dex: &[u8]) -> Self {
        Self {
            string_ids_size: read_nonneg_usize(dex, 56),
            string_ids_off: read_nonneg_usize(dex, 60),
            type_ids_size: read_nonneg_usize(dex, 64),
            type_ids_off: read_nonneg_usize(dex, 68),
            proto_ids_off: read_nonneg_usize(dex, 76),
            field_ids_size: read_nonneg_usize(dex, 80),
            field_ids_off: read_nonneg_usize(dex, 84),
            method_ids_size: read_nonneg_usize(dex, 88),
            method_ids_off: read_nonneg_usize(dex, 92),
            class_defs_size: read_nonneg_usize(dex, 96),
            class_defs_off: read_nonneg_usize(dex, 100),
        }
    }
}

fn for_each_dex<F>(path_str: &str, mut visitor: F)
where
    F: FnMut(&str, &[u8]) -> bool,
{
    let clean = path_str.trim();
    if clean.is_empty() {
        return;
    }
    let path = Path::new(clean);
    if !path.is_file() {
        return;
    }
    let low = path
        .file_name()
        .map(|s| s.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();

    if low.ends_with(".dex") {
        if let Ok(dex) = fs::read(path) {
            let name = path
                .file_name()
                .map(|s| s.to_string_lossy().into_owned())
                .unwrap_or_default();
            let _ = visitor(&name, &dex);
        }
        return;
    }

    if !(low.ends_with(".apk") || low.ends_with(".zip")) {
        return;
    }
    let Ok(file) = File::open(path) else {
        return;
    };
    let Ok(mut zf) = ZipArchive::new(file) else {
        return;
    };
    let mut dex_names = Vec::new();
    for i in 0..zf.len() {
        if let Ok(entry) = zf.by_index(i) {
            let n = entry.name().map(|c| c.into_owned()).unwrap_or_default();
            if n.ends_with(".dex") && !n.contains('/') {
                dex_names.push(n);
            }
        }
    }
    dex_names.sort();
    for name in dex_names {
        let Ok(mut entry) = zf.by_name(&name) else {
            continue;
        };
        let mut dex = Vec::new();
        if entry.read_to_end(&mut dex).is_ok() && !visitor(&name, &dex) {
            break;
        }
    }
}

pub fn count_dex_entries(path_str: &str) -> Result<i64, String> {
    let clean = path_str.trim();
    if clean.is_empty() {
        return Ok(0);
    }
    let path = Path::new(clean);
    if !path.exists() {
        return Ok(0);
    }
    let low = path
        .file_name()
        .map(|s| s.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    if low.ends_with(".dex") {
        return Ok(1);
    }
    if !(low.ends_with(".apk") || low.ends_with(".zip")) {
        return Ok(0);
    }
    let Ok(file) = File::open(path) else {
        return Ok(0);
    };
    let Ok(mut zf) = ZipArchive::new(file) else {
        return Ok(0);
    };
    let mut count = 0i64;
    for i in 0..zf.len() {
        if let Ok(entry) = zf.by_index(i) {
            let n = entry.name().map(|c| c.into_owned()).unwrap_or_default();
            if n.ends_with(".dex") && !n.contains('/') {
                count += 1;
            }
        }
    }
    Ok(count)
}

pub fn find_class_dex_entry(path_str: &str, class_name: &str) -> Result<String, String> {
    let desc = normalize_descriptor(class_name);
    if desc.is_empty() {
        return Ok(String::new());
    }
    let mut found = String::new();
    for_each_dex(path_str, |entry, dex| {
        if find_class_def_offset(dex, &desc).is_some() {
            found = entry.to_string();
            return false;
        }
        true
    });
    Ok(found)
}

pub fn parse_class_members(path_str: &str, class_desc: &str) -> Result<Value, String> {
    let desc = normalize_descriptor(class_desc);
    if desc.is_empty() {
        return Ok(json!({"found": false}));
    }
    let mut out = json!({"found": false});
    for_each_dex(path_str, |entry, dex| {
        if let Some(mut parsed) = parse_class_members_in_dex(dex, &desc) {
            if let Some(obj) = parsed.as_object_mut() {
                obj.insert("found".to_string(), Value::Bool(true));
                obj.insert("dex_entry".to_string(), Value::String(entry.to_string()));
            }
            out = parsed;
            return false;
        }
        true
    });
    Ok(out)
}

fn parse_class_members_in_dex(dex: &[u8], desc: &str) -> Option<Value> {
    if !is_valid_dex(dex) {
        return None;
    }
    let h = DexHeader::parse(dex);
    let def_pos = find_class_def_offset(dex, desc)?;

    let access_flags = read_i32(dex, def_pos + 4);
    let super_idx = read_i32(dex, def_pos + 8);
    let mut obj = serde_json::Map::new();
    obj.insert("class_name".to_string(), Value::String(desc.to_string()));
    obj.insert(
        "access_flags".to_string(),
        Value::String(format!("0x{:x}", access_flags as u32)),
    );
    if super_idx >= 0 && (super_idx as usize) < h.type_ids_size {
        let sup = type_descriptor(
            dex,
            h.type_ids_off,
            super_idx as usize,
            h.string_ids_off,
            h.string_ids_size,
        );
        obj.insert("superclass".to_string(), Value::String(sup));
    }

    let class_data_off = read_nonneg_usize(dex, def_pos + 24);
    let mut methods = Vec::new();
    let mut fields = Vec::new();

    if class_data_off > 0 && class_data_off < dex.len() {
        let mut pos = class_data_off;
        let static_fields = uleb(dex, &mut pos) as usize;
        let instance_fields = uleb(dex, &mut pos) as usize;
        let direct_methods = uleb(dex, &mut pos) as usize;
        let virtual_methods = uleb(dex, &mut pos) as usize;

        for section_count in [static_fields, instance_fields] {
            let mut field_idx = 0usize;
            for _ in 0..section_count {
                field_idx = field_idx.saturating_add(uleb(dex, &mut pos) as usize);
                let flags = uleb(dex, &mut pos);
                if let Some((f_name, f_type)) = field_name_and_type(dex, &h, field_idx) {
                    fields.push(json!({
                        "name": f_name,
                        "type": f_type,
                        "access": format!("0x{:x}", flags as u32),
                    }));
                }
            }
        }

        for section_count in [direct_methods, virtual_methods] {
            let mut method_idx = 0usize;
            for _ in 0..section_count {
                method_idx = method_idx.saturating_add(uleb(dex, &mut pos) as usize);
                let flags = uleb(dex, &mut pos);
                let _code_off = uleb(dex, &mut pos);
                if let Some((m_name, m_sig)) = method_name_and_sig(dex, &h, method_idx) {
                    methods.push(json!({
                        "name": m_name,
                        "signature": m_sig,
                        "access": format!("0x{:x}", flags as u32),
                        "is_native": (flags & ACC_NATIVE) != 0,
                    }));
                }
            }
        }
    }

    obj.insert("methods".to_string(), Value::Array(methods));
    obj.insert("fields".to_string(), Value::Array(fields));
    Some(Value::Object(obj))
}

pub fn disassemble_method(
    path_str: &str,
    class_name: &str,
    method_name: &str,
) -> Result<Value, String> {
    let desc = normalize_descriptor(class_name);
    let target_method = method_name.trim();
    if desc.is_empty() || target_method.is_empty() {
        return Ok(json!({}));
    }

    let mut res = json!({});
    for_each_dex(path_str, |entry, dex| {
        if !is_valid_dex(dex) {
            return true;
        }
        let Some(def_off) = find_class_def_offset(dex, &desc) else {
            return true;
        };
        let h = DexHeader::parse(dex);
        let class_data_off = read_nonneg_usize(dex, def_off + 24);
        if class_data_off == 0 || class_data_off >= dex.len() {
            return false;
        }
        let mut pos = class_data_off;
        let static_fields = uleb(dex, &mut pos);
        let instance_fields = uleb(dex, &mut pos);
        let direct_methods = uleb(dex, &mut pos);
        let virtual_methods = uleb(dex, &mut pos);
        for _ in 0..(static_fields + instance_fields) {
            uleb(dex, &mut pos);
            uleb(dex, &mut pos);
        }

        let mut all_bytecode = String::new();
        let mut callees: Vec<String> = Vec::new();
        let mut fields: Vec<String> = Vec::new();
        let mut strings: Vec<String> = Vec::new();
        let mut matched_methods: Vec<Value> = Vec::new();
        let mut any_found = false;
        let mut any_native = false;
        let mut last_registers = 0i32;

        for section_count in [direct_methods, virtual_methods] {
            let mut method_idx = 0usize;
            for _ in 0..section_count {
                method_idx = method_idx.saturating_add(uleb(dex, &mut pos) as usize);
                let flags = uleb(dex, &mut pos);
                let code_off = uleb(dex, &mut pos) as usize;
                let m_name = method_name_of(dex, &h, method_idx);
                if m_name != target_method {
                    continue;
                }
                any_found = true;
                let is_native = (flags & ACC_NATIVE) != 0;
                if is_native {
                    any_native = true;
                }
                let sig = method_signature_of(dex, &h, method_idx);
                matched_methods.push(json!({
                    "name": m_name,
                    "signature": sig,
                    "access": format!("0x{:x}", flags as u32),
                    "is_native": is_native,
                }));

                all_bytecode.push_str(&format!(".method 0x{:x} {m_name}{sig}\n", flags as u32));
                if code_off > 0 && code_off.saturating_add(16) <= dex.len() {
                    let regs = i32::from(read_u16(dex, code_off));
                    last_registers = regs;
                    let ins = read_u16(dex, code_off + 2);
                    let insns_size = read_nonneg_usize(dex, code_off + 12);
                    all_bytecode.push_str(&format!(
                        "    .registers {regs} (ins={ins}, units={insns_size})\n"
                    ));
                    decode_code_item(
                        dex,
                        &h,
                        code_off + 16,
                        insns_size,
                        &mut all_bytecode,
                        &mut callees,
                        &mut fields,
                        &mut strings,
                        MAX_METHOD_INSNS,
                    );
                } else if is_native {
                    all_bytecode.push_str("    # ACC_NATIVE (implemented in JNI .so library)\n");
                } else {
                    all_bytecode.push_str("    # no code_item (abstract/interface)\n");
                }
                all_bytecode.push_str(".end method\n\n");
            }
        }

        if any_found {
            res = json!({
                "found": true,
                "dex_entry": entry,
                "methods": matched_methods,
                "registers": last_registers,
                "is_native": any_native,
                "bytecode": all_bytecode.trim(),
                "callees": callees,
                "fields_used": fields,
                "strings_used": strings,
            });
        }
        false
    });
    Ok(res)
}

pub fn trace_method_or_class_references(
    path_str: &str,
    query: &str,
    limit: i64,
) -> Result<Value, String> {
    let max = if limit <= 0 {
        40
    } else {
        (limit as usize).min(120)
    };
    let clean_q = query.trim();
    if clean_q.is_empty() {
        return Ok(Value::Array(Vec::new()));
    }
    let q_low = clean_q.to_ascii_lowercase();
    let q_slash = q_low.replace('.', "/");
    let mut callers: Vec<Value> = Vec::new();

    for_each_dex(path_str, |entry, dex| {
        if callers.len() >= max || !is_valid_dex(dex) {
            return callers.len() < max;
        }
        let h = DexHeader::parse(dex);

        let mut hit_methods = HashMap::new();
        for i in 0..h.method_ids_size {
            let m_full = format_method_ref(dex, &h, i);
            let low = m_full.to_ascii_lowercase();
            if low.contains(&q_low) || low.contains(&q_slash) {
                hit_methods.insert(i, m_full);
            }
        }
        let mut hit_fields = HashMap::new();
        for i in 0..h.field_ids_size {
            let f_full = format_field_ref(dex, &h, i);
            let low = f_full.to_ascii_lowercase();
            if low.contains(&q_low) || low.contains(&q_slash) {
                hit_fields.insert(i, f_full);
            }
        }
        let mut hit_strings = HashMap::new();
        for i in 0..h.string_ids_size {
            let s = read_string_by_id(dex, i, h.string_ids_off, h.string_ids_size);
            let low = s.to_ascii_lowercase();
            if low.contains(&q_low) || (q_slash != q_low && low.contains(&q_slash)) {
                hit_strings.insert(i, s);
            }
        }

        if hit_methods.is_empty() && hit_fields.is_empty() && hit_strings.is_empty() {
            return true;
        }

        for c in 0..h.class_defs_size {
            if callers.len() >= max {
                break;
            }
            let def_off = h.class_defs_off + c * 32;
            if def_off + 32 > dex.len() {
                break;
            }
            let class_data_off = read_nonneg_usize(dex, def_off + 24);
            if class_data_off == 0 || class_data_off >= dex.len() {
                continue;
            }
            let caller_cls_idx = read_nonneg_usize(dex, def_off);
            let caller_class = type_descriptor(
                dex,
                h.type_ids_off,
                caller_cls_idx,
                h.string_ids_off,
                h.string_ids_size,
            );

            let mut pos = class_data_off;
            let sf = uleb(dex, &mut pos);
            let inf = uleb(dex, &mut pos);
            let dm = uleb(dex, &mut pos);
            let vm = uleb(dex, &mut pos);
            for _ in 0..(sf + inf) {
                uleb(dex, &mut pos);
                uleb(dex, &mut pos);
            }
            for section_count in [dm, vm] {
                let mut method_idx = 0usize;
                for _ in 0..section_count {
                    if callers.len() >= max {
                        break;
                    }
                    method_idx = method_idx.saturating_add(uleb(dex, &mut pos) as usize);
                    uleb(dex, &mut pos); // flags
                    let code_off = uleb(dex, &mut pos) as usize;
                    if code_off == 0 || code_off.saturating_add(16) > dex.len() {
                        continue;
                    }
                    let insns_size = read_nonneg_usize(dex, code_off + 12);
                    let caller_method = method_name_of(dex, &h, method_idx);
                    let caller_sig = method_signature_of(dex, &h, method_idx);
                    scan_method_for_xrefs(
                        dex,
                        code_off + 16,
                        insns_size,
                        entry,
                        &caller_class,
                        &caller_method,
                        &caller_sig,
                        &hit_methods,
                        &hit_fields,
                        &hit_strings,
                        &mut callers,
                        max,
                    );
                }
            }
        }
        callers.len() < max
    });

    Ok(Value::Array(callers))
}

pub fn discover_jni_bindings(path_str: &str, limit: i64) -> Result<Value, String> {
    let max = if limit <= 0 {
        30
    } else {
        (limit as usize).min(100)
    };
    let clean = path_str.trim();
    if clean.is_empty() || !Path::new(clean).exists() {
        return Ok(json!({}));
    }

    let mut native_methods: Vec<Value> = Vec::new();
    for_each_dex(clean, |entry, dex| {
        if native_methods.len() >= max || !is_valid_dex(dex) {
            return native_methods.len() < max;
        }
        let h = DexHeader::parse(dex);
        for c in 0..h.class_defs_size {
            if native_methods.len() >= max {
                break;
            }
            let def_off = h.class_defs_off + c * 32;
            if def_off + 32 > dex.len() {
                break;
            }
            let class_data_off = read_nonneg_usize(dex, def_off + 24);
            if class_data_off == 0 || class_data_off >= dex.len() {
                continue;
            }
            let cls_idx = read_nonneg_usize(dex, def_off);
            let cls_desc = type_descriptor(
                dex,
                h.type_ids_off,
                cls_idx,
                h.string_ids_off,
                h.string_ids_size,
            );
            let mut pos = class_data_off;
            let sf = uleb(dex, &mut pos);
            let inf = uleb(dex, &mut pos);
            let dm = uleb(dex, &mut pos);
            let vm = uleb(dex, &mut pos);
            for _ in 0..(sf + inf) {
                uleb(dex, &mut pos);
                uleb(dex, &mut pos);
            }
            for section_count in [dm, vm] {
                let mut method_idx = 0usize;
                for _ in 0..section_count {
                    if native_methods.len() >= max {
                        break;
                    }
                    method_idx = method_idx.saturating_add(uleb(dex, &mut pos) as usize);
                    let flags = uleb(dex, &mut pos);
                    uleb(dex, &mut pos);
                    if (flags & ACC_NATIVE) == 0 {
                        continue;
                    }
                    let m_name = method_name_of(dex, &h, method_idx);
                    let sig = method_signature_of(dex, &h, method_idx);
                    native_methods.push(json!({
                        "class_name": descriptor_to_dot(&cls_desc),
                        "method_name": m_name,
                        "signature": sig,
                        "expected_jni_symbol": to_jni_mangled_name(&cls_desc, &m_name),
                        "dex_entry": entry,
                    }));
                }
            }
        }
        native_methods.len() < max
    });

    let mut containers: Vec<PathBuf> = Vec::new();
    let path = Path::new(clean);
    let low = path
        .file_name()
        .map(|s| s.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    if low.ends_with(".apk") || low.ends_with(".zip") {
        containers.push(path.to_path_buf());
        containers.extend(find_sibling_split_paths(path));
    }

    let mut native_libs: Vec<Value> = Vec::new();
    let mut jni_symbols: Vec<Value> = Vec::new();
    let mut so_scanned = 0usize;

    for container in containers {
        if so_scanned >= MAX_SO_SCAN {
            break;
        }
        let Ok(file) = File::open(&container) else {
            continue;
        };
        let Ok(mut zf) = ZipArchive::new(file) else {
            continue;
        };
        let container_name = container
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        for idx in 0..zf.len() {
            if so_scanned >= MAX_SO_SCAN {
                break;
            }
            let Ok(entry) = zf.by_index(idx) else {
                continue;
            };
            let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();
            if !(name.starts_with("lib/") && name.ends_with(".so")) {
                continue;
            }
            native_libs.push(Value::String(format!("{container_name}:{name}")));
            so_scanned += 1;

            let mut elf = Vec::new();
            if entry.take(MAX_ELF_BYTES).read_to_end(&mut elf).is_ok() {
                let exports = scan_jni_export_strings(&elf);
                if !exports.is_empty() {
                    let syms: Vec<Value> =
                        exports.into_iter().take(25).map(Value::String).collect();
                    jni_symbols.push(json!({
                        "library": name,
                        "container": container_name,
                        "jni_symbols": syms,
                    }));
                }
            }
        }
    }

    Ok(json!({
        "native_methods": native_methods,
        "native_method_count": native_methods.len(),
        "native_libraries": native_libs,
        "matched_so_exports": jni_symbols,
    }))
}

#[allow(clippy::too_many_arguments)]
fn decode_code_item(
    dex: &[u8],
    h: &DexHeader,
    insns_start: usize,
    insns_units: usize,
    out: &mut String,
    callees: &mut Vec<String>,
    fields: &mut Vec<String>,
    strings: &mut Vec<String>,
    max_insns: usize,
) {
    let end_off = dex
        .len()
        .min(insns_start.saturating_add(insns_units.saturating_mul(2)));
    let mut pc = 0usize;
    let mut decoded = 0usize;
    while pc < insns_units && insns_start + pc * 2 + 2 <= end_off && decoded < max_insns {
        let off = insns_start + pc * 2;
        let unit0 = read_u16(dex, off);
        let op = (unit0 & 0xFF) as u8;
        let width = instruction_width(dex, off, unit0, insns_units - pc);
        if width == 0 || pc + width > insns_units {
            break;
        }

        let v_a = (unit0 >> 8) & 0x0F;
        let v_b = (unit0 >> 12) & 0x0F;
        let v_aa = (unit0 >> 8) & 0xFF;

        let mnem = opcode_mnemonic(op);
        let detail = if op == 0x12 {
            let lit = ((v_b as i32) << 28) >> 28;
            format!("v{v_a}, {lit}")
        } else if op == 0x13 && width >= 2 {
            let lit = read_u16(dex, off + 2) as i16;
            format!("v{v_aa}, {lit}")
        } else if matches!(op, 0x14..=0x16 | 0x19) && width >= 2 {
            let val = if width >= 3 {
                read_i32(dex, off + 2)
            } else {
                i32::from(read_u16(dex, off + 2) as i16)
            };
            format!("v{v_aa}, 0x{:x}", val as u32)
        } else if op == 0x1a && width >= 2 {
            let str_idx = usize::from(read_u16(dex, off + 2));
            let s = read_string_by_id(dex, str_idx, h.string_ids_off, h.string_ids_size);
            if strings.len() < 30 {
                push_unique(strings, s.clone());
            }
            format!("v{v_aa}, \"{}\"", truncate_escaped(&s, 90))
        } else if op == 0x1b && width >= 3 {
            let str_idx = read_nonneg_usize(dex, off + 2);
            let s = read_string_by_id(dex, str_idx, h.string_ids_off, h.string_ids_size);
            if strings.len() < 30 {
                push_unique(strings, s.clone());
            }
            format!("v{v_aa}, \"{}\"", truncate_escaped(&s, 90))
        } else if matches!(op, 0x1c | 0x1f | 0x22) && width >= 2 {
            let type_idx = usize::from(read_u16(dex, off + 2));
            let t = type_descriptor(
                dex,
                h.type_ids_off,
                type_idx,
                h.string_ids_off,
                h.string_ids_size,
            );
            format!("v{v_aa}, {t}")
        } else if (0x52..=0x6d).contains(&op) && width >= 2 {
            let fld_idx = usize::from(read_u16(dex, off + 2));
            let r = format_field_ref(dex, h, fld_idx);
            if fields.len() < 30 {
                push_unique(fields, r.clone());
            }
            let prefix = if op >= 0x60 {
                format!("v{v_aa}")
            } else {
                format!("v{v_a}, v{v_b}")
            };
            format!("{prefix}, {r}")
        } else if (matches!(op, 0x6e..=0x72) || matches!(op, 0x74..=0x78)) && width >= 3 {
            let m_idx = usize::from(read_u16(dex, off + 2));
            let r = format_method_ref(dex, h, m_idx);
            if callees.len() < 40 {
                push_unique(callees, r.clone());
            }
            let args = format_invoke_args(dex, off, op, unit0);
            format!("{args}, {r}")
        } else if (0x32..=0x3d).contains(&op) && width >= 2 {
            let rel = i32::from(read_u16(dex, off + 2) as i16);
            let target = (pc as i32).wrapping_add(rel) as u32;
            let prefix = if op <= 0x37 {
                format!("v{v_a}, v{v_b}")
            } else {
                format!("v{v_aa}")
            };
            format!("{prefix}, -> +0x{target:x}")
        } else if (0x28..=0x2a).contains(&op) {
            let rel = if op == 0x28 {
                i32::from((v_aa as u8) as i8)
            } else if op == 0x29 {
                i32::from(read_u16(dex, off + 2) as i16)
            } else {
                read_i32(dex, off + 2)
            };
            let target = (pc as i32).wrapping_add(rel) as u32;
            format!("-> +0x{target:x}")
        } else if (0x0a..=0x11).contains(&op) && op != 0x0e {
            format!("v{v_aa}")
        } else {
            String::new()
        };

        out.push_str(&format!("    {pc:04x}: {mnem:<18} {detail}\n"));
        pc += width;
        decoded += 1;
    }
    if pc < insns_units {
        out.push_str(&format!(
            "    ... (truncated after {decoded} instructions of {insns_units} units)\n"
        ));
    }
}

#[allow(clippy::too_many_arguments)]
fn scan_method_for_xrefs(
    dex: &[u8],
    insns_start: usize,
    insns_units: usize,
    dex_entry: &str,
    caller_class: &str,
    caller_method: &str,
    caller_sig: &str,
    hit_methods: &HashMap<usize, String>,
    hit_fields: &HashMap<usize, String>,
    hit_strings: &HashMap<usize, String>,
    callers: &mut Vec<Value>,
    max: usize,
) {
    let end_off = dex
        .len()
        .min(insns_start.saturating_add(insns_units.saturating_mul(2)));
    let mut pc = 0usize;
    while pc < insns_units && insns_start + pc * 2 + 2 <= end_off && callers.len() < max {
        let off = insns_start + pc * 2;
        let unit0 = read_u16(dex, off);
        let op = (unit0 & 0xFF) as u8;
        let width = instruction_width(dex, off, unit0, insns_units - pc);
        if width == 0 || pc + width > insns_units {
            break;
        }

        let matched_ref = if (matches!(op, 0x6e..=0x72) || matches!(op, 0x74..=0x78)) && width >= 3
        {
            hit_methods.get(&usize::from(read_u16(dex, off + 2)))
        } else if (0x52..=0x6d).contains(&op) && width >= 2 {
            hit_fields.get(&usize::from(read_u16(dex, off + 2)))
        } else if op == 0x1a && width >= 2 {
            hit_strings.get(&usize::from(read_u16(dex, off + 2)))
        } else if op == 0x1b && width >= 3 {
            hit_strings.get(&read_nonneg_usize(dex, off + 2))
        } else {
            None
        };

        if let Some(target_ref) = matched_ref {
            callers.push(json!({
                "caller_class": descriptor_to_dot(caller_class),
                "caller_method": caller_method,
                "caller_signature": caller_sig,
                "dex_entry": dex_entry,
                "opcode": opcode_mnemonic(op),
                "target_ref": truncate_escaped(target_ref, 140),
            }));
            return;
        }
        pc += width;
    }
}

fn instruction_width(dex: &[u8], off: usize, unit0: u16, rem_units: usize) -> usize {
    if unit0 == 0x0100 && rem_units >= 2 {
        let sz = usize::from(read_u16(dex, off + 2));
        return 4 + sz * 2;
    }
    if unit0 == 0x0200 && rem_units >= 2 {
        let sz = usize::from(read_u16(dex, off + 2));
        return 2 + sz * 4;
    }
    if unit0 == 0x0300 && rem_units >= 4 {
        let elem_width = usize::from(read_u16(dex, off + 2));
        let count = read_nonneg_usize(dex, off + 4);
        return 4 + (count.saturating_mul(elem_width).saturating_add(1) / 2);
    }
    opcode_width(unit0 as u8)
}

const fn opcode_width(op: u8) -> usize {
    match op {
        0x02
        | 0x05
        | 0x08
        | 0x13
        | 0x15
        | 0x16
        | 0x19
        | 0x1a
        | 0x1c
        | 0x1f
        | 0x20
        | 0x22
        | 0x23
        | 0x29
        | 0x2d..=0x3d
        | 0x44..=0x6d
        | 0x90..=0xaf
        | 0xd0..=0xe2
        | 0xfe
        | 0xff => 2,
        0x03
        | 0x06
        | 0x09
        | 0x14
        | 0x17
        | 0x1b
        | 0x24..=0x26
        | 0x2a..=0x2c
        | 0x6e..=0x72
        | 0x74..=0x78
        | 0xfc
        | 0xfd => 3,
        0xfa | 0xfb => 4,
        0x18 => 5,
        _ => 1,
    }
}

fn opcode_mnemonic(op: u8) -> String {
    match op {
        0x00 => "nop".to_string(),
        0x01..=0x03 => "move".to_string(),
        0x04..=0x06 => "move-wide".to_string(),
        0x07..=0x09 => "move-object".to_string(),
        0x0a => "move-result".to_string(),
        0x0b => "move-result-wide".to_string(),
        0x0c => "move-result-object".to_string(),
        0x0d => "move-exception".to_string(),
        0x0e => "return-void".to_string(),
        0x0f => "return".to_string(),
        0x10 => "return-wide".to_string(),
        0x11 => "return-object".to_string(),
        0x12 => "const/4".to_string(),
        0x13 => "const/16".to_string(),
        0x14 => "const".to_string(),
        0x15 => "const/high16".to_string(),
        0x16 => "const-wide/16".to_string(),
        0x17 => "const-wide/32".to_string(),
        0x18 => "const-wide".to_string(),
        0x19 => "const-wide/high16".to_string(),
        0x1a => "const-string".to_string(),
        0x1b => "const-string/jumbo".to_string(),
        0x1c => "const-class".to_string(),
        0x1f => "check-cast".to_string(),
        0x20 => "instance-of".to_string(),
        0x21 => "array-length".to_string(),
        0x22 => "new-instance".to_string(),
        0x23 => "new-array".to_string(),
        0x27 => "throw".to_string(),
        0x28..=0x2a => "goto".to_string(),
        0x32 => "if-eq".to_string(),
        0x33 => "if-ne".to_string(),
        0x34 => "if-lt".to_string(),
        0x35 => "if-ge".to_string(),
        0x36 => "if-gt".to_string(),
        0x37 => "if-le".to_string(),
        0x38 => "if-eqz".to_string(),
        0x39 => "if-nez".to_string(),
        0x3a => "if-ltz".to_string(),
        0x3b => "if-gez".to_string(),
        0x3c => "if-gtz".to_string(),
        0x3d => "if-lez".to_string(),
        0x52 => "iget".to_string(),
        0x53 => "iget-wide".to_string(),
        0x54 => "iget-object".to_string(),
        0x55 => "iget-boolean".to_string(),
        0x56 => "iget-byte".to_string(),
        0x57 => "iget-char".to_string(),
        0x58 => "iget-short".to_string(),
        0x59 => "iput".to_string(),
        0x5a => "iput-wide".to_string(),
        0x5b => "iput-object".to_string(),
        0x5c => "iput-boolean".to_string(),
        0x5d => "iput-byte".to_string(),
        0x5e => "iput-char".to_string(),
        0x5f => "iput-short".to_string(),
        0x60 => "sget".to_string(),
        0x61 => "sget-wide".to_string(),
        0x62 => "sget-object".to_string(),
        0x63 => "sget-boolean".to_string(),
        0x64 => "sget-byte".to_string(),
        0x65 => "sget-char".to_string(),
        0x66 => "sget-short".to_string(),
        0x67 => "sput".to_string(),
        0x68 => "sput-wide".to_string(),
        0x69 => "sput-object".to_string(),
        0x6a => "sput-boolean".to_string(),
        0x6b => "sput-byte".to_string(),
        0x6c => "sput-char".to_string(),
        0x6d => "sput-short".to_string(),
        0x6e => "invoke-virtual".to_string(),
        0x6f => "invoke-super".to_string(),
        0x70 => "invoke-direct".to_string(),
        0x71 => "invoke-static".to_string(),
        0x72 => "invoke-interface".to_string(),
        0x74 => "invoke-virtual/range".to_string(),
        0x75 => "invoke-super/range".to_string(),
        0x76 => "invoke-direct/range".to_string(),
        0x77 => "invoke-static/range".to_string(),
        0x78 => "invoke-interface/range".to_string(),
        _ => format!("op_0x{op:02x}"),
    }
}

fn format_invoke_args(dex: &[u8], off: usize, op: u8, unit0: u16) -> String {
    if op >= 0x74 {
        let count = usize::from((unit0 >> 8) & 0xFF);
        let first = usize::from(read_u16(dex, off + 4));
        if count == 0 {
            "{}".to_string()
        } else {
            format!("{{v{first}..v{}}}", first + count - 1)
        }
    } else {
        let count = usize::from((unit0 >> 12) & 0x0F);
        let reg_word = read_u16(dex, off + 4);
        let g = (unit0 >> 8) & 0x0F;
        let regs = [
            reg_word & 0x0F,
            (reg_word >> 4) & 0x0F,
            (reg_word >> 8) & 0x0F,
            (reg_word >> 12) & 0x0F,
            g,
        ];
        let mut s = String::from("{");
        for (i, r) in regs.iter().take(count.min(5)).enumerate() {
            if i > 0 {
                s.push_str(", ");
            }
            s.push_str(&format!("v{r}"));
        }
        s.push('}');
        s
    }
}

fn scan_jni_export_strings(elf: &[u8]) -> Vec<String> {
    let mut out = Vec::new();
    if elf.len() < 64 {
        return out;
    }
    let mut cur = String::new();
    for &b in elf {
        if (33..=126).contains(&b) {
            cur.push(char::from(b));
        } else {
            if cur.len() >= 8 {
                let s = std::mem::take(&mut cur);
                if s.starts_with("Java_") || s == "JNI_OnLoad" {
                    push_unique(&mut out, s);
                    if out.len() >= 40 {
                        break;
                    }
                }
            } else {
                cur.clear();
            }
        }
    }
    out
}

fn to_jni_mangled_name(cls_desc: &str, method_name: &str) -> String {
    let dot = descriptor_to_dot(cls_desc);
    format!(
        "Java_{}_{}",
        dot.replace('_', "_1").replace('.', "_"),
        method_name.replace('_', "_1")
    )
}

fn descriptor_to_dot(desc: &str) -> String {
    if desc.starts_with('L') && desc.ends_with(';') && desc.len() > 2 {
        desc[1..desc.len() - 1].replace('/', ".")
    } else {
        desc.to_string()
    }
}

fn normalize_descriptor(class_name: &str) -> String {
    let c = class_name.trim();
    if c.is_empty() {
        return String::new();
    }
    if c.starts_with('L') && c.ends_with(';') {
        c.to_string()
    } else {
        format!("L{};", c.replace('.', "/"))
    }
}

fn is_valid_dex(dex: &[u8]) -> bool {
    dex.len() >= 112 && dex[0] == 0x64 && dex[1] == 0x65 && dex[2] == 0x78 && dex[3] == 0x0a
}

fn find_class_def_offset(dex: &[u8], desc: &str) -> Option<usize> {
    if !is_valid_dex(dex) {
        return None;
    }
    let h = DexHeader::parse(dex);
    for i in 0..h.class_defs_size {
        let def_pos = h.class_defs_off.saturating_add(i.saturating_mul(32));
        if def_pos.saturating_add(32) > dex.len() {
            return None;
        }
        let class_idx_i = read_i32(dex, def_pos);
        if class_idx_i < 0 {
            continue;
        }
        let class_idx = class_idx_i as usize;
        if class_idx >= h.type_ids_size {
            continue;
        }
        if type_descriptor(
            dex,
            h.type_ids_off,
            class_idx,
            h.string_ids_off,
            h.string_ids_size,
        ) == desc
        {
            return Some(def_pos);
        }
    }
    None
}

fn field_name_and_type(dex: &[u8], h: &DexHeader, field_idx: usize) -> Option<(String, String)> {
    let pos = h.field_ids_off.saturating_add(field_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return None;
    }
    let type_idx = usize::from(read_u16(dex, pos + 2));
    let name_idx = read_nonneg_usize(dex, pos + 4);
    Some((
        read_string_by_id(dex, name_idx, h.string_ids_off, h.string_ids_size),
        type_descriptor(
            dex,
            h.type_ids_off,
            type_idx,
            h.string_ids_off,
            h.string_ids_size,
        ),
    ))
}

fn method_name_and_sig(dex: &[u8], h: &DexHeader, method_idx: usize) -> Option<(String, String)> {
    let pos = h
        .method_ids_off
        .saturating_add(method_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return None;
    }
    let proto_idx = usize::from(read_u16(dex, pos + 2));
    let name_idx = read_nonneg_usize(dex, pos + 4);
    Some((
        read_string_by_id(dex, name_idx, h.string_ids_off, h.string_ids_size),
        proto_signature(
            dex,
            h.proto_ids_off,
            proto_idx,
            h.type_ids_off,
            h.type_ids_size,
            h.string_ids_off,
            h.string_ids_size,
        ),
    ))
}

fn format_field_ref(dex: &[u8], h: &DexHeader, field_idx: usize) -> String {
    let pos = h.field_ids_off.saturating_add(field_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return String::new();
    }
    let cls_idx = usize::from(read_u16(dex, pos));
    let type_idx = usize::from(read_u16(dex, pos + 2));
    let name_idx = read_nonneg_usize(dex, pos + 4);
    format!(
        "{}->{}:{}",
        type_descriptor(
            dex,
            h.type_ids_off,
            cls_idx,
            h.string_ids_off,
            h.string_ids_size
        ),
        read_string_by_id(dex, name_idx, h.string_ids_off, h.string_ids_size),
        type_descriptor(
            dex,
            h.type_ids_off,
            type_idx,
            h.string_ids_off,
            h.string_ids_size
        ),
    )
}

fn format_method_ref(dex: &[u8], h: &DexHeader, method_idx: usize) -> String {
    let pos = h
        .method_ids_off
        .saturating_add(method_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return String::new();
    }
    let cls_idx = usize::from(read_u16(dex, pos));
    let proto_idx = usize::from(read_u16(dex, pos + 2));
    let name_idx = read_nonneg_usize(dex, pos + 4);
    format!(
        "{}->{}{}",
        type_descriptor(
            dex,
            h.type_ids_off,
            cls_idx,
            h.string_ids_off,
            h.string_ids_size
        ),
        read_string_by_id(dex, name_idx, h.string_ids_off, h.string_ids_size),
        proto_signature(
            dex,
            h.proto_ids_off,
            proto_idx,
            h.type_ids_off,
            h.type_ids_size,
            h.string_ids_off,
            h.string_ids_size,
        ),
    )
}

fn method_name_of(dex: &[u8], h: &DexHeader, method_idx: usize) -> String {
    let pos = h
        .method_ids_off
        .saturating_add(method_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return String::new();
    }
    let name_idx = read_nonneg_usize(dex, pos + 4);
    read_string_by_id(dex, name_idx, h.string_ids_off, h.string_ids_size)
}

fn method_signature_of(dex: &[u8], h: &DexHeader, method_idx: usize) -> String {
    let pos = h
        .method_ids_off
        .saturating_add(method_idx.saturating_mul(8));
    if pos.saturating_add(8) > dex.len() {
        return "()".to_string();
    }
    let proto_idx = usize::from(read_u16(dex, pos + 2));
    proto_signature(
        dex,
        h.proto_ids_off,
        proto_idx,
        h.type_ids_off,
        h.type_ids_size,
        h.string_ids_off,
        h.string_ids_size,
    )
}

fn proto_signature(
    dex: &[u8],
    proto_ids_off: usize,
    proto_idx: usize,
    type_ids_off: usize,
    type_ids_size: usize,
    string_ids_off: usize,
    string_ids_size: usize,
) -> String {
    let pos = proto_ids_off.saturating_add(proto_idx.saturating_mul(12));
    if pos.saturating_add(12) > dex.len() {
        return "()".to_string();
    }
    let return_type_idx = read_nonneg_usize(dex, pos + 4);
    let params_off = read_nonneg_usize(dex, pos + 8);
    let mut sig = String::from("(");
    if params_off > 0 && params_off.saturating_add(4) <= dex.len() {
        let count = read_nonneg_usize(dex, params_off);
        for i in 0..count {
            let t_pos = params_off.saturating_add(4 + i.saturating_mul(2));
            if t_pos.saturating_add(2) > dex.len() {
                break;
            }
            let type_idx = usize::from(read_u16(dex, t_pos));
            if type_idx < type_ids_size {
                sig.push_str(&type_descriptor(
                    dex,
                    type_ids_off,
                    type_idx,
                    string_ids_off,
                    string_ids_size,
                ));
            }
        }
    }
    sig.push(')');
    if return_type_idx < type_ids_size {
        sig.push_str(&type_descriptor(
            dex,
            type_ids_off,
            return_type_idx,
            string_ids_off,
            string_ids_size,
        ));
    }
    sig
}

fn type_descriptor(
    dex: &[u8],
    type_ids_off: usize,
    type_idx: usize,
    string_ids_off: usize,
    string_ids_size: usize,
) -> String {
    let pos = type_ids_off.saturating_add(type_idx.saturating_mul(4));
    if pos.saturating_add(4) > dex.len() {
        return String::new();
    }
    let str_idx = read_nonneg_usize(dex, pos);
    read_string_by_id(dex, str_idx, string_ids_off, string_ids_size)
}

fn read_string_by_id(
    dex: &[u8],
    idx: usize,
    string_ids_off: usize,
    string_ids_size: usize,
) -> String {
    if idx >= string_ids_size {
        return String::new();
    }
    let pos = string_ids_off.saturating_add(idx.saturating_mul(4));
    if pos.saturating_add(4) > dex.len() {
        return String::new();
    }
    let data_off = read_nonneg_usize(dex, pos);
    if data_off >= dex.len() {
        return String::new();
    }
    let mut cursor = data_off;
    let _ = uleb(dex, &mut cursor);
    let start = cursor;
    let mut end = start;
    while end < dex.len() && dex[end] != 0 {
        end += 1;
    }
    String::from_utf8_lossy(&dex[start..end]).into_owned()
}

fn uleb(dex: &[u8], pos: &mut usize) -> i32 {
    let mut res = 0u32;
    let mut shift = 0u32;
    let mut p = *pos;
    while p < dex.len() {
        let b = u32::from(dex[p]);
        p += 1;
        res |= (b & 0x7F) << shift;
        if (b & 0x80) == 0 {
            break;
        }
        shift += 7;
        if shift > 28 {
            break;
        }
    }
    *pos = p;
    res as i32
}

fn read_u16(data: &[u8], off: usize) -> u16 {
    if off.saturating_add(2) > data.len() {
        return 0;
    }
    u16::from_le_bytes([data[off], data[off + 1]])
}

fn read_i32(data: &[u8], off: usize) -> i32 {
    if off.saturating_add(4) > data.len() {
        return 0;
    }
    i32::from_le_bytes([data[off], data[off + 1], data[off + 2], data[off + 3]])
}

fn read_nonneg_usize(data: &[u8], off: usize) -> usize {
    let val = read_i32(data, off);
    if val <= 0 { 0 } else { val as usize }
}

fn truncate_escaped(s: &str, max: usize) -> String {
    let clean = s.replace('\n', "\\n").replace('\r', "\\r");
    let char_count = clean.chars().count();
    if char_count <= max {
        clean
    } else {
        let prefix: String = clean.chars().take(max).collect();
        format!("{prefix}...")
    }
}

fn push_unique(vec: &mut Vec<String>, item: String) {
    if !vec.iter().any(|existing| existing == &item) {
        vec.push(item);
    }
}

pub fn extract_class_names(path_str: &str) -> Result<Vec<String>, String> {
    let mut classes = Vec::new();
    for_each_dex(path_str, |_, dex| {
        if !is_valid_dex(dex) {
            return true;
        }
        let h = DexHeader::parse(dex);
        for i in 0..h.string_ids_size {
            let s = read_string_by_id(dex, i, h.string_ids_off, h.string_ids_size);
            if s.starts_with('L') && s.ends_with(';') && s.len() > 2 {
                push_unique(&mut classes, descriptor_to_dot(&s));
            }
        }
        true
    });
    Ok(classes)
}

enum ClassQueryMatcher {
    All,
    Literal(String),
    Regex(regex::Regex),
    AnyLiteral(Vec<String>),
}

impl ClassQueryMatcher {
    fn matches(&self, cls: &str) -> bool {
        match self {
            Self::All => true,
            Self::Literal(needle) => cls.to_lowercase().contains(needle),
            Self::Regex(re) => re.is_match(cls),
            Self::AnyLiteral(terms) => {
                let low = cls.to_lowercase();
                terms.iter().any(|term| low.contains(term))
            }
        }
    }
}

fn build_class_query_matcher(query: &str) -> ClassQueryMatcher {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return ClassQueryMatcher::All;
    }
    let has_regex_op = trimmed.chars().any(|c| {
        matches!(
            c,
            '|' | '*' | '+' | '?' | '^' | '$' | '[' | ']' | '(' | ')' | '\\'
        )
    });
    if !has_regex_op {
        return ClassQueryMatcher::Literal(trimmed.to_lowercase());
    }
    match regex::RegexBuilder::new(trimmed)
        .case_insensitive(true)
        .size_limit(1 << 20)
        .build()
    {
        Ok(re) => ClassQueryMatcher::Regex(re),
        Err(_) if trimmed.contains('|') => {
            let terms: Vec<String> = trimmed
                .split('|')
                .map(|part| part.trim().to_lowercase())
                .filter(|part| !part.is_empty())
                .collect();
            if terms.is_empty() {
                ClassQueryMatcher::All
            } else {
                ClassQueryMatcher::AnyLiteral(terms)
            }
        }
        Err(_) => ClassQueryMatcher::Literal(trimmed.to_lowercase()),
    }
}

pub fn search_classes(path_str: &str, query: &str, limit: i64) -> Result<Vec<String>, String> {
    let cap = if limit <= 0 {
        50
    } else {
        limit.min(500) as usize
    };
    let matcher = build_class_query_matcher(query);
    let all = extract_class_names(path_str)?;
    let mut matched = Vec::new();
    for cls in all {
        if matcher.matches(&cls) {
            matched.push(cls);
            if matched.len() >= cap {
                break;
            }
        }
    }
    Ok(matched)
}

pub fn materialize_dex_entries(path_str: &str, out_dir: &str) -> Result<Vec<String>, String> {
    let base = std::path::Path::new(out_dir.trim());
    if base.as_os_str().is_empty() {
        return Err("Empty output directory".to_string());
    }
    let _ = std::fs::create_dir_all(base);
    let mut out_paths = Vec::new();
    for_each_dex(path_str, |entry, dex| {
        let file_name = std::path::Path::new(entry)
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("classes.dex");
        if file_name.contains("..") {
            return true;
        }
        let dst = base.join(file_name);
        if std::fs::write(&dst, dex).is_ok() {
            out_paths.push(dst.to_string_lossy().into_owned());
        }
        true
    });
    Ok(out_paths)
}

pub fn inspect_class_with_dex_fallback(path_str: &str, class_name: &str) -> Result<Value, String> {
    let mut parsed = parse_class_members(path_str, class_name)?;
    if parsed
        .get("found")
        .and_then(Value::as_bool)
        .unwrap_or(false)
    {
        if let Some(obj) = parsed.as_object_mut() {
            obj.insert("classes_non_empty".to_string(), Value::Bool(true));
        }
        return Ok(parsed);
    }

    let norm_desc = normalize_descriptor(class_name);
    let norm_dot = descriptor_to_dot(&norm_desc);
    let mut classes_non_empty = false;
    let mut matched_entry = String::new();

    for_each_dex(path_str, |entry, dex| {
        if !is_valid_dex(dex) {
            return true;
        }
        let h = DexHeader::parse(dex);
        for i in 0..h.string_ids_size {
            let s = read_string_by_id(dex, i, h.string_ids_off, h.string_ids_size);
            if s.starts_with('L') && s.ends_with(';') && s.len() > 2 {
                classes_non_empty = true;
                if !norm_desc.is_empty() && (s == norm_desc || descriptor_to_dot(&s) == norm_dot) {
                    matched_entry = entry.to_string();
                    return false;
                }
            }
        }
        true
    });

    if !matched_entry.is_empty() {
        return Ok(json!({
            "found": true,
            "dex_entry": matched_entry,
            "class_name": norm_dot,
            "source": "dex_string_pool",
            "classes_non_empty": true
        }));
    }

    Ok(json!({
        "found": false,
        "class_name": norm_dot,
        "classes_non_empty": classes_non_empty
    }))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "countDexEntries" => {
            let path: String = crate::codec::arg(args, 0)?;
            Ok(Value::Number(count_dex_entries(&path)?.into()))
        }
        "findClassDexEntry" => {
            let path: String = crate::codec::arg(args, 0)?;
            let cls: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(find_class_dex_entry(&path, &cls)?))
        }
        "searchClasses" => {
            let path: String = crate::codec::arg(args, 0)?;
            let query: Option<String> = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                serde_json::to_string(&search_classes(
                    &path,
                    query.as_deref().unwrap_or(""),
                    limit,
                )?)
                .map_err(|e| e.to_string())?,
            ))
        }
        "materializeDexEntries" => {
            let path: String = crate::codec::arg(args, 0)?;
            let out_dir: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                serde_json::to_string(&materialize_dex_entries(&path, &out_dir)?)
                    .map_err(|e| e.to_string())?,
            ))
        }
        "inspectClassWithFallback" => {
            let path: String = crate::codec::arg(args, 0)?;
            let cls: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                inspect_class_with_dex_fallback(&path, cls.as_deref().unwrap_or(""))?.to_string(),
            ))
        }
        "disassembleMethod" => {
            let path: String = crate::codec::arg(args, 0)?;
            let cls: String = crate::codec::arg(args, 1)?;
            let mtd: String = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                disassemble_method(&path, &cls, &mtd)?.to_string(),
            ))
        }
        "traceMethodOrClassReferences" => {
            let path: String = crate::codec::arg(args, 0)?;
            let query: String = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                trace_method_or_class_references(&path, &query, limit)?.to_string(),
            ))
        }
        "discoverJniBindings" => {
            let path: String = crate::codec::arg(args, 0)?;
            let limit: i64 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                discover_jni_bindings(&path, limit)?.to_string(),
            ))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use zip::write::SimpleFileOptions;

    fn write_le16(out: &mut Vec<u8>, v: u16) {
        out.extend_from_slice(&v.to_le_bytes());
    }

    fn write_le32(out: &mut Vec<u8>, v: i32) {
        out.extend_from_slice(&v.to_le_bytes());
    }

    fn write_uleb(out: &mut Vec<u8>, mut v: u32) {
        while (v & !0x7F) != 0 {
            out.push(((v & 0x7F) | 0x80) as u8);
            v >>= 7;
        }
        out.push((v & 0x7F) as u8);
    }

    fn build_multi_method_test_dex() -> Vec<u8> {
        let strs = [
            "()Z",
            "Lcom/example/Caller;",
            "Lcom/example/Paywall;",
            "Ljava/lang/Object;",
            "Z",
            "callPaywall",
            "checkVip",
            "nativeInit",
            "vip_token",
        ];
        let type_str_idx = [2i32, 1, 3, 4];
        let hdr_size = 112i32;
        let str_ids_off = hdr_size;
        let type_ids_off = str_ids_off + (strs.len() as i32) * 4;
        let proto_ids_off = type_ids_off + (type_str_idx.len() as i32) * 4;
        let field_ids_off = proto_ids_off + 12;
        let method_ids_off = field_ids_off;
        let class_defs_off = method_ids_off + 3 * 8;
        let data_off = class_defs_off + 2 * 32;

        let mut data = Vec::new();
        let mut str_data_offs = Vec::new();
        for s in strs {
            str_data_offs.push(data_off + (data.len() as i32));
            let b = s.as_bytes();
            data.push(b.len() as u8);
            data.extend_from_slice(b);
            data.push(0);
        }
        while !((data_off as usize) + data.len()).is_multiple_of(4) {
            data.push(0);
        }

        let code_vip_off = (data_off as u32) + (data.len() as u32);
        write_le16(&mut data, 1);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le32(&mut data, 0);
        write_le32(&mut data, 4);
        write_le16(&mut data, 0x001a);
        write_le16(&mut data, 8);
        write_le16(&mut data, 0x1012);
        write_le16(&mut data, 0x000f);

        let code_caller_off = (data_off as u32) + (data.len() as u32);
        write_le16(&mut data, 1);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le32(&mut data, 0);
        write_le32(&mut data, 5);
        write_le16(&mut data, 0x0071);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0x000a);
        write_le16(&mut data, 0x000f);

        let class_data_paywall_off = data_off + (data.len() as i32);
        data.extend_from_slice(&[0, 0, 2, 0]);
        write_uleb(&mut data, 0);
        write_uleb(&mut data, 0x1);
        write_uleb(&mut data, code_vip_off);
        write_uleb(&mut data, 1);
        write_uleb(&mut data, 0x0101);
        write_uleb(&mut data, 0);

        let class_data_caller_off = data_off + (data.len() as i32);
        data.extend_from_slice(&[0, 0, 1, 0]);
        write_uleb(&mut data, 2);
        write_uleb(&mut data, 0x1);
        write_uleb(&mut data, code_caller_off);

        let total_size = data_off + (data.len() as i32);
        let mut dex = Vec::new();
        dex.extend_from_slice(&[0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00]);
        dex.extend_from_slice(&[0u8; 24]);
        write_le32(&mut dex, total_size);
        write_le32(&mut dex, hdr_size);
        write_le32(&mut dex, 0x12345678);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, strs.len() as i32);
        write_le32(&mut dex, str_ids_off);
        write_le32(&mut dex, type_str_idx.len() as i32);
        write_le32(&mut dex, type_ids_off);
        write_le32(&mut dex, 1);
        write_le32(&mut dex, proto_ids_off);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, field_ids_off);
        write_le32(&mut dex, 3);
        write_le32(&mut dex, method_ids_off);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, class_defs_off);
        write_le32(&mut dex, data.len() as i32);
        write_le32(&mut dex, data_off);

        for off in str_data_offs {
            write_le32(&mut dex, off);
        }
        for idx in type_str_idx {
            write_le32(&mut dex, idx);
        }
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 3);
        write_le32(&mut dex, 0);

        write_le16(&mut dex, 0);
        write_le16(&mut dex, 0);
        write_le32(&mut dex, 6);
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 0);
        write_le32(&mut dex, 7);
        write_le16(&mut dex, 1);
        write_le16(&mut dex, 0);
        write_le32(&mut dex, 5);

        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0x1);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, -1);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, class_data_paywall_off);
        write_le32(&mut dex, 0);

        write_le32(&mut dex, 1);
        write_le32(&mut dex, 0x1);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, -1);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, class_data_caller_off);
        write_le32(&mut dex, 0);

        dex.extend_from_slice(&data);
        dex
    }

    #[test]
    fn dex_disassemble_xref_members_and_jni_work() {
        let dir = std::env::temp_dir().join(format!("inspect_dex_rs_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let apk = dir.join("bytecode.apk");
        {
            let f = File::create(&apk).unwrap();
            let mut z = zip::ZipWriter::new(f);
            z.start_file("classes.dex", SimpleFileOptions::default())
                .unwrap();
            z.write_all(&build_multi_method_test_dex()).unwrap();
            z.finish().unwrap();
        }
        let path_s = apk.to_str().unwrap();

        assert_eq!(count_dex_entries(path_s).unwrap(), 1);
        assert_eq!(
            find_class_dex_entry(path_s, "com.example.Paywall").unwrap(),
            "classes.dex"
        );

        let members = parse_class_members(path_s, "Lcom/example/Paywall;").unwrap();
        assert_eq!(members["found"], Value::Bool(true));
        assert_eq!(members["methods"].as_array().unwrap().len(), 2);

        let dis = disassemble_method(path_s, "com.example.Paywall", "checkVip").unwrap();
        assert_eq!(dis["found"], Value::Bool(true));
        let bc = dis["bytecode"].as_str().unwrap();
        assert!(bc.contains("const-string") && bc.contains("vip_token"));

        let xrefs = trace_method_or_class_references(path_s, "checkVip", 40).unwrap();
        let callers = xrefs.as_array().unwrap();
        assert_eq!(callers.len(), 1);
        assert_eq!(callers[0]["caller_class"], "com.example.Caller");

        let jni = discover_jni_bindings(path_s, 30).unwrap();
        assert_eq!(jni["native_method_count"], 1);
        assert_eq!(
            jni["native_methods"][0]["expected_jni_symbol"],
            "Java_com_example_Paywall_nativeInit"
        );

        let _ = fs::remove_dir_all(&dir);
    }

    fn build_split_section_test_dex() -> Vec<u8> {
        let strs = [
            "()V",
            "()Z",
            "<init>",
            "Lcom/example/Caller;",
            "Lcom/example/Paywall;",
            "Ljava/lang/Object;",
            "V",
            "Z",
            "callPaywall",
            "flag",
            "isVip",
            "nativeVip",
            "tier",
        ];
        // type_ids: 0=Paywall(str4), 1=Caller(str3), 2=Object(str5), 3=V(str6), 4=Z(str7)
        let type_str_idx = [4i32, 3, 5, 6, 7];
        // proto_ids: 0=()V (shorty idx6="V", ret=3), 1=()Z (shorty idx7="Z", ret=4)
        // field_ids: 0=(Paywall, Z, flag=str9), 1=(Paywall, Z, tier=str12)
        // method_ids:
        //   0: (Paywall, proto1=()Z, isVip=str10) -> virtual method idx 0!
        //   1: (Paywall, proto0=()V, <init>=str2) -> direct method idx 1!
        //   2: (Paywall, proto1=()Z, nativeVip=str11) -> native virtual method idx 2!
        //   3: (Caller, proto0=()V, callPaywall=str8) -> virtual caller method idx 3!
        let hdr_size = 112i32;
        let str_ids_off = hdr_size;
        let type_ids_off = str_ids_off + (strs.len() as i32) * 4;
        let proto_ids_off = type_ids_off + (type_str_idx.len() as i32) * 4;
        let field_ids_off = proto_ids_off + 2 * 12;
        let method_ids_off = field_ids_off + 2 * 8;
        let class_defs_off = method_ids_off + 4 * 8;
        let data_off = class_defs_off + 2 * 32;

        let mut data = Vec::new();
        let mut str_data_offs = Vec::new();
        for s in strs {
            str_data_offs.push(data_off + (data.len() as i32));
            let b = s.as_bytes();
            data.push(b.len() as u8);
            data.extend_from_slice(b);
            data.push(0);
        }
        while !((data_off as usize) + data.len()).is_multiple_of(4) {
            data.push(0);
        }

        // Code for Paywall.isVip(): const/4 v0, 1; return v0 (2 insns)
        let code_is_vip_off = (data_off as u32) + (data.len() as u32);
        write_le16(&mut data, 1);
        write_le16(&mut data, 1);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le32(&mut data, 0);
        write_le32(&mut data, 2);
        write_le16(&mut data, 0x1012);
        write_le16(&mut data, 0x000f);

        // Code for Caller.callPaywall(): invoke-virtual {v0}, Paywall.isVip(); return-void (4 insns)
        let code_caller_off = (data_off as u32) + (data.len() as u32);
        write_le16(&mut data, 1);
        write_le16(&mut data, 1);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le32(&mut data, 0);
        write_le32(&mut data, 4);
        write_le16(&mut data, 0x006e);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0);
        write_le16(&mut data, 0x000e);

        // Paywall class_data: 1 static field (field_idx=1 "tier"), 1 instance field (delta resets -> field_idx=0 "flag"),
        // 1 direct method (method_idx=1 "<init>"), 2 virtual methods (delta resets -> method_idx=0 "isVip", +2 -> method_idx=2 "nativeVip")
        let class_data_paywall_off = data_off + (data.len() as i32);
        data.extend_from_slice(&[1, 1, 1, 2]);
        write_uleb(&mut data, 1); // static field idx 1 ("tier")
        write_uleb(&mut data, 0x08); // ACC_STATIC
        write_uleb(&mut data, 0); // instance field delta 0 -> field idx 0 ("flag")!
        write_uleb(&mut data, 0x02); // ACC_PRIVATE
        write_uleb(&mut data, 1); // direct method idx 1 ("<init>")
        write_uleb(&mut data, 0x10001); // constructor | public
        write_uleb(&mut data, 0);
        write_uleb(&mut data, 0); // virtual method delta 0 -> method idx 0 ("isVip")!
        write_uleb(&mut data, 0x01); // ACC_PUBLIC
        write_uleb(&mut data, code_is_vip_off);
        write_uleb(&mut data, 2); // virtual method delta 2 -> method idx 2 ("nativeVip")!
        write_uleb(&mut data, 0x0101); // ACC_PUBLIC | ACC_NATIVE
        write_uleb(&mut data, 0);

        // Caller class_data: 0 sf, 0 if, 0 dm, 1 vm (method_idx=3 "callPaywall")
        let class_data_caller_off = data_off + (data.len() as i32);
        data.extend_from_slice(&[0, 0, 0, 1]);
        write_uleb(&mut data, 3);
        write_uleb(&mut data, 0x01);
        write_uleb(&mut data, code_caller_off);

        let total_size = data_off + (data.len() as i32);
        let mut dex = Vec::new();
        dex.extend_from_slice(&[0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00]);
        dex.extend_from_slice(&[0u8; 24]);
        write_le32(&mut dex, total_size);
        write_le32(&mut dex, hdr_size);
        write_le32(&mut dex, 0x12345678);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, strs.len() as i32);
        write_le32(&mut dex, str_ids_off);
        write_le32(&mut dex, type_str_idx.len() as i32);
        write_le32(&mut dex, type_ids_off);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, proto_ids_off);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, field_ids_off);
        write_le32(&mut dex, 4);
        write_le32(&mut dex, method_ids_off);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, class_defs_off);
        write_le32(&mut dex, data.len() as i32);
        write_le32(&mut dex, data_off);

        for off in str_data_offs {
            write_le32(&mut dex, off);
        }
        for idx in type_str_idx {
            write_le32(&mut dex, idx);
        }
        // proto 0: ()V
        write_le32(&mut dex, 6);
        write_le32(&mut dex, 3);
        write_le32(&mut dex, 0);
        // proto 1: ()Z
        write_le32(&mut dex, 7);
        write_le32(&mut dex, 4);
        write_le32(&mut dex, 0);

        // field 0: Paywall, Z, flag
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 4);
        write_le32(&mut dex, 9);
        // field 1: Paywall, Z, tier
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 4);
        write_le32(&mut dex, 12);

        // method 0: Paywall, ()Z, isVip
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 1);
        write_le32(&mut dex, 10);
        // method 1: Paywall, ()V, <init>
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 0);
        write_le32(&mut dex, 2);
        // method 2: Paywall, ()Z, nativeVip
        write_le16(&mut dex, 0);
        write_le16(&mut dex, 1);
        write_le32(&mut dex, 11);
        // method 3: Caller, ()V, callPaywall
        write_le16(&mut dex, 1);
        write_le16(&mut dex, 0);
        write_le32(&mut dex, 8);

        // class_def 0: Paywall
        write_le32(&mut dex, 0);
        write_le32(&mut dex, 0x1);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, -1);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, class_data_paywall_off);
        write_le32(&mut dex, 0);

        // class_def 1: Caller
        write_le32(&mut dex, 1);
        write_le32(&mut dex, 0x1);
        write_le32(&mut dex, 2);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, -1);
        write_le32(&mut dex, 0);
        write_le32(&mut dex, class_data_caller_off);
        write_le32(&mut dex, 0);

        dex.extend_from_slice(&data);
        dex
    }

    #[test]
    fn dex_resets_field_and_method_deltas_across_sections() {
        let dir =
            std::env::temp_dir().join(format!("inspect_dex_split_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let apk = dir.join("split.apk");
        {
            let f = File::create(&apk).unwrap();
            let mut z = zip::ZipWriter::new(f);
            z.start_file("classes.dex", SimpleFileOptions::default())
                .unwrap();
            z.write_all(&build_split_section_test_dex()).unwrap();
            z.finish().unwrap();
        }
        let path_s = apk.to_str().unwrap();

        let members = parse_class_members(path_s, "Lcom/example/Paywall;").unwrap();
        assert_eq!(members["found"], Value::Bool(true));
        let field_names: Vec<&str> = members["fields"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|v| v["name"].as_str())
            .collect();
        assert_eq!(field_names, vec!["tier", "flag"]);
        let method_names: Vec<&str> = members["methods"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|v| v["name"].as_str())
            .collect();
        assert_eq!(method_names, vec!["<init>", "isVip", "nativeVip"]);

        let dis = disassemble_method(path_s, "com.example.Paywall", "isVip").unwrap();
        assert_eq!(dis["found"], Value::Bool(true));
        assert!(dis["bytecode"].as_str().unwrap().contains("return"));

        let xrefs = trace_method_or_class_references(path_s, "isVip", 20).unwrap();
        let callers = xrefs.as_array().unwrap();
        assert_eq!(callers.len(), 1);
        assert_eq!(callers[0]["caller_method"], "callPaywall");

        let jni = discover_jni_bindings(path_s, 20).unwrap();
        assert_eq!(jni["native_method_count"], 1);
        assert_eq!(
            jni["native_methods"][0]["expected_jni_symbol"],
            "Java_com_example_Paywall_nativeVip"
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn search_classes_supports_alternation_regex_and_fallback() {
        let dir =
            std::env::temp_dir().join(format!("aissistant-dex-search-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let dex_path = dir.join("classes.dex");
        fs::write(&dex_path, build_multi_method_test_dex()).unwrap();
        let path_s = dex_path.to_str().unwrap();

        assert_eq!(
            search_classes(path_s, "Paywall", 20).unwrap(),
            vec!["com.example.Paywall"]
        );
        assert_eq!(
            search_classes(path_s, "vip|paywall|subscri", 20).unwrap(),
            vec!["com.example.Paywall"]
        );
        assert_eq!(
            search_classes(path_s, r"^com\.example\.(caller|paywall)$", 20).unwrap(),
            vec!["com.example.Caller", "com.example.Paywall"]
        );
        assert_eq!(
            search_classes(path_s, "paywall|[unclosed", 20).unwrap(),
            vec!["com.example.Paywall"]
        );
        assert!(
            search_classes(path_s, "nonexistent|missing", 20)
                .unwrap()
                .is_empty()
        );

        let _ = fs::remove_dir_all(&dir);
    }
}

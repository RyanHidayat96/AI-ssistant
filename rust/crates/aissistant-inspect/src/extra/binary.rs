use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;

pub fn binary_inspect_header(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({ "exists": false });
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({ "exists": false });
    };

    let header = super::artifact::read_header(path, 256);
    let format = detect_format(&header);
    let mut arch = "unknown".to_string();
    let mut bits = 0i32;
    let mut little_endian = true;
    let mut entry_point = 0u64;
    let mut section_count = 0i32;

    if format == "ELF" && header.len() >= 52 {
        bits = if header[4] == 2 { 64 } else { 32 };
        little_endian = header[5] == 1;
        let e_machine = read_u16(&header, 18, little_endian);
        arch = decode_elf_machine(e_machine);
        entry_point = if bits == 64 {
            read_u64(&header, 24, little_endian)
        } else {
            u64::from(read_u32(&header, 24, little_endian))
        };
        section_count = i32::from(read_u16(
            &header,
            if bits == 64 { 60 } else { 48 },
            little_endian,
        ));
    } else if format == "DEX" {
        arch = "dalvik".to_string();
        bits = 32;
        little_endian = true;
        if header.len() >= 60 {
            section_count = read_u32(&header, 56, true) as i32;
        }
    } else if format == "PE" {
        arch = "x86_windows".to_string();
        bits = 64;
    } else if format == "WASM" {
        arch = "wasm".to_string();
        bits = 32;
    }

    let sha256 = super::artifact::compute_sha256(path);
    json!({
        "exists": true,
        "path": trimmed,
        "format": format,
        "architecture": arch,
        "bits": bits,
        "little_endian": little_endian,
        "entry_point": entry_point,
        "file_size": meta.len(),
        "sha256": sha256,
        "section_count": section_count,
    })
}

pub fn binary_list_elf_sections(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return Value::Array(Vec::new());
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return Value::Array(Vec::new());
    };
    let file_len = meta.len();
    let bytes = super::artifact::read_header(path, 65536);
    if bytes.len() < 52 || !is_elf(&bytes) {
        return Value::Array(Vec::new());
    }

    let is64 = bytes[4] == 2;
    let le = bytes[5] == 1;
    let shoff = if is64 {
        read_u64(&bytes, 40, le)
    } else {
        u64::from(read_u32(&bytes, 32, le))
    };
    let shentsize = u64::from(read_u16(&bytes, if is64 { 58 } else { 46 }, le));
    let shnum = u64::from(read_u16(&bytes, if is64 { 60 } else { 48 }, le));
    let shstrndx = u64::from(read_u16(&bytes, if is64 { 62 } else { 50 }, le));

    if shoff == 0 || shnum == 0 || shentsize == 0 {
        return Value::Array(Vec::new());
    }

    let shstr_hdr_off = shoff.saturating_add(shstrndx.saturating_mul(shentsize));
    let shstr_hdr = read_section_bytes(path, shstr_hdr_off, shentsize as usize);
    let (shstrtab_off, shstrtab_size) = if shstr_hdr.len() >= (if is64 { 40 } else { 24 }) {
        if is64 {
            (read_u64(&shstr_hdr, 24, le), read_u64(&shstr_hdr, 32, le))
        } else {
            (
                u64::from(read_u32(&shstr_hdr, 16, le)),
                u64::from(read_u32(&shstr_hdr, 20, le)),
            )
        }
    } else {
        (0, 0)
    };
    let shstrtab = read_section_bytes(path, shstrtab_off, shstrtab_size as usize);

    let min_hdr = if is64 { 64 } else { 40 };
    let mut out = Vec::new();
    for i in 0..shnum {
        let off = shoff.saturating_add(i.saturating_mul(shentsize));
        if file_len < off.saturating_add(shentsize) {
            break;
        }
        let s_hdr = read_section_bytes(path, off, shentsize as usize);
        if s_hdr.len() < min_hdr {
            continue;
        }
        let name_off = read_u32(&s_hdr, 0, le) as usize;
        let sec_type = read_u32(&s_hdr, 4, le);
        let addr = if is64 {
            read_u64(&s_hdr, 16, le)
        } else {
            u64::from(read_u32(&s_hdr, 12, le))
        };
        let sec_off = if is64 {
            read_u64(&s_hdr, 24, le)
        } else {
            u64::from(read_u32(&s_hdr, 16, le))
        };
        let size = if is64 {
            read_u64(&s_hdr, 32, le)
        } else {
            u64::from(read_u32(&s_hdr, 20, le))
        };
        let name = read_c_string(&shstrtab, name_off);
        if !name.is_empty() {
            out.push(json!({
                "name": name,
                "type": sec_type,
                "address": addr,
                "offset": sec_off,
                "size": size,
            }));
        }
    }

    Value::Array(out)
}

pub fn binary_parse_readelf_sections(output: &str) -> Value {
    let mut out = Vec::new();
    for raw in output.lines() {
        let line = raw.trim();
        if line.starts_with('[')
            && let Some(end_bracket) = line.find(']')
        {
            let rest = line[end_bracket + 1..].trim();
            let parts: Vec<&str> = rest.split_whitespace().collect();
            if parts.len() >= 2 {
                out.push(json!({
                    "name": parts[0],
                    "type": parts[1],
                }));
            }
        }
    }
    Value::Array(out)
}

pub fn binary_parse_readelf_symbols(output: &str) -> Value {
    let mut out = Vec::new();
    for raw in output.lines() {
        let line = raw.trim();
        if line.starts_with("Symbol") || line.starts_with("Num") {
            continue;
        }
        let parts: Vec<&str> = line.split_whitespace().collect();
        if parts.len() >= 8 {
            let name = parts[7];
            let demangled =
                crate::engine::demangle_symbol(Some(name.to_string())).unwrap_or_default();
            out.push(json!({
                "name": name,
                "value": parts[1],
                "size": parts[2],
                "type": parts[3],
                "demangled": demangled,
            }));
        }
    }
    Value::Array(out)
}

pub fn binary_list_strings(path_str: &str, min_length: i64, limit: i64) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return Value::Array(Vec::new());
    }
    let path = Path::new(trimmed);
    let Ok(mut file) = File::open(path) else {
        return Value::Array(Vec::new());
    };
    let min = min_length.max(3) as usize;
    let max = if limit <= 0 {
        100
    } else {
        limit.min(500) as usize
    };

    let mut out = Vec::new();
    let mut cur = Vec::<u8>::new();
    let mut buf = [0u8; 32768];
    let mut offset = 0u64;

    while out.len() < max {
        let Ok(r) = file.read(&mut buf) else {
            break;
        };
        if r == 0 {
            break;
        }
        for (i, &b) in buf[..r].iter().enumerate() {
            if (32..=126).contains(&b) {
                cur.push(b);
            } else {
                if cur.len() >= min {
                    let s = String::from_utf8_lossy(&cur).into_owned();
                    let str_off = offset + i as u64 - cur.len() as u64;
                    out.push(json!({
                        "offset": str_off,
                        "string": s,
                    }));
                    if out.len() >= max {
                        break;
                    }
                }
                cur.clear();
            }
        }
        offset += r as u64;
    }

    if out.len() < max && cur.len() >= min {
        let s = String::from_utf8_lossy(&cur).into_owned();
        let str_off = offset - cur.len() as u64;
        out.push(json!({
            "offset": str_off,
            "string": s,
        }));
    }

    Value::Array(out)
}

pub fn binary_search_strings(path_str: &str, query: &str, limit: i64) -> Value {
    let all = binary_list_strings(path_str, 4, 1000);
    let Value::Array(items) = all else {
        return Value::Array(Vec::new());
    };
    let q = query.to_lowercase();
    let mut matched = Vec::new();
    for item in items {
        let s = item
            .get("string")
            .and_then(Value::as_str)
            .unwrap_or_default();
        if s.to_lowercase().contains(&q) {
            matched.push(item);
            if limit > 0 && matched.len() >= limit as usize {
                break;
            }
        }
    }
    Value::Array(matched)
}

pub fn binary_read_bytes_hex_dump(path_str: &str, offset: i64, length: i64) -> String {
    let trimmed = path_str.trim();
    if trimmed.is_empty() || length <= 0 || offset < 0 {
        return String::new();
    }
    let path = Path::new(trimmed);
    let Ok(mut file) = File::open(path) else {
        return String::new();
    };
    if offset > 0 && file.seek(SeekFrom::Start(offset as u64)).is_err() {
        return String::new();
    }
    let len = length.min(1024) as usize;
    let mut bytes = vec![0u8; len];
    let read = match file.read(&mut bytes) {
        Ok(r) if r > 0 => r,
        Ok(_) => return String::new(),
        Err(e) => return format!("Error reading bytes: {e}"),
    };

    let mut out = String::new();
    let base = offset as u64;
    for i in (0..read).step_by(16) {
        out.push_str(&format!("{:08X}  ", base + i as u64));
        let mut ascii = String::with_capacity(16);
        for j in 0..16 {
            if i + j < read {
                let b = bytes[i + j];
                out.push_str(&format!("{b:02X} "));
                ascii.push(if (32..=126).contains(&b) {
                    b as char
                } else {
                    '.'
                });
            } else {
                out.push_str("   ");
            }
        }
        out.push_str(" |");
        out.push_str(&ascii);
        out.push_str("|\n");
    }
    out
}

fn is_elf(data: &[u8]) -> bool {
    data.len() >= 4 && data[..4] == [0x7F, b'E', b'L', b'F']
}

fn detect_format(data: &[u8]) -> &'static str {
    if is_elf(data) {
        return "ELF";
    }
    if data.len() >= 4 && data[..4] == *b"dex\n" {
        return "DEX";
    }
    if data.len() >= 2 && data[..2] == *b"MZ" {
        return "PE";
    }
    if data.len() >= 4
        && (data[..4] == [0xFE, 0xED, 0xFA, 0xCE] || data[..4] == [0xCF, 0xFA, 0xED, 0xFE])
    {
        return "MACH_O";
    }
    if data.len() >= 4 && data[..4] == [0x00, b'a', b's', b'm'] {
        return "WASM";
    }
    "UNKNOWN"
}

fn decode_elf_machine(machine: u16) -> String {
    match machine {
        0x03 => "x86".to_string(),
        0x28 => "arm".to_string(),
        0x3E => "x86_64".to_string(),
        0xB7 => "aarch64".to_string(),
        other => format!("unknown_0x{other:x}"),
    }
}

fn read_u16(data: &[u8], offset: usize, le: bool) -> u16 {
    if offset + 2 > data.len() {
        return 0;
    }
    if le {
        u16::from_le_bytes([data[offset], data[offset + 1]])
    } else {
        u16::from_be_bytes([data[offset], data[offset + 1]])
    }
}

fn read_u32(data: &[u8], offset: usize, le: bool) -> u32 {
    if offset + 4 > data.len() {
        return 0;
    }
    let slice = [
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ];
    if le {
        u32::from_le_bytes(slice)
    } else {
        u32::from_be_bytes(slice)
    }
}

fn read_u64(data: &[u8], offset: usize, le: bool) -> u64 {
    if offset + 8 > data.len() {
        return 0;
    }
    let slice = [
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
        data[offset + 4],
        data[offset + 5],
        data[offset + 6],
        data[offset + 7],
    ];
    if le {
        u64::from_le_bytes(slice)
    } else {
        u64::from_be_bytes(slice)
    }
}

fn read_c_string(data: &[u8], offset: usize) -> String {
    if offset >= data.len() {
        return String::new();
    }
    let mut end = offset;
    while end < data.len() && data[end] != 0 {
        end += 1;
    }
    String::from_utf8_lossy(&data[offset..end]).into_owned()
}

fn read_section_bytes(path: &Path, offset: u64, length: usize) -> Vec<u8> {
    if length == 0 || length > 1_048_576 {
        return Vec::new();
    }
    let Ok(mut file) = File::open(path) else {
        return Vec::new();
    };
    if offset > 0 && file.seek(SeekFrom::Start(offset)).is_err() {
        return Vec::new();
    }
    let mut buf = vec![0u8; length];
    let Ok(r) = file.read(&mut buf) else {
        return Vec::new();
    };
    buf.truncate(r);
    buf
}

#[derive(Clone, Default)]
struct BinaryState {
    comments: std::collections::BTreeMap<i64, String>,
    bookmarks: std::collections::BTreeMap<i64, String>,
}

static NEXT_BINARY_HANDLE: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(1);
static BINARY_STATES: std::sync::OnceLock<
    std::sync::Mutex<std::collections::HashMap<i64, BinaryState>>,
> = std::sync::OnceLock::new();

fn binary_map() -> &'static std::sync::Mutex<std::collections::HashMap<i64, BinaryState>> {
    BINARY_STATES.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

pub fn binary_state_new() -> i64 {
    let h = NEXT_BINARY_HANDLE.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    if let Ok(mut g) = binary_map().lock() {
        g.insert(h, BinaryState::default());
    }
    h
}

pub fn binary_set_comment(handle: i64, address: i64, comment: &str) {
    if let Ok(mut g) = binary_map().lock() {
        let st = g.entry(handle).or_default();
        st.comments.insert(address, comment.to_string());
    }
}

pub fn binary_get_comment(handle: i64, address: i64) -> Option<String> {
    binary_map().lock().ok().and_then(|g| {
        g.get(&handle)
            .and_then(|st| st.comments.get(&address).cloned())
    })
}

pub fn binary_set_bookmark(handle: i64, address: i64, label: &str) {
    if let Ok(mut g) = binary_map().lock() {
        let st = g.entry(handle).or_default();
        st.bookmarks.insert(address, label.to_string());
    }
}

pub fn binary_unset_bookmark(handle: i64, address: i64) {
    if let Ok(mut g) = binary_map().lock()
        && let Some(st) = g.get_mut(&handle)
    {
        st.bookmarks.remove(&address);
    }
}

pub fn binary_list_bookmarks(handle: i64) -> Value {
    let mut map = serde_json::Map::new();
    if let Ok(g) = binary_map().lock()
        && let Some(st) = g.get(&handle)
    {
        for (&addr, label) in &st.bookmarks {
            map.insert(addr.to_string(), Value::String(label.clone()));
        }
    }
    Value::Object(map)
}

pub fn binary_parse_elf_needed(readelf_output: &str) -> Vec<String> {
    let mut libs = Vec::new();
    for line in readelf_output.lines() {
        if let Some(start) = line.find('[') {
            let rest = &line[start + 1..];
            if let Some(rel_end) = rest.find(']') {
                let lib = rest[..rel_end]
                    .trim_matches(|c: char| c <= '\u{0020}')
                    .to_string();
                if !lib.is_empty() && !libs.contains(&lib) {
                    libs.push(lib);
                }
            }
        }
    }
    libs
}

pub fn binary_filter_procedures(syms: &[Value]) -> Value {
    let mut out = Vec::new();
    for s in syms {
        let typ = s.get("type").and_then(Value::as_str).unwrap_or("");
        let name = s.get("name").and_then(Value::as_str).unwrap_or("");
        if typ.eq_ignore_ascii_case("FUNC") || name.starts_with("Java_") || name.starts_with("_Z") {
            let v = s.get("value").and_then(Value::as_str).unwrap_or("0");
            let addr = if let Some(hex) = v.strip_prefix("0x") {
                i64::from_str_radix(hex, 16).unwrap_or(0)
            } else {
                v.parse::<i64>().unwrap_or(0)
            };
            let size = s
                .get("size")
                .and_then(|x| {
                    x.as_i64()
                        .or_else(|| x.as_str().and_then(|s| s.parse().ok()))
                })
                .unwrap_or(0);
            let demangled =
                crate::engine::demangle_symbol(Some(name.to_string())).unwrap_or_default();
            out.push(json!({
                "name": name,
                "demangled": demangled,
                "address": addr,
                "size": size,
                "section": ".text"
            }));
        }
    }
    Value::Array(out)
}

fn shell_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

pub fn binary_procedure_assembly_cmd(path: &str, proc_name: Option<&str>) -> String {
    let mut cmd = format!("objdump -d --no-show-raw-insn {}", shell_quote(path));
    if let Some(p) = proc_name
        && !p.is_empty()
    {
        cmd.push_str(" | grep -A 25 -E ");
        cmd.push_str(&shell_quote(&format!("<{p}>:")));
    }
    cmd
}

pub fn binary_parse_procedure_assembly(objdump_output: &str, proc_name: &str) -> Value {
    let trimmed = objdump_output.trim();
    json!({
        "target": proc_name,
        "assembly": if trimmed.is_empty() { "No disassembly returned" } else { trimmed }
    })
}

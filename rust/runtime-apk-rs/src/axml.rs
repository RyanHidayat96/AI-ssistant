//! Zero-dependency in-process decoder for Android binary XML (AXML) manifests.

const RES_STRING_POOL_TYPE: u16 = 0x0001;
const RES_XML_TYPE: u16 = 0x0003;
const RES_XML_START_ELEMENT_TYPE: u16 = 0x0102;
const RES_XML_END_ELEMENT_TYPE: u16 = 0x0103;
const UTF8_FLAG: u32 = 0x0100;

const TYPE_STRING: u8 = 0x03;
const TYPE_INT_DEC: u8 = 0x10;
const TYPE_INT_HEX: u8 = 0x11;
const TYPE_INT_BOOLEAN: u8 = 0x12;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ManifestInfo {
    pub package_name: String,
    pub version_name: String,
    pub version_code: i32,
    pub min_sdk_version: i32,
    pub target_sdk_version: i32,
    pub debuggable: bool,
    pub permissions: Vec<String>,
    pub exported_components: Vec<String>,
    pub all_components: Vec<String>,
}

impl Default for ManifestInfo {
    fn default() -> Self {
        Self {
            package_name: "unknown".to_string(),
            version_name: "1.0".to_string(),
            version_code: 1,
            min_sdk_version: 0,
            target_sdk_version: 0,
            debuggable: false,
            permissions: Vec::new(),
            exported_components: Vec::new(),
            all_components: Vec::new(),
        }
    }
}

pub fn is_binary_xml(data: &[u8]) -> bool {
    data.len() >= 8 && read_u16(data, 0) == RES_XML_TYPE
}

pub fn decode_manifest(data: &[u8]) -> ManifestInfo {
    if !is_binary_xml(data) {
        return ManifestInfo::default();
    }

    let mut package_name = "unknown".to_string();
    let mut version_name = "1.0".to_string();
    let mut version_code: i32 = 1;
    let mut min_sdk: i32 = 0;
    let mut target_sdk: i32 = 0;
    let mut debuggable = false;
    let mut perms: Vec<String> = Vec::new();
    let mut exported: Vec<String> = Vec::new();
    let mut all_comps: Vec<String> = Vec::new();

    let mut pool: Vec<String> = Vec::new();
    let mut active_comp_tag = String::new();
    let mut active_comp_name = String::new();
    let mut active_comp_exported: Option<bool> = None;
    let mut active_comp_has_intent_filter = false;

    let mut pos = usize::from(read_u16(data, 2));
    if pos < 8 {
        pos = 8;
    }

    while pos.saturating_add(8) <= data.len() {
        let chunk_type = read_u16(data, pos);
        let header_size = usize::from(read_u16(data, pos + 2));
        let chunk_size_i = read_i32(data, pos + 4);
        if chunk_size_i < 8 {
            break;
        }
        let chunk_size = chunk_size_i as usize;
        if pos.saturating_add(chunk_size) > data.len() {
            break;
        }

        if chunk_type == RES_STRING_POOL_TYPE && pool.is_empty() {
            pool = decode_string_pool(data, pos, header_size, chunk_size);
        } else if chunk_type == RES_XML_START_ELEMENT_TYPE && header_size >= 16 {
            let ext_off = pos + header_size;
            let chunk_end = pos + chunk_size;
            if ext_off.saturating_add(20) <= chunk_end {
                let name_idx = read_i32(data, ext_off + 4);
                let tag = pool_str(&pool, name_idx).to_string();
                let attr_start = usize::from(read_u16(data, ext_off + 8));
                let attr_size = usize::from(read_u16(data, ext_off + 10));
                let attr_count = usize::from(read_u16(data, ext_off + 12));

                let mut attr_name_val = String::new();
                let mut attr_pkg_val = String::new();
                let mut attr_ver_name_val = String::new();
                let mut attr_ver_code_val: Option<i32> = None;
                let mut attr_min_sdk_val: Option<i32> = None;
                let mut attr_target_sdk_val: Option<i32> = None;
                let mut attr_debuggable_val: Option<bool> = None;
                let mut attr_exported_val: Option<bool> = None;

                if attr_size >= 20 {
                    for i in 0..attr_count {
                        let a_off = ext_off + attr_start + i.saturating_mul(attr_size);
                        if a_off.saturating_add(20) > chunk_end {
                            break;
                        }
                        let a_name_idx = read_i32(data, a_off + 4);
                        let a_raw_idx = read_i32(data, a_off + 8);
                        let val_type = data[a_off + 15];
                        let val_data = read_i32(data, a_off + 16);
                        match pool_str(&pool, a_name_idx) {
                            "package" => {
                                attr_pkg_val =
                                    resolve_attr_string(&pool, a_raw_idx, val_type, val_data)
                            }
                            "name" => {
                                attr_name_val =
                                    resolve_attr_string(&pool, a_raw_idx, val_type, val_data)
                            }
                            "versionName" => {
                                attr_ver_name_val =
                                    resolve_attr_string(&pool, a_raw_idx, val_type, val_data);
                            }
                            "versionCode" => {
                                attr_ver_code_val =
                                    resolve_attr_int(&pool, a_raw_idx, val_type, val_data)
                            }
                            "minSdkVersion" => {
                                attr_min_sdk_val =
                                    resolve_attr_int(&pool, a_raw_idx, val_type, val_data);
                            }
                            "targetSdkVersion" => {
                                attr_target_sdk_val =
                                    resolve_attr_int(&pool, a_raw_idx, val_type, val_data);
                            }
                            "debuggable" => {
                                attr_debuggable_val =
                                    resolve_attr_bool(&pool, a_raw_idx, val_type, val_data);
                            }
                            "exported" => {
                                attr_exported_val =
                                    resolve_attr_bool(&pool, a_raw_idx, val_type, val_data);
                            }
                            _ => {}
                        }
                    }
                }

                if tag == "manifest" {
                    if !attr_pkg_val.is_empty() {
                        package_name = attr_pkg_val;
                    }
                    if !attr_ver_name_val.is_empty() {
                        version_name = attr_ver_name_val;
                    }
                    if let Some(vc) = attr_ver_code_val
                        && vc > 0
                    {
                        version_code = vc;
                    }
                } else if tag == "uses-sdk" {
                    if let Some(ms) = attr_min_sdk_val
                        && ms > 0
                    {
                        min_sdk = ms;
                    }
                    if let Some(ts) = attr_target_sdk_val
                        && ts > 0
                    {
                        target_sdk = ts;
                    }
                } else if tag == "application" {
                    if let Some(dbg) = attr_debuggable_val {
                        debuggable = dbg;
                    }
                } else if (tag == "uses-permission" || tag == "uses-permission-sdk-23")
                    && !attr_name_val.is_empty()
                {
                    push_unique(&mut perms, attr_name_val);
                } else if is_component_tag(&tag) {
                    active_comp_tag = tag;
                    active_comp_name = normalize_component_name(&package_name, &attr_name_val);
                    active_comp_exported = attr_exported_val;
                    active_comp_has_intent_filter = false;
                    if !active_comp_name.is_empty() {
                        push_unique(&mut all_comps, active_comp_name.clone());
                        if active_comp_exported == Some(true) {
                            push_unique(&mut exported, active_comp_name.clone());
                        }
                    }
                } else if tag == "intent-filter" && !active_comp_tag.is_empty() {
                    active_comp_has_intent_filter = true;
                }
            }
        } else if chunk_type == RES_XML_END_ELEMENT_TYPE && header_size >= 16 {
            let ext_off = pos + header_size;
            let chunk_end = pos + chunk_size;
            if ext_off.saturating_add(8) <= chunk_end {
                let tag = pool_str(&pool, read_i32(data, ext_off + 4));
                if !active_comp_tag.is_empty() && active_comp_tag == tag {
                    if !active_comp_name.is_empty() {
                        let is_exp = active_comp_exported == Some(true)
                            || (active_comp_exported.is_none() && active_comp_has_intent_filter);
                        if is_exp {
                            push_unique(&mut exported, active_comp_name.clone());
                        }
                    }
                    active_comp_tag.clear();
                    active_comp_name.clear();
                    active_comp_exported = None;
                    active_comp_has_intent_filter = false;
                }
            }
        }

        pos += chunk_size;
    }

    ManifestInfo {
        package_name: if package_name.is_empty() {
            "unknown".to_string()
        } else {
            package_name
        },
        version_name: if version_name.is_empty() {
            "1.0".to_string()
        } else {
            version_name
        },
        version_code,
        min_sdk_version: min_sdk,
        target_sdk_version: target_sdk,
        debuggable,
        permissions: perms,
        exported_components: exported,
        all_components: all_comps,
    }
}

fn push_unique(vec: &mut Vec<String>, item: String) {
    if !vec.iter().any(|existing| existing == &item) {
        vec.push(item);
    }
}

fn is_component_tag(tag: &str) -> bool {
    matches!(
        tag,
        "activity" | "activity-alias" | "service" | "receiver" | "provider"
    )
}

fn normalize_component_name(pkg: &str, raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    if raw.starts_with('.') && !pkg.is_empty() && pkg != "unknown" {
        format!("{pkg}{raw}")
    } else {
        raw.to_string()
    }
}

fn decode_string_pool(
    data: &[u8],
    chunk_off: usize,
    header_size: usize,
    chunk_size: usize,
) -> Vec<String> {
    if header_size < 28 || chunk_size < 28 {
        return Vec::new();
    }
    let string_count_i = read_i32(data, chunk_off + 8);
    let flags = read_i32(data, chunk_off + 16) as u32;
    let strings_start_i = read_i32(data, chunk_off + 20);
    if string_count_i <= 0 || string_count_i > 100_000 || strings_start_i < 0 {
        return Vec::new();
    }
    let string_count = string_count_i as usize;
    let strings_start = strings_start_i as usize;

    let utf8 = (flags & UTF8_FLAG) != 0;
    let offsets_base = chunk_off + header_size;
    let pool_data_base = chunk_off + strings_start;
    let chunk_end = chunk_off + chunk_size;
    if pool_data_base > chunk_end
        || offsets_base.saturating_add(string_count.saturating_mul(4)) > chunk_end
    {
        return Vec::new();
    }

    let mut pool = Vec::with_capacity(string_count);
    for i in 0..string_count {
        let str_off_i = read_i32(data, offsets_base + i * 4);
        if str_off_i < 0 {
            pool.push(String::new());
            continue;
        }
        let mut p = pool_data_base.saturating_add(str_off_i as usize);
        if p < pool_data_base || p >= chunk_end {
            pool.push(String::new());
            continue;
        }
        if utf8 {
            let c0 = data[p];
            p += 1;
            if (c0 & 0x80) != 0 && p < chunk_end {
                p += 1;
            }
            if p >= chunk_end {
                pool.push(String::new());
                continue;
            }
            let mut byte_len = usize::from(data[p]);
            p += 1;
            if (byte_len & 0x80) != 0 && p < chunk_end {
                byte_len = ((byte_len & 0x7F) << 8) | usize::from(data[p]);
                p += 1;
            }
            let avail = byte_len.min(chunk_end.saturating_sub(p));
            if avail > 0 {
                pool.push(String::from_utf8_lossy(&data[p..p + avail]).into_owned());
            } else {
                pool.push(String::new());
            }
        } else {
            let mut char_len = usize::from(read_u16(data, p));
            p += 2;
            if (char_len & 0x8000) != 0 && p + 2 <= chunk_end {
                char_len = ((char_len & 0x7FFF) << 16) | usize::from(read_u16(data, p));
                p += 2;
            }
            let byte_len = char_len.saturating_mul(2).min(chunk_end.saturating_sub(p));
            if byte_len >= 2 {
                let units: Vec<u16> = data[p..p + byte_len]
                    .as_chunks::<2>()
                    .0
                    .iter()
                    .map(|c| u16::from_le_bytes(*c))
                    .collect();
                pool.push(String::from_utf16_lossy(&units));
            } else {
                pool.push(String::new());
            }
        }
    }
    pool
}

fn pool_str(pool: &[String], idx: i32) -> &str {
    if idx < 0 {
        return "";
    }
    pool.get(idx as usize).map(String::as_str).unwrap_or("")
}

fn resolve_attr_string(pool: &[String], raw_idx: i32, val_type: u8, val_data: i32) -> String {
    if val_type == TYPE_STRING {
        let s = pool_str(pool, val_data);
        if !s.is_empty() {
            return s.to_string();
        }
    }
    if raw_idx >= 0 {
        pool_str(pool, raw_idx).to_string()
    } else {
        String::new()
    }
}

fn resolve_attr_int(pool: &[String], raw_idx: i32, val_type: u8, val_data: i32) -> Option<i32> {
    if val_type == TYPE_INT_DEC || val_type == TYPE_INT_HEX {
        return Some(val_data);
    }
    let raw = if raw_idx >= 0 {
        pool_str(pool, raw_idx)
    } else {
        ""
    };
    if !raw.is_empty() {
        raw.trim().parse::<i32>().ok()
    } else {
        None
    }
}

fn resolve_attr_bool(pool: &[String], raw_idx: i32, val_type: u8, val_data: i32) -> Option<bool> {
    if val_type == TYPE_INT_BOOLEAN {
        return Some(val_data != 0);
    }
    let raw = if raw_idx >= 0 {
        pool_str(pool, raw_idx).trim().to_ascii_lowercase()
    } else {
        String::new()
    };
    match raw.as_str() {
        "true" => Some(true),
        "false" => Some(false),
        _ => None,
    }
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

//! APK archive, split APK discovery, and binary AXML manifest parser.

pub mod axml;

use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::fs::{self, File};
use std::io::Read;
use std::path::Path;
use zip::ZipArchive;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ApkReportData {
    pub file_name: String,
    pub file_size_bytes: u64,
    pub sha256: String,
    pub package_name: String,
    pub version_name: String,
    pub version_code: i32,
    pub min_sdk: i32,
    pub target_sdk: i32,
    pub debuggable: bool,
    pub signed_v1: bool,
    pub supported_abis: Vec<String>,
    pub native_libraries: Vec<String>,
    pub declared_permissions: Vec<String>,
    pub exported_components: Vec<String>,
    pub discovered_strings: Vec<String>,
}

pub fn inspect_apk(apk_path: &str) -> Result<Value, String> {
    let clean = apk_path.trim();
    if clean.is_empty() {
        return Err("IllegalArgumentException: Valid APK file is required".to_string());
    }
    let path = Path::new(clean);
    let meta = fs::metadata(path)
        .map_err(|_| "IllegalArgumentException: Valid APK file is required".to_string())?;
    if !meta.is_file() {
        return Err("IllegalArgumentException: Valid APK file is required".to_string());
    }

    let sha256 = calculate_sha256(path)?;
    let file_size_bytes = meta.len();
    let file_name = path
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();

    let mut abis: BTreeSet<String> = BTreeSet::new();
    let mut native_libs: Vec<String> = Vec::new();
    let mut permissions: Vec<String> = Vec::new();
    let mut exported_components: Vec<String> = Vec::new();
    let mut discovered_strings: Vec<String> = Vec::new();

    let mut signed_v1 = false;
    let mut debuggable = false;
    let mut package_name = "unknown".to_string();
    let mut version_name = "1.0".to_string();
    let mut version_code = 1;
    let mut min_sdk = 0;
    let mut target_sdk = 0;

    let file = File::open(path).map_err(|e| format!("IOException: {e}"))?;
    let mut archive = ZipArchive::new(file).map_err(|e| format!("ZipException: {e}"))?;

    for idx in 0..archive.len() {
        let mut entry = archive
            .by_index(idx)
            .map_err(|e| format!("ZipException: {e}"))?;
        let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();

        if name.starts_with("META-INF/")
            && (name.ends_with(".RSA") || name.ends_with(".DSA") || name.ends_with(".EC"))
        {
            signed_v1 = true;
        }

        if name.starts_with("lib/") && name.ends_with(".so") {
            let parts: Vec<&str> = name.split('/').collect();
            if parts.len() >= 3 {
                abis.insert(parts[1].to_string());
                native_libs.push(name.clone());
            }
        }

        if name == "AndroidManifest.xml" {
            let mut data = Vec::new();
            entry
                .by_ref()
                .take(8 * 1024 * 1024)
                .read_to_end(&mut data)
                .map_err(|e| format!("IOException: {e}"))?;

            if axml::is_binary_xml(&data) {
                let info = axml::decode_manifest(&data);
                if info.package_name != "unknown" {
                    package_name = info.package_name;
                }
                version_name = info.version_name;
                version_code = info.version_code;
                min_sdk = info.min_sdk_version;
                target_sdk = info.target_sdk_version;
                debuggable = info.debuggable;
                for p in info.permissions {
                    push_unique(&mut permissions, p);
                }
                for c in info.exported_components {
                    push_unique(&mut exported_components, c);
                }
            } else {
                for s in extract_printable_strings(&data, 4) {
                    if s.contains("permission.") {
                        permissions.push(s.clone());
                    }
                    if s.to_ascii_lowercase().contains("debuggable")
                        || s.contains("android:debuggable=\"true\"")
                    {
                        debuggable = true;
                    }
                    if (s.contains(".activity")
                        || s.contains("Activity")
                        || s.contains(".service")
                        || s.contains("Service"))
                        && !exported_components.contains(&s)
                    {
                        exported_components.push(s.clone());
                    }
                    if let Some(p_idx) = s.find("package=\"") {
                        let start = p_idx + 9;
                        if let Some(rel_end) = s[start..].find('"')
                            && rel_end > 0
                        {
                            package_name = s[start..start + rel_end].to_string();
                        }
                    }
                    if package_name == "unknown" && is_plain_package_token(&s) {
                        package_name = s;
                    }
                }
            }
        }

        if name.ends_with(".dex") && discovered_strings.len() < 15 {
            let mut dex_data = Vec::new();
            entry
                .by_ref()
                .take(2 * 1024 * 1024)
                .read_to_end(&mut dex_data)
                .map_err(|e| format!("IOException: {e}"))?;
            for s in extract_printable_strings(&dex_data, 8) {
                for token in s.split(' ') {
                    if (token.starts_with("https://") || token.starts_with("http://"))
                        && !discovered_strings.iter().any(|x| x == token)
                        && discovered_strings.len() < 15
                    {
                        discovered_strings.push(token.to_string());
                    }
                }
            }
        }
    }

    scan_sibling_splits_for_native_libs(path, &mut abis, &mut native_libs);

    let report = ApkReportData {
        file_name,
        file_size_bytes,
        sha256,
        package_name,
        version_name,
        version_code,
        min_sdk,
        target_sdk,
        debuggable,
        signed_v1,
        supported_abis: abis.into_iter().collect(),
        native_libraries: native_libs,
        declared_permissions: permissions,
        exported_components,
        discovered_strings,
    };
    serde_json::to_value(report).map_err(|e| format!("SerializationError: {e}"))
}

pub fn find_sibling_split_apks(base_apk_path: &str) -> Result<Vec<String>, String> {
    Ok(find_sibling_split_paths(Path::new(base_apk_path.trim()))
        .into_iter()
        .map(|p| p.to_string_lossy().into_owned())
        .collect())
}

pub fn find_sibling_split_paths(base_apk: &Path) -> Vec<std::path::PathBuf> {
    let mut splits = Vec::new();
    let Some(dir) = base_apk.parent() else {
        return splits;
    };
    if !dir.is_dir() {
        return splits;
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return splits;
    };
    let base_abs = fs::canonicalize(base_apk).unwrap_or_else(|_| base_apk.to_path_buf());
    for entry in entries.flatten() {
        let candidate = entry.path();
        if !candidate.is_file() {
            continue;
        }
        let cand_abs = fs::canonicalize(&candidate).unwrap_or_else(|_| candidate.clone());
        if cand_abs == base_abs {
            continue;
        }
        let low = candidate
            .file_name()
            .map(|n| n.to_string_lossy().to_ascii_lowercase())
            .unwrap_or_default();
        if !low.ends_with(".apk") {
            continue;
        }
        if low.contains("split_config")
            || low.contains("arm64")
            || low.contains("armeabi")
            || low.contains("x86")
            || low.contains("split.")
        {
            splits.push(candidate);
            if splits.len() >= 8 {
                break;
            }
        }
    }
    splits
}

pub fn format_markdown(report_json: &str) -> Result<String, String> {
    let report: ApkReportData = serde_json::from_str(report_json)
        .map_err(|e| format!("IllegalArgumentException: invalid report JSON: {e}"))?;
    let mut sb = String::new();
    sb.push_str("# APK Inspection Report: ");
    sb.push_str(&report.file_name);
    sb.push_str("\n\n");
    sb.push_str("**Package Name:** `");
    sb.push_str(&report.package_name);
    sb.push_str("`\n");
    sb.push_str("**Version:** `");
    sb.push_str(&report.version_name);
    sb.push_str("` (code ");
    sb.push_str(&report.version_code.to_string());
    sb.push_str(")\n");
    sb.push_str("**File Size:** ");
    sb.push_str(&report.file_size_bytes.to_string());
    sb.push_str(" bytes\n");
    sb.push_str("**SHA-256:** `");
    sb.push_str(&report.sha256);
    sb.push_str("`\n");
    sb.push_str("**Debuggable:** ");
    sb.push_str(if report.debuggable {
        "YES (Security Warning)"
    } else {
        "No"
    });
    sb.push('\n');
    sb.push_str("**Signature (v1 Scheme):** ");
    sb.push_str(if report.signed_v1 {
        "Signed"
    } else {
        "Unsigned / Scheme v2+ only"
    });
    sb.push_str("\n\n");

    sb.push_str("## Native Library ABI Check\n");
    if report.supported_abis.is_empty() {
        sb.push_str("No native `.so` libraries bundled (pure Java/Kotlin APK).\n\n");
    } else {
        sb.push_str("- Supported ABIs: ");
        sb.push_str(&report.supported_abis.join(", "));
        sb.push('\n');
        sb.push_str(&format!(
            "- Bundled Libraries ({}):\n",
            report.native_libraries.len()
        ));
        for lib in &report.native_libraries {
            sb.push_str("  * ");
            sb.push_str(lib);
            sb.push('\n');
        }
        sb.push('\n');
    }

    sb.push_str(&format!(
        "## Declared Permissions ({})\n",
        report.declared_permissions.len()
    ));
    if report.declared_permissions.is_empty() {
        sb.push_str("No permissions requested.\n\n");
    } else {
        for perm in &report.declared_permissions {
            sb.push_str("- `");
            sb.push_str(perm);
            sb.push_str("`\n");
        }
        sb.push('\n');
    }

    sb.push_str(&format!(
        "## Exported Components ({})\n",
        report.exported_components.len()
    ));
    if report.exported_components.is_empty() {
        sb.push_str("No explicitly exported components found.\n\n");
    } else {
        for comp in &report.exported_components {
            sb.push_str("- `");
            sb.push_str(comp);
            sb.push_str("`\n");
        }
        sb.push('\n');
    }

    if !report.discovered_strings.is_empty() {
        sb.push_str("## Discovered String References\n");
        for str_ref in &report.discovered_strings {
            sb.push_str("- `");
            sb.push_str(str_ref);
            sb.push_str("`\n");
        }
        sb.push('\n');
    }

    Ok(sb.trim().to_string())
}

fn scan_sibling_splits_for_native_libs(
    apk_file: &Path,
    abis: &mut BTreeSet<String>,
    native_libs: &mut Vec<String>,
) {
    for split in find_sibling_split_paths(apk_file) {
        let Ok(file) = File::open(&split) else {
            continue;
        };
        let Ok(mut zf) = ZipArchive::new(file) else {
            continue;
        };
        let split_name = split
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        for i in 0..zf.len() {
            let Ok(entry) = zf.by_index(i) else {
                continue;
            };
            let name = entry.name().map(|c| c.into_owned()).unwrap_or_default();
            if name.starts_with("lib/") && name.ends_with(".so") {
                let parts: Vec<&str> = name.split('/').collect();
                if parts.len() >= 3 {
                    abis.insert(parts[1].to_string());
                    let tagged = format!("{split_name}:{name}");
                    push_unique(native_libs, tagged);
                }
            }
        }
    }
}

fn calculate_sha256(path: &Path) -> Result<String, String> {
    let mut file = File::open(path).map_err(|e| format!("IOException: {e}"))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 8192];
    loop {
        let n = file
            .read(&mut buf)
            .map_err(|e| format!("IOException: {e}"))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(64);
    for b in digest {
        hex.push_str(&format!("{b:02x}"));
    }
    Ok(hex)
}

fn extract_printable_strings(data: &[u8], min_length: usize) -> Vec<String> {
    let mut strings = Vec::new();
    let mut current = String::new();
    for &b in data {
        if (32..=126).contains(&b) {
            current.push(char::from(b));
        } else {
            if current.len() >= min_length {
                strings.push(std::mem::take(&mut current));
            } else {
                current.clear();
            }
        }
    }
    if current.len() >= min_length {
        strings.push(current);
    }
    strings
}

fn is_plain_package_token(s: &str) -> bool {
    if !s.contains('.') || s.contains('/') || s.contains(' ') || s.len() < 5 || s.len() > 80 {
        return false;
    }
    if s.starts_with("android.") {
        return false;
    }
    let mut parts = s.split('.');
    let Some(first) = parts.next() else {
        return false;
    };
    let mut first_chars = first.chars();
    let Some(fc) = first_chars.next() else {
        return false;
    };
    if !fc.is_ascii_lowercase()
        || !first_chars.all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_')
    {
        return false;
    }
    let mut segment_count = 1usize;
    for seg in parts {
        segment_count += 1;
        if seg.is_empty()
            || !seg
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_')
        {
            return false;
        }
    }
    segment_count >= 2
}

fn push_unique(list: &mut Vec<String>, item: String) {
    if !list.iter().any(|existing| existing == &item) {
        list.push(item);
    }
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "inspectApk" => {
            let path: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(inspect_apk(&path)?.to_string()))
        }
        "findSiblingSplitApks" => {
            let path: String = crate::codec::arg(args, 0)?;
            let out = find_sibling_split_apks(&path)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
        }
        "formatMarkdown" => {
            let report_json: String = crate::codec::arg(args, 0)?;
            let out = format_markdown(&report_json)?;
            Ok(Value::String(out))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use zip::write::SimpleFileOptions;

    fn write_u16(out: &mut Vec<u8>, v: u16) {
        out.extend_from_slice(&v.to_le_bytes());
    }

    fn write_u32(out: &mut Vec<u8>, v: i32) {
        out.extend_from_slice(&v.to_le_bytes());
    }

    fn write_axml_start(out: &mut Vec<u8>, name_idx: i32, attrs: &[(i32, i32, u8, i32)]) {
        let chunk_size = 16 + 20 + (attrs.len() as i32) * 20;
        write_u16(out, 0x0102);
        write_u16(out, 16);
        write_u32(out, chunk_size);
        write_u32(out, 1);
        write_u32(out, -1);
        write_u32(out, -1);
        write_u32(out, name_idx);
        write_u16(out, 20);
        write_u16(out, 20);
        write_u16(out, attrs.len() as u16);
        write_u16(out, 0);
        write_u16(out, 0);
        write_u16(out, 0);
        for &(a0, a1, a2, a3) in attrs {
            write_u32(out, -1);
            write_u32(out, a0);
            write_u32(out, a1);
            write_u16(out, 8);
            out.push(0);
            out.push(a2);
            write_u32(out, a3);
        }
    }

    fn write_axml_end(out: &mut Vec<u8>, name_idx: i32) {
        write_u16(out, 0x0103);
        write_u16(out, 16);
        write_u32(out, 24);
        write_u32(out, 1);
        write_u32(out, -1);
        write_u32(out, -1);
        write_u32(out, name_idx);
    }

    fn build_test_binary_manifest() -> Vec<u8> {
        let strings = [
            "manifest",
            "package",
            "versionName",
            "versionCode",
            "uses-sdk",
            "minSdkVersion",
            "targetSdkVersion",
            "application",
            "debuggable",
            "uses-permission",
            "name",
            "activity",
            "exported",
            "com.example.axmlapp",
            "2.5.1",
            "android.permission.CAMERA",
            ".MainActivity",
            "intent-filter",
            "service",
            ".ImplicitService",
        ];
        let mut str_data = Vec::new();
        let mut str_offsets = Vec::new();
        for s in strings {
            str_offsets.push(str_data.len() as i32);
            let utf8 = s.as_bytes();
            str_data.push(utf8.len() as u8);
            str_data.push(utf8.len() as u8);
            str_data.extend_from_slice(utf8);
            str_data.push(0);
        }
        while str_data.len() % 4 != 0 {
            str_data.push(0);
        }

        let mut pool_chunk = Vec::new();
        let pool_header_size = 28i32;
        let strings_start = pool_header_size + (strings.len() as i32) * 4;
        let pool_chunk_size = strings_start + (str_data.len() as i32);
        write_u16(&mut pool_chunk, 0x0001);
        write_u16(&mut pool_chunk, pool_header_size as u16);
        write_u32(&mut pool_chunk, pool_chunk_size);
        write_u32(&mut pool_chunk, strings.len() as i32);
        write_u32(&mut pool_chunk, 0);
        write_u32(&mut pool_chunk, 0x0100);
        write_u32(&mut pool_chunk, strings_start);
        write_u32(&mut pool_chunk, 0);
        for off in str_offsets {
            write_u32(&mut pool_chunk, off);
        }
        pool_chunk.extend_from_slice(&str_data);

        let mut body = Vec::new();
        body.extend_from_slice(&pool_chunk);
        write_axml_start(
            &mut body,
            0,
            &[(1, 13, 0x03, 13), (2, 14, 0x03, 14), (3, -1, 0x10, 42)],
        );
        write_axml_start(&mut body, 4, &[(5, -1, 0x10, 26), (6, -1, 0x10, 35)]);
        write_axml_end(&mut body, 4);
        write_axml_start(&mut body, 7, &[(8, -1, 0x12, 1)]);
        write_axml_start(&mut body, 11, &[(10, 16, 0x03, 16), (12, -1, 0x12, 1)]);
        write_axml_end(&mut body, 11);
        write_axml_start(&mut body, 18, &[(10, 19, 0x03, 19)]);
        write_axml_start(&mut body, 17, &[]);
        write_axml_end(&mut body, 17);
        write_axml_end(&mut body, 18);
        write_axml_end(&mut body, 7);
        write_axml_start(&mut body, 9, &[(10, 15, 0x03, 15)]);
        write_axml_end(&mut body, 9);
        write_axml_end(&mut body, 0);

        let mut doc = Vec::new();
        write_u16(&mut doc, 0x0003);
        write_u16(&mut doc, 8);
        write_u32(&mut doc, 8 + body.len() as i32);
        doc.extend_from_slice(&body);
        doc
    }

    #[test]
    fn binary_axml_and_split_apk_roundtrip() {
        let dir = std::env::temp_dir().join(format!("runtime_apk_rs_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let base_apk = dir.join("base.apk");
        {
            let f = File::create(&base_apk).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opts = SimpleFileOptions::default();
            z.start_file("AndroidManifest.xml", opts).unwrap();
            z.write_all(&build_test_binary_manifest()).unwrap();
            z.start_file("META-INF/CERT.RSA", opts).unwrap();
            z.write_all(&[0x30, 0x82, 0x01]).unwrap();
            z.start_file("classes.dex", opts).unwrap();
            z.write_all(b"DEX\0https://api.example.org/v1/ok\0")
                .unwrap();
            z.finish().unwrap();
        }

        let split_apk = dir.join("split_config.arm64_v8a.apk");
        {
            let f = File::create(&split_apk).unwrap();
            let mut z = zip::ZipWriter::new(f);
            z.start_file(
                "lib/arm64-v8a/libsplitcore.so",
                SimpleFileOptions::default(),
            )
            .unwrap();
            z.write_all(&[0x7f, b'E', b'L', b'F']).unwrap();
            z.finish().unwrap();
        }

        let report_val = inspect_apk(base_apk.to_str().unwrap()).unwrap();
        let report: ApkReportData = serde_json::from_value(report_val.clone()).unwrap();
        assert_eq!(report.package_name, "com.example.axmlapp");
        assert_eq!(report.version_name, "2.5.1");
        assert_eq!(report.version_code, 42);
        assert_eq!(report.min_sdk, 26);
        assert_eq!(report.target_sdk, 35);
        assert!(report.debuggable);
        assert!(report.signed_v1);
        assert_eq!(report.sha256.len(), 64);
        assert!(
            report
                .declared_permissions
                .contains(&"android.permission.CAMERA".to_string())
        );
        assert!(
            report
                .exported_components
                .contains(&"com.example.axmlapp.MainActivity".to_string())
        );
        assert!(
            report
                .exported_components
                .contains(&"com.example.axmlapp.ImplicitService".to_string())
        );
        assert!(report.supported_abis.contains(&"arm64-v8a".to_string()));
        assert!(
            report
                .native_libraries
                .contains(&"split_config.arm64_v8a.apk:lib/arm64-v8a/libsplitcore.so".to_string())
        );
        assert!(
            report
                .discovered_strings
                .contains(&"https://api.example.org/v1/ok".to_string())
        );

        let md = format_markdown(&report_val.to_string()).unwrap();
        assert!(md.contains("# APK Inspection Report: base.apk"));
        assert!(md.contains("**Package Name:** `com.example.axmlapp`"));
        assert!(md.contains("Supported ABIs: arm64-v8a"));

        assert!(inspect_apk(dir.join("missing.apk").to_str().unwrap()).is_err());

        let _ = fs::remove_dir_all(&dir);
    }
}

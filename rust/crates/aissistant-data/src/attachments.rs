//! Attachment metadata, MIME detection, size formatting, legacy bubble header parsing,
//! clean session title derivation, and content-provider filename validation.

use serde_json::{Value, json};
use std::collections::HashSet;

const IMAGE_EXTENSIONS: &[&str] = &[
    ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif",
];

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn extension_lower(path_or_name: &str) -> String {
    let trimmed = java_trim(path_or_name);
    let file_part = trimmed.rsplit(['/', '\\']).next().unwrap_or(trimmed);
    match file_part.rsplit_once('.') {
        Some((_, ext)) if !ext.is_empty() => format!(".{}", ext.to_lowercase()),
        _ => String::new(),
    }
}

/// Strips the copy timestamp prefix `1797319833337_` or `1797319833337_0_` added by `saveAttachments`.
fn clean_display_filename(raw_path_or_name: &str) -> String {
    let file_part = java_trim(raw_path_or_name)
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or("")
        .trim();
    if file_part.is_empty() {
        return "attachment".to_string();
    }
    if let Some((first, rest)) = file_part.split_once('_')
        && first.len() >= 12
        && first.chars().all(|c| c.is_ascii_digit())
        && !rest.is_empty()
    {
        if let Some((idx_part, tail)) = rest.split_once('_')
            && !idx_part.is_empty()
            && idx_part.len() <= 3
            && idx_part.chars().all(|c| c.is_ascii_digit())
            && !tail.is_empty()
        {
            return tail.to_string();
        }
        return rest.to_string();
    }
    file_part.to_string()
}

pub fn is_image_path(path: Option<&str>) -> bool {
    let ext = extension_lower(path.unwrap_or(""));
    IMAGE_EXTENSIONS.contains(&ext.as_str())
}

pub fn detect_mime_type(path_or_name: Option<&str>) -> String {
    match extension_lower(path_or_name.unwrap_or("")).as_str() {
        ".jpg" | ".jpeg" => "image/jpeg",
        ".png" => "image/png",
        ".webp" => "image/webp",
        ".gif" => "image/gif",
        ".bmp" => "image/bmp",
        ".heic" => "image/heic",
        ".heif" => "image/heif",
        ".svg" => "image/svg+xml",
        ".pdf" => "application/pdf",
        ".txt" | ".log" | ".cfg" | ".ini" | ".conf" | ".env" | ".sh" | ".py" | ".rs" | ".java"
        | ".kt" | ".js" | ".ts" | ".c" | ".cpp" | ".h" | ".hpp" | ".go" | ".rb" | ".yaml"
        | ".yml" | ".toml" | ".gradle" | ".smali" => "text/plain",
        ".md" | ".markdown" => "text/markdown",
        ".json" => "application/json",
        ".xml" => "text/xml",
        ".csv" => "text/csv",
        ".html" | ".htm" => "text/html",
        ".zip" => "application/zip",
        ".tar" => "application/x-tar",
        ".gz" | ".tgz" => "application/gzip",
        ".7z" => "application/x-7z-compressed",
        ".rar" => "application/vnd.rar",
        ".apk" => "application/vnd.android.package-archive",
        ".jar" => "application/java-archive",
        ".dex" | ".so" | ".bin" => "application/octet-stream",
        ".mp3" => "audio/mpeg",
        ".wav" => "audio/wav",
        ".ogg" => "audio/ogg",
        ".m4a" | ".aac" => "audio/mp4",
        ".flac" => "audio/flac",
        ".mp4" => "video/mp4",
        ".mkv" => "video/x-matroska",
        ".webm" => "video/webm",
        ".mov" => "video/quicktime",
        ".doc" => "application/msword",
        ".docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ".xls" => "application/vnd.ms-excel",
        ".xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ".ppt" => "application/vnd.ms-powerpoint",
        ".pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        _ => "application/octet-stream",
    }
    .to_string()
}

pub fn format_file_size(size_bytes: i64) -> String {
    if size_bytes < 0 {
        return String::new();
    }
    if size_bytes < 1024 {
        return format!("{size_bytes} B");
    }
    let kb = size_bytes / 1024;
    if kb < 1024 {
        return format!("{kb} KB");
    }
    let mb = size_bytes as f64 / (1024.0 * 1024.0);
    if mb < 1024.0 {
        return format!("{mb:.1} MB");
    }
    let gb = mb / 1024.0;
    format!("{gb:.2} GB")
}

pub fn file_extension_badge(name: Option<&str>) -> String {
    let ext = extension_lower(name.unwrap_or(""));
    let stripped = ext.strip_prefix('.').unwrap_or("");
    if stripped.is_empty() {
        return "FILE".to_string();
    }
    let upper = stripped.to_uppercase();
    if upper.chars().count() <= 5 {
        upper
    } else {
        upper.chars().take(5).collect()
    }
}

pub fn build_model_text(attachments_json: Option<&str>, user_text: Option<&str>) -> String {
    let raw_arr = attachments_json.unwrap_or("[]");
    let mut headers = Vec::new();
    if let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw_arr) {
        for item in items {
            if let Some(path) = item.get("path").and_then(Value::as_str) {
                let p = java_trim(path);
                if !p.is_empty() {
                    headers.push(format!("[attached file on device: {p}]"));
                }
            }
        }
    }
    let caption = java_trim(user_text.unwrap_or(""));
    if headers.is_empty() {
        return caption.to_string();
    }
    let joined = headers.join("\n");
    if caption.is_empty() {
        joined
    } else {
        format!("{joined}\n\n{caption}")
    }
}

fn split_legacy_attachment_headers(raw_text: &str) -> (Vec<String>, String) {
    let mut paths = Vec::new();
    let mut rest_text = raw_text.trim_start().to_string();
    loop {
        let trimmed = rest_text.trim_start();
        if let Some(after_prefix) = trimmed.strip_prefix("[attached file on device:") {
            if let Some(close_idx) = after_prefix.find(']') {
                let p = after_prefix[..close_idx].trim();
                if !p.is_empty() {
                    paths.push(p.to_string());
                }
                rest_text = after_prefix[close_idx + 1..].to_string();
                continue;
            }
            // Truncated header without closing bracket
            return (paths, String::new());
        }
        break;
    }
    let mut body_lines = Vec::new();
    let mut still_leading = true;
    for line in rest_text.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("[attached file on device:")
            && let Some(inner) = rest.strip_suffix(']')
        {
            let p = inner.trim();
            if !p.is_empty() {
                paths.push(p.to_string());
                continue;
            }
        }
        if still_leading && trimmed.is_empty() && !paths.is_empty() {
            continue;
        }
        still_leading = false;
        body_lines.push(line);
    }
    let display_text = body_lines.join("\n").trim().to_string();
    (paths, display_text)
}

fn normalize_attachment_entry(
    path: &str,
    name_opt: Option<&str>,
    size_opt: Option<i64>,
    mime_opt: Option<&str>,
) -> Value {
    let clean_path = java_trim(path).to_string();
    let name = name_opt
        .map(java_trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| clean_display_filename(&clean_path));
    let is_image = is_image_path(Some(&clean_path)) || is_image_path(Some(&name));
    let mime = mime_opt
        .map(java_trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| {
            if !name.is_empty() {
                detect_mime_type(Some(&name))
            } else {
                detect_mime_type(Some(&clean_path))
            }
        });
    let size = size_opt.unwrap_or(-1);
    let size_label = format_file_size(size);
    let badge = if is_image {
        "IMG".to_string()
    } else {
        file_extension_badge(Some(&name))
    };
    json!({
        "path": clean_path,
        "name": name,
        "size": size,
        "mime": mime,
        "badge": badge,
        "sizeLabel": size_label,
        "isImage": is_image,
    })
}

fn push_unique_attachment(out: &mut Vec<Value>, seen: &mut HashSet<String>, entry: Value) {
    let path = entry
        .get("path")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    if path.is_empty() || seen.contains(&path) {
        return;
    }
    seen.insert(path);
    out.push(entry);
}

fn collect_array_entries(arr: &[Value], out: &mut Vec<Value>, seen: &mut HashSet<String>) {
    for item in arr {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let path = obj.get("path").and_then(Value::as_str).unwrap_or("");
        if java_trim(path).is_empty() {
            continue;
        }
        let name = obj.get("name").and_then(Value::as_str);
        let size = obj.get("size").and_then(Value::as_i64);
        let mime = obj.get("mime").and_then(Value::as_str);
        push_unique_attachment(
            out,
            seen,
            normalize_attachment_entry(path, name, size, mime),
        );
    }
}

pub fn parse_bubble_attachments(bubble_json: Option<&str>) -> String {
    let raw = bubble_json.unwrap_or("").trim();
    let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(raw) else {
        return json!({
            "displayText": raw,
            "attachments": []
        })
        .to_string();
    };

    let raw_text = obj.get("text").and_then(Value::as_str).unwrap_or("");
    let (legacy_paths, display_text) = split_legacy_attachment_headers(raw_text);

    let mut out = Vec::new();
    let mut seen = HashSet::new();

    if let Some(arr) = obj.get("attachments").and_then(Value::as_array) {
        collect_array_entries(arr, &mut out, &mut seen);
    }
    if out.is_empty()
        && let Some(snap) = obj.get("turn_snapshot").and_then(Value::as_object)
    {
        if let Some(arr) = snap.get("attachments").and_then(Value::as_array) {
            collect_array_entries(arr, &mut out, &mut seen);
        }
        if out.is_empty()
            && let Some(p) = snap.get("attachment_path").and_then(Value::as_str)
            && !java_trim(p).is_empty()
        {
            let n = snap.get("attachment_name").and_then(Value::as_str);
            push_unique_attachment(
                &mut out,
                &mut seen,
                normalize_attachment_entry(p, n, None, None),
            );
        }
    }
    for p in legacy_paths {
        push_unique_attachment(
            &mut out,
            &mut seen,
            normalize_attachment_entry(&p, None, None, None),
        );
    }

    json!({
        "displayText": display_text,
        "attachments": out
    })
    .to_string()
}

fn clean_markdown_image_path(raw_target: &str) -> Option<String> {
    let mut t = java_trim(raw_target);
    if t.starts_with('<') {
        if let Some(end_gt) = t.find('>') {
            t = java_trim(&t[1..end_gt]);
        }
    } else if (t.ends_with('"') || t.ends_with('\''))
        && let Some(q) = t.chars().last()
    {
        let without_end = &t[..t.len() - q.len_utf8()];
        if let Some(open_idx) = without_end.rfind(q)
            && open_idx > 0
            && without_end[..open_idx].ends_with(char::is_whitespace)
        {
            t = java_trim(&without_end[..open_idx]);
        }
    }
    if let Some(rest) = t.strip_prefix("file://") {
        t = java_trim(rest);
    }
    if t.starts_with('/') && !t.starts_with("//") && is_image_path(Some(t)) {
        Some(t.to_string())
    } else {
        None
    }
}

pub fn extract_markdown_images(text: Option<&str>) -> String {
    let raw = text.unwrap_or("");
    let mut out_lines: Vec<String> = Vec::new();
    let mut attachments: Vec<Value> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    let mut in_fence = false;

    for line in raw.lines() {
        let trimmed = line.trim_start();
        if trimmed.starts_with("```") {
            in_fence = !in_fence;
            out_lines.push(line.to_string());
            continue;
        }
        if in_fence || !line.contains("![") {
            out_lines.push(line.to_string());
            continue;
        }

        let mut cleaned_line = String::with_capacity(line.len());
        let mut cursor = 0usize;
        let mut matched_any = false;
        while let Some(rel_bang) = line[cursor..].find("![") {
            let bang_idx = cursor + rel_bang;
            let Some(rel_mid) = line[bang_idx + 2..].find("](") else {
                break;
            };
            let target_start = bang_idx + 2 + rel_mid + 2;
            let Some(rel_end) = line[target_start..].find(')') else {
                break;
            };
            let end_idx = target_start + rel_end;
            let raw_target = &line[target_start..end_idx];
            if let Some(path) = clean_markdown_image_path(raw_target) {
                cleaned_line.push_str(&line[cursor..bang_idx]);
                push_unique_attachment(
                    &mut attachments,
                    &mut seen,
                    normalize_attachment_entry(&path, None, None, None),
                );
                matched_any = true;
            } else {
                cleaned_line.push_str(&line[cursor..=end_idx]);
            }
            cursor = end_idx + 1;
        }
        cleaned_line.push_str(&line[cursor..]);
        if matched_any && cleaned_line.trim().is_empty() {
            continue;
        }
        out_lines.push(cleaned_line);
    }

    let cleaned_text = out_lines.join("\n").trim().to_string();
    json!({
        "cleanedText": cleaned_text,
        "attachments": attachments
    })
    .to_string()
}

pub fn derive_clean_title(
    raw_text: Option<&str>,
    attachments_json: Option<&str>,
    max_chars: i32,
) -> String {
    let cap = max_chars.max(4) as usize;
    let raw = raw_text.unwrap_or("");
    let (legacy_paths, clean) = split_legacy_attachment_headers(raw);
    let mut names: Vec<String> = Vec::new();

    if let Some(arr_str) = attachments_json
        && let Ok(Value::Array(items)) = serde_json::from_str::<Value>(arr_str)
    {
        for item in items {
            let name = item
                .get("name")
                .and_then(Value::as_str)
                .map(java_trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .or_else(|| {
                    item.get("path")
                        .and_then(Value::as_str)
                        .map(clean_display_filename)
                });
            if let Some(n) = name {
                names.push(n);
            }
        }
    }
    if names.is_empty() {
        for p in legacy_paths {
            names.push(clean_display_filename(&p));
        }
    }

    let flat = clean.replace('\n', " ");
    let base = flat.trim();
    let chosen = if !base.is_empty() {
        base.to_string()
    } else if !names.is_empty() {
        if names.len() == 1 {
            names[0].clone()
        } else {
            format!("{} +{}", names[0], names.len() - 1)
        }
    } else {
        return String::new();
    };

    let chars: Vec<char> = chosen.chars().collect();
    if chars.len() <= cap {
        chosen
    } else {
        let prefix: String = chars[..cap].iter().collect();
        format!("{prefix}\u{2026}")
    }
}

pub fn validate_provider_file_name(segment: Option<&str>) -> bool {
    let Some(raw) = segment else {
        return false;
    };
    if raw.is_empty() || raw == "." || raw == ".." {
        return false;
    }
    if raw.contains('/') || raw.contains('\\') || raw.contains("..") || raw.contains('\0') {
        return false;
    }
    !raw.chars().any(char::is_control)
}

fn strip_internal_image_prefix(file_part: &str) -> String {
    let cleaned = clean_display_filename(file_part);
    if let Some(after_ast) = cleaned.strip_prefix("ast_")
        && let Some((ts, rest)) = after_ast.split_once('_')
        && ts.len() >= 10
        && ts.chars().all(|c| c.is_ascii_digit())
    {
        if let Some((idx, tail)) = rest.split_once('_')
            && !idx.is_empty()
            && idx.chars().all(|c| c.is_ascii_digit())
        {
            return tail.to_string();
        }
        if let Some((idx, ext)) = rest.split_once('.')
            && !idx.is_empty()
            && idx.chars().all(|c| c.is_ascii_digit())
            && !ext.is_empty()
        {
            return format!(".{ext}");
        }
    }
    cleaned
}

fn valid_image_extension(path_or_name: &str) -> Option<String> {
    let ext = extension_lower(path_or_name);
    if IMAGE_EXTENSIONS.contains(&ext.as_str()) {
        Some(ext)
    } else {
        None
    }
}

fn sanitize_filename_stem(raw_stem: &str) -> String {
    let mut out = String::with_capacity(raw_stem.len());
    let mut prev_underscore = false;
    for ch in raw_stem.chars() {
        let invalid =
            ch.is_control() || matches!(ch, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|');
        let mapped = if invalid { '_' } else { ch };
        if mapped == '_' {
            if !prev_underscore && !out.is_empty() {
                out.push('_');
            }
            prev_underscore = true;
        } else {
            out.push(mapped);
            prev_underscore = false;
        }
    }
    let trimmed = out.trim_matches(|c: char| c == '.' || c == '_' || c <= ' ');
    let chars: Vec<char> = trimmed.chars().collect();
    let capped: String = if chars.len() > 72 {
        chars[..72].iter().collect()
    } else {
        trimmed.to_string()
    };
    capped
        .trim_matches(|c: char| c == '.' || c == '_' || c <= ' ')
        .to_string()
}

/// Builds a sanitized Gallery export filename, MIME type, extension, and target relative directory.
pub fn prepare_image_export(
    raw_name: Option<&str>,
    source_path: Option<&str>,
    timestamp_ms: i64,
) -> String {
    let name_arg = java_trim(raw_name.unwrap_or(""));
    let path_arg = java_trim(source_path.unwrap_or(""));
    let ext = valid_image_extension(name_arg)
        .or_else(|| valid_image_extension(path_arg))
        .unwrap_or_else(|| ".png".to_string());

    let candidate = if !name_arg.is_empty() {
        name_arg
    } else {
        path_arg
    };
    let file_part = candidate.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let stripped = if file_part.is_empty() {
        String::new()
    } else {
        strip_internal_image_prefix(file_part)
    };
    let without_ext = match stripped.rsplit_once('.') {
        Some((stem, found_ext)) if !found_ext.is_empty() && found_ext.len() <= 8 => stem,
        _ => stripped.as_str(),
    };
    let mut stem = sanitize_filename_stem(without_ext);
    if stem.is_empty() {
        stem = if timestamp_ms > 0 {
            format!("AIssistant_{timestamp_ms}")
        } else {
            "AIssistant_image".to_string()
        };
    }

    let display_name = format!("{stem}{ext}");
    let mime_type = detect_mime_type(Some(&display_name));
    json!({
        "displayName": display_name,
        "mimeType": mime_type,
        "extension": ext,
        "relativeDir": "Pictures/AI-ssistant"
    })
    .to_string()
}

/// Formats concise image metadata such as `"1200 × 2670 · 299 KB · PNG"`.
pub fn format_image_metadata(
    name: Option<&str>,
    width: i32,
    height: i32,
    size_bytes: i64,
    mime: Option<&str>,
) -> String {
    let mut parts = Vec::new();
    if width > 0 && height > 0 {
        parts.push(format!("{width} \u{00d7} {height}"));
    }
    let size_label = format_file_size(size_bytes);
    if !size_label.is_empty() {
        parts.push(size_label);
    }
    let badge = file_extension_badge(name);
    if badge != "FILE" {
        parts.push(badge);
    } else if let Some(raw_mime) = mime {
        let lower = java_trim(raw_mime).to_ascii_lowercase();
        if let Some(sub) = lower.strip_prefix("image/") {
            let fmt = match sub {
                "jpeg" => "JPG",
                "svg+xml" => "SVG",
                other if !other.is_empty() && other != "*" => other,
                _ => "",
            };
            if !fmt.is_empty() {
                parts.push(fmt.to_uppercase());
            }
        }
    }
    parts.join(" \u{00b7} ")
}

pub fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "isImagePath" => {
            let path: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::Bool(is_image_path(path.as_deref())))
        }
        "detectMimeType" => {
            let path: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(detect_mime_type(path.as_deref())))
        }
        "formatFileSize" => {
            let size: i64 = super::codec::arg(args, 0)?;
            Ok(Value::String(format_file_size(size)))
        }
        "fileExtensionBadge" => {
            let name: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(file_extension_badge(name.as_deref())))
        }
        "buildModelText" => {
            let att: Option<String> = super::codec::arg(args, 0)?;
            let txt: Option<String> = super::codec::arg(args, 1)?;
            Ok(Value::String(build_model_text(
                att.as_deref(),
                txt.as_deref(),
            )))
        }
        "parseBubbleAttachments" => {
            let bubble: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(parse_bubble_attachments(bubble.as_deref())))
        }
        "deriveCleanTitle" => {
            let raw: Option<String> = super::codec::arg(args, 0)?;
            let att: Option<String> = super::codec::arg(args, 1)?;
            let max_chars: i32 = super::codec::arg(args, 2)?;
            Ok(Value::String(derive_clean_title(
                raw.as_deref(),
                att.as_deref(),
                max_chars,
            )))
        }
        "validateProviderFileName" => {
            let seg: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::Bool(validate_provider_file_name(seg.as_deref())))
        }
        "extractMarkdownImages" => {
            let txt: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(extract_markdown_images(txt.as_deref())))
        }
        "prepareImageExport" => {
            let raw_name: Option<String> = super::codec::arg(args, 0)?;
            let source_path: Option<String> = super::codec::arg(args, 1)?;
            let ts: i64 = super::codec::arg(args, 2)?;
            Ok(Value::String(prepare_image_export(
                raw_name.as_deref(),
                source_path.as_deref(),
                ts,
            )))
        }
        "formatImageMetadata" => {
            let name: Option<String> = super::codec::arg(args, 0)?;
            let width: i32 = super::codec::arg(args, 1)?;
            let height: i32 = super::codec::arg(args, 2)?;
            let size_bytes: i64 = super::codec::arg(args, 3)?;
            let mime: Option<String> = super::codec::arg(args, 4)?;
            Ok(Value::String(format_image_metadata(
                name.as_deref(),
                width,
                height,
                size_bytes,
                mime.as_deref(),
            )))
        }
        _ => Err(format!("unknown attachments fn: {fn_name}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn image_mime_size_and_badge_work() {
        assert!(is_image_path(Some("/tmp/Photo.JPG")));
        assert!(is_image_path(Some("shot.webp")));
        assert!(!is_image_path(Some("report.pdf")));

        assert_eq!(detect_mime_type(Some("doc.pdf")), "application/pdf");
        assert_eq!(
            detect_mime_type(Some("app-release.apk")),
            "application/vnd.android.package-archive"
        );
        assert_eq!(detect_mime_type(Some("photo.jpeg")), "image/jpeg");
        assert_eq!(
            detect_mime_type(Some("unknown.xyz")),
            "application/octet-stream"
        );

        assert_eq!(format_file_size(-1), "");
        assert_eq!(format_file_size(512), "512 B");
        assert_eq!(format_file_size(685_202), "669 KB");
        assert_eq!(format_file_size(2_621_440), "2.5 MB");

        assert_eq!(file_extension_badge(Some("report.pdf")), "PDF");
        assert_eq!(file_extension_badge(Some("README")), "FILE");
    }

    #[test]
    fn builds_model_text_and_parses_structured_and_legacy_bubbles() {
        let model_txt = build_model_text(
            Some(r#"[{"path":"/a/one.jpg"},{"path":"/b/two.pdf"}]"#),
            Some("tolong cek ini"),
        );
        assert_eq!(
            model_txt,
            "[attached file on device: /a/one.jpg]\n[attached file on device: /b/two.pdf]\n\ntolong cek ini"
        );

        let legacy_bubble = json!({
            "role": "user",
            "text": "[attached file on device: /storage/emulated/0/Android/data/com.aissistant.app/files/attachments/1797319833337_1000314941.jpg]\n\nini gambar apa",
            "turn_snapshot": {
                "attachment_path": "/storage/emulated/0/Android/data/com.aissistant.app/files/attachments/1797319833337_1000314941.jpg",
                "attachment_name": "1000314941.jpg"
            }
        });
        let parsed: Value =
            serde_json::from_str(&parse_bubble_attachments(Some(&legacy_bubble.to_string())))
                .unwrap();
        assert_eq!(parsed["displayText"], "ini gambar apa");
        assert_eq!(parsed["attachments"].as_array().unwrap().len(), 1);
        assert_eq!(parsed["attachments"][0]["name"], "1000314941.jpg");
        assert_eq!(parsed["attachments"][0]["isImage"], true);

        let multi_bubble = json!({
            "role": "user",
            "text": "bandingkan dua lampiran ini",
            "attachments": [
                {"path": "/ext/1_a.png", "name": "a.png", "size": 102400},
                {"path": "/ext/2_b.pdf", "name": "spec.pdf", "size": 2048}
            ]
        });
        let parsed_multi: Value =
            serde_json::from_str(&parse_bubble_attachments(Some(&multi_bubble.to_string())))
                .unwrap();
        assert_eq!(parsed_multi["displayText"], "bandingkan dua lampiran ini");
        let atts = parsed_multi["attachments"].as_array().unwrap();
        assert_eq!(atts.len(), 2);
        assert_eq!(atts[0]["isImage"], true);
        assert_eq!(atts[1]["isImage"], false);
        assert_eq!(atts[1]["badge"], "PDF");
        assert_eq!(atts[1]["mime"], "application/pdf");
    }

    #[test]
    fn clean_title_and_provider_filename_validation() {
        assert_eq!(
            derive_clean_title(
                Some(
                    "[attached file on device: /storage/1797319833337_shot.jpg]\n\nini gambar apa"
                ),
                None,
                40
            ),
            "ini gambar apa"
        );
        assert_eq!(
            derive_clean_title(
                None,
                Some(r#"[{"name":"shot.png"},{"name":"doc.pdf"}]"#),
                40
            ),
            "shot.png +1"
        );
        assert!(validate_provider_file_name(Some("1797319_file name.pdf")));
        assert!(!validate_provider_file_name(Some("../secret")));
        assert!(!validate_provider_file_name(Some("a/b.txt")));
        assert!(!validate_provider_file_name(Some("..")));
        assert!(!validate_provider_file_name(Some("")));
    }

    #[test]
    fn extracts_local_markdown_images_outside_code_fences() {
        let md = "Play Store opened.\n\n![Akulaku](/sdcard/Pictures/playstore_akulaku.png)\n![Dup](<file:///sdcard/Pictures/playstore_akulaku.png>)\n![Web](https://example.com/pic.png)\n```md\n![Ignored](/sdcard/Pictures/code.png)\n```\nDone.";
        let parsed: Value = serde_json::from_str(&extract_markdown_images(Some(md))).unwrap();
        let atts = parsed["attachments"].as_array().unwrap();
        assert_eq!(atts.len(), 1);
        assert_eq!(atts[0]["path"], "/sdcard/Pictures/playstore_akulaku.png");
        assert_eq!(atts[0]["name"], "playstore_akulaku.png");
        assert_eq!(atts[0]["isImage"], true);
        let cleaned = parsed["cleanedText"].as_str().unwrap();
        assert!(cleaned.contains("Play Store opened."));
        assert!(cleaned.contains("![Web](https://example.com/pic.png)"));
        assert!(cleaned.contains("![Ignored](/sdcard/Pictures/code.png)"));
        assert!(!cleaned.contains("/sdcard/Pictures/playstore_akulaku.png"));
    }

    #[test]
    fn prepares_clean_image_export_and_formats_metadata() {
        let named: Value = serde_json::from_str(&prepare_image_export(
            Some("playstore_akulaku.png"),
            Some("/data/user/0/com.aissistant.app/files/attachments/ast_1797352410309_0.png"),
            1_797_352_500_000,
        ))
        .unwrap();
        assert_eq!(named["displayName"], "playstore_akulaku.png");
        assert_eq!(named["mimeType"], "image/png");
        assert_eq!(named["relativeDir"], "Pictures/AI-ssistant");

        let staged_only: Value = serde_json::from_str(&prepare_image_export(
            Some("ast_1797352410309_0.jpg"),
            None,
            1_797_352_500_000,
        ))
        .unwrap();
        assert_eq!(staged_only["displayName"], "AIssistant_1797352500000.jpg");
        assert_eq!(staged_only["mimeType"], "image/jpeg");

        let unsafe_name: Value = serde_json::from_str(&prepare_image_export(
            Some("../../foo:bar*?.webp"),
            None,
            1234,
        ))
        .unwrap();
        assert_eq!(unsafe_name["displayName"], "foo_bar.webp");
        assert_eq!(unsafe_name["mimeType"], "image/webp");

        assert_eq!(
            format_image_metadata(Some("shot.png"), 1200, 2670, 306_546, Some("image/png")),
            "1200 \u{00d7} 2670 \u{00b7} 299 KB \u{00b7} PNG"
        );
        assert_eq!(
            format_image_metadata(Some("noext"), 0, 0, 2048, Some("image/jpeg")),
            "2 KB \u{00b7} JPG"
        );
    }
}

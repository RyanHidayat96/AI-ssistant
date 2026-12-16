//! On-device document inspection, text extraction, and hybrid prompt construction.
//! Supports UTF-8/UTF-16 text & code, DOCX, XLSX, PPTX, ODT/ODS/ODP, EPUB, and PDF.

use regex::Regex;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::fs;
use std::io::{Cursor, Read};
use std::path::Path;
use std::sync::OnceLock;
use zip::ZipArchive;

pub const MAX_DOC_EXTRACT_BYTES: u64 = 25 * 1024 * 1024;
const MAX_ZIP_XML_BYTES: u64 = 16 * 1024 * 1024;
const LOW_TEXT_PDF_CHARS_PER_PAGE: usize = 40;
const MAX_XLSX_ROWS_PER_SHEET: usize = 4_000;
const MAX_TOTAL_EXTRACTED_LINES: usize = 20_000;

const STRUCTURED_EXTS: &[&str] = &[
    ".pdf", ".docx", ".xlsx", ".pptx", ".odt", ".ods", ".odp", ".epub",
];

const TEXT_EXTS: &[&str] = &[
    ".txt",
    ".md",
    ".markdown",
    ".csv",
    ".tsv",
    ".json",
    ".jsonl",
    ".xml",
    ".yaml",
    ".yml",
    ".toml",
    ".ini",
    ".cfg",
    ".conf",
    ".env",
    ".log",
    ".html",
    ".htm",
    ".css",
    ".scss",
    ".js",
    ".mjs",
    ".cjs",
    ".ts",
    ".tsx",
    ".jsx",
    ".java",
    ".kt",
    ".kts",
    ".rs",
    ".py",
    ".go",
    ".c",
    ".cc",
    ".cpp",
    ".h",
    ".hpp",
    ".sh",
    ".bash",
    ".zsh",
    ".ps1",
    ".sql",
    ".gradle",
    ".smali",
    ".rb",
    ".php",
    ".swift",
    ".properties",
    ".rtf",
];

#[derive(Debug, Clone)]
pub struct ExtractedDocument {
    pub format: String,
    pub page_count: usize,
    pub sheet_count: usize,
    pub slide_count: usize,
    pub needs_visual_fallback: bool,
    pub sheets: Vec<String>,
    pub lines: Vec<String>,
    pub summary_label: String,
    pub note: String,
}

impl ExtractedDocument {
    pub fn joined_text(&self) -> String {
        self.lines.join("\n")
    }
}

fn extension_lower(path_or_name: &str) -> String {
    let trimmed = path_or_name.trim();
    let file_part = trimmed.rsplit(['/', '\\']).next().unwrap_or(trimmed);
    match file_part.rsplit_once('.') {
        Some((_, ext)) if !ext.is_empty() => format!(".{}", ext.to_lowercase()),
        _ => String::new(),
    }
}

pub fn is_structured_document_path(path_or_name: &str) -> bool {
    let ext = extension_lower(path_or_name);
    STRUCTURED_EXTS.contains(&ext.as_str())
}

pub fn is_supported_document_path(path_or_name: &str) -> bool {
    let ext = extension_lower(path_or_name);
    STRUCTURED_EXTS.contains(&ext.as_str()) || TEXT_EXTS.contains(&ext.as_str())
}

fn format_label_for_ext(ext: &str) -> String {
    let stripped = ext.strip_prefix('.').unwrap_or(ext);
    if stripped.is_empty() {
        "TEXT".to_string()
    } else {
        stripped.to_uppercase()
    }
}

/// Decodes UTF-8 BOM, UTF-16LE/BE BOM, UTF-8, or falls back safely if there are no NUL bytes.
pub fn decode_text_bytes(raw: &[u8]) -> Option<String> {
    if raw.starts_with(&[0xEF, 0xBB, 0xBF]) {
        return Some(String::from_utf8_lossy(&raw[3..]).into_owned());
    }
    if raw.starts_with(&[0xFF, 0xFE]) {
        return Some(decode_utf16(&raw[2..], true));
    }
    if raw.starts_with(&[0xFE, 0xFF]) {
        return Some(decode_utf16(&raw[2..], false));
    }
    if raw.iter().take(4096).any(|&b| b == 0) {
        return None;
    }
    match std::str::from_utf8(raw) {
        Ok(s) => Some(s.to_string()),
        Err(_) => {
            // Heuristic: if high bytes mostly look printable Latin-1, decode as ISO-8859-1 / lossy.
            Some(String::from_utf8_lossy(raw).into_owned())
        }
    }
}

fn decode_utf16(bytes: &[u8], little_endian: bool) -> String {
    let (chunks, _) = bytes.as_chunks::<2>();
    let mut units = Vec::with_capacity(chunks.len());
    for chunk in chunks {
        let u = if little_endian {
            u16::from_le_bytes(*chunk)
        } else {
            u16::from_be_bytes(*chunk)
        };
        units.push(u);
    }
    String::from_utf16_lossy(&units)
}

fn split_normalized_lines(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut blank_streak = 0usize;
    for raw_line in text.lines() {
        let line = raw_line.trim_end_matches('\r');
        if line.trim().is_empty() {
            blank_streak += 1;
            if blank_streak <= 1 && !out.is_empty() {
                out.push(String::new());
            }
        } else {
            blank_streak = 0;
            out.push(line.to_string());
        }
        if out.len() >= MAX_TOTAL_EXTRACTED_LINES {
            break;
        }
    }
    while out.last().is_some_and(|s| s.is_empty()) {
        out.pop();
    }
    out
}

fn read_zip_entry_limited<R: Read + std::io::Seek>(
    archive: &mut ZipArchive<R>,
    name: &str,
) -> Result<String, String> {
    let entry = archive
        .by_name(name)
        .map_err(|e| format!("Missing {name}: {e}"))?;
    let mut buf = Vec::new();
    entry
        .take(MAX_ZIP_XML_BYTES)
        .read_to_end(&mut buf)
        .map_err(|e| format!("Failed reading {name}: {e}"))?;
    Ok(String::from_utf8_lossy(&buf).into_owned())
}

fn unescape_xml(raw: &str) -> String {
    if !raw.contains('&') {
        return raw.to_string();
    }
    let mut out = String::with_capacity(raw.len());
    let mut i = 0usize;
    while i < raw.len() {
        if raw[i..].starts_with('&')
            && let Some(rel_semi) = raw[i + 1..].find(';')
            && rel_semi <= 10
        {
            let entity = &raw[i + 1..i + 1 + rel_semi];
            let decoded = match entity {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                "nbsp" => Some(' '),
                s if s.starts_with("#x") || s.starts_with("#X") => u32::from_str_radix(&s[2..], 16)
                    .ok()
                    .and_then(char::from_u32),
                s if s.starts_with('#') => s[1..].parse::<u32>().ok().and_then(char::from_u32),
                _ => None,
            };
            if let Some(ch) = decoded {
                out.push(ch);
                i += rel_semi + 2;
                continue;
            }
        }
        let ch = raw[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn xml_attr(attrs: &str, key: &str) -> Option<String> {
    let double_pat = format!("{key}=\"");
    if let Some(idx) = attrs.find(&double_pat) {
        let rest = &attrs[idx + double_pat.len()..];
        if let Some(end) = rest.find('"') {
            return Some(unescape_xml(&rest[..end]));
        }
    }
    let single_pat = format!("{key}='");
    if let Some(idx) = attrs.find(&single_pat) {
        let rest = &attrs[idx + single_pat.len()..];
        if let Some(end) = rest.find('\'') {
            return Some(unescape_xml(&rest[..end]));
        }
    }
    None
}

fn extract_docx(bytes: &[u8]) -> Result<ExtractedDocument, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("Invalid DOCX archive: {e}"))?;
    let xml = read_zip_entry_limited(&mut archive, "word/document.xml")?;

    let mut out = String::new();
    let mut in_table_cell = false;
    let mut cell_has_text = false;
    let mut first_cell_in_row = true;
    let mut pos = 0usize;

    while pos < xml.len() {
        if let Some(lt_rel) = xml[pos..].find('<') {
            let text_chunk = &xml[pos..pos + lt_rel];
            if !text_chunk.is_empty() {
                let decoded = unescape_xml(text_chunk);
                if !decoded.is_empty() {
                    out.push_str(&decoded);
                    if in_table_cell && !decoded.trim().is_empty() {
                        cell_has_text = true;
                    }
                }
            }
            let tag_start = pos + lt_rel + 1;
            let Some(gt_rel) = xml[tag_start..].find('>') else {
                break;
            };
            let tag = xml[tag_start..tag_start + gt_rel].trim();
            let tag_name = tag
                .trim_end_matches('/')
                .split_whitespace()
                .next()
                .unwrap_or("")
                .trim_start_matches('/');
            let is_closing = tag.starts_with('/');

            match tag_name {
                "w:tr" | "tr" => {
                    if !is_closing {
                        first_cell_in_row = true;
                    } else if !out.ends_with('\n') {
                        out.push('\n');
                    }
                }
                "w:tc" | "tc" => {
                    if !is_closing {
                        if !first_cell_in_row && !out.ends_with('\n') {
                            if out.ends_with(' ') {
                                out.push_str("| ");
                            } else {
                                out.push_str(" | ");
                            }
                        }
                        first_cell_in_row = false;
                        in_table_cell = true;
                        cell_has_text = false;
                    } else {
                        in_table_cell = false;
                    }
                }
                "w:p" | "p" => {
                    if is_closing {
                        if in_table_cell {
                            if cell_has_text && !out.ends_with([' ', '\n']) {
                                out.push(' ');
                            }
                        } else if !out.is_empty() && !out.ends_with('\n') {
                            out.push('\n');
                        }
                    }
                }
                "w:br" | "br" | "w:cr" => out.push('\n'),
                "w:tab" | "tab" => out.push('\t'),
                _ => {}
            }
            pos = tag_start + gt_rel + 1;
        } else {
            out.push_str(&unescape_xml(&xml[pos..]));
            break;
        }
    }

    let lines = split_normalized_lines(&out);
    let line_count = lines.len();
    Ok(ExtractedDocument {
        format: "DOCX".to_string(),
        page_count: 0,
        sheet_count: 0,
        slide_count: 0,
        needs_visual_fallback: false,
        sheets: Vec::new(),
        lines,
        summary_label: format!("{line_count} lines"),
        note: String::new(),
    })
}

fn parse_xlsx_shared_strings(xml: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cursor = 0usize;
    while let Some(si_start_rel) = xml[cursor..].find("<si") {
        let si_start = cursor + si_start_rel;
        let Some(gt_rel) = xml[si_start..].find('>') else {
            break;
        };
        let body_start = si_start + gt_rel + 1;
        let Some(si_end_rel) = xml[body_start..].find("</si>") else {
            break;
        };
        let si_body = &xml[body_start..body_start + si_end_rel];
        out.push(strip_xml_tags(si_body, false));
        cursor = body_start + si_end_rel + 5;
    }
    out
}

fn strip_xml_tags(xml: &str, preserve_blocks: bool) -> String {
    let mut out = String::new();
    let mut pos = 0usize;
    while pos < xml.len() {
        if let Some(lt_rel) = xml[pos..].find('<') {
            if lt_rel > 0 {
                out.push_str(&unescape_xml(&xml[pos..pos + lt_rel]));
            }
            let tag_start = pos + lt_rel + 1;
            let Some(gt_rel) = xml[tag_start..].find('>') else {
                break;
            };
            if preserve_blocks {
                let tag = xml[tag_start..tag_start + gt_rel].trim();
                let name = tag
                    .trim_end_matches('/')
                    .trim_start_matches('/')
                    .split_whitespace()
                    .next()
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let is_block_close = matches!(
                    name.as_str(),
                    "p" | "div"
                        | "br"
                        | "li"
                        | "tr"
                        | "h1"
                        | "h2"
                        | "h3"
                        | "h4"
                        | "h5"
                        | "h6"
                        | "text:p"
                        | "text:h"
                        | "a:p"
                        | "table:table-row"
                ) && tag.starts_with('/')
                    && !out.is_empty()
                    && !out.ends_with('\n');
                if is_block_close || matches!(name.as_str(), "br" | "text:line-break" | "a:br") {
                    out.push('\n');
                } else if matches!(name.as_str(), "td" | "th" | "table:table-cell")
                    && tag.starts_with('/')
                    && !out.ends_with(['\n', '|'])
                {
                    out.push_str(" | ");
                }
            }
            pos = tag_start + gt_rel + 1;
        } else {
            out.push_str(&unescape_xml(&xml[pos..]));
            break;
        }
    }
    out
}

fn extract_xlsx_sheet_entries(archive: &mut ZipArchive<Cursor<&[u8]>>) -> Vec<(String, String)> {
    let mut rel_targets: HashMap<String, String> = HashMap::new();
    if let Ok(rels_xml) = read_zip_entry_limited(archive, "xl/_rels/workbook.xml.rels") {
        let mut cursor = 0usize;
        while let Some(rel_idx) = rels_xml[cursor..].find("<Relationship") {
            let start = cursor + rel_idx;
            let Some(end_rel) = rels_xml[start..].find('>') else {
                break;
            };
            let tag = &rels_xml[start..start + end_rel];
            if let (Some(id), Some(target)) = (xml_attr(tag, "Id"), xml_attr(tag, "Target")) {
                let norm = if let Some(stripped) = target.strip_prefix('/') {
                    stripped.to_string()
                } else if target.starts_with("xl/") {
                    target
                } else {
                    format!("xl/{}", target.trim_start_matches("./"))
                };
                rel_targets.insert(id, norm);
            }
            cursor = start + end_rel + 1;
        }
    }

    let mut sheets = Vec::new();
    if let Ok(wb_xml) = read_zip_entry_limited(archive, "xl/workbook.xml") {
        let mut cursor = 0usize;
        let mut fallback_idx = 1usize;
        while let Some(s_idx) = wb_xml[cursor..].find("<sheet ") {
            let start = cursor + s_idx;
            let Some(end_rel) = wb_xml[start..].find('>') else {
                break;
            };
            let tag = &wb_xml[start..start + end_rel];
            if let Some(name) = xml_attr(tag, "name") {
                let path = xml_attr(tag, "r:id")
                    .and_then(|rid| rel_targets.get(&rid).cloned())
                    .unwrap_or_else(|| format!("xl/worksheets/sheet{fallback_idx}.xml"));
                sheets.push((name, path));
                fallback_idx += 1;
            }
            cursor = start + end_rel + 1;
        }
    }

    if sheets.is_empty() {
        let mut names = Vec::new();
        for name in archive.file_names().flatten() {
            if name.starts_with("xl/worksheets/sheet") && name.ends_with(".xml") {
                names.push(name.to_string());
            }
        }
        names.sort();
        for (i, p) in names.into_iter().enumerate() {
            sheets.push((format!("Sheet{}", i + 1), p));
        }
    }
    sheets
}

fn col_index_from_cell_ref(cell_ref: &str) -> Option<usize> {
    let letters: String = cell_ref
        .chars()
        .take_while(|c| c.is_ascii_alphabetic())
        .collect();
    if letters.is_empty() {
        return None;
    }
    let mut idx = 0usize;
    for ch in letters.to_ascii_uppercase().chars() {
        idx = idx * 26 + ((ch as usize) - ('A' as usize) + 1);
    }
    Some(idx.saturating_sub(1))
}

fn parse_xlsx_sheet_rows(sheet_xml: &str, shared: &[String]) -> Vec<String> {
    let mut rows_out = Vec::new();
    let mut cursor = 0usize;
    while let Some(row_rel) = sheet_xml[cursor..].find("<row") {
        let row_start = cursor + row_rel;
        let Some(row_gt) = sheet_xml[row_start..].find('>') else {
            break;
        };
        let tag = &sheet_xml[row_start..row_start + row_gt];
        if tag.ends_with('/') {
            cursor = row_start + row_gt + 1;
            continue;
        }
        let body_start = row_start + row_gt + 1;
        let Some(row_end_rel) = sheet_xml[body_start..].find("</row>") else {
            break;
        };
        let row_body = &sheet_xml[body_start..body_start + row_end_rel];
        cursor = body_start + row_end_rel + 6;

        let mut cells: Vec<String> = Vec::new();
        let mut cpos = 0usize;
        while let Some(c_rel) = row_body[cpos..].find("<c") {
            let c_start = cpos + c_rel;
            let after_c = &row_body[c_start + 2..];
            if !after_c.starts_with([' ', '>']) {
                cpos = c_start + 2;
                continue;
            }
            let Some(c_gt) = row_body[c_start..].find('>') else {
                break;
            };
            let c_tag = &row_body[c_start..c_start + c_gt];
            let c_body = if c_tag.ends_with('/') {
                cpos = c_start + c_gt + 1;
                ""
            } else {
                let cb_start = c_start + c_gt + 1;
                let Some(c_end_rel) = row_body[cb_start..].find("</c>") else {
                    break;
                };
                cpos = cb_start + c_end_rel + 4;
                &row_body[cb_start..cb_start + c_end_rel]
            };

            let cell_type = xml_attr(c_tag, "t").unwrap_or_default();
            let col_idx = xml_attr(c_tag, "r")
                .and_then(|r| col_index_from_cell_ref(&r))
                .unwrap_or(cells.len());

            let val = if cell_type == "inlineStr" {
                strip_xml_tags(c_body, false)
            } else if let Some(v_start_rel) = c_body.find("<v>")
                && let Some(v_end_rel) = c_body[v_start_rel + 3..].find("</v>")
            {
                let raw_v = unescape_xml(&c_body[v_start_rel + 3..v_start_rel + 3 + v_end_rel]);
                if cell_type == "s" {
                    raw_v
                        .trim()
                        .parse::<usize>()
                        .ok()
                        .and_then(|idx| shared.get(idx).cloned())
                        .unwrap_or(raw_v)
                } else if cell_type == "b" {
                    if raw_v.trim() == "1" {
                        "TRUE".to_string()
                    } else {
                        "FALSE".to_string()
                    }
                } else {
                    raw_v
                }
            } else {
                String::new()
            };

            let clean_val = val.replace(['\r', '\n'], " ").trim().to_string();
            while cells.len() <= col_idx && cells.len() < 128 {
                cells.push(String::new());
            }
            if col_idx < cells.len() {
                cells[col_idx] = clean_val;
            }
        }
        while cells.last().is_some_and(|s| s.is_empty()) {
            cells.pop();
        }
        if !cells.is_empty() {
            rows_out.push(cells.join(" | "));
        }
        if rows_out.len() >= MAX_XLSX_ROWS_PER_SHEET {
            rows_out.push("... [sheet rows truncated]".to_string());
            break;
        }
    }
    rows_out
}

fn extract_xlsx(bytes: &[u8]) -> Result<ExtractedDocument, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("Invalid XLSX archive: {e}"))?;
    let shared = read_zip_entry_limited(&mut archive, "xl/sharedStrings.xml")
        .map(|xml| parse_xlsx_shared_strings(&xml))
        .unwrap_or_default();
    let entries = extract_xlsx_sheet_entries(&mut archive);

    let mut lines = Vec::new();
    let mut sheet_names = Vec::new();
    for (name, path) in entries {
        sheet_names.push(name.clone());
        let Ok(sheet_xml) = read_zip_entry_limited(&mut archive, &path) else {
            continue;
        };
        let rows = parse_xlsx_sheet_rows(&sheet_xml, &shared);
        lines.push(format!("--- Sheet: {name} ---"));
        if rows.is_empty() {
            lines.push("(empty sheet)".to_string());
        } else {
            for row in rows {
                lines.push(row);
                if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
                    break;
                }
            }
        }
        if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
            break;
        }
    }

    let sheet_count = sheet_names.len();
    Ok(ExtractedDocument {
        format: "XLSX".to_string(),
        page_count: 0,
        sheet_count,
        slide_count: 0,
        needs_visual_fallback: false,
        sheets: sheet_names,
        lines,
        summary_label: if sheet_count == 1 {
            "1 sheet".to_string()
        } else {
            format!("{sheet_count} sheets")
        },
        note: String::new(),
    })
}

fn slide_number(entry_name: &str) -> Option<usize> {
    let rest = entry_name.strip_prefix("ppt/slides/slide")?;
    let digits = rest.strip_suffix(".xml")?;
    digits.parse::<usize>().ok()
}

fn extract_pptx(bytes: &[u8]) -> Result<ExtractedDocument, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("Invalid PPTX archive: {e}"))?;
    let mut slide_entries = Vec::new();
    for name in archive.file_names().flatten() {
        if let Some(num) = slide_number(&name) {
            slide_entries.push((num, name.to_string()));
        }
    }
    slide_entries.sort_by_key(|(num, _)| *num);
    let total = slide_entries.len();
    let mut lines = Vec::new();

    for (idx, (_, entry_name)) in slide_entries.iter().enumerate() {
        let Ok(xml) = read_zip_entry_limited(&mut archive, entry_name) else {
            continue;
        };
        let txt = strip_xml_tags(&xml, true);
        let slide_lines = split_normalized_lines(&txt);
        lines.push(format!("--- Slide {} / {total} ---", idx + 1));
        if slide_lines.is_empty() {
            lines.push("(no text on slide)".to_string());
        } else {
            for line in slide_lines {
                lines.push(line);
                if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
                    break;
                }
            }
        }
        if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
            break;
        }
    }

    Ok(ExtractedDocument {
        format: "PPTX".to_string(),
        page_count: 0,
        sheet_count: 0,
        slide_count: total,
        needs_visual_fallback: false,
        sheets: Vec::new(),
        lines,
        summary_label: if total == 1 {
            "1 slide".to_string()
        } else {
            format!("{total} slides")
        },
        note: String::new(),
    })
}

fn extract_odf(bytes: &[u8], ext: &str) -> Result<ExtractedDocument, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("Invalid ODF archive: {e}"))?;
    let xml = read_zip_entry_limited(&mut archive, "content.xml")?;
    let txt = strip_xml_tags(&xml, true);
    let lines = split_normalized_lines(&txt);
    let line_count = lines.len();
    Ok(ExtractedDocument {
        format: format_label_for_ext(ext),
        page_count: 0,
        sheet_count: 0,
        slide_count: 0,
        needs_visual_fallback: false,
        sheets: Vec::new(),
        lines,
        summary_label: format!("{line_count} lines"),
        note: String::new(),
    })
}

fn extract_epub(bytes: &[u8]) -> Result<ExtractedDocument, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("Invalid EPUB archive: {e}"))?;
    let mut chapters = Vec::new();
    for name in archive.file_names().flatten() {
        let low = name.to_ascii_lowercase();
        if low.ends_with(".xhtml") || low.ends_with(".html") || low.ends_with(".htm") {
            chapters.push(name.to_string());
        }
    }
    chapters.sort();
    let mut lines = Vec::new();
    for ch in &chapters {
        let Ok(xml) = read_zip_entry_limited(&mut archive, ch) else {
            continue;
        };
        let stripped = strip_xml_tags(&xml, true);
        for line in split_normalized_lines(&stripped) {
            lines.push(line);
            if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
                break;
            }
        }
        if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
            break;
        }
    }
    let line_count = lines.len();
    Ok(ExtractedDocument {
        format: "EPUB".to_string(),
        page_count: 0,
        sheet_count: 0,
        slide_count: 0,
        needs_visual_fallback: false,
        sheets: Vec::new(),
        lines,
        summary_label: format!("{line_count} lines"),
        note: String::new(),
    })
}

fn extract_pdf(bytes: &[u8]) -> Result<ExtractedDocument, String> {
    let doc = match lopdf::Document::load_mem(bytes) {
        Ok(d) => d,
        Err(err) => {
            return Ok(ExtractedDocument {
                format: "PDF".to_string(),
                page_count: 0,
                sheet_count: 0,
                slide_count: 0,
                needs_visual_fallback: true,
                sheets: Vec::new(),
                lines: Vec::new(),
                summary_label: "PDF (visual/encrypted)".to_string(),
                note: format!("Could not parse PDF text layer ({err})"),
            });
        }
    };

    let mut page_nums: Vec<u32> = doc.get_pages().keys().copied().collect();
    page_nums.sort_unstable();
    let total_pages = page_nums.len();
    let mut lines = Vec::new();
    let mut meaningful_chars = 0usize;

    for (idx, pnum) in page_nums.iter().enumerate() {
        let page_text = doc.extract_text(&[*pnum]).unwrap_or_default();
        let cleaned_lines = split_normalized_lines(&page_text);
        let page_chars: usize = cleaned_lines
            .iter()
            .map(|l| l.chars().filter(|c| !c.is_whitespace()).count())
            .sum();
        meaningful_chars += page_chars;

        if total_pages > 1 || !cleaned_lines.is_empty() {
            lines.push(format!("--- Page {} / {total_pages} ---", idx + 1));
        }
        if cleaned_lines.is_empty() {
            if total_pages > 0 {
                lines.push("(no extractable text on page)".to_string());
            }
        } else {
            for line in cleaned_lines {
                lines.push(line);
                if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
                    break;
                }
            }
        }
        if lines.len() >= MAX_TOTAL_EXTRACTED_LINES {
            break;
        }
    }

    let avg_chars = meaningful_chars.checked_div(total_pages).unwrap_or(0);
    let needs_visual = total_pages == 0 || avg_chars < LOW_TEXT_PDF_CHARS_PER_PAGE;
    let label = if total_pages == 1 {
        "1 page".to_string()
    } else if total_pages > 1 {
        format!("{total_pages} pages")
    } else {
        "PDF".to_string()
    };

    Ok(ExtractedDocument {
        format: "PDF".to_string(),
        page_count: total_pages,
        sheet_count: 0,
        slide_count: 0,
        needs_visual_fallback: needs_visual,
        sheets: Vec::new(),
        lines: if meaningful_chars == 0 {
            Vec::new()
        } else {
            lines
        },
        summary_label: label,
        note: if needs_visual {
            "Low or empty PDF text layer; visual page rendering recommended.".to_string()
        } else {
            String::new()
        },
    })
}

pub fn extract_document_lines(path: &Path) -> Result<ExtractedDocument, String> {
    let meta = fs::metadata(path).map_err(|e| format!("Cannot stat {}: {e}", path.display()))?;
    if meta.len() > MAX_DOC_EXTRACT_BYTES {
        return Err(format!(
            "Document exceeds extraction limit ({} bytes > {} bytes)",
            meta.len(),
            MAX_DOC_EXTRACT_BYTES
        ));
    }
    let bytes = fs::read(path).map_err(|e| format!("Cannot read {}: {e}", path.display()))?;
    let ext = extension_lower(&path.to_string_lossy());
    match ext.as_str() {
        ".docx" => extract_docx(&bytes),
        ".xlsx" => extract_xlsx(&bytes),
        ".pptx" => extract_pptx(&bytes),
        ".odt" | ".ods" | ".odp" => extract_odf(&bytes, &ext),
        ".epub" => extract_epub(&bytes),
        ".pdf" => extract_pdf(&bytes),
        _ => {
            let text = decode_text_bytes(&bytes)
                .ok_or_else(|| format!("Binary file cannot be read as text: {}", path.display()))?;
            let lines = split_normalized_lines(&text);
            let line_count = lines.len();
            Ok(ExtractedDocument {
                format: format_label_for_ext(&ext),
                page_count: 0,
                sheet_count: 0,
                slide_count: 0,
                needs_visual_fallback: false,
                sheets: Vec::new(),
                lines,
                summary_label: format!("{line_count} lines"),
                note: String::new(),
            })
        }
    }
}

pub fn inspect_document(raw_path: Option<&str>) -> String {
    let path_str = raw_path.unwrap_or("").trim();
    if path_str.is_empty() {
        return json!({ "supported": false }).to_string();
    }
    let p = Path::new(path_str);
    if !p.is_file() || !is_supported_document_path(path_str) {
        return json!({ "supported": false }).to_string();
    }
    match extract_document_lines(p) {
        Ok(doc) => {
            let char_count: usize = doc.lines.iter().map(|l| l.len() + 1).sum();
            json!({
                "supported": true,
                "format": doc.format,
                "pageCount": doc.page_count,
                "sheetCount": doc.sheet_count,
                "slideCount": doc.slide_count,
                "lineCount": doc.lines.len(),
                "charCount": char_count,
                "needsVisualFallback": doc.needs_visual_fallback,
                "summaryLabel": doc.summary_label,
                "sheets": doc.sheets
            })
            .to_string()
        }
        Err(err) => json!({
            "supported": false,
            "error": err
        })
        .to_string(),
    }
}

fn xml_escape_attr(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('"', "&quot;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

fn truncate_at_line_boundary(lines: &[String], max_chars: usize) -> (String, usize) {
    let mut out = String::new();
    let mut included = 0usize;
    for line in lines {
        let add = if out.is_empty() {
            line.len()
        } else {
            1 + line.len()
        };
        if out.len() + add > max_chars {
            if out.is_empty() && !line.is_empty() {
                let mut cut = max_chars.min(line.len());
                while cut > 0 && !line.is_char_boundary(cut) {
                    cut -= 1;
                }
                out.push_str(&line[..cut]);
                included = 1;
            }
            break;
        }
        if !out.is_empty() {
            out.push('\n');
        }
        out.push_str(line);
        included += 1;
    }
    (out, included)
}

pub fn build_hybrid_document_context(
    attachments_json: Option<&str>,
    user_text: Option<&str>,
    max_total_chars: i32,
    max_per_file_chars: i32,
    vision_supported: bool,
) -> String {
    let raw_arr = attachments_json.unwrap_or("[]");
    let total_budget = if max_total_chars <= 0 {
        24_000usize
    } else {
        max_total_chars as usize
    };
    let per_file_cap = if max_per_file_chars <= 0 {
        16_000usize
    } else {
        max_per_file_chars as usize
    };

    let mut path_headers = Vec::new();
    let mut doc_blocks = Vec::new();
    let mut visual_pdf_requests = Vec::new();
    let mut remaining_budget = total_budget;
    let mut inline_doc_count = 0usize;

    if let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw_arr) {
        for item in items {
            let Some(path) = item.get("path").and_then(Value::as_str) else {
                continue;
            };
            let clean_path = path.trim();
            if clean_path.is_empty() {
                continue;
            }
            path_headers.push(format!("[attached file on device: {clean_path}]"));

            let is_image = item
                .get("isImage")
                .and_then(Value::as_bool)
                .unwrap_or_else(|| super::attachments::is_image_path(Some(clean_path)));
            if is_image {
                continue;
            }

            let display_name = item
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| clean_path.rsplit(['/', '\\']).next().unwrap_or(clean_path));

            let p = Path::new(clean_path);
            if !p.is_file() || !is_supported_document_path(clean_path) {
                continue;
            }

            let Ok(doc) = extract_document_lines(p) else {
                continue;
            };

            let ext = extension_lower(clean_path);
            if ext == ".pdf" && doc.needs_visual_fallback {
                let pages = doc.page_count.max(1);
                if vision_supported {
                    visual_pdf_requests.push(json!({
                        "path": clean_path,
                        "name": display_name,
                        "maxPages": pages.min(4)
                    }));
                    doc_blocks.push(format!(
                        "<attached_document path=\"{}\" name=\"{}\" format=\"PDF\" meta=\"{}\" mode=\"visual_pages\">\nScanned/visual PDF ({pages} page(s)); rendered page images are attached.\n</attached_document>",
                        xml_escape_attr(clean_path),
                        xml_escape_attr(display_name),
                        xml_escape_attr(&doc.summary_label),
                    ));
                } else {
                    doc_blocks.push(format!(
                        "<attached_document path=\"{}\" name=\"{}\" format=\"PDF\" meta=\"{}\" mode=\"visual_only\">\nScanned/visual PDF with little or no extractable text ({pages} page(s)). The current model does not have vision enabled to read scanned PDF pages.\n</attached_document>",
                        xml_escape_attr(clean_path),
                        xml_escape_attr(display_name),
                        xml_escape_attr(&doc.summary_label),
                    ));
                }
                inline_doc_count += 1;
                continue;
            }

            if doc.lines.is_empty() {
                doc_blocks.push(format!(
                    "<attached_document path=\"{}\" name=\"{}\" format=\"{}\" meta=\"{}\" mode=\"empty\">\n(file has no extractable text content)\n</attached_document>",
                    xml_escape_attr(clean_path),
                    xml_escape_attr(display_name),
                    xml_escape_attr(&doc.format),
                    xml_escape_attr(&doc.summary_label),
                ));
                inline_doc_count += 1;
                continue;
            }

            let full_text = doc.joined_text();
            let file_budget = remaining_budget.min(per_file_cap);
            if file_budget >= 200 && full_text.len() <= file_budget {
                remaining_budget = remaining_budget.saturating_sub(full_text.len());
                doc_blocks.push(format!(
                    "<attached_document path=\"{}\" name=\"{}\" format=\"{}\" meta=\"{}\" mode=\"full\">\n{}\n</attached_document>",
                    xml_escape_attr(clean_path),
                    xml_escape_attr(display_name),
                    xml_escape_attr(&doc.format),
                    xml_escape_attr(&doc.summary_label),
                    full_text,
                ));
            } else {
                let preview_cap = file_budget.clamp(600, 6_000);
                let (preview_txt, included_lines) =
                    truncate_at_line_boundary(&doc.lines, preview_cap);
                remaining_budget = remaining_budget.saturating_sub(preview_txt.len());
                let next_offset = included_lines + 1;
                let total_lines = doc.lines.len();
                let sheets_hint = if doc.sheets.is_empty() {
                    String::new()
                } else {
                    format!(" | Sheets: {}", doc.sheets.join(", "))
                };
                doc_blocks.push(format!(
                    "<attached_document path=\"{}\" name=\"{}\" format=\"{}\" meta=\"{}{}\" mode=\"preview\" lines=\"1-{}/{} \">\n{}\n[... truncated ({}/{} lines shown). Use read_file(path=\"{}\", offset={}, limit=200) or grep_files(pattern=\"...\", path=\"{}\") to inspect remaining sections.]\n</attached_document>",
                    xml_escape_attr(clean_path),
                    xml_escape_attr(display_name),
                    xml_escape_attr(&doc.format),
                    xml_escape_attr(&doc.summary_label),
                    xml_escape_attr(&sheets_hint),
                    included_lines,
                    total_lines,
                    preview_txt,
                    included_lines,
                    total_lines,
                    clean_path,
                    next_offset,
                    clean_path,
                ));
            }
            inline_doc_count += 1;
        }
    }

    let caption = user_text.unwrap_or("").trim();
    let mut sections = Vec::new();
    if !path_headers.is_empty() {
        sections.push(path_headers.join("\n"));
    }
    if !doc_blocks.is_empty() {
        sections.push(doc_blocks.join("\n\n"));
    }
    if !caption.is_empty() {
        sections.push(caption.to_string());
    }

    json!({
        "modelText": sections.join("\n\n"),
        "visualPdfRequests": visual_pdf_requests,
        "hasInlineDocuments": inline_doc_count > 0,
        "inlineDocCount": inline_doc_count,
        "visualPdfCount": visual_pdf_requests.len(),
    })
    .to_string()
}

pub fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "isSupportedDocumentPath" => {
            let path: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::Bool(is_supported_document_path(
                path.as_deref().unwrap_or(""),
            )))
        }
        "inspectDocument" => {
            let path: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(inspect_document(path.as_deref())))
        }
        "buildHybridDocumentContext" => {
            let att: Option<String> = super::codec::arg(args, 0)?;
            let txt: Option<String> = super::codec::arg(args, 1)?;
            let max_total: i32 = super::codec::arg(args, 2)?;
            let max_per_file: i32 = super::codec::arg(args, 3)?;
            let vision: bool = super::codec::arg(args, 4)?;
            Ok(Value::String(build_hybrid_document_context(
                att.as_deref(),
                txt.as_deref(),
                max_total,
                max_per_file,
                vision,
            )))
        }
        _ => Err(format!("unknown documents fn: {fn_name}")),
    }
}

/// Regex helper left available for future pattern checks without extra crate cost.
#[allow(dead_code)]
fn _page_marker_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^---\s+(Page|Sheet|Slide)\s+").expect("valid regex"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::File;
    use std::io::Write;
    use zip::write::SimpleFileOptions;

    fn temp_dir(label: &str) -> std::path::PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!(
            "aissistant_doc_test_{label}_{}_{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&p).unwrap();
        p
    }

    fn build_minimal_pdf(text: Option<&str>) -> Vec<u8> {
        use lopdf::{Dictionary, Object, Stream, dictionary};
        let mut doc = lopdf::Document::with_version("1.5");
        let pages_id = doc.new_object_id();
        let font_id = doc.add_object(dictionary! {
            "Type" => "Font",
            "Subtype" => "Type1",
            "BaseFont" => "Helvetica",
        });
        let resources_id = doc.add_object(dictionary! {
            "Font" => dictionary! { "F1" => font_id },
        });
        let content_bytes = match text {
            Some(t) => format!("BT /F1 12 Tf 72 720 Td ({t}) Tj ET").into_bytes(),
            None => Vec::new(),
        };
        let content_id = doc.add_object(Stream::new(Dictionary::new(), content_bytes));
        let page_id = doc.add_object(dictionary! {
            "Type" => "Page",
            "Parent" => pages_id,
            "MediaBox" => vec![0.into(), 0.into(), 612.into(), 792.into()],
            "Resources" => resources_id,
            "Contents" => content_id,
        });
        let pages = dictionary! {
            "Type" => "Pages",
            "Kids" => vec![page_id.into()],
            "Count" => 1,
        };
        doc.objects.insert(pages_id, Object::Dictionary(pages));
        let catalog_id = doc.add_object(dictionary! {
            "Type" => "Catalog",
            "Pages" => pages_id,
        });
        doc.trailer.set("Root", catalog_id);
        let mut out = Vec::new();
        doc.compress();
        doc.save_to(&mut out).unwrap();
        out
    }

    #[test]
    fn extracts_utf16le_txt_docx_xlsx_pptx_and_pdf() {
        let dir = temp_dir("formats");

        // 1. UTF-16LE BOM .txt
        let txt_path = dir.join("notes.txt");
        let mut utf16 = vec![0xFFu8, 0xFEu8];
        for unit in "Halo\nBaris dua dari UTF-16LE".encode_utf16() {
            utf16.extend_from_slice(&unit.to_le_bytes());
        }
        fs::write(&txt_path, &utf16).unwrap();
        let txt_doc = extract_document_lines(&txt_path).unwrap();
        assert_eq!(txt_doc.format, "TXT");
        assert!(txt_doc.joined_text().contains("Baris dua dari UTF-16LE"));

        // 2. DOCX
        let docx_path = dir.join("contract.docx");
        {
            let mut zw = ZipArchiveWriter::new(File::create(&docx_path).unwrap());
            zw.add(
                "word/document.xml",
                r#"<w:document><w:body><w:p><w:r><w:t>Pasal 1: Ketentuan Umum</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>Item</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Nilai</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>"#,
            );
        }
        let docx_doc = extract_document_lines(&docx_path).unwrap();
        assert_eq!(docx_doc.format, "DOCX");
        let docx_txt = docx_doc.joined_text();
        assert!(docx_txt.contains("Pasal 1: Ketentuan Umum"));
        assert!(docx_txt.contains("Item | Nilai"));

        // 3. XLSX
        let xlsx_path = dir.join("budget.xlsx");
        {
            let mut zw = ZipArchiveWriter::new(File::create(&xlsx_path).unwrap());
            zw.add(
                "xl/workbook.xml",
                r#"<workbook><sheets><sheet name="Rekap" r:id="rId1"/></sheets></workbook>"#,
            );
            zw.add(
                "xl/_rels/workbook.xml.rels",
                r#"<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"#,
            );
            zw.add(
                "xl/sharedStrings.xml",
                r#"<sst><si><t>Bulan</t></si><si><t>Januari</t></si></sst>"#,
            );
            zw.add(
                "xl/worksheets/sheet1.xml",
                r#"<worksheet><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>Total</v></c></row><row r="2"><c r="A2" t="s"><v>1</v></c><c r="B2"><v>500000</v></c></row></sheetData></worksheet>"#,
            );
        }
        let xlsx_doc = extract_document_lines(&xlsx_path).unwrap();
        assert_eq!(xlsx_doc.format, "XLSX");
        assert_eq!(xlsx_doc.sheets, vec!["Rekap".to_string()]);
        let xlsx_txt = xlsx_doc.joined_text();
        assert!(xlsx_txt.contains("--- Sheet: Rekap ---"));
        assert!(xlsx_txt.contains("Januari | 500000"));

        // 4. PPTX
        let pptx_path = dir.join("deck.pptx");
        {
            let mut zw = ZipArchiveWriter::new(File::create(&pptx_path).unwrap());
            zw.add(
                "ppt/slides/slide1.xml",
                r#"<p:sld><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>Judul Presentasi</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>"#,
            );
        }
        let pptx_doc = extract_document_lines(&pptx_path).unwrap();
        assert_eq!(pptx_doc.slide_count, 1);
        assert!(pptx_doc.joined_text().contains("Judul Presentasi"));

        // 5. Text PDF & scanned PDF
        let text_pdf = dir.join("report.pdf");
        fs::write(
            &text_pdf,
            build_minimal_pdf(Some(
                "Laporan Keuangan Triwulan Pertama Tahun 2026 sangat sehat dan bertumbuh.",
            )),
        )
        .unwrap();
        let pdf_doc = extract_document_lines(&text_pdf).unwrap();
        assert_eq!(pdf_doc.page_count, 1);
        assert!(!pdf_doc.needs_visual_fallback);
        assert!(pdf_doc.joined_text().contains("Laporan Keuangan Triwulan"));

        let scan_pdf = dir.join("scan.pdf");
        fs::write(&scan_pdf, build_minimal_pdf(None)).unwrap();
        let scan_doc = extract_document_lines(&scan_pdf).unwrap();
        assert_eq!(scan_doc.page_count, 1);
        assert!(scan_doc.needs_visual_fallback);

        // 6. Hybrid context: full text inline vs visual PDF request
        let atts = json!([
            { "path": txt_path.to_string_lossy(), "name": "notes.txt", "isImage": false },
            { "path": text_pdf.to_string_lossy(), "name": "report.pdf", "isImage": false },
            { "path": scan_pdf.to_string_lossy(), "name": "scan.pdf", "isImage": false }
        ]);
        let res: Value = serde_json::from_str(&build_hybrid_document_context(
            Some(&atts.to_string()),
            Some("tolong rangkum semua"),
            24_000,
            16_000,
            true,
        ))
        .unwrap();
        let mt = res["modelText"].as_str().unwrap();
        assert!(mt.contains("Baris dua dari UTF-16LE"));
        assert!(mt.contains("Laporan Keuangan Triwulan"));
        assert!(mt.contains("mode=\"visual_pages\""));
        assert!(mt.ends_with("tolong rangkum semua"));
        assert_eq!(res["visualPdfCount"], 1);
        assert_eq!(res["inlineDocCount"], 3);

        // Preview truncation when total budget is tight
        let preview_res: Value = serde_json::from_str(&build_hybrid_document_context(
            Some(&atts.to_string()),
            Some("ringkas"),
            100,
            50,
            false,
        ))
        .unwrap();
        let pmt = preview_res["modelText"].as_str().unwrap();
        assert!(pmt.contains("mode=\"preview\""));
        assert!(pmt.contains("read_file("));

        let _ = fs::remove_dir_all(&dir);
    }

    struct ZipArchiveWriter(Option<zip::ZipWriter<File>>);
    impl ZipArchiveWriter {
        fn new(file: File) -> Self {
            Self(Some(zip::ZipWriter::new(file)))
        }
        fn add(&mut self, name: &str, body: &str) {
            let zw = self.0.as_mut().unwrap();
            zw.start_file(name, SimpleFileOptions::default()).unwrap();
            zw.write_all(body.as_bytes()).unwrap();
        }
    }
    impl Drop for ZipArchiveWriter {
        fn drop(&mut self) {
            if let Some(zw) = self.0.take() {
                let _ = zw.finish();
            }
        }
    }
}

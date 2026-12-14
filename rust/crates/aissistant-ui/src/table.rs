//! Domain module `table`.

use serde_json::Value;

use regex::Regex;
use serde::Serialize;
use std::sync::OnceLock;

fn delimiter_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^\|[ \t]*:?[-]+:?[ \t]*(?:\|[ \t]*:?[-]+:?[ \t]*)*\|[ \t]*$")
            .expect("valid delimiter regex")
    })
}

fn split_row_cells(row_line: &str) -> Vec<String> {
    let mut inner = row_line;
    if let Some(rest) = inner.strip_prefix('|') {
        inner = rest;
    }
    if let Some(rest) = inner.strip_suffix('|') {
        inner = rest;
    }
    inner.split('|').map(|p| p.trim().to_string()).collect()
}

fn utf16_len(s: &str) -> usize {
    s.encode_utf16().count()
}

fn pad_right(s: &str, width: usize) -> String {
    let len = utf16_len(s);
    if len >= width {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len() + (width - len));
    out.push_str(s);
    for _ in len..width {
        out.push(' ');
    }
    out
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TableModelJson {
    headers: Vec<String>,
    rows: Vec<Vec<String>>,
    column_widths: Vec<usize>,
}

pub fn contains_table(text: Option<String>) -> Result<bool, String> {
    let Some(raw) = text else {
        return Ok(false);
    };
    if raw.is_empty() {
        return Ok(false);
    }
    let normalized = raw.replace("\r\n", "\n");
    let lines: Vec<&str> = normalized.split('\n').collect();
    if lines.len() < 2 {
        return Ok(false);
    }
    let delim = delimiter_regex();
    for i in 0..lines.len() - 1 {
        let l1 = lines[i].trim();
        let l2 = lines[i + 1].trim();
        if l1.starts_with('|') && l1.ends_with('|') && delim.is_match(l2) {
            return Ok(true);
        }
    }
    Ok(false)
}

pub fn parse_table(markdown: Option<String>) -> Result<String, String> {
    let empty = || {
        serde_json::to_string(&TableModelJson {
            headers: Vec::new(),
            rows: Vec::new(),
            column_widths: Vec::new(),
        })
        .map_err(|e| e.to_string())
    };
    let Some(raw) = markdown else {
        return empty();
    };
    if raw.is_empty() {
        return empty();
    }
    let normalized = raw.replace("\r\n", "\n");
    let lines: Vec<&str> = normalized.split('\n').collect();
    let delim = delimiter_regex();
    let mut headers: Vec<String> = Vec::new();
    let mut delimiter_line: Option<usize> = None;

    for i in 1..lines.len() {
        let line = lines[i].trim();
        if delim.is_match(line) && lines[i - 1].trim().starts_with('|') {
            delimiter_line = Some(i);
            headers = split_row_cells(lines[i - 1].trim());
            break;
        }
    }

    let Some(delim_idx) = delimiter_line else {
        return empty();
    };
    if headers.is_empty() {
        return empty();
    }

    let mut rows: Vec<Vec<String>> = Vec::new();
    for &raw_line in &lines[delim_idx + 1..] {
        let line = raw_line.trim();
        if !line.starts_with('|') || !line.ends_with('|') {
            break;
        }
        rows.push(split_row_cells(line));
    }

    let mut column_widths = Vec::with_capacity(headers.len());
    for (c, header) in headers.iter().enumerate() {
        let mut max_w = utf16_len(header);
        for r in &rows {
            if let Some(cell) = r.get(c) {
                max_w = max_w.max(utf16_len(cell));
            }
        }
        column_widths.push(max_w.max(3));
    }

    serde_json::to_string(&TableModelJson {
        headers,
        rows,
        column_widths,
    })
    .map_err(|e| e.to_string())
}

pub fn format_aligned(
    headers_json: String,
    rows_json: String,
    widths_json: String,
) -> Result<String, String> {
    let headers: Vec<String> =
        serde_json::from_str(&headers_json).map_err(|e| format!("headersJson: {e}"))?;
    if headers.is_empty() {
        return Ok(String::new());
    }
    let rows: Vec<Vec<String>> =
        serde_json::from_str(&rows_json).map_err(|e| format!("rowsJson: {e}"))?;
    let widths: Vec<usize> =
        serde_json::from_str(&widths_json).map_err(|e| format!("columnWidthsJson: {e}"))?;

    let mut sb = String::new();
    sb.push('|');
    for (i, h) in headers.iter().enumerate() {
        let width = widths.get(i).copied().unwrap_or_else(|| utf16_len(h));
        sb.push(' ');
        sb.push_str(&pad_right(h, width));
        sb.push_str(" |");
    }
    sb.push('\n');

    sb.push('|');
    for (i, h) in headers.iter().enumerate() {
        let width = widths.get(i).copied().unwrap_or_else(|| utf16_len(h));
        sb.push('-');
        for _ in 0..width {
            sb.push('-');
        }
        sb.push_str("-|");
    }
    sb.push('\n');

    for row in &rows {
        sb.push('|');
        for i in 0..headers.len() {
            let cell = row.get(i).map(String::as_str).unwrap_or("");
            let width = widths.get(i).copied().unwrap_or_else(|| utf16_len(cell));
            sb.push(' ');
            sb.push_str(&pad_right(cell, width));
            sb.push_str(" |");
        }
        sb.push('\n');
    }

    Ok(sb.trim().to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "containsTable" => crate::codec::to_json(contains_table(crate::codec::arg(args, 0)?)),
        "parseTable" => crate::codec::to_json(parse_table(crate::codec::arg(args, 0)?)),
        "formatAligned" => crate::codec::to_json(format_aligned(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_markdown_table() {
        let md = "| A | B |\n| --- | --- |\n| 1 | 2 |";
        assert!(contains_table(Some(md.to_string())).unwrap());
        let parsed: Value =
            serde_json::from_str(&parse_table(Some(md.to_string())).unwrap()).unwrap();
        assert_eq!(parsed["headers"].as_array().unwrap().len(), 2);
    }
}

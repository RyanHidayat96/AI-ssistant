//! Domain module `code_blocks`.

use serde_json::Value;

use regex::Regex;
use serde::Serialize;
use std::sync::OnceLock;

fn code_block_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)```([a-zA-Z0-9_-]*)\r?\n(.*?)(?:```|$)").expect("valid code block regex")
    })
}

fn line_split_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\r?\n").expect("valid line split regex"))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CodeBlockJson {
    language: String,
    code: String,
    line_count: usize,
}

pub fn contains_code_block(markdown: Option<String>) -> Result<bool, String> {
    let Some(raw) = markdown else {
        return Ok(false);
    };
    if raw.is_empty() {
        return Ok(false);
    }
    Ok(code_block_regex().is_match(&raw))
}

pub fn extract_code_blocks(markdown: Option<String>) -> Result<String, String> {
    let Some(raw) = markdown else {
        return Ok("[]".to_string());
    };
    if raw.is_empty() {
        return Ok("[]".to_string());
    }
    let split_re = line_split_regex();
    let mut out = Vec::new();
    for caps in code_block_regex().captures_iter(&raw) {
        let lang_raw = caps.get(1).map_or("", |m| m.as_str()).trim();
        let language = if lang_raw.is_empty() {
            "text".to_string()
        } else {
            lang_raw.to_ascii_lowercase()
        };
        let code = caps.get(2).map_or("", |m| m.as_str()).trim().to_string();
        let line_count = if code.is_empty() {
            0
        } else {
            split_re.split(&code).count()
        };
        out.push(CodeBlockJson {
            language,
            code,
            line_count,
        });
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "containsCodeBlock" => {
            crate::codec::to_json(contains_code_block(crate::codec::arg(args, 0)?))
        }
        "extractCodeBlocks" => {
            crate::codec::to_json(extract_code_blocks(crate::codec::arg(args, 0)?))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_fenced_code_blocks() {
        let code_md = "Text\n```sh\necho hi\n```";
        assert!(contains_code_block(Some(code_md.to_string())).unwrap());
        let blocks: Value =
            serde_json::from_str(&extract_code_blocks(Some(code_md.to_string())).unwrap()).unwrap();
        assert_eq!(blocks[0]["language"], "sh");
        assert_eq!(blocks[0]["lineCount"], 1);
    }
}

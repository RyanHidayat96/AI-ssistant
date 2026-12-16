//! Markdown block parser, syntax highlighter, and thinking duration formatter.

use serde_json::Value;

use serde::Serialize;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ListItem {
    pub depth: u8,
    pub marker: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub checked: Option<bool>,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Block {
    Prose {
        text: String,
    },
    Heading {
        level: u8,
        text: String,
    },
    Code {
        lang: String,
        code: String,
        lines: usize,
        shell: bool,
    },
    Table {
        headers: Vec<String>,
        #[serde(default)]
        alignments: Vec<String>,
        rows: Vec<Vec<String>>,
    },
    Quote {
        text: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        callout: Option<String>,
    },
    List {
        ordered: bool,
        items: Vec<ListItem>,
    },
    Math {
        tex: String,
    },
    Hr,
}

fn is_shell_lang(lang: &str) -> bool {
    matches!(
        lang.trim().to_ascii_lowercase().as_str(),
        "sh" | "bash" | "zsh" | "shell"
    )
}

fn is_hr_line(trimmed: &str) -> bool {
    if trimmed.len() < 3 {
        return false;
    }
    let ch = trimmed.chars().next().unwrap_or(' ');
    if !matches!(ch, '-' | '*' | '_') {
        return false;
    }
    let count = trimmed.chars().filter(|&c| c == ch).count();
    count >= 3 && trimmed.chars().all(|c| c == ch || c == ' ' || c == '\t')
}

fn parse_heading_line(trimmed_start: &str) -> Option<(u8, &str)> {
    let mut level: usize = 0;
    for b in trimmed_start.as_bytes() {
        if *b == b'#' {
            level += 1;
        } else {
            break;
        }
    }
    if level == 0 || level > 6 {
        return None;
    }
    let rest = &trimmed_start[level..];
    if rest.is_empty() || !rest.starts_with([' ', '\t']) {
        return None;
    }
    Some((level as u8, rest.trim()))
}

fn parse_fence_open(trimmed_start: &str) -> Option<(char, usize, String)> {
    let first = trimmed_start.chars().next()?;
    if first != '`' && first != '~' {
        return None;
    }
    let count = trimmed_start.chars().take_while(|&c| c == first).count();
    if count < 3 {
        return None;
    }
    let info = trimmed_start[count * first.len_utf8()..].trim();
    if first == '`' && info.contains('`') {
        return None;
    }
    let lang = info
        .split(|c: char| c.is_whitespace())
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    Some((first, count, lang))
}

fn is_fence_close(trimmed: &str, fence_char: char, min_len: usize) -> bool {
    let count = trimmed.chars().take_while(|&c| c == fence_char).count();
    count >= min_len && trimmed[count * fence_char.len_utf8()..].trim().is_empty()
}

fn split_table_cells(line: &str) -> Vec<String> {
    let mut s = line.trim();
    if s.starts_with('|') {
        s = &s[1..];
    }
    if s.ends_with('|') {
        let mut bs = 0usize;
        for b in s[..s.len() - 1].bytes().rev() {
            if b == b'\\' {
                bs += 1;
            } else {
                break;
            }
        }
        if bs.is_multiple_of(2) {
            s = &s[..s.len() - 1];
        }
    }
    let mut cells = Vec::new();
    let mut cur = String::new();
    let mut chars = s.chars().peekable();
    while let Some(c) = chars.next() {
        if c == '\\' && chars.peek() == Some(&'|') {
            chars.next();
            cur.push('|');
        } else if c == '|' {
            cells.push(cur.trim().to_string());
            cur.clear();
        } else {
            cur.push(c);
        }
    }
    cells.push(cur.trim().to_string());
    cells
}

fn is_table_separator_cell(cell: &str) -> bool {
    let t = cell.trim();
    if t.is_empty() {
        return false;
    }
    let t = t.strip_prefix(':').unwrap_or(t);
    let t = t.strip_suffix(':').unwrap_or(t);
    !t.is_empty() && t.chars().all(|c| c == '-')
}

fn is_table_separator_line(line: &str) -> bool {
    let t = line.trim();
    if !t.contains('|') {
        return false;
    }
    let cells = split_table_cells(t);
    !cells.is_empty() && cells.iter().all(|c| is_table_separator_cell(c))
}

fn parse_table_alignments(line: &str, col_count: usize) -> Vec<String> {
    let cells = split_table_cells(line.trim());
    let mut out: Vec<String> = cells
        .into_iter()
        .map(|c| {
            let t = c.trim();
            let left = t.starts_with(':');
            let right = t.ends_with(':');
            if left && right {
                "center".to_string()
            } else if right {
                "right".to_string()
            } else {
                "left".to_string()
            }
        })
        .collect();
    out.resize(col_count, "left".to_string());
    if out.len() > col_count {
        out.truncate(col_count);
    }
    out
}

#[derive(Debug, Clone)]
struct ParsedListLine {
    ordered: bool,
    depth: u8,
    marker: String,
    checked: Option<bool>,
    text: String,
}

fn parse_list_line(raw: &str) -> Option<ParsedListLine> {
    let indent_spaces: usize = raw
        .chars()
        .take_while(|&c| c == ' ' || c == '\t')
        .map(|c| if c == '\t' { 2 } else { 1 })
        .sum();
    let trimmed = raw.trim_start();
    let depth = (indent_spaces / 2).min(4) as u8;

    // Task checklist: - [ ] / - [x] / * [ ] / * [x]
    for prefix in ["- [ ] ", "* [ ] ", "+ [ ] "] {
        if let Some(rest) = trimmed.strip_prefix(prefix) {
            return Some(ParsedListLine {
                ordered: false,
                depth,
                marker: "\u{2610}".to_string(),
                checked: Some(false),
                text: rest.trim_end().to_string(),
            });
        }
    }
    for prefix in ["- [x] ", "- [X] ", "* [x] ", "* [X] ", "+ [x] ", "+ [X] "] {
        if let Some(rest) = trimmed.strip_prefix(prefix) {
            return Some(ParsedListLine {
                ordered: false,
                depth,
                marker: "\u{2713}".to_string(),
                checked: Some(true),
                text: rest.trim_end().to_string(),
            });
        }
    }

    // Unordered bullet: - / * / + (and avoid matching HR lines handled above)
    if (trimmed.starts_with("- ") || trimmed.starts_with("* ") || trimmed.starts_with("+ "))
        && !is_hr_line(trimmed.trim())
    {
        return Some(ParsedListLine {
            ordered: false,
            depth,
            marker: match depth {
                0 => "\u{2022}",
                1 => "\u{25E6}",
                _ => "\u{25AA}",
            }
            .to_string(),
            checked: None,
            text: trimmed[2..].trim_end().to_string(),
        });
    }

    // Ordered list: 1. item or 1) item
    let digits_len = trimmed.bytes().take_while(|b| b.is_ascii_digit()).count();
    if digits_len > 0 && digits_len <= 4 && trimmed.len() > digits_len + 1 {
        let sep = trimmed.as_bytes()[digits_len];
        let after = trimmed.as_bytes()[digits_len + 1];
        if (sep == b'.' || sep == b')') && (after == b' ' || after == b'\t') {
            return Some(ParsedListLine {
                ordered: true,
                depth,
                marker: trimmed[..=digits_len].to_string(),
                checked: None,
                text: trimmed[digits_len + 2..]
                    .trim_start()
                    .trim_end()
                    .to_string(),
            });
        }
    }

    None
}

fn parse_callout_prefix(first_line: &str) -> Option<&'static str> {
    let t = first_line.trim().to_ascii_uppercase();
    match t.as_str() {
        "[!NOTE]" => Some("note"),
        "[!TIP]" => Some("tip"),
        "[!IMPORTANT]" => Some("important"),
        "[!WARNING]" => Some("warning"),
        "[!CAUTION]" => Some("caution"),
        _ => None,
    }
}

fn looks_like_table_row(line: &str) -> bool {
    let t = line.trim();
    !t.is_empty() && t.contains('|')
}

fn flush_prose(blocks: &mut Vec<Block>, prose: &mut Vec<String>) {
    while prose.first().is_some_and(|s| s.trim().is_empty()) {
        prose.remove(0);
    }
    while prose.last().is_some_and(|s| s.trim().is_empty()) {
        prose.pop();
    }
    if !prose.is_empty() {
        blocks.push(Block::Prose {
            text: prose.join("\n"),
        });
        prose.clear();
    }
}

pub fn parse_blocks(markdown: Option<String>) -> Result<Vec<Block>, String> {
    let Some(raw) = markdown else {
        return Ok(Vec::new());
    };
    if raw.is_empty() {
        return Ok(Vec::new());
    }
    let normalized = raw.replace("\r\n", "\n").replace('\r', "\n");
    let lines: Vec<&str> = normalized.split('\n').collect();
    let mut blocks = Vec::new();
    let mut prose: Vec<String> = Vec::new();
    let mut i = 0usize;

    while i < lines.len() {
        let line = lines[i];
        let trimmed_start = line.trim_start();
        let trimmed = trimmed_start.trim_end();

        // 1. Fenced code block (closed or unclosed while streaming)
        if let Some((fchar, flen, lang)) = parse_fence_open(trimmed_start) {
            flush_prose(&mut blocks, &mut prose);
            let mut code_lines = Vec::new();
            i += 1;
            while i < lines.len() {
                let inner = lines[i];
                if is_fence_close(inner.trim(), fchar, flen) {
                    i += 1;
                    break;
                }
                code_lines.push(inner);
                i += 1;
            }
            let code = code_lines.join("\n");
            let count = if code.is_empty() { 0 } else { code_lines.len() };
            let clean_lang = if lang.is_empty() {
                "text".to_string()
            } else {
                lang
            };
            let shell = is_shell_lang(&clean_lang);
            blocks.push(Block::Code {
                lang: clean_lang,
                code,
                lines: count,
                shell,
            });
            continue;
        }

        // 2. Display Math block ($$...$$ or \[...\])
        if let Some(after) = trimmed.strip_prefix("$$") {
            flush_prose(&mut blocks, &mut prose);
            let inner_same_line = after.trim();
            if let Some(inline_expr) = inner_same_line.strip_suffix("$$")
                && !inline_expr.trim().is_empty()
                && inner_same_line.len() >= 2
            {
                blocks.push(Block::Math {
                    tex: inline_expr.trim().to_string(),
                });
                i += 1;
                continue;
            }
            let mut math_lines = Vec::new();
            if !inner_same_line.is_empty() {
                math_lines.push(inner_same_line.to_string());
            }
            i += 1;
            while i < lines.len() {
                let raw_inner = lines[i].trim();
                if let Some(before_close) = raw_inner.strip_suffix("$$") {
                    if !before_close.trim().is_empty() {
                        math_lines.push(before_close.trim().to_string());
                    }
                    i += 1;
                    break;
                }
                if !raw_inner.is_empty() {
                    math_lines.push(raw_inner.to_string());
                }
                i += 1;
            }
            let tex = math_lines.join(" ").trim().to_string();
            if !tex.is_empty() {
                blocks.push(Block::Math { tex });
            }
            continue;
        }
        if let Some(after) = trimmed.strip_prefix(r"\[") {
            flush_prose(&mut blocks, &mut prose);
            let inner_same_line = after.trim();
            if let Some(inline_expr) = inner_same_line.strip_suffix(r"\]")
                && !inline_expr.trim().is_empty()
            {
                blocks.push(Block::Math {
                    tex: inline_expr.trim().to_string(),
                });
                i += 1;
                continue;
            }
            let mut math_lines = Vec::new();
            if !inner_same_line.is_empty() {
                math_lines.push(inner_same_line.to_string());
            }
            i += 1;
            while i < lines.len() {
                let raw_inner = lines[i].trim();
                if let Some(before_close) = raw_inner.strip_suffix(r"\]") {
                    if !before_close.trim().is_empty() {
                        math_lines.push(before_close.trim().to_string());
                    }
                    i += 1;
                    break;
                }
                if !raw_inner.is_empty() {
                    math_lines.push(raw_inner.to_string());
                }
                i += 1;
            }
            let tex = math_lines.join(" ").trim().to_string();
            if !tex.is_empty() {
                blocks.push(Block::Math { tex });
            }
            continue;
        }

        // 3. GFM Table (header + separator + data rows)
        if i + 1 < lines.len()
            && looks_like_table_row(line)
            && is_table_separator_line(lines[i + 1])
        {
            flush_prose(&mut blocks, &mut prose);
            let headers = split_table_cells(line);
            let col_count = headers.len().max(1);
            let alignments = parse_table_alignments(lines[i + 1], col_count);
            let mut rows = Vec::new();
            i += 2;
            while i < lines.len() && looks_like_table_row(lines[i]) && !is_hr_line(lines[i].trim())
            {
                let mut row = split_table_cells(lines[i]);
                row.resize(col_count, String::new());
                if row.len() > col_count {
                    row.truncate(col_count);
                }
                rows.push(row);
                i += 1;
            }
            blocks.push(Block::Table {
                headers,
                alignments,
                rows,
            });
            continue;
        }

        // 4. Heading
        if let Some((level, text)) = parse_heading_line(trimmed_start) {
            flush_prose(&mut blocks, &mut prose);
            blocks.push(Block::Heading {
                level,
                text: text.to_string(),
            });
            i += 1;
            continue;
        }

        // 5. Horizontal rule
        if is_hr_line(trimmed) {
            flush_prose(&mut blocks, &mut prose);
            blocks.push(Block::Hr);
            i += 1;
            continue;
        }

        // 6. Blockquote / GitHub-style Callout (merge contiguous > lines)
        if let Some(after) = trimmed_start.strip_prefix('>') {
            flush_prose(&mut blocks, &mut prose);
            let mut q_lines = Vec::new();
            q_lines.push(after.strip_prefix(' ').unwrap_or(after).to_string());
            i += 1;
            while i < lines.len() {
                let next_trim = lines[i].trim_start();
                if let Some(next_after) = next_trim.strip_prefix('>') {
                    q_lines.push(
                        next_after
                            .strip_prefix(' ')
                            .unwrap_or(next_after)
                            .to_string(),
                    );
                    i += 1;
                } else {
                    break;
                }
            }
            let callout = q_lines
                .first()
                .and_then(|first| parse_callout_prefix(first))
                .map(|c| c.to_string());
            if callout.is_some() {
                q_lines.remove(0);
            }
            let text = q_lines.join("\n").trim().to_string();
            blocks.push(Block::Quote { text, callout });
            continue;
        }

        // 7. Structured List (unordered, ordered, nested, or task checklist)
        if let Some(first_item) = parse_list_line(line) {
            flush_prose(&mut blocks, &mut prose);
            let list_ordered = first_item.ordered;
            let mut items = vec![ListItem {
                depth: first_item.depth,
                marker: first_item.marker,
                checked: first_item.checked,
                text: first_item.text,
            }];
            i += 1;
            while i < lines.len() {
                let next = lines[i];
                let next_trim = next.trim();
                if next_trim.is_empty() {
                    // Allow loose blank line between items if next non-blank line continues same list
                    let mut look = i + 1;
                    while look < lines.len() && lines[look].trim().is_empty() {
                        look += 1;
                    }
                    if look < lines.len()
                        && let Some(peek_item) = parse_list_line(lines[look])
                        && peek_item.ordered == list_ordered
                    {
                        i = look;
                        continue;
                    }
                    break;
                }
                if parse_fence_open(next.trim_start()).is_some()
                    || parse_heading_line(next.trim_start()).is_some()
                    || is_hr_line(next_trim)
                    || next_trim.starts_with("$$")
                    || next_trim.starts_with(r"\[")
                    || next.trim_start().starts_with('>')
                {
                    break;
                }
                if let Some(next_item) = parse_list_line(next) {
                    if next_item.ordered == list_ordered || next_item.depth > 0 {
                        items.push(ListItem {
                            depth: next_item.depth,
                            marker: next_item.marker,
                            checked: next_item.checked,
                            text: next_item.text,
                        });
                        i += 1;
                        continue;
                    }
                    break;
                }
                // Indented wrapped continuation line for current item
                if (next.starts_with("  ") || next.starts_with('\t'))
                    && let Some(last) = items.last_mut()
                {
                    if !last.text.is_empty() {
                        last.text.push(' ');
                    }
                    last.text.push_str(next_trim);
                    i += 1;
                    continue;
                }
                break;
            }
            blocks.push(Block::List {
                ordered: list_ordered,
                items,
            });
            continue;
        }

        // 8. Blank line splits consecutive prose paragraphs for crisp vertical spacing
        if trimmed.is_empty() {
            flush_prose(&mut blocks, &mut prose);
            i += 1;
            continue;
        }

        // 9. Prose line
        prose.push(line.to_string());
        i += 1;
    }

    flush_prose(&mut blocks, &mut prose);
    Ok(blocks)
}

pub fn parse_blocks_json(markdown: Option<String>) -> Result<String, String> {
    let blocks = parse_blocks(markdown)?;
    serde_json::to_string(&blocks).map_err(|e| e.to_string())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum LangKind {
    Shell,
    JavaKt,
    Rust,
    Python,
    JsTs,
    Json,
    XmlSmali,
    CCpp,
    Diff,
    Log,
    Asm,
    Yaml,
    Sql,
    Go,
    Plain,
}

fn classify_lang(lang: Option<&str>) -> LangKind {
    match lang.unwrap_or("").trim().to_ascii_lowercase().as_str() {
        "sh" | "bash" | "zsh" | "shell" => LangKind::Shell,
        "java" | "kotlin" | "kt" | "kts" => LangKind::JavaKt,
        "rust" | "rs" => LangKind::Rust,
        "python" | "py" => LangKind::Python,
        "js" | "jsx" | "ts" | "tsx" | "javascript" | "typescript" => LangKind::JsTs,
        "json" | "jsonc" => LangKind::Json,
        "xml" | "html" | "smali" => LangKind::XmlSmali,
        "c" | "h" | "cpp" | "cc" | "cxx" | "hpp" => LangKind::CCpp,
        "diff" | "patch" => LangKind::Diff,
        "log" | "logcat" | "stacktrace" => LangKind::Log,
        "asm" | "arm64" | "aarch64" | "s" | "hex" => LangKind::Asm,
        "yaml" | "yml" => LangKind::Yaml,
        "sql" => LangKind::Sql,
        "go" | "golang" => LangKind::Go,
        _ => LangKind::Plain,
    }
}

fn is_keyword(lang: LangKind, word: &str) -> bool {
    match lang {
        LangKind::Shell => matches!(
            word,
            "if" | "then"
                | "else"
                | "elif"
                | "fi"
                | "for"
                | "while"
                | "do"
                | "done"
                | "case"
                | "esac"
                | "in"
                | "function"
                | "export"
                | "local"
                | "return"
                | "exit"
                | "sudo"
                | "su"
                | "echo"
                | "adb"
                | "am"
                | "pm"
                | "grep"
                | "sed"
                | "awk"
                | "find"
                | "chmod"
                | "chown"
                | "cat"
                | "ls"
                | "rm"
                | "cp"
                | "mv"
                | "mkdir"
                | "curl"
                | "true"
                | "false"
        ),
        LangKind::JavaKt => matches!(
            word,
            "package"
                | "import"
                | "public"
                | "private"
                | "protected"
                | "class"
                | "interface"
                | "enum"
                | "extends"
                | "implements"
                | "static"
                | "final"
                | "void"
                | "return"
                | "if"
                | "else"
                | "for"
                | "while"
                | "switch"
                | "case"
                | "default"
                | "break"
                | "continue"
                | "try"
                | "catch"
                | "finally"
                | "throw"
                | "throws"
                | "new"
                | "this"
                | "super"
                | "null"
                | "true"
                | "false"
                | "fun"
                | "val"
                | "var"
                | "object"
                | "when"
                | "suspend"
                | "override"
                | "boolean"
                | "int"
                | "long"
                | "double"
                | "float"
        ),
        LangKind::Rust => matches!(
            word,
            "fn" | "let"
                | "mut"
                | "pub"
                | "use"
                | "mod"
                | "crate"
                | "struct"
                | "enum"
                | "impl"
                | "trait"
                | "for"
                | "while"
                | "loop"
                | "if"
                | "else"
                | "match"
                | "return"
                | "break"
                | "continue"
                | "where"
                | "async"
                | "await"
                | "unsafe"
                | "const"
                | "static"
                | "type"
                | "self"
                | "Self"
                | "true"
                | "false"
                | "as"
                | "in"
                | "ref"
                | "move"
        ),
        LangKind::Python => matches!(
            word,
            "def"
                | "class"
                | "import"
                | "from"
                | "as"
                | "if"
                | "elif"
                | "else"
                | "for"
                | "while"
                | "in"
                | "return"
                | "yield"
                | "try"
                | "except"
                | "finally"
                | "raise"
                | "with"
                | "pass"
                | "break"
                | "continue"
                | "lambda"
                | "async"
                | "await"
                | "and"
                | "or"
                | "not"
                | "is"
                | "None"
                | "True"
                | "False"
        ),
        LangKind::JsTs => matches!(
            word,
            "const"
                | "let"
                | "var"
                | "function"
                | "return"
                | "if"
                | "else"
                | "for"
                | "while"
                | "switch"
                | "case"
                | "break"
                | "continue"
                | "try"
                | "catch"
                | "finally"
                | "throw"
                | "new"
                | "class"
                | "extends"
                | "import"
                | "export"
                | "from"
                | "default"
                | "async"
                | "await"
                | "type"
                | "interface"
                | "null"
                | "undefined"
                | "true"
                | "false"
                | "this"
                | "typeof"
        ),
        LangKind::Json => matches!(word, "true" | "false" | "null"),
        LangKind::XmlSmali => matches!(
            word,
            "method"
                | "end"
                | "class"
                | "super"
                | "field"
                | "locals"
                | "registers"
                | "return"
                | "invoke"
                | "const"
                | "if"
                | "goto"
                | "public"
                | "private"
                | "static"
                | "final"
                | "void"
        ),
        LangKind::CCpp => matches!(
            word,
            "if" | "else"
                | "for"
                | "while"
                | "do"
                | "switch"
                | "case"
                | "break"
                | "continue"
                | "return"
                | "struct"
                | "class"
                | "enum"
                | "typedef"
                | "const"
                | "static"
                | "void"
                | "int"
                | "long"
                | "char"
                | "float"
                | "double"
                | "bool"
                | "auto"
                | "nullptr"
                | "NULL"
                | "true"
                | "false"
                | "include"
                | "define"
                | "namespace"
                | "using"
        ),
        LangKind::Diff | LangKind::Log => false,
        LangKind::Asm | LangKind::Yaml => matches!(
            word,
            "if" | "else"
                | "for"
                | "while"
                | "return"
                | "fn"
                | "let"
                | "const"
                | "def"
                | "class"
                | "public"
                | "private"
                | "true"
                | "false"
                | "null"
                | "echo"
                | "adb"
                | "pm"
                | "am"
                | "su"
        ),
        LangKind::Sql => matches!(
            word.to_ascii_uppercase().as_str(),
            "SELECT"
                | "FROM"
                | "WHERE"
                | "INSERT"
                | "INTO"
                | "UPDATE"
                | "SET"
                | "DELETE"
                | "CREATE"
                | "TABLE"
                | "JOIN"
                | "ON"
                | "GROUP"
                | "ORDER"
                | "BY"
                | "LIMIT"
                | "AND"
                | "OR"
                | "NOT"
                | "NULL"
                | "TRUE"
                | "FALSE"
        ),
        LangKind::Go => matches!(
            word,
            "func"
                | "package"
                | "import"
                | "var"
                | "type"
                | "struct"
                | "interface"
                | "defer"
                | "go"
                | "chan"
                | "range"
                | "err"
                | "nil"
                | "if"
                | "else"
                | "for"
                | "return"
                | "const"
                | "true"
                | "false"
                | "switch"
                | "case"
                | "default"
                | "break"
                | "continue"
                | "select"
                | "map"
                | "make"
        ),
        LangKind::Plain => false,
    }
}

fn is_type_name(lang: LangKind, word: &str) -> bool {
    if matches!(
        lang,
        LangKind::Shell
            | LangKind::Json
            | LangKind::Plain
            | LangKind::Diff
            | LangKind::Log
            | LangKind::Yaml
            | LangKind::Asm
            | LangKind::Sql
    ) {
        return false;
    }
    let first = word.chars().next().unwrap_or('a');
    if first.is_ascii_uppercase() && word.chars().any(|c| c.is_ascii_lowercase()) {
        return true;
    }
    matches!(
        word,
        "u8" | "u16"
            | "u32"
            | "u64"
            | "usize"
            | "i8"
            | "i16"
            | "i32"
            | "i64"
            | "isize"
            | "f32"
            | "f64"
            | "str"
            | "size_t"
            | "uint32_t"
            | "int32_t"
            | "uint64_t"
            | "int64_t"
    )
}

pub fn highlight_code_spans(
    lang: Option<String>,
    code: Option<String>,
) -> Result<Vec<(usize, usize, &'static str)>, String> {
    let Some(text) = code else {
        return Ok(Vec::new());
    };
    if text.is_empty() {
        return Ok(Vec::new());
    }
    let lk = classify_lang(lang.as_deref());
    if lk == LangKind::Plain {
        return Ok(Vec::new());
    }

    let bytes = text.as_bytes();
    let len = bytes.len();

    // Precompute byte_idx -> utf16_offset only at char boundaries so every span fits Android Spannable.
    let mut utf16_map = vec![0usize; len + 1];
    let mut u16_pos = 0usize;
    for (bidx, ch) in text.char_indices() {
        utf16_map[bidx] = u16_pos;
        u16_pos += ch.len_utf16();
    }
    utf16_map[len] = u16_pos;

    if lk == LangKind::Diff {
        return Ok(highlight_diff(&text, &utf16_map));
    }
    if lk == LangKind::Log {
        return Ok(highlight_log(&text, &utf16_map));
    }

    let mut spans: Vec<(usize, usize, &'static str)> = Vec::new();
    let mut i = 0usize;
    let hash_comments = matches!(
        lk,
        LangKind::Shell | LangKind::Python | LangKind::XmlSmali | LangKind::Yaml | LangKind::Asm
    );
    let slash_comments = matches!(
        lk,
        LangKind::JavaKt
            | LangKind::Rust
            | LangKind::JsTs
            | LangKind::CCpp
            | LangKind::Go
            | LangKind::Json
    );

    while i < len {
        let b = bytes[i];

        // 1. Line comments (#, ;, --, or //)
        if (hash_comments && b == b'#')
            || (lk == LangKind::Asm && b == b';')
            || (lk == LangKind::Sql && b == b'-' && i + 1 < len && bytes[i + 1] == b'-')
            || (slash_comments && b == b'/' && i + 1 < len && bytes[i + 1] == b'/')
        {
            let start = i;
            while i < len && bytes[i] != b'\n' {
                i += 1;
            }
            spans.push((utf16_map[start], utf16_map[i], "cmt"));
            continue;
        }

        // 2. Block comments (/* ... */ or <!-- ... -->)
        if (slash_comments || lk == LangKind::Sql)
            && b == b'/'
            && i + 1 < len
            && bytes[i + 1] == b'*'
        {
            let start = i;
            i += 2;
            while i + 1 < len && !(bytes[i] == b'*' && bytes[i + 1] == b'/') {
                i += 1;
            }
            i = if i + 1 < len { i + 2 } else { len };
            spans.push((utf16_map[start], utf16_map[i], "cmt"));
            continue;
        }
        if lk == LangKind::XmlSmali && text[i..].starts_with("<!--") {
            let start = i;
            i += 4;
            if let Some(rel) = text[i..].find("-->") {
                i += rel + 3;
            } else {
                i = len;
            }
            spans.push((utf16_map[start], utf16_map[i], "cmt"));
            continue;
        }

        // 2b. YAML mapping key at line start
        if lk == LangKind::Yaml && (i == 0 || bytes[i - 1] == b'\n') {
            let mut k = i;
            while k < len && (bytes[k] == b' ' || bytes[k] == b'-') {
                k += 1;
            }
            let key_start = k;
            while k < len && bytes[k] != b':' && bytes[k] != b'\n' && bytes[k] != b'#' {
                k += 1;
            }
            if k > key_start && k < len && bytes[k] == b':' {
                spans.push((utf16_map[key_start], utf16_map[k], "kw"));
                i = k + 1;
                continue;
            }
        }

        // 3. Strings ("..." / '...')
        if b == b'"' || (b == b'\'' && lk != LangKind::Rust) {
            let quote = b;
            let start = i;
            i += 1;
            while i < len {
                if bytes[i] == b'\\' && i + 1 < len {
                    i += 2;
                    continue;
                }
                if bytes[i] == quote {
                    i += 1;
                    break;
                }
                if bytes[i] == b'\n' {
                    break;
                }
                i += 1;
            }
            spans.push((utf16_map[start], utf16_map[i], "str"));
            continue;
        }

        // 4. Shell / Asm variables ($VAR, ${VAR})
        if matches!(lk, LangKind::Shell | LangKind::Asm) && b == b'$' && i + 1 < len {
            let next = bytes[i + 1];
            if next == b'{' || next.is_ascii_alphanumeric() || next == b'_' {
                let start = i;
                i += 1;
                if bytes[i] == b'{' {
                    i += 1;
                    while i < len && bytes[i] != b'}' && bytes[i] != b'\n' {
                        i += 1;
                    }
                    if i < len && bytes[i] == b'}' {
                        i += 1;
                    }
                } else {
                    while i < len && (bytes[i].is_ascii_alphanumeric() || bytes[i] == b'_') {
                        i += 1;
                    }
                }
                spans.push((utf16_map[start], utf16_map[i], "var"));
                continue;
            }
        }

        // 5. Numbers (hex 0x... or decimal)
        let prev_ident = i > 0 && (bytes[i - 1].is_ascii_alphanumeric() || bytes[i - 1] == b'_');
        if !prev_ident && b.is_ascii_digit() {
            let start = i;
            if b == b'0' && i + 1 < len && (bytes[i + 1] == b'x' || bytes[i + 1] == b'X') {
                i += 2;
                while i < len && (bytes[i].is_ascii_hexdigit() || bytes[i] == b'_') {
                    i += 1;
                }
            } else {
                while i < len
                    && (bytes[i].is_ascii_digit()
                        || bytes[i] == b'_'
                        || (bytes[i] == b'.' && i + 1 < len && bytes[i + 1].is_ascii_digit()))
                {
                    i += 1;
                }
            }
            spans.push((utf16_map[start], utf16_map[i], "num"));
            continue;
        }

        // 6. Identifiers -> keywords, types, or function calls (`ident(`)
        if b.is_ascii_alphabetic() || b == b'_' {
            let start = i;
            i += 1;
            while i < len && (bytes[i].is_ascii_alphanumeric() || bytes[i] == b'_') {
                i += 1;
            }
            let word = &text[start..i];
            if is_keyword(lk, word) {
                spans.push((utf16_map[start], utf16_map[i], "kw"));
            } else if is_type_name(lk, word) {
                spans.push((utf16_map[start], utf16_map[i], "typ"));
            } else if i < len && bytes[i] == b'(' {
                spans.push((utf16_map[start], utf16_map[i], "fn"));
            }
            continue;
        }

        // Advance cleanly to next UTF-8 char boundary
        let ch_len = text[i..].chars().next().map_or(1, char::len_utf8);
        i += ch_len;
    }

    Ok(spans)
}

fn highlight_diff(code: &str, utf16_map: &[usize]) -> Vec<(usize, usize, &'static str)> {
    let mut spans = Vec::new();
    let bytes = code.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    while i < len {
        let line_start = i;
        while i < len && bytes[i] != b'\n' {
            i += 1;
        }
        let line_end = i;
        if line_end > line_start {
            let line = &code[line_start..line_end];
            if line.starts_with("@@") || line.starts_with("diff ") || line.starts_with("index ") {
                spans.push((utf16_map[line_start], utf16_map[line_end], "hunk"));
            } else if line.starts_with("+++") || line.starts_with("---") {
                spans.push((utf16_map[line_start], utf16_map[line_end], "cmt"));
            } else if line.starts_with('+') {
                spans.push((utf16_map[line_start], utf16_map[line_end], "add"));
            } else if line.starts_with('-') {
                spans.push((utf16_map[line_start], utf16_map[line_end], "del"));
            }
        }
        i = line_end + 1;
    }
    spans
}

fn highlight_log(code: &str, utf16_map: &[usize]) -> Vec<(usize, usize, &'static str)> {
    let mut spans = Vec::new();
    let bytes = code.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    while i < len {
        let line_start = i;
        while i < len && bytes[i] != b'\n' {
            i += 1;
        }
        let line_end = i;
        if line_end > line_start {
            let low = code[line_start..line_end].to_ascii_lowercase();
            if low.contains("fatal")
                || low.contains("exception")
                || low.contains("error")
                || low.contains("caused by:")
                || low.contains("failed")
                || low.starts_with("e ")
            {
                spans.push((utf16_map[line_start], utf16_map[line_end], "del"));
            } else if low.contains("warn") || low.starts_with("w ") {
                spans.push((utf16_map[line_start], utf16_map[line_end], "num"));
            } else if low.contains("pass") || low.contains("ok ") {
                spans.push((utf16_map[line_start], utf16_map[line_end], "add"));
            }
        }
        i = line_end + 1;
    }
    spans
}

pub fn highlight_code_json(lang: Option<String>, code: Option<String>) -> Result<String, String> {
    let spans = highlight_code_spans(lang, code)?;
    serde_json::to_string(&spans).map_err(|e| e.to_string())
}

pub fn format_thinking_duration(duration_ms: i64, active: bool) -> Result<String, String> {
    let ms = duration_ms.max(0);
    if active {
        if ms < 1_000 {
            return Ok("Thinking".to_string());
        }
        let secs = ms / 1_000;
        if secs < 60 {
            return Ok(format!("Thinking \u{00B7} {secs}s"));
        }
        let mins = secs / 60;
        let rem = secs % 60;
        return Ok(format!("Thinking \u{00B7} {mins}m {rem}s"));
    }
    if ms == 0 {
        return Ok("Thought".to_string());
    }
    if ms < 1_500 {
        return Ok("Thought for a second".to_string());
    }
    let secs = (ms + 500) / 1_000;
    if secs < 60 {
        return Ok(format!("Thought for {secs}s"));
    }
    let mins = secs / 60;
    let rem = secs % 60;
    Ok(format!("Thought for {mins}m {rem}s"))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "formatThinkingDuration" => {
            let out =
                format_thinking_duration(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
        }
        "parseMathAst" => {
            let tex: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(crate::math::parse_math_ast_json(tex)?))
        }
        "formatInlineMath" => {
            let tex: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(crate::math::format_inline_math(tex)?))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_interleaved_blocks_in_order() {
        let md = "# Title\n\nIntro paragraph.\n\n```sh\necho hi\n```\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\n> quoted line\n\n---\n\nOutro.";
        let blocks = parse_blocks(Some(md.to_string())).unwrap();
        assert_eq!(blocks.len(), 7);
        assert!(matches!(&blocks[0], Block::Heading { level: 1, text } if text == "Title"));
        assert!(matches!(&blocks[1], Block::Prose { text } if text == "Intro paragraph."));
        assert!(
            matches!(&blocks[2], Block::Code { lang, shell: true, lines: 1, .. } if lang == "sh")
        );
        assert!(
            matches!(&blocks[3], Block::Table { headers, rows, .. } if headers.len() == 2 && rows.len() == 1)
        );
        assert!(
            matches!(&blocks[4], Block::Quote { text, callout: None } if text == "quoted line")
        );
        assert!(matches!(&blocks[5], Block::Hr));
        assert!(matches!(&blocks[6], Block::Prose { text } if text == "Outro."));
    }

    #[test]
    fn parses_unclosed_streaming_fence() {
        let md = "Working:\n```rust\nfn main() {}";
        let blocks = parse_blocks(Some(md.to_string())).unwrap();
        assert_eq!(blocks.len(), 2);
        assert!(
            matches!(&blocks[1], Block::Code { lang, code, shell: false, .. } if lang == "rust" && code == "fn main() {}")
        );
    }

    #[test]
    fn highlights_with_utf16_offsets_around_emoji() {
        // '😀' is 4 UTF-8 bytes and 2 UTF-16 code units.
        let code = "// 😀\nfn demo() { let x = 42; }";
        let spans = highlight_code_spans(Some("rust".to_string()), Some(code.to_string())).unwrap();
        let utf16_len: usize = code.encode_utf16().count();
        assert!(!spans.is_empty());
        for (start, end, kind) in &spans {
            assert!(
                start < end && *end <= utf16_len,
                "invalid span {start}..{end} {kind}"
            );
        }
        // Comment "// 😀" spans 0..5 in UTF-16 ("// " = 3, "😀" = 2)
        assert_eq!(spans[0], (0, 5, "cmt"));
        assert!(spans.iter().any(|&(_, _, k)| k == "kw"));
        assert!(spans.iter().any(|&(_, _, k)| k == "fn"));
        assert!(spans.iter().any(|&(_, _, k)| k == "num"));
    }

    #[test]
    fn formats_thinking_durations() {
        assert_eq!(format_thinking_duration(400, true).unwrap(), "Thinking");
        assert_eq!(
            format_thinking_duration(5_200, true).unwrap(),
            "Thinking \u{00B7} 5s"
        );
        assert_eq!(format_thinking_duration(0, false).unwrap(), "Thought");
        assert_eq!(
            format_thinking_duration(900, false).unwrap(),
            "Thought for a second"
        );
        assert_eq!(
            format_thinking_duration(12_000, false).unwrap(),
            "Thought for 12s"
        );
        assert_eq!(
            format_thinking_duration(75_000, false).unwrap(),
            "Thought for 1m 15s"
        );
    }

    #[test]
    fn highlights_extended_languages() {
        let diff_spans = highlight_code_spans(
            Some("diff".to_string()),
            Some("--- a/f\n+++ b/f\n@@ -1 +1 @@\n-old\n+new".to_string()),
        )
        .unwrap();
        assert!(diff_spans.iter().any(|&(_, _, k)| k == "cmt"));
        assert!(diff_spans.iter().any(|&(_, _, k)| k == "hunk"));
        assert!(diff_spans.iter().any(|&(_, _, k)| k == "del"));
        assert!(diff_spans.iter().any(|&(_, _, k)| k == "add"));

        let log_spans = highlight_code_spans(
            Some("logcat".to_string()),
            Some("E crash exception\nW warn\nPASS ok ".to_string()),
        )
        .unwrap();
        assert!(log_spans.iter().any(|&(_, _, k)| k == "del"));
        assert!(log_spans.iter().any(|&(_, _, k)| k == "num"));
        assert!(log_spans.iter().any(|&(_, _, k)| k == "add"));

        let sql_spans = highlight_code_spans(
            Some("sql".to_string()),
            Some("-- q\nSELECT id FROM users WHERE id = 1".to_string()),
        )
        .unwrap();
        assert!(sql_spans.iter().any(|&(_, _, k)| k == "cmt"));
        assert!(sql_spans.iter().any(|&(_, _, k)| k == "kw"));
        assert!(sql_spans.iter().any(|&(_, _, k)| k == "num"));

        let go_spans = highlight_code_spans(
            Some("go".to_string()),
            Some("func main() { var err error = nil }".to_string()),
        )
        .unwrap();
        assert!(go_spans.iter().any(|&(_, _, k)| k == "kw"));
        assert!(go_spans.iter().any(|&(_, _, k)| k == "fn"));

        let yaml_spans = highlight_code_spans(
            Some("yaml".to_string()),
            Some("# cfg\nname: \"app\"".to_string()),
        )
        .unwrap();
        assert!(yaml_spans.iter().any(|&(_, _, k)| k == "cmt"));
        assert!(yaml_spans.iter().any(|&(_, _, k)| k == "kw"));
        assert!(yaml_spans.iter().any(|&(_, _, k)| k == "str"));

        let asm_spans = highlight_code_spans(
            Some("arm64".to_string()),
            Some("; reg\nmov x0, 0x1".to_string()),
        )
        .unwrap();
        assert!(asm_spans.iter().any(|&(_, _, k)| k == "cmt"));
        assert!(asm_spans.iter().any(|&(_, _, k)| k == "num"));
    }

    #[test]
    fn parses_lists_display_math_callouts_alignments_and_paragraphs() {
        let md = "First para.\n\nSecond para.\n\n1. One\n2. Two\n  - Sub\n- [x] Checked\n\n$$F = G \\frac{m_1 m_2}{r^2}$$\n\n> [!TIP]\n> Useful insight\n\n| Name | Align |\n| :---: | ---: |\n| A | 10 |";
        let blocks = parse_blocks(Some(md.to_string())).unwrap();
        assert_eq!(blocks.len(), 7, "blocks: {blocks:?}");
        assert!(matches!(&blocks[0], Block::Prose { text } if text == "First para."));
        assert!(matches!(&blocks[1], Block::Prose { text } if text == "Second para."));
        assert!(
            matches!(&blocks[2], Block::List { ordered: true, items } if items.len() == 3 && items[2].depth == 1)
        );
        assert!(
            matches!(&blocks[3], Block::List { ordered: false, items } if items[0].checked == Some(true))
        );
        assert!(matches!(&blocks[4], Block::Math { tex } if tex == r"F = G \frac{m_1 m_2}{r^2}"));
        assert!(
            matches!(&blocks[5], Block::Quote { text, callout: Some(kind) } if kind == "tip" && text == "Useful insight")
        );
        assert!(
            matches!(&blocks[6], Block::Table { alignments, .. } if alignments == &vec!["center".to_string(), "right".to_string()])
        );
    }
}

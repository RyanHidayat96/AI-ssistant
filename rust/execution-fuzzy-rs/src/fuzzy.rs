//! Exact Rust port of `FuzzyEditReplacer.java`.

use serde::Serialize;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplaceResult {
    pub ok: bool,
    pub strategy: String,
    pub updated_content: Option<String>,
    pub diff_preview: String,
    pub match_line: i32,
    pub error: String,
}

impl ReplaceResult {
    fn success(
        strategy: &str,
        updated_content: String,
        diff_preview: String,
        match_line: i32,
    ) -> Self {
        Self {
            ok: true,
            strategy: strategy.to_string(),
            updated_content: Some(updated_content),
            diff_preview,
            match_line,
            error: String::new(),
        }
    }

    fn failure(error: &str) -> Self {
        Self {
            ok: false,
            strategy: String::new(),
            updated_content: None,
            diff_preview: String::new(),
            match_line: -1,
            error: error.to_string(),
        }
    }
}

fn normalize_newlines(s: &str) -> String {
    s.replace("\r\n", "\n").replace('\r', "\n")
}

fn to_crlf(s: &str) -> String {
    s.replace('\n', "\r\n")
}

fn split_lines(s: &str) -> Vec<&str> {
    s.split('\n').collect()
}

fn count_line_number(content: &str, byte_idx: usize) -> i32 {
    content[..byte_idx.min(content.len())]
        .bytes()
        .filter(|&b| b == b'\n')
        .count() as i32
        + 1
}

fn common_indent(lines: &[&str]) -> String {
    let mut min_indent = usize::MAX;
    let mut sample = String::new();
    for &line in lines {
        if line.trim().is_empty() {
            continue;
        }
        let mut idx = 0usize;
        for (bidx, ch) in line.char_indices() {
            if ch == ' ' || ch == '\t' {
                idx = bidx + 1;
            } else {
                break;
            }
        }
        if idx < min_indent {
            min_indent = idx;
            sample = line[..idx].to_string();
        }
    }
    if min_indent == usize::MAX {
        String::new()
    } else {
        sample
    }
}

fn strip_indent<'a>(lines: &[&'a str], indent: &str) -> Vec<&'a str> {
    lines
        .iter()
        .map(|&line| {
            if !indent.is_empty() && line.starts_with(indent) {
                &line[indent.len()..]
            } else {
                line
            }
        })
        .collect()
}

fn apply_indent(lines: &[&str], indent: &str) -> Vec<String> {
    if indent.is_empty() {
        return lines.iter().map(|s| (*s).to_string()).collect();
    }
    lines
        .iter()
        .map(|&line| {
            if line.trim().is_empty() {
                String::new()
            } else {
                format!("{indent}{line}")
            }
        })
        .collect()
}

fn splice_lines(
    content_lines: &[&str],
    start_idx: usize,
    replace_count: usize,
    new_lines: &[String],
) -> String {
    let mut out = String::new();
    let mut line_count = 0usize;
    for &line in &content_lines[..start_idx] {
        if line_count > 0 {
            out.push('\n');
        }
        line_count += 1;
        out.push_str(line);
    }
    for line in new_lines {
        if line_count > 0 {
            out.push('\n');
        }
        line_count += 1;
        out.push_str(line);
    }
    for &line in &content_lines[start_idx + replace_count..] {
        if line_count > 0 {
            out.push('\n');
        }
        line_count += 1;
        out.push_str(line);
    }
    out
}

fn levenshtein(s: &str, t: &str) -> usize {
    let sc: Vec<char> = s.chars().take(160).collect();
    let tc: Vec<char> = t.chars().take(160).collect();
    let n = sc.len();
    let m = tc.len();
    let mut prev: Vec<usize> = (0..=m).collect();
    let mut curr = vec![0usize; m + 1];
    for i in 1..=n {
        curr[0] = i;
        for j in 1..=m {
            let cost = usize::from(sc[i - 1] != tc[j - 1]);
            curr[j] = (curr[j - 1] + 1).min(prev[j] + 1).min(prev[j - 1] + cost);
        }
        std::mem::swap(&mut prev, &mut curr);
    }
    prev[m]
}

fn middle_similarity(
    a: &[&str],
    a_start: usize,
    a_end: usize,
    b: &[&str],
    b_start: usize,
    b_end: usize,
) -> f64 {
    let a_len = a_end - a_start;
    let b_len = b_end - b_start;
    let count = a_len.min(b_len);
    if count == 0 {
        return if a_len == b_len { 1.0 } else { 0.0 };
    }
    let mut sum = 0.0f64;
    for k in 0..count {
        let left = a[a_start + k].trim();
        let right = b[b_start + k].trim();
        if left == right {
            sum += 1.0;
        } else {
            let max_len = left.chars().count().max(right.chars().count());
            if max_len == 0 {
                sum += 1.0;
            } else {
                let dist = levenshtein(left, right);
                sum += (1.0 - (dist as f64 / max_len as f64)).max(0.0);
            }
        }
    }
    sum / (a_len.max(b_len).max(1) as f64)
}

pub fn build_diff_preview_inner(before: &str, after: &str, _hint_line: i32) -> String {
    let norm_before = normalize_newlines(before);
    let norm_after = normalize_newlines(after);
    let old_lines = split_lines(&norm_before);
    let new_lines = split_lines(&norm_after);

    let min_len = old_lines.len().min(new_lines.len());
    let mut prefix = 0usize;
    while prefix < min_len && old_lines[prefix] == new_lines[prefix] {
        prefix += 1;
    }
    let mut suffix = 0usize;
    while suffix < (min_len - prefix)
        && old_lines[old_lines.len() - 1 - suffix] == new_lines[new_lines.len() - 1 - suffix]
    {
        suffix += 1;
    }

    let ctx_start = prefix.saturating_sub(2);
    let old_end = old_lines.len().min(old_lines.len() - suffix + 2);
    let new_end = new_lines.len().min(new_lines.len() - suffix + 2);

    let mut sb = format!("@@ -{} +{} @@\n", ctx_start + 1, ctx_start + 1);
    let mut emitted = 0usize;
    let max_emitted = 36usize;
    for &line in old_lines.iter().take(prefix).skip(ctx_start) {
        if emitted >= max_emitted {
            break;
        }
        sb.push(' ');
        sb.push_str(line);
        sb.push('\n');
        emitted += 1;
    }
    for &line in old_lines.iter().take(old_lines.len() - suffix).skip(prefix) {
        if emitted >= max_emitted {
            break;
        }
        sb.push('-');
        sb.push_str(line);
        sb.push('\n');
        emitted += 1;
    }
    for &line in new_lines.iter().take(new_lines.len() - suffix).skip(prefix) {
        if emitted >= max_emitted {
            break;
        }
        sb.push('+');
        sb.push_str(line);
        sb.push('\n');
        emitted += 1;
    }
    for &line in old_lines
        .iter()
        .take(old_end)
        .skip(old_lines.len() - suffix)
    {
        if emitted >= max_emitted {
            break;
        }
        sb.push(' ');
        sb.push_str(line);
        sb.push('\n');
        emitted += 1;
    }
    if emitted >= max_emitted || new_end.saturating_sub(prefix) > max_emitted {
        sb.push_str("... (diff truncated)\n");
    }
    if sb.chars().count() > 1600 {
        let prefix_str: String = sb.chars().take(1600).collect();
        return format!("{prefix_str}\n... (diff truncated)");
    }
    sb.trim().to_string()
}

pub fn build_diff_preview(before: Option<String>, after: Option<String>, hint_line: i32) -> String {
    build_diff_preview_inner(
        before.as_deref().unwrap_or(""),
        after.as_deref().unwrap_or(""),
        hint_line,
    )
}

fn try_exact(
    content: &str,
    old_str: &str,
    new_str: &str,
    replace_all: bool,
    restore_crlf: bool,
) -> Option<ReplaceResult> {
    let first_idx = content.find(old_str)?;
    let mut count = 0usize;
    let mut pos = 0usize;
    while let Some(rel) = content[pos..].find(old_str) {
        count += 1;
        pos += rel + old_str.len();
    }
    if count > 1 && !replace_all {
        return Some(ReplaceResult::failure(&format!(
            "Multiple exact matches found ({count}); include more surrounding lines or set replace_all=true."
        )));
    }
    let match_line = count_line_number(content, first_idx);
    let updated = if replace_all {
        content.replace(old_str, new_str)
    } else {
        format!(
            "{}{}{}",
            &content[..first_idx],
            new_str,
            &content[first_idx + old_str.len()..]
        )
    };
    let preview = build_diff_preview_inner(content, &updated, match_line);
    Some(ReplaceResult::success(
        "exact",
        if restore_crlf {
            to_crlf(&updated)
        } else {
            updated
        },
        preview,
        match_line,
    ))
}

fn try_line_trimmed(
    content_lines: &[&str],
    old_lines: &[&str],
    norm_content: &str,
    norm_new: &str,
    restore_crlf: bool,
) -> Option<ReplaceResult> {
    if old_lines.is_empty() || old_lines.len() > content_lines.len() {
        return None;
    }
    let mut matches = Vec::new();
    for i in 0..=content_lines.len() - old_lines.len() {
        let mut ok = true;
        for j in 0..old_lines.len() {
            if content_lines[i + j].trim() != old_lines[j].trim() {
                ok = false;
                break;
            }
        }
        if ok {
            matches.push(i);
        }
    }
    if matches.is_empty() {
        return None;
    }
    if matches.len() > 1 {
        return Some(ReplaceResult::failure(&format!(
            "Multiple line_trimmed matches ({}); add more surrounding context.",
            matches.len()
        )));
    }
    let start_idx = matches[0];
    let new_lines: Vec<String> = split_lines(norm_new)
        .into_iter()
        .map(str::to_string)
        .collect();
    let updated = splice_lines(content_lines, start_idx, old_lines.len(), &new_lines);
    let preview = build_diff_preview_inner(norm_content, &updated, start_idx as i32 + 1);
    Some(ReplaceResult::success(
        "line_trimmed",
        if restore_crlf {
            to_crlf(&updated)
        } else {
            updated
        },
        preview,
        start_idx as i32 + 1,
    ))
}

fn try_indent_flexible(
    content_lines: &[&str],
    old_lines: &[&str],
    norm_content: &str,
    norm_new: &str,
    restore_crlf: bool,
) -> Option<ReplaceResult> {
    if old_lines.is_empty() || old_lines.len() > content_lines.len() {
        return None;
    }
    let old_common = common_indent(old_lines);
    let dedented_old = strip_indent(old_lines, &old_common);

    let mut matches = Vec::new();
    let mut matched_indents = Vec::new();
    for i in 0..=content_lines.len() - old_lines.len() {
        let window = &content_lines[i..i + old_lines.len()];
        let win_common = common_indent(window);
        let dedented_win = strip_indent(window, &win_common);
        if dedented_win == dedented_old {
            matches.push(i);
            matched_indents.push(win_common);
        }
    }
    if matches.is_empty() {
        return None;
    }
    if matches.len() > 1 {
        return Some(ReplaceResult::failure(&format!(
            "Multiple indent_flexible matches ({}); add more surrounding context.",
            matches.len()
        )));
    }
    let start_idx = matches[0];
    let target_indent = &matched_indents[0];
    let new_lines = split_lines(norm_new);
    let adjusted: Vec<String> = if old_common != *target_indent {
        apply_indent(&strip_indent(&new_lines, &old_common), target_indent)
    } else {
        new_lines.into_iter().map(str::to_string).collect()
    };
    let updated = splice_lines(content_lines, start_idx, old_lines.len(), &adjusted);
    let preview = build_diff_preview_inner(norm_content, &updated, start_idx as i32 + 1);
    Some(ReplaceResult::success(
        "indent_flexible",
        if restore_crlf {
            to_crlf(&updated)
        } else {
            updated
        },
        preview,
        start_idx as i32 + 1,
    ))
}

fn try_block_anchor(
    content_lines: &[&str],
    old_lines: &[&str],
    norm_content: &str,
    norm_new: &str,
    restore_crlf: bool,
) -> Option<ReplaceResult> {
    if old_lines.len() < 3 || old_lines.len() > content_lines.len() {
        return None;
    }
    let first_anchor = old_lines[0].trim();
    let last_anchor = old_lines[old_lines.len() - 1].trim();
    if first_anchor.is_empty() || last_anchor.is_empty() {
        return None;
    }
    let span = old_lines.len() as isize - 1;
    let mut best_start: Option<usize> = None;
    let mut best_end: usize = 0;
    let mut best_score = -1.0f64;
    let mut second_score = -1.0f64;

    for i in 0..content_lines.len() {
        if content_lines[i].trim() != first_anchor {
            continue;
        }
        for delta in -2isize..=2isize {
            let j_signed = i as isize + span + delta;
            if j_signed <= i as isize + 1 || j_signed >= content_lines.len() as isize {
                continue;
            }
            let j = j_signed as usize;
            if content_lines[j].trim() != last_anchor {
                continue;
            }
            let score =
                middle_similarity(content_lines, i + 1, j, old_lines, 1, old_lines.len() - 1);
            if score > best_score {
                second_score = best_score;
                best_score = score;
                best_start = Some(i);
                best_end = j;
            } else if score > second_score {
                second_score = score;
            }
        }
    }

    let start = best_start?;
    if best_score < 0.65 {
        return None;
    }
    if second_score >= 0.65 && (best_score - second_score) < 0.12 {
        return Some(ReplaceResult::failure(
            "Multiple similar block_anchor candidates; include more distinctive context lines.",
        ));
    }
    let old_span_count = (best_end - start) + 1;
    let new_lines: Vec<String> = split_lines(norm_new)
        .into_iter()
        .map(str::to_string)
        .collect();
    let updated = splice_lines(content_lines, start, old_span_count, &new_lines);
    let preview = build_diff_preview_inner(norm_content, &updated, start as i32 + 1);
    Some(ReplaceResult::success(
        "block_anchor",
        if restore_crlf {
            to_crlf(&updated)
        } else {
            updated
        },
        preview,
        start as i32 + 1,
    ))
}

pub fn replace_inner(
    content: Option<&str>,
    old_string: Option<&str>,
    new_string: Option<&str>,
    replace_all: bool,
) -> ReplaceResult {
    let Some(raw_content) = content else {
        return ReplaceResult::failure("File content is null.");
    };
    let Some(raw_old) = old_string else {
        return ReplaceResult::failure("old_string must not be empty.");
    };
    if raw_old.is_empty() {
        return ReplaceResult::failure("old_string must not be empty.");
    }
    let raw_new = new_string.unwrap_or("");

    let had_crlf = raw_content.contains("\r\n");
    let norm_content = normalize_newlines(raw_content);
    let norm_old = normalize_newlines(raw_old);
    let norm_new = normalize_newlines(raw_new);

    if norm_old == norm_new {
        return ReplaceResult::failure("old_string and new_string are identical.");
    }

    if let Some(res) = try_exact(&norm_content, &norm_old, &norm_new, replace_all, had_crlf) {
        return res;
    }

    if replace_all {
        return ReplaceResult::failure(
            "old_string not found for replace_all; verify exact text with read_file.",
        );
    }

    let content_lines = split_lines(&norm_content);
    let old_lines = split_lines(&norm_old);

    if let Some(res) = try_line_trimmed(
        &content_lines,
        &old_lines,
        &norm_content,
        &norm_new,
        had_crlf,
    ) {
        return res;
    }
    if let Some(res) = try_indent_flexible(
        &content_lines,
        &old_lines,
        &norm_content,
        &norm_new,
        had_crlf,
    ) {
        return res;
    }
    if let Some(res) = try_block_anchor(
        &content_lines,
        &old_lines,
        &norm_content,
        &norm_new,
        had_crlf,
    ) {
        return res;
    }

    ReplaceResult::failure(
        "old_string not found in file (tried exact, line_trimmed, indent_flexible, block_anchor). Call read_file to inspect exact lines.",
    )
}

pub fn replace_json(
    content: Option<String>,
    old_string: Option<String>,
    new_string: Option<String>,
    replace_all: bool,
) -> Result<String, String> {
    let res = replace_inner(
        content.as_deref(),
        old_string.as_deref(),
        new_string.as_deref(),
        replace_all,
    );
    serde_json::to_string(&res).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_indent_and_block_anchor_work() {
        let sample = "public class Demo {\n    public int add(int a, int b) {\n        return a + b;\n    }\n}\n";
        let r1 = replace_inner(
            Some(sample),
            Some("return a + b;"),
            Some("return a + b + 1;"),
            false,
        );
        assert!(r1.ok && r1.strategy == "exact");

        let r2 = replace_inner(
            Some(sample),
            Some("public int add(int a, int b) {\n    return a + b;\n}"),
            Some("public int add(int a, int b) {\n    return (a + b) * 2;\n}"),
            false,
        );
        assert!(r2.ok && (r2.strategy == "line_trimmed" || r2.strategy == "indent_flexible"));

        let block_src = "void calc() {\n    int stepOne = 10;\n    int stepTwo = 20;\n    log(stepOne + stepTwo);\n}\n";
        let r3 = replace_inner(
            Some(block_src),
            Some(
                "void calc() {\n    int stepOne = 10;\n    int stepTwo = 21;\n    log(stepOne + stepTwo);\n}",
            ),
            Some("void calc() {\n    log(30);\n}"),
            false,
        );
        assert!(r3.ok && r3.strategy == "block_anchor");
    }
}

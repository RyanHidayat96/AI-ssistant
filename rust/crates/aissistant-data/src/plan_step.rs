//! Plan step normalization and status helpers.

use serde_json::Value;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn split_ascii_ws(s: &str) -> Vec<&str> {
    s.split([' ', '\t', '\n', '\x0B', '\x0C', '\r'])
        .filter(|w| !w.is_empty())
        .collect()
}

/// Port of `isStepDescriptionWordBounded` (`app-src/src/com/aissistant/app/data/run/PlanStep.java:67`).
pub fn is_step_description_word_bounded(description: Option<String>) -> Result<bool, String> {
    let Some(raw) = description.as_deref() else {
        return Ok(false);
    };
    let trimmed = java_trim(raw);
    if trimmed.is_empty() {
        return Ok(false);
    }
    let count = split_ascii_ws(trimmed).len();
    Ok((3..=10).contains(&count))
}

/// Port of `normalizeStepDescription` (`app-src/src/com/aissistant/app/data/run/PlanStep.java:73`).
pub fn normalize_step_description(
    description: Option<String>,
    max_words: i64,
) -> Result<String, String> {
    let Some(raw) = description.as_deref() else {
        return Ok("Perform task step".to_string());
    };
    let trimmed = java_trim(raw);
    if trimmed.is_empty() {
        return Ok("Perform task step".to_string());
    }
    if max_words <= 0 {
        return Ok(String::new());
    }
    let cap = max_words as usize;
    let words = split_ascii_ws(trimmed);
    if words.len() <= cap {
        return Ok(trimmed.to_string());
    }
    Ok(words[..cap].join(" "))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "isStepDescriptionWordBounded" => {
            let out = is_step_description_word_bounded(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "normalizeStepDescription" => {
            let out = normalize_step_description(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn word_bounds_and_normalization() {
        assert!(!is_step_description_word_bounded(None).unwrap());
        assert!(!is_step_description_word_bounded(Some("only two".into())).unwrap());
        assert!(is_step_description_word_bounded(Some("inspect elf header".into())).unwrap());
        assert_eq!(
            normalize_step_description(Some("".into()), 5).unwrap(),
            "Perform task step"
        );
        assert_eq!(
            normalize_step_description(Some("a b c d".into()), 2).unwrap(),
            "a b"
        );
        assert_eq!(
            normalize_step_description(Some("a b c".into()), 0).unwrap(),
            ""
        );
    }
}

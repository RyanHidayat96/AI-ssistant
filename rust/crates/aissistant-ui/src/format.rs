//! Assistant response cleanup and style formatting.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn leading_slop_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(concat!(
            r"(?is)^[ \t\n\x0B\f\r]*(?:",
            r"tentu(?: saja)?,?[ \t\n\x0B\f\r]*(?:saya|aku|gue)?(?:[ \t\n\x0B\f\r]+akan|[ \t\n\x0B\f\r]+bisa)?(?:[ \t\n\x0B\f\r]+bantu|[ \t\n\x0B\f\r]+jelaskan|[ \t\n\x0B\f\r]+kerjakan)?[^\n]*[.:!]?\r?\n+",
            r"|tentu(?: saja)?,?[ \t\n\x0B\f\r]+",
            r"|baik(?:lah)?,?[ \t\n\x0B\f\r]*(?:saya|aku|gue)?[^\n]*[.:!]?\r?\n+",
            r"|baik(?:lah)?,?[ \t\n\x0B\f\r]+",
            r"|berikut[ \t\n\x0B\f\r]+(?:ini[ \t\n\x0B\f\r]+)?(?:adalah[ \t\n\x0B\f\r]+)?(?:langkah|cara|penjelasan|hasil|perintah|solusi)[^\n]*[:.]?\r?\n+",
            r"|sebagai[ \t\n\x0B\f\r]+(?:seorang[ \t\n\x0B\f\r]+)?(?:asisten|ai|model)[^\n]*[.:!]?\r?\n+",
            r"|halo,?|hai,?[^\n]*\r?\n+",
            r"|sure(?: thing)?,?[ \t\n\x0B\f\r]*(?:i(?:'d| would)?[ \t\n\x0B\f\r]+be[ \t\n\x0B\f\r]+happy[ \t\n\x0B\f\r]+to|i[ \t\n\x0B\f\r]+can|here[ \t\n\x0B\f\r]+is|here's)?[^\n]*[.:!]?\r?\n+",
            r"|sure(?: thing)?,?[ \t\n\x0B\f\r]+",
            r"|certainly,?[^\n]*[.:!]?\r?\n+",
            r"|certainly,?[ \t\n\x0B\f\r]+",
            r"|as[ \t\n\x0B\f\r]+an[ \t\n\x0B\f\r]+ai(?:[ \t\n\x0B\f\r]+assistant)?[^\n]*[.:!]?\r?\n+",
            r"|great[ \t\n\x0B\f\r]+question!?[^\n]*\r?\n+",
            r"|here[ \t\n\x0B\f\r]+(?:is|are)[ \t\n\x0B\f\r]+(?:the|some)[^\n]*[:.]?\r?\n+",
            r")+"
        ))
        .expect("INFALLIBLE: LEADING_SLOP_PATTERN is a compile-time constant")
    })
}

fn trailing_slop_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(concat!(
            r"(?is)\r?\n+[ \t\n\x0B\f\r]*(?:",
            r"(?:",
            r"semoga[ \t\n\x0B\f\r]+membantu[.!]*",
            r"|jika[ \t\n\x0B\f\r]+ada[ \t\n\x0B\f\r]+pertanyaan[ \t\n\x0B\f\r]+(?:lain|lebih[ \t\n\x0B\f\r]+lanjut)[^\n]*",
            r"|jangan[ \t\n\x0B\f\r]+ragu[ \t\n\x0B\f\r]+untuk[ \t\n\x0B\f\r]+bertanya[^\n]*",
            r"|hope[ \t\n\x0B\f\r]+this[ \t\n\x0B\f\r]+helps[.!]*",
            r"|let[ \t\n\x0B\f\r]+me[ \t\n\x0B\f\r]+know[ \t\n\x0B\f\r]+if[ \t\n\x0B\f\r]+you[ \t\n\x0B\f\r]+(?:need|have)[^\n]*",
            r"|feel[ \t\n\x0B\f\r]+free[ \t\n\x0B\f\r]+to[ \t\n\x0B\f\r]+ask[^\n]*",
            r")[ \t.!,]*",
            r")+[ \t\n\x0B\f\r]*$"
        ))
        .expect("INFALLIBLE: TRAILING_SLOP_PATTERN is a compile-time constant")
    })
}

/// Matches Java `String.trim()`: strips leading/trailing code points `<= '\u{0020}'`.
fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

/// Port of `stripAiSlop` (`app-src/src/com/aissistant/app/ui/format/ResponseStyleFormatter.java:50`).
pub fn strip_ai_slop(raw_text: Option<String>) -> Result<String, String> {
    let Some(raw) = raw_text else {
        return Ok(String::new());
    };
    if raw.is_empty() {
        return Ok(String::new());
    }
    let after_lead = leading_slop_re().replace(&raw, "");
    let after_trail = trailing_slop_re().replace(&after_lead, "");
    Ok(java_trim(&after_trail).to_string())
}

/// Port of `isZeroSlopCompliant` (`app-src/src/com/aissistant/app/ui/format/ResponseStyleFormatter.java:70`).
pub fn is_zero_slop_compliant(text: Option<String>) -> Result<bool, String> {
    let Some(t) = text else {
        return Ok(true);
    };
    if java_trim(&t).is_empty() {
        return Ok(true);
    }
    Ok(!leading_slop_re().is_match(&t) && !trailing_slop_re().is_match(&t))
}

/// Port of `formatActionableReport` (`app-src/src/com/aissistant/app/ui/format/ResponseStyleFormatter.java:79`).
pub fn format_actionable_report(
    direct_outcome: Option<String>,
    command_block: Option<String>,
    table_block: Option<String>,
    evidence_note: Option<String>,
) -> Result<String, String> {
    let mut sb = String::new();

    if let Some(outcome) = direct_outcome.as_deref() {
        let trimmed = java_trim(outcome);
        if !trimmed.is_empty() {
            let stripped = strip_ai_slop(Some(trimmed.to_string()))?;
            sb.push_str(&stripped);
            sb.push_str("\n\n");
        }
    }

    if let Some(cb_raw) = command_block.as_deref() {
        let cb = java_trim(cb_raw);
        if !cb.is_empty() {
            if !cb.starts_with("```") {
                sb.push_str("```sh\n");
                sb.push_str(cb);
                sb.push_str("\n```\n\n");
            } else {
                sb.push_str(cb);
                sb.push_str("\n\n");
            }
        }
    }

    if let Some(tb_raw) = table_block.as_deref() {
        let tb = java_trim(tb_raw);
        if !tb.is_empty() {
            sb.push_str(tb);
            sb.push_str("\n\n");
        }
    }

    if let Some(ev_raw) = evidence_note.as_deref() {
        let ev = java_trim(ev_raw);
        if !ev.is_empty() {
            sb.push_str("> **Bukti & Artefak:** ");
            sb.push_str(ev);
            sb.push('\n');
        }
    }

    Ok(java_trim(&sb).to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "stripAiSlop" => {
            let out = strip_ai_slop(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isZeroSlopCompliant" => {
            let out = is_zero_slop_compliant(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "formatActionableReport" => {
            let out = format_actionable_report(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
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
    fn strips_indonesian_and_english_slop() {
        let res = strip_ai_slop(Some(
            "Tentu saja, saya akan bantu:\nHasilnya siap.\nSemoga membantu!".to_string(),
        ))
        .unwrap();
        assert_eq!(res, "Hasilnya siap.");

        let res_en = strip_ai_slop(Some(
            "Sure! Here is the fix:\npm path com.example\nHope this helps!".to_string(),
        ))
        .unwrap();
        assert_eq!(res_en, "pm path com.example");
    }

    #[test]
    fn compliance_and_null_handling() {
        assert!(is_zero_slop_compliant(None).unwrap());
        assert!(is_zero_slop_compliant(Some("   \t\n".to_string())).unwrap());
        assert!(is_zero_slop_compliant(Some("Status: DONE".to_string())).unwrap());
        assert!(!is_zero_slop_compliant(Some("Tentu saja, oke\nDone".to_string())).unwrap());
        assert_eq!(strip_ai_slop(None).unwrap(), "");
    }

    #[test]
    fn actionable_report_wraps_command_and_preserves_buktih() {
        let out = format_actionable_report(
            Some("Tentu, berhasil.".to_string()),
            Some("id".to_string()),
            Some("| A | B |\n|---|---|\n| 1 | 2 |".to_string()),
            Some("SHA256 ok".to_string()),
        )
        .unwrap();
        assert!(out.contains("```sh\nid\n```"));
        assert!(out.contains("> **Bukti & Artefak:** SHA256 ok"));
    }
}

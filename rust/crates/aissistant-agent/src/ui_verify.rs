//! Closed-loop UI state-delta verification (dHash + A11y + focus/keyboard) and action risk classification.

use crate::codec::{arg, to_json};
use regex::Regex;
use serde_json::{Value, json};
use std::sync::OnceLock;

fn sensitive_action_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)(?:\b(?:send|kirim|submit|pay|payment|bayar|pembayaran|transfer|kirim uang|checkout|place order|purchase|beli|delete|remove|hapus|uninstall|copot|confirm|konfirmasi|format|factory reset)\b|发送|支付|付款|下单|删除|确认)",
        )
        .expect("const risk regex")
    })
}

fn decode_hex_bytes(raw: &str) -> Option<Vec<u8>> {
    let trimmed = raw.trim();
    if trimmed.len() != 144 {
        return None;
    }
    let bytes = trimmed.as_bytes();
    let mut out = Vec::with_capacity(72);
    for pair in bytes.as_chunks::<2>().0 {
        let hi = (pair[0] as char).to_digit(16)?;
        let lo = (pair[1] as char).to_digit(16)?;
        out.push(((hi << 4) | lo) as u8);
    }
    Some(out)
}

/// Computes a 64-bit horizontal gradient difference hash (dHash) from a 9x8 grayscale byte grid encoded as 144 hex chars.
pub fn compute_dhash_hex(luma_9x8_hex: Option<String>) -> Result<String, String> {
    let Some(raw) = luma_9x8_hex else {
        return Ok(String::new());
    };
    let Some(px) = decode_hex_bytes(&raw) else {
        return Ok(String::new());
    };
    let mut hash: u64 = 0;
    for row in 0..8usize {
        let base = row * 9;
        for col in 0..8usize {
            if px[base + col] > px[base + col + 1] {
                let bit = row * 8 + col;
                hash |= 1u64 << bit;
            }
        }
    }
    Ok(format!("{hash:016x}"))
}

fn parse_dhash(raw: Option<String>) -> Option<u64> {
    let s = raw?;
    let trimmed = s.trim();
    if trimmed.len() != 16 {
        return None;
    }
    u64::from_str_radix(trimmed, 16).ok()
}

#[allow(clippy::too_many_arguments)]
pub fn compare_screen_state(
    before_dhash: Option<String>,
    after_dhash: Option<String>,
    before_a11y: Option<String>,
    after_a11y: Option<String>,
    before_pkg: Option<String>,
    after_pkg: Option<String>,
    before_kb: bool,
    after_kb: bool,
) -> Result<Value, String> {
    let b_hash = parse_dhash(before_dhash);
    let a_hash = parse_dhash(after_dhash);
    let (visual_available, hamming) = match (b_hash, a_hash) {
        (Some(b), Some(a)) => (true, (b ^ a).count_ones()),
        _ => (false, 0),
    };
    let visual_delta_pct = if visual_available {
        (hamming * 100) / 64
    } else {
        0
    };

    let b_a11y = before_a11y.unwrap_or_default().trim().to_string();
    let a_a11y = after_a11y.unwrap_or_default().trim().to_string();
    let a11y_available = !b_a11y.is_empty() && !a_a11y.is_empty();
    let a11y_changed = a11y_available && b_a11y != a_a11y;

    let b_pkg = before_pkg.unwrap_or_default().trim().to_string();
    let a_pkg = after_pkg.unwrap_or_default().trim().to_string();
    let pkg_changed = !b_pkg.is_empty() && !a_pkg.is_empty() && b_pkg != a_pkg;
    let keyboard_changed = before_kb != after_kb;

    let verified_available = visual_available || a11y_available;
    let screen_changed =
        (visual_available && hamming >= 3) || a11y_changed || pkg_changed || keyboard_changed;

    let shown_pkg = if a_pkg.is_empty() { b_pkg } else { a_pkg };
    let summary = if screen_changed {
        let mut parts = vec!["verified: screen_changed=true".to_string()];
        if visual_available {
            parts.push(format!("visual_delta={visual_delta_pct}%"));
        }
        parts.push(format!("a11y_changed={a11y_changed}"));
        if !shown_pkg.is_empty() {
            parts.push(format!("pkg={shown_pkg}"));
        }
        parts.push(format!("kb={after_kb}"));
        parts.join(" ")
    } else if verified_available {
        let mut parts = vec!["verified: screen_changed=false".to_string()];
        if visual_available {
            parts.push(format!("visual_delta={visual_delta_pct}%"));
        }
        if !shown_pkg.is_empty() {
            parts.push(format!("pkg={shown_pkg}"));
        }
        parts.push(format!("kb={after_kb}"));
        format!(
            "{} — WARNING: action produced no visible screen change; verify target coordinates/state instead of repeating blindly.",
            parts.join(" ")
        )
    } else if pkg_changed || keyboard_changed {
        format!("verified: screen_changed=true pkg={shown_pkg} kb={after_kb}")
    } else {
        format!("verified: screen_changed=unknown pkg={shown_pkg} kb={after_kb}")
    };

    Ok(json!({
        "screenChanged": screen_changed,
        "verifiedAvailable": verified_available,
        "visualAvailable": visual_available,
        "hamming": hamming,
        "visualDeltaPct": visual_delta_pct,
        "a11yChanged": a11y_changed,
        "pkgChanged": pkg_changed,
        "keyboardChanged": keyboard_changed,
        "summary": summary
    }))
}

pub fn classify_ui_action_risk(
    _tool_name: Option<String>,
    action: Option<String>,
    target_label: Option<String>,
    _text: Option<String>,
    submit: bool,
) -> Result<String, String> {
    if submit {
        return Ok("irreversible".to_string());
    }
    let act = action.unwrap_or_default();
    if act.trim().eq_ignore_ascii_case("submit") {
        return Ok("irreversible".to_string());
    }
    let label = target_label.unwrap_or_default();
    if !label.trim().is_empty() && sensitive_action_re().is_match(&label) {
        return Ok("irreversible".to_string());
    }
    Ok("normal".to_string())
}

pub(crate) fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "computeDhashHex" => to_json(compute_dhash_hex(arg(args, 0)?)),
        "compareScreenState" => compare_screen_state(
            arg(args, 0)?,
            arg(args, 1)?,
            arg(args, 2)?,
            arg(args, 3)?,
            arg(args, 4)?,
            arg(args, 5)?,
            arg::<Option<bool>>(args, 6)?.unwrap_or(false),
            arg::<Option<bool>>(args, 7)?.unwrap_or(false),
        )
        .map(|v| Value::String(v.to_string())),
        "classifyUiActionRisk" => to_json(classify_ui_action_risk(
            arg(args, 0)?,
            arg(args, 1)?,
            arg(args, 2)?,
            arg(args, 3)?,
            arg::<Option<bool>>(args, 4)?.unwrap_or(false),
        )),
        _ => Err(format!("no function `{fn_name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex_from_pattern(f: impl Fn(usize, usize) -> u8) -> String {
        let mut out = String::with_capacity(144);
        for row in 0..8 {
            for col in 0..9 {
                let v = f(row, col);
                out.push_str(&format!("{v:02x}"));
            }
        }
        out
    }

    #[test]
    fn dhash_distinguishes_identical_vs_inverted_gradients() {
        let dec = hex_from_pattern(|_, c| (200 - c * 20) as u8);
        let inc = hex_from_pattern(|_, c| (c * 20) as u8);
        let h_dec = compute_dhash_hex(Some(dec)).unwrap();
        let h_inc = compute_dhash_hex(Some(inc)).unwrap();
        assert_eq!(h_dec, "ffffffffffffffff");
        assert_eq!(h_inc, "0000000000000000");

        let changed = compare_screen_state(
            Some(h_dec.clone()),
            Some(h_inc),
            None,
            None,
            Some("com.whatsapp".into()),
            Some("com.whatsapp".into()),
            false,
            false,
        )
        .unwrap();
        assert_eq!(changed["screenChanged"], true);
        assert_eq!(changed["hamming"], 64);
        assert_eq!(changed["visualDeltaPct"], 100);

        let same = compare_screen_state(
            Some(h_dec.clone()),
            Some(h_dec),
            Some("aaaa1111bbbb2222".into()),
            Some("aaaa1111bbbb2222".into()),
            Some("com.whatsapp".into()),
            Some("com.whatsapp".into()),
            true,
            true,
        )
        .unwrap();
        assert_eq!(same["screenChanged"], false);
        assert!(same["summary"].as_str().unwrap().contains("WARNING:"));
    }

    #[test]
    fn risk_classifier_flags_submit_and_sensitive_labels() {
        assert_eq!(
            classify_ui_action_risk(
                Some("type_text".into()),
                Some("type".into()),
                Some("".into()),
                Some("hi".into()),
                true
            )
            .unwrap(),
            "irreversible"
        );
        assert_eq!(
            classify_ui_action_risk(
                Some("act_app".into()),
                Some("click".into()),
                Some("Kirim Pesan".into()),
                None,
                false
            )
            .unwrap(),
            "irreversible"
        );
        assert_eq!(
            classify_ui_action_risk(
                Some("gesture_app".into()),
                Some("tap".into()),
                Some("Search bar".into()),
                None,
                false
            )
            .unwrap(),
            "normal"
        );
    }

    #[test]
    fn dispatch_compare_screen_state_returns_json_string() {
        let dec = hex_from_pattern(|_, c| (200 - c * 20) as u8);
        let inc = hex_from_pattern(|_, c| (c * 20) as u8);
        let h_dec = compute_dhash_hex(Some(dec)).unwrap();
        let h_inc = compute_dhash_hex(Some(inc)).unwrap();
        let args = vec![
            Value::String(h_dec),
            Value::String(h_inc),
            Value::String("aaa".into()),
            Value::String("bbb".into()),
            Value::String("com.android.settings".into()),
            Value::String("com.android.settings".into()),
            Value::Bool(false),
            Value::Bool(false),
        ];
        let out = dispatch("compareScreenState", &args).unwrap();
        let raw = out.as_str().expect("dispatch must return JSON string");
        let parsed: Value = serde_json::from_str(raw).expect("valid JSON");
        assert_eq!(parsed["screenChanged"], true);
        assert!(
            parsed["summary"]
                .as_str()
                .unwrap_or("")
                .starts_with("verified: screen_changed=true")
        );
    }
}

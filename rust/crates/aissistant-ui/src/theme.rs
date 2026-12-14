//! Theme luminance and WCAG AA contrast calculations.

use serde_json::Value;

fn linearize_channel(c: f64) -> f64 {
    if c <= 0.03928 {
        c / 12.92
    } else {
        ((c + 0.055) / 1.055).powf(2.4)
    }
}

/// Port of `relativeLuminance` (`app-src/src/com/aissistant/app/ui/theme/AppTheme.java:86`).
pub fn relative_luminance(color: i64) -> Result<f64, String> {
    let r = linearize_channel(((color >> 16) & 0xFF) as f64 / 255.0);
    let g = linearize_channel(((color >> 8) & 0xFF) as f64 / 255.0);
    let b = linearize_channel((color & 0xFF) as f64 / 255.0);
    Ok(0.2126 * r + 0.7152 * g + 0.0722 * b)
}

/// Port of `contrastRatio` (`app-src/src/com/aissistant/app/ui/theme/AppTheme.java:102`).
pub fn contrast_ratio(fg_color: i64, bg_color: i64) -> Result<f64, String> {
    let l1 = relative_luminance(fg_color)?;
    let l2 = relative_luminance(bg_color)?;
    let lighter = l1.max(l2);
    let darker = l1.min(l2);
    Ok((lighter + 0.05) / (darker + 0.05))
}

/// Port of `isWcagAaCompliant` (`app-src/src/com/aissistant/app/ui/theme/AppTheme.java:113`).
pub fn is_wcag_aa_compliant(fg_color: i64, bg_color: i64) -> Result<bool, String> {
    Ok(contrast_ratio(fg_color, bg_color)? >= 4.5)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "relativeLuminance" => {
            let out = relative_luminance(crate::codec::arg(args, 0)?)?;
            Ok(crate::codec::out_num(out))
        }
        "contrastRatio" => {
            let out = contrast_ratio(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(crate::codec::out_num(out))
        }
        "isWcagAaCompliant" => {
            let out =
                is_wcag_aa_compliant(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn black_and_white_contrast() {
        let l_black = relative_luminance(0xFF000000_u32 as i32 as i64).unwrap();
        let l_white = relative_luminance(0xFFFFFFFF_u32 as i32 as i64).unwrap();
        assert!((l_black - 0.0).abs() < 1e-12);
        assert!((l_white - 1.0).abs() < 1e-12);
        let ratio = contrast_ratio(-1, 0xFF000000_u32 as i32 as i64).unwrap();
        assert!((ratio - 21.0).abs() < 1e-12);
    }

    #[test]
    fn app_theme_tokens_wcag_aa() {
        let fg = 0xFFECECEC_u32 as i32 as i64;
        let bg = 0xFF121212_u32 as i32 as i64;
        assert!(is_wcag_aa_compliant(fg, bg).unwrap());
    }
}

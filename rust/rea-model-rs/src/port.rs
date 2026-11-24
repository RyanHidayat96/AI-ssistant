//! The Rust port of `app-src/src/com/aissistant/app/rea/model/ReconstructionLedger.java`.

#![forbid(unsafe_code)]

fn java_math_round(a: f64) -> i64 {
    if a.is_nan() {
        0
    } else if a >= i64::MAX as f64 {
        i64::MAX
    } else if a <= i64::MIN as f64 {
        i64::MIN
    } else {
        (a + 0.5).floor() as i64
    }
}

/// Port of `computeCoveragePercentage` (`app-src/src/com/aissistant/app/rea/model/ReconstructionLedger.java:77`).
pub fn compute_coverage_percentage(
    total_obligations: i64,
    resolved_obligations: i64,
    total_unknowns: i64,
    resolved_unknowns: i64,
) -> Result<f64, String> {
    let total_ob = (total_obligations as i32).max(0);
    let total_un = (total_unknowns as i32).max(0);
    let total = total_ob.wrapping_add(total_un);
    if total == 0 {
        return Ok(100.0);
    }
    let res_ob = (resolved_obligations as i32).max(0);
    let res_un = (resolved_unknowns as i32).max(0);
    let resolved = res_ob.wrapping_add(res_un);
    let scaled = (f64::from(resolved) / f64::from(total)) * 1000.0;
    Ok(java_math_round(scaled) as f64 / 10.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coverage_cases() {
        assert_eq!(compute_coverage_percentage(0, 0, 0, 0).unwrap(), 100.0);
        assert_eq!(compute_coverage_percentage(2, 1, 1, 0).unwrap(), 33.3);
        assert_eq!(compute_coverage_percentage(2, 2, 1, 0).unwrap(), 66.7);
        assert_eq!(compute_coverage_percentage(4, 3, 0, 0).unwrap(), 75.0);
        assert_eq!(compute_coverage_percentage(-5, -2, 0, 0).unwrap(), 100.0);
    }
}

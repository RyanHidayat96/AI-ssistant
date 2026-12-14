//! Exact Rust port of `RunStreamCursor.java`.

use serde_json::json;

pub fn observe(
    epoch: i64,
    acknowledged_sequence: i64,
    incoming_epoch: i64,
    incoming_seq: i64,
) -> String {
    let cur_epoch = epoch.max(0);
    let cur_ack = acknowledged_sequence.max(0);
    let safe_epoch = incoming_epoch.max(0);
    let safe_seq = incoming_seq.max(0);

    if safe_epoch < cur_epoch {
        return json!({
            "disposition": "STALE_EPOCH",
            "epoch": cur_epoch,
            "acknowledgedSequence": cur_ack
        })
        .to_string();
    }
    if safe_epoch > cur_epoch {
        if safe_seq != 1 {
            return json!({
                "disposition": "GAP",
                "epoch": cur_epoch,
                "acknowledgedSequence": cur_ack
            })
            .to_string();
        }
        return json!({
            "disposition": "ACCEPTED",
            "epoch": safe_epoch,
            "acknowledgedSequence": 1i64
        })
        .to_string();
    }
    if safe_seq <= cur_ack {
        return json!({
            "disposition": "DUPLICATE",
            "epoch": cur_epoch,
            "acknowledgedSequence": cur_ack
        })
        .to_string();
    }
    if safe_seq != cur_ack + 1 {
        return json!({
            "disposition": "GAP",
            "epoch": cur_epoch,
            "acknowledgedSequence": cur_ack
        })
        .to_string();
    }
    json!({
        "disposition": "ACCEPTED",
        "epoch": cur_epoch,
        "acknowledgedSequence": safe_seq
    })
    .to_string()
}

pub fn commit_local(
    epoch: i64,
    acknowledged_sequence: i64,
    local_epoch: i64,
    local_seq: i64,
) -> String {
    let mut cur_epoch = epoch.max(0);
    let mut cur_ack = acknowledged_sequence.max(0);
    let safe_epoch = local_epoch.max(0);
    let safe_seq = local_seq.max(0);
    if safe_epoch > cur_epoch {
        cur_epoch = safe_epoch;
        cur_ack = safe_seq;
    } else if safe_epoch == cur_epoch {
        cur_ack = cur_ack.max(safe_seq);
    }
    json!({
        "epoch": cur_epoch,
        "acknowledgedSequence": cur_ack
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn cursor_enforces_sequence_duplicate_gap_and_epoch() {
        let r1: Value = serde_json::from_str(&observe(1, 0, 1, 1)).unwrap();
        assert_eq!(r1["disposition"], "ACCEPTED");
        assert_eq!(r1["acknowledgedSequence"], 1);

        let dup: Value = serde_json::from_str(&observe(1, 1, 1, 1)).unwrap();
        assert_eq!(dup["disposition"], "DUPLICATE");

        let gap: Value = serde_json::from_str(&observe(1, 1, 1, 3)).unwrap();
        assert_eq!(gap["disposition"], "GAP");

        let stale: Value = serde_json::from_str(&observe(2, 0, 1, 1)).unwrap();
        assert_eq!(stale["disposition"], "STALE_EPOCH");
    }
}

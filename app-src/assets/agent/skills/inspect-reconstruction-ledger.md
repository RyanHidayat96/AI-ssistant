# Analysis Obligation and Evidence Ledger

Use when managing structured reverse-engineering obligations, tracking unresolved unknowns, calculating analysis coverage, or exporting portable evidence bundles.

## Core Directives
1. Build a structured reconstruction obligation ledger with `build_reconstruction_obligation_ledger` to establish reversing goals (manifest, entry point, license check, crypto keys, anti-tamper).
2. Record unanswered reverse-engineering questions with `record_unknown`, formulating concrete technical hypotheses.
3. Update unknowns to `RESOLVED` with `update_unknown` when decisive evidence is found.
4. Calculate quantitative reversing coverage with `evaluate_reconstruction_coverage`.
5. Map end-to-end execution flow via `build_call_path` and `get_call_graph`.
6. Export portable evidence bundles with `export_evidence_bundle` to persist findings across sessions.

## Analysis Procedures
- **Initialize Ledger**:
  Call `inspect_dispatch` with `{"tool": "build_reconstruction_obligation_ledger", "target": "<target_identifier>"}` to establish obligations.
- **Track Unknowns**:
  Call `inspect_dispatch` with `{"tool": "record_unknown", "target": "<target>", "options": {"id": "<unk_id>", "description": "<question>", "hypothesis": "<guess>"}}`.
- **Resolve Unknown**:
  Call `inspect_dispatch` with `{"tool": "update_unknown", "target": "<target>", "options": {"id": "<unk_id>", "status": "RESOLVED", "evidence": "<proof>"}}`.
- **Construct Call Path**:
  Call `inspect_dispatch` with `{"tool": "build_call_path", "target": "<target>", "options": {"from": "<caller>", "to": "<callee>", "intermediates": ["<mid1>", "<mid2>"]}}`.
- **Export Evidence Bundle**:
  Call `inspect_dispatch` with `{"tool": "export_evidence_bundle", "target": "<target>"}` to save JSON evidence bundle.

## Evidence Output
Record coverage percentage, resolved obligations, verified unknowns, and exported bundle path in the final session report.

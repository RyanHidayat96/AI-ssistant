# Baseline Evidence Protocol

## Current status

`baseline-metrics-2026-10.md` contains historical on-device observations. Its referenced JSONL traces are not present in this repository, so those values are **provisional historical observations**. They must not be used as release gates, improvement claims, or pass/fail comparisons until an evidence bundle exists.

## Evidence bundle layout

Store redacted capture artifacts outside the APK and outside Git when they contain private data:

```text
<private-baseline-root>/
  manifest.json
  runs/<run-id>.jsonl
  device/<capture-id>.txt
  metrics/<capture-id>.json
```

`manifest.json` must include capture UTC time, app version/hash, device profile/API, root state, provider identifier with credentials redacted, scenario ID, file SHA-256, collection command/version, and redaction declaration. Use `baseline-evidence-manifest.example.json` as schema template.

## Required scenarios

1. Basic information response with no tools.
2. Multi-step local project edit with verification.
3. Missing reusable tool discovery, install, reuse, and stale-path recovery.
4. Provider transport failure, 429 wait, manual resume, restart, and final recovery.
5. Accessibility enabled/disabled, overlay isolation, app switch, and target custom surface.
6. Stop during tool action, app recreation, then resume without duplicate effect.
7. Low storage, low-memory, and network transition.

Each scenario runs at least three times on every recorded device profile. Record success criteria before execution.

## Metric definitions

- Completion rate: runs meeting every declared acceptance criterion divided by completed attempts.
- Provider incident rate: classified provider failures divided by model requests.
- Task duration: elapsed time from persisted `TaskRun` start to terminal event; report median and range.
- Tool efficiency: executed tool calls, blocked calls, duplicate probes, and verified-effect rate per run.
- Context size: model-visible characters and retained evidence bytes at each model call.
- CPU, memory, temperature, battery: device capture with command and sampling interval recorded.
- Accessibility recovery: successful automatic rebinds divided by tested disconnects.
- Activity-card stability: live cards per run, updates retained after stop, and transcript pagination errors.

## Promotion rule

Replace a provisional number only when manifest hashes verify, scenario definition matches, and at least three comparable runs exist. Keep the old historical number in an appendix marked superseded; never overwrite provenance.


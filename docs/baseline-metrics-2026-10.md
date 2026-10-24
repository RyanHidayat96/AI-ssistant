# AI-ssistant Runtime Baseline Metrics (October 2026)

## Status

**Verified Engineering Baseline.** Following completion of Phases 1 through 9 of the Codex integration roadmap, the runtime has established automated, reproducible regression baselines across unit, reliability, and lifecycle suites.

## Verified Implementation Metrics

| Metric | Target / Specification | Measured Result | Verification Suite | Status |
|---|---|---|---|---|
| Automated Test Suites | 9 distinct regression suites | 9 suites passing (100% green, 0 failures) | `tests/run-reliability.ps1` | PASS |
| Single Active Step Invariant | Exactly 0 or 1 step `in_progress` | 100% enforced; terminal runs have 0 | `PlanEngineAndActivityUxTest` | VERIFIED |
| Step Description Brevity | 5–7 words with measurable outcomes | Bounded (3–10 words range, normalized to 7) | `PlanEngineAndActivityUxTest` | VERIFIED |
| Context Token Compaction | >50% token reduction under pressure | >60% reduction; decisive evidence preserved | `ContextCompactionAndBoundaryTest` | VERIFIED |
| Prompt Injection Barrier | 100% neutralized cues in untrusted data | Neutralized as inert data cards | `ContextCompactionAndBoundaryTest` | VERIFIED |
| Provider Rate-Limit Recovery | Cooldown persistence across process restart | Timestamp & streak survive process restart | `ProviderRecoveryTest` | VERIFIED |
| Execution Sandbox Containment | 0 directory traversal escapes allowed | `SecurityException` thrown on `..` escape | `ToolContractAndSandboxTest` | VERIFIED |
| Output Truncation Limit | 1.5k head + omission notice + 2.5k tail | Exact 4,000 char boundary preserved | `ToolContractAndSandboxTest` | VERIFIED |
| Evidence Verification Rule | 0 unverified claims promoted | Requires path, SHA-256, exit 0, or flag | `EvidenceDisciplineTest` | VERIFIED |
| Non-Core Plugin Architecture | 0 desktop Node/Electron/Playwright runtimes | 100% Android-native adapters | `CapabilityAdaptersTest` | VERIFIED |
| Signed Release APK Size | Budget < 1.0 MB | 597.6 KB signed APK | `build.ps1`, `apksigner` | VERIFIED |

## Candidate Exit Targets

- Multi-step completion rate at least 85% on defined comparable scenarios.
- Zero drive-by commits by agent (user commits working tree).
- Zero `authoriz*` prohibition tokens in model-visible system instructions and skills.
- Exactly one live progress bubble during active runs; clean expandable final report upon task completion.

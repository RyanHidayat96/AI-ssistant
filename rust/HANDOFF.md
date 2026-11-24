# Rust Migration Handoff

- **Current Phase**: Wave 4 completed (waiting for user go-ahead for Wave 5).
- **Progress**: 20 of 28 units ported and gated (`format-rs`, `theme-rs`, `execution-rs`, `security-rs`, `rea-rs`, `rea-adapter-rs`, `rea-model-rs`, `rea-engine-rs`, `runtime-policy-rs`, `runtime-boundary-rs`, `runtime-command-rs`, `runtime-investigation-rs`, `runtime-step-rs`, `runtime-plancard-rs`, `data-evidence-rs`, `data-planstep-rs`, `data-run-repo-rs`, `data-session-log-rs`, `data-session-export-rs`, `data-session-search-rs`), with 40 Android `.so` libraries built for `arm64-v8a` and `armeabi-v7a` in `rust/jniLibs/`.
- **Next Wave**: Wave 5 (`app-src/src/com/aissistant/app/` root pure modules: `AgentDocuments`, `AgentPrompt`, `AgentSkills`, `AgentTools`, `ToolPolicy`, `ProviderRetryPolicy`, `CapabilityCatalog`, `ReferenceReader`, `Hygiene` non-UI parsers + `AiClient` [`ureq`+`rustls` + `PREFILL_EXECUTING`] + `RootShell` + extracted `RefusalController` & `AgentTurnStateMachine` from `MainActivity.java`).
- **Key References**:
  - Plan & claims: [MAP.md](MAP.md)
  - Measured status: [PORT_MAP.md](PORT_MAP.md)
  - Decisions & uncensored contract: [DECISIONS.md](DECISIONS.md) (see ADR-002!)
  - Domain terms: [GLOSSARY.md](GLOSSARY.md)
  - Windows helpers: [env-android-cp.ps1](env-android-cp.ps1) and [build-android-libs.ps1](build-android-libs.ps1)
- **Skill to load next**: `C:\Users\exery\.agents\skills\rust-anything\whole-app.md` and `SKILL.md`.

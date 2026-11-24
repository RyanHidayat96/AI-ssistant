# Rust Migration Handoff

- **Current Phase**: Wave 5 completed (waiting for user go-ahead for Wave 6).
- **Progress**: 28 of 35 units ported and gated (`format-rs`, `theme-rs`, `execution-rs`, `security-rs`, `rea-rs`, `rea-adapter-rs`, `rea-model-rs`, `rea-engine-rs`, `runtime-policy-rs`, `runtime-boundary-rs`, `runtime-command-rs`, `runtime-investigation-rs`, `runtime-step-rs`, `runtime-plancard-rs`, `data-evidence-rs`, `data-planstep-rs`, `data-run-repo-rs`, `data-session-log-rs`, `data-session-export-rs`, `data-session-search-rs`, `refusal-controller-rs`, `app-aiclient-rs`, `app-rootshell-rs`, `app-tool-policy-rs`, `app-provider-retry-rs`, `app-hygiene-rs`, `app-window-filter-rs`, `app-rollout-rs`), with 56 Android `.so` libraries built for `arm64-v8a` and `armeabi-v7a` in `rust/jniLibs/`.
- **Next Wave**: Wave 6 (`rust-anything map --write .`, `rust-anything app lift .` into unified `libaissistant_core.so`, cutover verification, final APK check).
- **Key References**:
  - Plan & claims: [MAP.md](MAP.md)
  - Measured status: [PORT_MAP.md](PORT_MAP.md)
  - Decisions & uncensored contract: [DECISIONS.md](DECISIONS.md) (see ADR-002!)
  - Domain terms: [GLOSSARY.md](GLOSSARY.md)
  - Windows helpers: [env-android-cp.ps1](env-android-cp.ps1) and [build-android-libs.ps1](build-android-libs.ps1)
- **Skill to load next**: `C:\Users\exery\.agents\skills\rust-anything\whole-app.md` and `SKILL.md`.

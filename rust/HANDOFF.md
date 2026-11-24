# Rust Migration Handoff

- **Current Phase**: Wave 3 completed (waiting for user go-ahead for Wave 4).
- **Progress**: 14 of 24 Java units ported and gated (`format-rs`, `theme-rs`, `execution-rs`, `security-rs`, `rea-rs`, `rea-adapter-rs`, `rea-model-rs`, `rea-engine-rs`, `runtime-policy-rs`, `runtime-boundary-rs`, `runtime-command-rs`, `runtime-investigation-rs`, `runtime-step-rs`, `runtime-plancard-rs`), with 28 Android `.so` libraries built for `arm64-v8a` and `armeabi-v7a` in `rust/jniLibs/`. `RunActivitySummary` (overloaded `finalResponseIndex`) and `runtime/adapter/` remain in Java until Wave 6.
- **Next Wave**: Wave 4 (`app-src/src/com/aissistant/app/data/run/` and pure `app-src/src/com/aissistant/app/data/` — `SessionLog`, `SessionSearch`, `SessionExport`, `SessionCursorPager`, `SessionMetadata`, `SessionRepository`, `ModelRepository`, `ProviderCooldownStore`; `Store.java` & `AndroidKeystoreProviderSecretStore.java` remain in Java Shell).
- **Key References**:
  - Plan & claims: [MAP.md](MAP.md)
  - Measured status: [PORT_MAP.md](PORT_MAP.md)
  - Decisions & uncensored contract: [DECISIONS.md](DECISIONS.md) (see ADR-002!)
  - Domain terms: [GLOSSARY.md](GLOSSARY.md)
  - Windows helpers: [env-android-cp.ps1](env-android-cp.ps1) and [build-android-libs.ps1](build-android-libs.ps1)
- **Skill to load next**: `C:\Users\exery\.agents\skills\rust-anything\whole-app.md` and `SKILL.md`.

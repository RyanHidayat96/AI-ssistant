# AI-ssistant Native Core (`rust/`)

Unified Rust workspace providing deterministic business logic, parsers, security primitives, reverse-engineering engines, and agent runtime orchestration for the Android app via `libaissistant_core.so` (`com.aissistant.core.NativeCore`).

## Workspace Architecture (`Cargo.toml`)

```
Layer 3   crates/aissistant-core        Unified cdylib/rlib JNI boundary (`Java_com_aissistant_core_NativeCore_*`)
Layer 2   crates/aissistant-agent       Agent tools, memory, skills, prompts, branching, capability catalog, teamwork
Layer 1   crates/aissistant-runtime     Policy, refusal controller, boundaries, fenced parser, router, compactor, stream
Layer 0   crates/aissistant-platform    AiClient helpers, hygiene, retry/cooldown, rollouts, window filter, PBKDF2 security
          crates/aissistant-execution   Shell shaping, tool policy, root shell, fuzzy editor/snapshots, storage maintenance
          crates/aissistant-ui          Markdown AST/syntax highlighter, inline parser, tables, code cards, format, WCAG theme
          crates/aissistant-data        Evidence, plans, run repo, sessions, search, exports, model repo, local GGUF catalog
          crates/aissistant-rea         APK/AXML, DEX bytecode, Frida templates, ELF/PCAP/ASAR/EVM/WASM, coverage ledgers
```

- **Safety**: All 7 domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` FFI code is confined solely to `aissistant-core`.
- **Single Lockfile & Target**: Shared `[workspace.dependencies]`, `[workspace.lints]`, single `Cargo.lock`, and single `target/` directory.

## Common Commands

```powershell
# Format, lint, and test all 8 crates
cargo fmt --all --manifest-path rust\Cargo.toml
cargo clippy --workspace --all-targets --manifest-path rust\Cargo.toml -- -D warnings
cargo test --workspace --manifest-path rust\Cargo.toml

# Build host DLL and verify all Java + JNI bridges
cargo build --release --manifest-path rust\Cargo.toml -p aissistant-core
$env:AI_SSISTANT_SDK = "C:\Android"
powershell -ExecutionPolicy Bypass -File rust\verify-native-runtime.ps1

# Build Android .so libraries (arm64-v8a & armeabi-v7a)
powershell -ExecutionPolicy Bypass -File rust\build-android-libs.ps1
```

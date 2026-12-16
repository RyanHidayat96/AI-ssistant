# ADR-0009: Java UI Layer and Rust JNI Domain Core Split

## Status
Accepted

## Context
Keeping prompt logic, policy gates, fuzzy patching, document extraction (PDF/DOCX/XLSX), and binary/APK parsing inside Android Java made testing slower and mixed OS UI lifecycle code with deterministic domain logic.

## Decision
- Keep Android Views, Accessibility, overlays, services, Keystore credentials, and media bridges in zero-AndroidX Java (`app-src/src/com/aissistant/`).
- Move domain logic into an 8-crate Rust workspace (`rust/crates/`) compiled into `libaissistant_core.so` and exposed through `com.aissistant.core.NativeCore`.
- Isolate all `unsafe` JNI FFI glue inside `aissistant-core`; enforce `#![forbid(unsafe_code)]` across the 7 domain crates (`aissistant-agent`, `aissistant-runtime`, `aissistant-execution`, `aissistant-platform`, `aissistant-data`, `aissistant-ui`, `aissistant-inspect`).

## Consequences
- Core logic is testable quickly on host via `cargo test` as well as through JNI parity tests (`tests/run-reliability.ps1`).
- Native build changes require `rust\build-android-libs.ps1` (`cargo-ndk`) for `arm64-v8a` and `armeabi-v7a` targets.

## Evidence
- Cargo test suite (`rust\Cargo.toml`)
- JNI parity suite: `RustCoreCutoverTest`

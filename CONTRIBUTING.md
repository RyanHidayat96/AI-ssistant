# Contributing to AI-ssistant

Contributions, bug reports, and documentation improvements are welcome.

## Engineering Principles

- **Rust-first domain logic:** Deterministic parsing, agent policy/compaction, execution helpers, data repositories, and inspection engines live under `rust/crates/`. All domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` JNI bindings stay isolated in `aissistant-core`.
- **Zero-AndroidX Java layer:** `app-src/src/com/aissistant/` uses platform Android SDK APIs only and communicates with Rust through thin JNI facades (`com.aissistant.core.NativeCore`).
- **Preserve strict privacy boundaries:** Never route a failed/refused turn across different AI providers, and never introduce analytics or unrequested telemetry.

## Prerequisites

- **JDK:** 17 or newer
- **Android SDK:** `platforms;android-35` and `build-tools;35.0.0`
- **Rust:** `1.97` or newer (`edition = "2024"`) with targets `aarch64-linux-android` and `armv7-linux-androideabi`
- **Android NDK + `cargo-ndk`** (required when modifying `rust/` or rebuilding `.so` binaries)

Configure `ANDROID_HOME` (or `sdk.dir` in `local.properties`). Do **not** commit `local.properties`, `keystore.properties`, or `*.keystore` files.

## Verification Checklist

Before opening a pull request, verify all affected checks pass:

```powershell
# 1. Rust formatting, lints, and tests
cargo fmt --all --check --manifest-path rust\Cargo.toml
cargo clippy --workspace --all-targets --manifest-path rust\Cargo.toml -- -D warnings
cargo test --workspace --manifest-path rust\Cargo.toml

# 2. Host JNI build and reliability test suite
cargo build --release --manifest-path rust\Cargo.toml -p aissistant-core
powershell -ExecutionPolicy Bypass -File tests\run-reliability.ps1

# 3. Android native libraries (when Rust code changes)
powershell -ExecutionPolicy Bypass -File rust\build-android-libs.ps1

# 4. Signed or debug APK build
powershell -ExecutionPolicy Bypass -File build.ps1
```

Gradle builds are also verified with `./gradlew :app:assembleDebug` (or `.\gradlew.bat :app:assembleDebug` on Windows).

## Pull Requests & Bug Reports

- Keep pull requests focused on one change with concise commit messages explaining *why*.
- For bug reports, include:
  1. APK version (`versionName` from settings or release tag)
  2. Device model, Android version, and ROM (e.g., Pixel, HyperOS/MIUI, One UI)
  3. Operating mode (**Standard / Non-Root** or **Rooted** — Magisk / KernelSU / APatch)
  4. Clear reproduction steps and relevant redacted `adb logcat` output.

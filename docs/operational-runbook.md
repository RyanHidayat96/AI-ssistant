# Operational Runbook

Build, test, deployment, and troubleshooting procedures for AI-ssistant on Windows (PowerShell) and Linux/macOS (Gradle).

## Toolchain prerequisites

- **JDK:** 17 or newer (`build.ps1` uses `javac` and `apksigner`).
- **Android SDK:** `platforms;android-35` and `build-tools;35.0.0`, configured via `sdk.dir` in `local.properties` or `ANDROID_HOME` / `AI_SSISTANT_SDK`.
- **Rust:** 1.97 or newer (`edition = "2024"`) with targets `aarch64-linux-android` and `armv7-linux-androideabi`.
- **Android NDK + `cargo-ndk`:** Required when modifying `rust/` crates or rebuilding `rust/jniLibs/<abi>/libaissistant_core.so`.

## Build and verification

### 1. Rust checks and host JNI library

```powershell
cargo fmt --all --check --manifest-path rust\Cargo.toml
cargo clippy --workspace --all-targets --manifest-path rust\Cargo.toml -- -D warnings
cargo test --workspace --manifest-path rust\Cargo.toml
cargo build --release --manifest-path rust\Cargo.toml -p aissistant-core
```

### 2. JVM and JNI regression suite

```powershell
powershell -ExecutionPolicy Bypass -File tests\run-reliability.ps1
```

This compiles and runs the Java/JNI reliability suites under `tests/java/com/aissistant/app/` (session storage, provider recovery, tool sandboxing, inspection engines, Markdown AST, and UI components) against the host-built `aissistant_core` library. Quick behavioral smoke checks can also be run with `tests\run-quick-eval.ps1`.

### 3. Android APK build and deployment

Rebuild `.so` libraries after any Rust change:

```powershell
powershell -ExecutionPolicy Bypass -File rust\build-android-libs.ps1
```

Build and optionally install the signed APK (`release\AI-ssistant-v<ver>.apk`):

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy -Serial <device-serial>
```

Cross-platform Gradle build (uses the same `app-src/` and `rust/jniLibs/` inputs):

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

## Runtime setup on device

- **Cloud models:** Open **Settings -> Manage models & providers** (**Cloud** tab), add an OpenAI-compatible base URL, API key, and model ID, then run **TEST** before starting a chat.
- **Local GGUF models:** Switch to the **On-Device** tab and open **Local Model Library** to check available RAM/CPU/storage, filter compatible models, pause/resume downloads, or import an existing `.gguf` file.
- **Local OpenAI API:** Switch to the **Local API** tab to expose `http://127.0.0.1:4891/v1` for Termux or other local apps using either Cloud or On-Device models (default key `local123456`, customizable with copyable cURL snippets).
- **Workspaces and Non-Root / Root:** Select a project directory from the drawer when working with code. Workspace files, history, and bootstrapped CLI tools live in shared paths so enabling or revoking root access does not break existing sessions.
- **UI automation (optional):** Enable AI-ssistant under Android **Accessibility** and **Display over other apps** only when driving external apps.

## Device diagnostics

Stream filtered logs over ADB:

```powershell
adb logcat -s AndroidRuntime:E AI-ssistant:V NativeCore:V
```

Dump UI hierarchy or check Accessibility window visibility when debugging overlays:

```powershell
adb shell uiautomator dump /data/local/tmp/ui.xml
adb shell dumpsys window windows
```

See [Target Operation Manual Matrix](target-operation-manual-matrix.md) for on-device regression scenarios covering Accessibility, overlay isolation, status borders, and Stop cancellation.

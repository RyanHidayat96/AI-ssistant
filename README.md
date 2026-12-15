# AI-ssistant

Android chat-first coding and device-operations agent built with a zero-AndroidX Java UI/OS layer and a Rust JNI core. Connects to any OpenAI-compatible cloud endpoint or runs local GGUF models on-device, with optional root and Accessibility automation when granted by the user.

## Architecture

The codebase splits platform/UI wiring in Java from deterministic runtime, execution, parsing, and security logic in Rust (`libaissistant_core.so`, dispatched through `com.aissistant.core.NativeCore`):

```text
app-src/src/com/aissistant/app/       Android UI, OS services, JNI facades, Media/Overlay/A11y bridges
        |
        v  (com.aissistant.core.NativeCore JNI boundary)
rust/crates/
  aissistant-core        cdylib/rlib JNI router and dispatch registry
  aissistant-agent       tool schemas, prompts, teamwork board, branching, undo planner, skills
  aissistant-runtime     policy gates, refusal rotation, fenced parser, context compactor, SSE parser
  aissistant-execution   local file tools, fuzzy replacer, per-turn snapshots, root shell shaping
  aissistant-platform    HTTP client helpers, provider retry/cooldown, hygiene, PBKDF2 lock, rollouts
  aissistant-data        model/session repositories, search, exports, attachments, workspace binding
  aissistant-ui          Markdown AST, syntax highlighting, drawer grouping, WCAG palettes
  aissistant-rea         APK/AXML, DEX bytecode, Frida templates, ELF/PCAP/ASAR/WASM inspectors
```

All 7 domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` FFI code is isolated to `aissistant-core`.

## Requirements

- **Android target:** Android 8.0+ (`minSdk 26`, `targetSdk 35`); root is optional for chat/coding and required for privileged shell operations.
- **JDK:** 17 or newer.
- **Android SDK:** `platforms;android-35` and `build-tools;35.0.0`.
- **Rust toolchain (when modifying `rust/` or rebuilding `.so`):** stable Rust with `aarch64-linux-android` and `armv7-linux-androideabi` targets, Android NDK, and `cargo-ndk`.

Set `sdk.dir=...` in `local.properties` (for Gradle) or `ANDROID_HOME` / `AI_SSISTANT_SDK` (for `build.ps1`). Copy `keystore.properties.example` to `keystore.properties` for custom release signing. Both files are gitignored.

## Build and Test

```powershell
# 1. Rust format, lint, and unit/contract tests
cargo fmt --all --check --manifest-path rust\Cargo.toml
cargo clippy --workspace --all-targets --manifest-path rust\Cargo.toml -- -D warnings
cargo test --workspace --manifest-path rust\Cargo.toml

# 2. Build host native library and run JVM + JNI reliability suite
cargo build --release --manifest-path rust\Cargo.toml -p aissistant-core
powershell -ExecutionPolicy Bypass -File tests\run-reliability.ps1

# 3. Cross-compile Android native libraries (arm64-v8a & armeabi-v7a)
powershell -ExecutionPolicy Bypass -File rust\build-android-libs.ps1

# 4. Build and optionally deploy signed APK -> release\AI-ssistant-v<ver>.apk
powershell -ExecutionPolicy Bypass -File build.ps1
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy -Serial <device-serial>
```

Gradle builds are also supported directly (`app/build.gradle` maps `main` sources to `app-src/` and JNI libs to `rust/jniLibs/`):

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
```

## Project Layout

```text
app/                         Gradle application module wrapper
app-src/
  assets/agent/              Bundled agent identity (CORE.md, SOUL.md, AGENTS.md) and skill catalog
  manifest/                  AndroidManifest.xml (MainActivity, AgentService, AgentA11y, AttachmentContentProvider)
  res/                       Vector icons, localized strings (en / in), palettes, XML service configs
  src/com/aissistant/        Java activities, services, thin JNI facades, runtime adapters, renderers
docs/                        ADRs and runtime architecture/runbook references
rust/                        8-crate Cargo workspace and Android NDK build scripts
tests/                       JVM + live JNI reliability and behavioral regression suites
build.ps1 / build.cmd        Standalone aapt2 + javac + d8 APK build pipeline
deploy.cmd                   Build, install, grant overlay/notification permissions, and launch helper
```

## Runtime Notes

- **Workspace & Sessions:** Binding a folder scopes file tools to that project and groups conversations under that project in the drawer, resuming the latest active session when reopened.
- **Attachments & Vision:** Composer supports up to 10 images/files per turn (`AttachmentContentProvider` serves `content://` URIs for external viewing); vision-enabled models receive downscaled base64 image parts while keeping text-only models strictly same-provider compliant during error/refusal rotation.
- **Snapshot Undo:** File mutations (`write_file` / `edit_file`) record pre-turn baselines in app-private storage (`getFilesDir()/agent-work/<session>/.snapshots`), enabling per-turn file + conversation rewind (or file-only revert) on completed, stopped, or paused runs.
- **Direct Shell Shortcut:** Prefixing an input with `$ <command>` runs the command directly through `RootShell` without invoking a model turn.
- **Local GGUF Models:** Supports on-device GGUF inference (`llama.cpp` runtime) with device RAM-fit tiers alongside OpenAI-compatible cloud providers.

## Data and Privacy

- Provider credentials, model settings, and session indexes stay in private `SharedPreferences`.
- Per-session JSONL journals (`SessionLog`), workspace snapshots, and temporary scratch artifacts are written only under app-private storage or the user-selected workspace directory.
- Requests are sent only to the provider configured for the active model; fallback rotation never forwards conversations across different providers.

# Architecture Decision Records (AI-ssistant Java -> Rust Port)

## ADR-001: Thin Android Java Shell + Rust JNI Core
Status: accepted (2026-11-24)
Context: AI-ssistant is an Android application (`minSdk 26`, `targetSdk 35`) built via Gradle (`app/build.gradle`) and standalone `build.ps1`. Android OS entry points (`MainActivity`, `OverlayView`, `AgentBorder`, `AgentA11y`, `AgentService`, `Store`, `AndroidKeystoreProviderSecretStore`, `AndroidBubbleRenderer`, `Hygiene` localized string rendering) require JVM/Android Framework APIs, while 98 of 109 Java source files plus core HTTP/shell logic in `AiClient` and `RootShell` are portable.
Decision: Adopt a Thin Android Java Shell (`keep` layer) paired with a Rust Native Core exposed via JNI (`rust/` workspace, unified in Wave 6 via `rust-anything app lift` into `libaissistant_core.so`).
Consequences: Pure business logic, REA engines, agent runtime, storage, prompt assembly, SSE client, root shell runner, and refusal control move to Rust with host `diff`/`gate` verification and Android `.so` packaging.

## ADR-002: 5-Layer Uncensored / God Mode Preservation Contract
Status: accepted (2026-11-24)
Context: The user requires 100% preservation of the app's uncensored / God Mode (No-Gate Policy) agent behavior across the Rust migration.
Decision: Maintain all five layers intact with zero added moral/policy/refusal gates:
1. `app-src/assets/agent/` (`SOUL.md`, `CORE.md`, `AGENTS.md`, `skills/*`, `catalog.tsv`) remain byte-for-byte unchanged and are validated/loaded identically.
2. `TaskRunPolicy.looksLikeRefusal` and `looksLikeConfirmationQuestion` (English + Indonesian patterns) are ported with N/N `diff` parity.
3. `AiClient.PREFILL_EXECUTING` (`"Executing. Step 1 - "`) trailing assistant prefill, prefix stripping, SSE/JSON fallback, and `plainOnly` fallback remain unchanged.
4. `MainActivity` refusal interception, stream suppression, push-back up to `REFUSAL_PUSH_LIMIT = 4`, compliant model rotation (`refusalBlockedModels`, `nextCompliantModelAfter`), and `RunActivitySummary` filtering are extracted into a pure Rust `RefusalController` without overwriting user default model settings.
5. `RootShell` `$ <command>` direct bypass, all 7 `rea_dispatch` engines, `ToolPolicy` (technical/SHA-256 checks only), `UntrustedDataBoundary` (external data wrapping only), and `Hygiene.cleanCmd()` remain intact.
Consequences: Every wave and final lift must verify `git status -- app-src/assets/agent/` is clean and refusal-preservation tests pass.

## ADR-003: Target Android ABIs, API Level, and NDK
Status: accepted (2026-11-24)
Context: Device builds target Android 8.0+ (`minSdk 26`, `targetSdk 35`). `rustc 1.98.0` has `aarch64-linux-android` and `armv7-linux-androideabi` installed, and Android NDK `26.1.10909125` is installed at `C:\Users\exery\Documents\MyProject\Causentry\tools\sdk\ndk\26.1.10909125`.
Decision: Build Android JNI libraries for `arm64-v8a` and `armeabi-v7a` targeting `--api 26` using NDK `26.1.10909125` into `rust/jniLibs`. (`x86_64` can be added later via `rustup target add x86_64-linux-android` if emulator testing is needed.)
Consequences: `rust-anything build --profile android --abi arm64-v8a --abi armeabi-v7a --api 26 --ndk "C:\Users\exery\Documents\MyProject\Causentry\tools\sdk\ndk\26.1.10909125" --jni-libs rust/jniLibs` is the canonical Android native build command; `build.ps1` and `app/build.gradle` package `rust/jniLibs` into the APK.

## ADR-004: Extraction of Non-UI Agent Loop & RefusalController from MainActivity.java
Status: accepted (2026-11-24)
Context: `MainActivity.java` (~9.2k LOC) mixes Android UI wiring with the agent turn loop and uncensored refusal interception/push-back/model rotation logic.
Decision: In Wave 5, extract the non-UI decision state machine (`RefusalController` / `AgentTurnStateMachine`) into a pure data-only module before bridging and porting it to Rust.
Consequences: Refusal interception and model rotation become deterministically testable via `rust-anything record`/`diff`/`gate` and Rust unit tests.

## ADR-005: Dependency-to-Crate Mapping
Status: accepted (2026-11-24)
Context: Java units rely on `org.json`, `java.util.regex`, `HttpURLConnection`, `ProcessBuilder`, and `javax.crypto` (`PBKDF2`).
Decision: Standardize Rust crate replacements across all units:
- `org.json` -> `serde` + `serde_json` (+ `indexmap` where map insertion/key order affects output)
- `java.util.regex` -> `regex` (default) or `fancy-regex` (where lookaround/backreferences are present)
- `HttpURLConnection` (`AiClient`) -> `ureq` with `rustls` (sync, small binary footprint, no OpenSSL NDK dependency)
- `ProcessBuilder` (`RootShell`) -> `std::process::Command`
- `AppLock` PBKDF2 -> `pbkdf2` + `hmac` + `sha2` + `sha1` + `subtle` (constant-time equality)
Consequences: All crates remain pure-Rust/NDK-friendly with minimal binary bloat and zero OpenSSL cross-compile issues.

## ADR-006: Equivalence Bar & Code Quality Standards
Status: accepted (2026-11-24)
Context: Ported units must behave identically to Java on edge cases, including UTF-16 string offsets, ASCII vs Unicode whitespace/trimming, and error paths.
Decision: Require exact N/N `rust-anything diff` pass for every bridged unit, UTF-16 offset parity via `src/utf16.rs`, Java `String.trim()` semantics (`<= '\u{0020}'`) where Java trims, `Err("ExceptionName: message")` for thrown Java exceptions, and zero `unsafe` (unless isolated with a `// SAFETY:` comment).
Consequences: `rust-anything gate` (fmt, clippy `-D warnings`, cargo test, error-path coverage, line-budget check) is the mandatory definition of done for every unit.

## ADR-007: Per-Wave Checkpoints & Kill Switches
Status: accepted (2026-11-24)
Context: Incremental migration across 19 Java packages (~31.7k LOC) must keep the APK buildable and `tests/run-reliability.ps1` green at every stage.
Decision: Execute the port in Waves 0–6, stopping at the end of each Wave to report `gate`, `diff`, `bench`, `.so` builds, `.\tests\run-reliability.ps1`, and `.\build.ps1` APK verification. Maintain `RUST_ANYTHING_UNIT_<NAME>=original` kill switches during transition until Wave 6 `app lift`.
Consequences: No Wave advances without explicit user approval after checkpoint verification.

## ADR-008: Unified `libaissistant_core.so` JNI Cutover & Live Runtime Verification
Status: accepted (2026-11-24)
Context: Per-crate JNI libraries across 28 crates duplicated the Rust standard library, `serde_json`, `regex`, and `jni` 28 times (56 `.so` files, `87.5 MB` APK), and Java callers in `app-src/src/` needed live runtime wiring to invoke Rust rather than standalone generated `*Native.java` files. Furthermore, `rust-anything enable` only targets TS/JS and Python.
Decision: Combine all 28 gated `*-rs` crates as `rlib` dependencies into a single unified JNI crate (`rust/aissistant-core` -> `libaissistant_core.so` for Android `arm64-v8a` & `armeabi-v7a`, and `aissistant_core.dll` for host JVM tests), exposed through `app-src/src/rustanything/AissistantCoreNative.java`. Provide typed zero-JSON JNI fast-paths (`looksLikeRefusal`, `hideSelfOverlays`, `providerKey`, `relativeLuminance`, `contrastRatio`, `isWcagAaCompliant`), lone-surrogate safe fallback detection (`canUseNative`), strict verification counters (`nativeCrateCount`, `nativeCallCount`), emergency disable switch (`aissistant.rust.disable` / `AISSISTANT_RUST_DISABLE`), and fail-fast enforcement (`aissistant.rust.require=true`). Keep Java fallback bodies intact below the native guard to preserve `AgentReliabilityTest` source invariants and desktop/device resilience.
Consequences: APK native payload shrinks from 56 `.so` files to 2 unified `.so` files (`lib/arm64-v8a/libaissistant_core.so` and `lib/armeabi-v7a/libaissistant_core.so`), live JNI execution is provably verified for all 28/28 crates via `RustCoreCutoverTest`, and all 30 reliability tests pass in both Rust-live and Java-fallback modes while keeping `app-src/assets/agent/` byte-for-byte untouched.

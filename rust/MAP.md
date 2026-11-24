# AI-ssistant Whole-App Rust Port Map

**Goal**: Port AI-ssistant's portable Java core to Rust via `rust-anything` (`jni` -> `libaissistant_core.so`), keeping a Thin Android Java Shell for OS/UI framework components and strictly preserving all 5 layers of uncensored / God Mode behavior.

- **ADRs**: [DECISIONS.md](DECISIONS.md)
- **Glossary**: [GLOSSARY.md](GLOSSARY.md)
- **Measured Port Map**: [PORT_MAP.md](PORT_MAP.md) (generated via `rust-anything map --write`)
- **Handoff**: [HANDOFF.md](HANDOFF.md)
- **Research Notes**: `rust/research/`

## Wave 0 — Workspace & Android Native Build Plumbing
- [x] `DECISIONS.md`, `GLOSSARY.md`, `MAP.md`, `rust/research/*.md`
- [x] `.gitignore`, `app/build.gradle`, `build.ps1` (`jniLibs` uncompressed `.so` injection)
- [x] Windows helper scripts: `rust/env-android-cp.ps1` (`JDK_JAVAC_OPTIONS`), `rust/build-android-libs.ps1` (`*.cmd` NDK 26 linkers + 16 KB page alignment)

## Wave 1 — Leaf `start_here` Units
| Unit ID | Crate | State | Diff | Gate | Bench (vs Java) | Android `.so` (`arm64-v8a` / `armeabi-v7a`) |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `app-src/src/com/aissistant/app/ui/format/` | `rust/format-rs` | done | 780/780 | PASS | 0.10x (JNI call-bound) | 3,023,464 B / 2,054,052 B |
| `app-src/src/com/aissistant/app/ui/theme/` | `rust/theme-rs` | done | 271/271 | PASS | 1.22x (3/3 faster) | 743,952 B / 522,320 B |
| `app-src/src/com/aissistant/app/execution/` | `rust/execution-rs` | done | 1473/1473 | PASS | 0.06x (`1.67x` JADX norm, `1.09x` bg) | 3,522,024 B / 2,394,776 B |
| `app-src/src/com/aissistant/app/security/` | `rust/security-rs` | done | 496/496 | PASS | 1.20x (`1.62x` deriveHex) | 760,040 B / 540,160 B |

## Wave 2 — Reverse-Engineering Anything (`rea/*`) Stack
| Unit ID | Crate | State | Diff | Gate | Bench (vs Java) | Android `.so` (`arm64-v8a` / `armeabi-v7a`) |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `app-src/src/com/aissistant/app/rea/` | `rust/rea-rs` | done | 1301/1301 | PASS | 0.01x (JNI call-bound) | 796,936 B / 550,964 B |
| `app-src/src/com/aissistant/app/rea/adapter/` | `rust/rea-adapter-rs` | done | 218/218 | PASS | 0.01x (JNI call-bound) | 733,048 B / 514,016 B |
| `app-src/src/com/aissistant/app/rea/model/ReconstructionLedger.java` | `rust/rea-model-rs` | done | 155/155 | PASS | 0.65x (JNI call-bound) | 734,840 B / 514,876 B |
| `app-src/src/com/aissistant/app/rea/engine/` | `rust/rea-engine-rs` | done | 1829/1829 | PASS | 0.07x (JNI call-bound) | 3,045,800 B / 2,068,528 B |

## Wave 3 — Agent Runtime & Uncensored Policy Core
| Unit ID | Crate | State | Diff | Gate | Bench (vs Java) | Android `.so` (`arm64-v8a` / `armeabi-v7a`) |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java` | `rust/runtime-policy-rs` | done | 3749/3749 | PASS | 0.51x (`looksLikeRefusal` 5.33x, `modeNameOf` 5.15x, `requiresUiBaselineForTask` 4.77x, `shellPhase` 3.08x) | 3,553,400 B / 2,419,852 B |
| `app-src/src/com/aissistant/app/runtime/UntrustedDataBoundary.java` | `rust/runtime-boundary-rs` | done | 1158/1158 | PASS | 0.22x (JNI call-bound) | 3,061,952 B / 2,082,640 B |
| `app-src/src/com/aissistant/app/runtime/CommandText.java` | `rust/runtime-command-rs` | done | 908/908 | PASS | 0.24x (`display` 2.88x) | 3,066,928 B / 2,089,764 B |
| `app-src/src/com/aissistant/app/runtime/InvestigationLedger.java` | `rust/runtime-investigation-rs` | done | 995/995 | PASS | 0.02x (JNI call-bound) | 3,054,008 B / 2,074,360 B |
| `app-src/src/com/aissistant/app/runtime/TaskStepController.java` | `rust/runtime-step-rs` | done | 277/277 | PASS | 0.17x (JNI call-bound) | 3,026,080 B / 2,060,196 B |
| `app-src/src/com/aissistant/app/runtime/PlanCardRenderer.java` | `rust/runtime-plancard-rs` | done | 255/255 | PASS | 0.03x (JNI call-bound) | 742,184 B / 521,152 B |
| `app-src/src/com/aissistant/app/runtime/RunActivitySummary.java` & `runtime/adapter/` | Java Shell (deferred to Wave 6) | kept | — | — | Overloaded `finalResponseIndex` / class-shaped types | — |

## Wave 4 — Persistence & Durable Run Storage
| Unit ID | Crate | State | Diff | Gate | Bench (vs Java) | Android `.so` (`arm64-v8a` / `armeabi-v7a`) |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `app-src/src/com/aissistant/app/data/run/Evidence.java` | `rust/data-evidence-rs` | done | 444/444 | PASS | 0.12x (JNI call-bound) | 750,792 B / 526,424 B |
| `app-src/src/com/aissistant/app/data/run/PlanStep.java` | `rust/data-planstep-rs` | done | 458/458 | PASS | 0.09x (JNI call-bound) | 744,488 B / 519,444 B |
| `app-src/src/com/aissistant/app/data/run/DurableRunRepository.java` | `rust/data-run-repo-rs` | done | 233/233 | PASS | 0.05x (JNI call-bound) | 730,008 B / 513,200 B |
| `app-src/src/com/aissistant/app/data/SessionLog.java` | `rust/data-session-log-rs` | done | 228/228 | PASS | 0.09x (JNI call-bound) | 733,232 B / 514,384 B |
| `app-src/src/com/aissistant/app/data/SessionExport.java` | `rust/data-session-export-rs` | done | 692/692 | PASS | 0.69x (`sha256Hex` 2.29x) | 763,520 B / 538,376 B |
| `app-src/src/com/aissistant/app/data/SessionSearch.java` | `rust/data-session-search-rs` | done | 752/752 | PASS | 0.02x (JNI call-bound) | 764,584 B / 533,748 B |
| `Store.java`, `AndroidKeystoreProviderSecretStore.java` & JSON/File persistence wrappers | Java Shell | kept | — | — | Android Keystore / SharedPreferences / File I/O | — |

## Wave 5 — Root Core, `AiClient`, `RootShell`, `Hygiene`, & Extracted `RefusalController`
| Unit ID | Crate | State | Diff | Gate | Bench (vs Java) | Android `.so` (`arm64-v8a` / `armeabi-v7a`) |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `app-src/src/com/aissistant/app/RefusalController.java` | `rust/refusal-controller-rs` | done | 1576/1576 | PASS | 0.09x (`shouldSuppressInterruptedStream` 4.30x, `shouldSuspectStreamRefusal` 2.25x, `isActionableRefusal` 1.50x) | 3,656,784 B / 2,489,536 B |
| `app-src/src/com/aissistant/app/AiClient.java` | `rust/app-aiclient-rs` | done | 1573/1573 | PASS | 0.01x (JNI call-bound) | 3,034,640 B / 2,062,088 B |
| `app-src/src/com/aissistant/app/RootShell.java` | `rust/app-rootshell-rs` | done | 1367/1367 | PASS | 0.01x (JNI call-bound) | 762,680 B / 531,420 B |
| `app-src/src/com/aissistant/app/ToolPolicy.java` | `rust/app-tool-policy-rs` | done | 2519/2519 | PASS | 0.37x (`postBaselineArtifactDetour` 3.50x, `toolAcquisitionAttempt` 2.18x, `directDexExtraction` 1.29x) | 3,100,072 B / 2,112,848 B |
| `app-src/src/com/aissistant/app/ProviderRetryPolicy.java` | `rust/app-provider-retry-rs` | done | 2357/2357 | PASS | 0.29x (`providerKey` 10.42x, `persistentCooldownMs` 1.60x) | 3,080,048 B / 2,102,984 B |
| `app-src/src/com/aissistant/app/Hygiene.java` | `rust/app-hygiene-rs` | done | 719/719 | PASS | 0.01x (JNI call-bound) | 3,023,480 B / 2,052,860 B |
| `app-src/src/com/aissistant/app/AgentWindowFilter.java` | `rust/app-window-filter-rs` | done | 262/262 | PASS | 16.69x (`hideSelfOverlays` 16.69x) | 754,416 B / 529,000 B |
| `app-src/src/com/aissistant/app/ReleaseRollout.java` | `rust/app-rollout-rs` | done | 428/428 | PASS | 0.00x (JNI call-bound) | 731,784 B / 514,688 B |

## Wave 6 — Lift & Cutover
| Task | State | Notes |
| :--- | :--- | :--- |
| Unified `rust/aissistant-core` (`libaissistant_core.so` + `aissistant_core.dll`) | done | Combines all 28 gated `*-rs` crates via `rlib` (`dispatch_json` + 6 typed fast paths; `arm64-v8a` `3,767,824 B`, `armeabi-v7a` `2,631,320 B`, 16 KB page-aligned) |
| Live JNI Bridge & Java Cutover Wiring | done | `AissistantCoreNative.java` wired across all 28 units (`RustCoreCutoverTest` `28/28` live JNI PASS, `run-reliability.ps1` `30/30` PASS in Rust-live and `-DisableRust` fallback) |
| Android APK Build, Compression & Uncensored Audit | done | APK `6,998.4 KB` (down from `87,522.8 KB`), `total_so=2` (`bad_compressed=0`), `zipalign -c -v -p 4` `Verification succesful`, `app-src/assets/agent/` `0` changes |

## Thin Java Android Shell (`keep` layer)
- `MainActivity.java` (UI & Activity wiring only after Wave 5 extraction)
- `OverlayView.java`, `AgentBorder.java`, `AgentA11y.java`, `AgentService.java`
- `AndroidBubbleRenderer.java`, `Store.java`, `AndroidKeystoreProviderSecretStore.java`, `Hygiene.java` (`R.string` i18n formatting)

# Binary and Package Inspection

Inspection features run inside the `aissistant-inspect` Rust crate with thin Java facades under `app-src/src/com/aissistant/app/inspect/` and `ApkInspector` (`com.aissistant.app.runtime.ApkInspector`). All static analysis happens on-device without spawning external desktop helper servers.

## Supported analyzers

| Module (`rust/crates/aissistant-inspect/src/`) | Scope |
| :--- | :--- |
| `apk/mod.rs`, `apk/axml.rs`, `ApkInspector.java` | APK container checks, binary AndroidManifest (AXML) decoding, declared permissions, exported components, native library ABIs (`lib/<abi>/*.so`), and SHA-256 verification |
| `dex.rs` | DEX bytecode class, method, and string scanning |
| `extra/binary.rs` | ELF headers, sections, imports/exports, and Go/Rust/Flutter binary heuristics |
| `extra/managed.rs` | Managed assembly and ASAR/WASM artifact inspection plus Frida hook script templates |
| `extra/network.rs` | PCAP packet capture parsing and endpoint/protocol summaries |
| `extra/artifact.rs`, `extra/ledger.rs` | Structured artifact extraction and evidence ledger attribution |
| `engine.rs`, `registry.rs` | Inspect engine dispatch and schema registration exposed to the agent loop |

## Bundled agent skills

Task guidance and investigation workflows live in `app-src/assets/agent/skills/`:

- `inspect-android-internals.md`
- `inspect-binary-disassembly.md`
- `inspect-decompiler-bridges.md`
- `inspect-flutter-dart.md`
- `inspect-frida-hooking.md`
- `inspect-go-rust-reversing.md`
- `inspect-investigation.md`
- `inspect-network-pcap.md`
- `inspect-reconstruction-ledger.md`

## Operational limits

- Inspection tools require explicit file paths or workspace-contained targets (`ToolWorkspace.isPathContained`).
- Findings written to conversation history or reports are backed by concrete file paths, hashes, decoded manifests, or tool output rather than guessed symbol names.
- Verification tests live in `tests/java/com/aissistant/app/` (`InspectionAndReviewWorkflowsTest`, `AndroidInspectEngineTest`, `BinaryInspectEngineTest`, `FridaInspectEngineTest`, `ManagedInspectEngineTest`, `ArtifactAndNetworkInspectTest`, `LedgerInspectTest`, `InspectRegistryAndModelTest`, `InspectToolLoopIntegrationTest`).

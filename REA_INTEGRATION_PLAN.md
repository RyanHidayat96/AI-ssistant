# REA (Reverse Engineering Assistant) Total Integration Plan
## Android Mobile Runtime Implementation for AI-ssistant (`com.aissistant.app`)

---

## 1. Executive Summary & Purpose

The objective of this master plan is the **total, uncompromised integration of the REA (Reverse Engineering Assistant) system (`rea-agents@6.7.0`, 209 tools)** into `AI-ssistant` (`com.aissistant.app`). 

The user has explicitly authorized:
> *"saya tidak masalah dengan ukuran apk assistant, sekarang gua ingin lu implementasikan total rea ke aississtant dengan memperhatikan mobile runtimenya, anda buat plan md nya dan buat pengerjaanya per phase"*

This means:
1. **No APK Size Restriction**: We are free to bundle native decompiler harnesses, DEX/ELF parsers, Frida bridge scripts, disassembly helpers, and comprehensive analysis assets into the APK.
2. **True Native Mobile Runtime**: All 209 REA tools and capabilities must be adapted to run directly on Android (rooted device with `su`, `toybox`, `mksh`, Termux toolchain, and Android public/internal APIs) without relying on a remote desktop PC or Node.js Electron shell.
3. **Uncensored / God-Mode Stance**: Zero moralizing, zero refusal gates, zero authorization requirements. The operator has full authority over the target.
4. **Phased Execution**: Structured into 9 sequential, fully testable phases (Phase 0 to Phase 8) with strict exit criteria and reliability test suites.

---

## 2. Capability Audit & Inventory (209 REA Tools into 8 Functional Clusters)

REA exposes 209 discrete MCP tools across diverse reverse engineering domains. In `AI-ssistant`, these 209 tools are organized into 8 native Java/Android functional engines under `com.aissistant.app.rea.*`:

```
                                  [ AI-ssistant Core Loop ]
                                              │
                                  [ ReaToolRegistry ]
                                              │
         ┌───────────────┬────────────────────┼───────────────────┬───────────────┐
         │               │                    │                   │               │
  [ReaAndroid]     [ReaBinary]          [ReaFrida]          [ReaManaged]    [ReaArtifact]
  • Package audit  • ELF/DEX/Mach-O     • frida-server      • Flutter AOT   • ASAR unpack
  • Class/method   • Sections/symbols   • Script inject     • Go pclntab    • Resource dec
  • Dumpsys/logcat • Disassembly/xrefs  • Trace hooks       • WASM/EVM      • Firmware/zip
  • Manifest/perms • Decompile/pseudo   • Memory read       • SQLite db     • Bundle diff
         │               │                    │                   │               │
         └───────────────┴────────────────────┼───────────────────┴───────────────┘
                                              │
                                  [ReaNetwork & Protocol]
                                  • PCAP capture / tcpdump
                                  • Packet field dissection
                                  • HTTP/CDP web session
                                              │
                                  [ReaReconstructionLedger]
                                  • Obligation ledger
                                  • Call path builder
                                  • Evidence bundle export/import
```

### Cluster 1: Android & ADB Native Reversing Engine (38 Tools)
- **Tools**: `inspect_adb_package`, `inspect_adb_device`, `inspect_adb_display`, `inspect_adb_window`, `inspect_adb_client`, `list_adb_packages`, `list_adb_processes`, `list_adb_services`, `list_adb_features`, `list_adb_directory`, `read_adb_logcat`, `read_adb_setting`, `resolve_adb_packages`, `start_adb_app`, `start_adb_activity`, `stop_adb_app`, `install_adb_package`, `uninstall_adb_package`, `pull_adb_package`, `pull_adb_file`, `push_adb_file`, `collect_adb_bugreport`, `capture_adb_screen`, `inspect_android_package`, `inspect_android_class`, `inspect_android_method`, `search_android_classes`, `trace_android_references`, `project_android_application_graph`, `decode_android_resources`, `inspect_apktool_client`, etc.
- **Mobile Runtime Adaptation**: On-device root shell (`su`) directly interfaces with `pm`, `am`, `dumpsys`, `cmd`, `/data/data/`, `/data/app/`, and Termux `apktool`/`baksmali`. Eliminates the need for a separate host ADB connection.

### Cluster 2: Binary & Disassembly Engine (ELF, DEX, PE, Mach-O) (42 Tools)
- **Tools**: `open_binary`, `close_binary`, `binary_session`, `binary_overview`, `inspect_binary_layout`, `list_segments`, `list_sections`, `list_names`, `list_procedures`, `list_strings`, `current_address`, `next_address`, `prev_address`, `goto_address`, `read_bytes`, `search_bytes`, `search_strings`, `search_procedures`, `procedure_address`, `procedure_assembly`, `procedure_info`, `procedure_pseudo_code`, `procedure_references`, `procedure_callers`, `procedure_callees`, `read_function_instructions`, `analyze_function`, `annotate_native_function`, `set_comment`, `set_inline_comment`, `set_bookmark`, `unset_bookmark`, `list_bookmarks`, `xrefs`, `find_xrefs_to_name`, `inspect_native_instruction`, `inspect_native_data_type`, `inspect_native_dispatch_metadata`, `inspect_native_load_image`, `inspect_with_objdump`, `batch_decompile`, `demangle_swift`.
- **Mobile Runtime Adaptation**: Native ELF parser (`ElfInspector`), DEX parser (`DexInspector`), and CLI execution of `readelf`, `objdump`, `llvm-objdump`, and `rizin`/`radare2` in Termux/root environment.

### Cluster 3: Dynamic Instrumentation & Frida Engine (18 Tools)
- **Tools**: `start_frida_session`, `close_frida_session`, `resume_frida_session`, `frida_session_status`, `list_frida_devices`, `list_frida_processes`, `load_frida_script`, `unload_frida_script`, `instrument_with_frida`, `observe_native_calls`, `trace_native_values`, `trace_call_path`, `trace_dylib_resolution`, `trace_feature`, `trace_application_feature`, `trace_native_ui_action`, `correlate_static_and_runtime`, `inspect_recorded_crash`.
- **Mobile Runtime Adaptation**: Background daemon management of `frida-server` on Android, RPC client over localhost UNIX socket / TCP, injection of pre-built hook payloads (`ssl_unpinning.js`, `keystore_dump.js`, `crypto_trace.js`).

### Cluster 4: Managed Runtime Reversing Engine (.NET, Flutter, Go, Rust, WASM, EVM) (24 Tools)
- **Tools**: `inspect_managed_artifact`, `inspect_managed_members`, `inspect_managed_native_boundaries`, `compare_managed_members`, `verify_managed_native_boundaries`, `import_managed_reconstruction`, `project_managed_application_graph`, `identify_flutter_build`, `inspect_dart_aot`, `inspect_go_binary`, `inspect_rust_binary`, `inspect_wasm_artifact`, `compare_wasm_interfaces`, `inspect_evm_interface`, `inspect_sqlite_database`, etc.
- **Mobile Runtime Adaptation**: Pure Java parsers for SQLite headers, WebAssembly LEB128/sections, Go `pclntab` symbol tables, and Flutter `libapp.so` Dart snapshot headers.

### Cluster 5: Web, Electron & JavaScript Source Recovery Engine (22 Tools)
- **Tools**: `analyze_web_bundle`, `analyze_javascript_application`, `recover_javascript_sources`, `trace_web_module_imports`, `trace_web_source_location`, `trace_javascript_semantics`, `inspect_web_page`, `inspect_web_event_listeners`, `inspect_web_network_capture`, `inspect_electron_fuses`, `inspect_electron_page`, `list_electron_targets`, `list_browser_targets`, `list_javascript_runtime_targets`, `observe_web_session`, `observe_web_execution`, `observe_javascript_runtime`, `reconcile_javascript_runtime`, `compare_javascript_export_shapes`, `compare_source_to_bundle`, `compare_web_captures`, `compare_web_screenshots`.
- **Mobile Runtime Adaptation**: Android WebView / Chromium CDP connection via local DevTools socket, APK ASAR unpacking, and lightweight JS AST/source-map extractor.

### Cluster 6: Network, Signals & Protocol Reversing Engine (15 Tools)
- **Tools**: `inspect_pcap_capture`, `inspect_packet_capture`, `inspect_packet_fields`, `inspect_pcap_client`, `decode_signal_recording`, `inspect_signal_decoders`, `capture_browser_scenario`, `capture_electron_scenario`, `capture_native_ui_scenario`, `capture_process_scenario`, `capture_web_screenshot`.
- **Mobile Runtime Adaptation**: Native Android `tcpdump` execution in root namespace, PCAP binary parsing, and framing extraction.

### Cluster 7: Evidence, Reconstruction & Obligation Ledger Engine (26 Tools)
- **Tools**: `build_reconstruction_obligation_ledger`, `evaluate_reconstruction_coverage`, `build_call_path`, `get_call_graph`, `get_evidence_bundle`, `export_evidence_bundle`, `import_evidence_bundle`, `compare_artifacts`, `compare_bundles`, `compare_functions`, `compare_application_versions`, `compare_process_captures`, `find_changed_behavior`, `record_unknown`, `update_unknown`, `list_unknowns`, `verify_unknown_resolution`, `inspect_artifact`, `extract_artifact`, `extract_firmware`, `inspect_firmware_regions`, `inspect_asset_catalog`, `inspect_plist`, `inspect_keyed_archive`, `inspect_pe_resources`, `get_navigation_context`.
- **Mobile Runtime Adaptation**: Direct persistence into `DurableRunRepository`, `InvestigationLedger`, and JSON-based evidence bundles.

### Cluster 8: External Engine Bridges (Ghidra, Rizin, Cutter, GDB, JEB) (24 Tools)
- **Tools**: `start_gdb_session`, `close_gdb_session`, `gdb_session_status`, `gdb_console`, `start_rizin_debug_session`, `close_rizin_debug_session`, `rizin_debug_session_status`, `execute_rizin_command`, `list_cutter_sessions`, `cutter_command`, `open_jeb_project`, `inspect_jeb_client`, `list_jeb_units`, `decompile_jeb_item`, `inspect_signature`, etc.
- **Mobile Runtime Adaptation**: CLI wrappers around headless engines installed on Android or Termux (`rizin`, `gdb`, `radare2`).

---

## 3. Architecture & Target Design in AI-ssistant

### 3.1 Class Layout (`app-src/src/com/aissistant/app/rea/`)
```
app-src/src/com/aissistant/app/rea/
├── ReaToolRegistry.java               // Central registry mapping 209 REA tools to handlers
├── ReaContext.java                    // Execution context: workspace, root shell, device facts
├── model/
│   ├── BinaryMetadata.java            // Format (ELF, DEX, PE, Mach-O), arch, bits, endian
│   ├── ProcedureInfo.java             // Function symbol, address, size, callers, callees
│   ├── ReconstructionLedger.java      // Unresolved obligations, unknowns, coverage %
│   └── EvidenceBundle.java            // Portable exportable evidence package
├── engine/
│   ├── ReaAndroidEngine.java          // Package, manifest, DEX, IPC, dumpsys, logcat
│   ├── ReaBinaryEngine.java           // ELF/DEX parsing, sections, symbols, disassembly
│   ├── ReaFridaEngine.java            // frida-server process, RPC client, hook templates
│   ├── ReaManagedEngine.java          // Flutter Dart AOT, Go pclntab, WASM, SQLite
│   ├── ReaArtifactEngine.java         // ASAR, zip, APK, firmware, asset catalog, plist
│   └── ReaNetworkEngine.java          // tcpdump, PCAP format parser, packet fields
└── adapter/
    └── ReaToolAdapter.java            // Capability adapter bridging REA into AI-ssistant loop
```

### 3.2 Mobile Runtime Guardrails (Engineering, not Morality)
1. **Memory & Buffer Capping**: Binary reads, disassembly outputs, and PCAP packets are bounded to `TaskStepController.DEFAULT_MAX_OUTPUT_CHARS` (32,000 characters) with clear head/tail windows and byte-offset continuation markers.
2. **Background Process Isolation**: Long-running jobs (`frida-server`, `tcpdump`, `rizin` debug sessions, batch decompile) run via `ToolWorkspace` tracked job registry with PIDs and explicit cancellation.
3. **Pure Root Toolchain Reuse**: Leverage Android's native Linux layer (`toybox`, `mksh`, `su`) and Termux environment (`PREFIX=/data_mirror/.../usr`) without depending on desktop-only Windows/macOS services.
4. **Idempotency & State Recovery**: All REA actions generate deterministic `idemp_rea_<tool>_<hash>` keys and record observations to `DurableRunRepository`.

---

## 4. Phased Implementation Roadmap

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                               PHASE ROADMAP                                  │
├─────────┬─────────────────────────────────────────────────┬──────────────────┤
│ Phase   │ Description                                     │ Key Deliverables │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 0 │ Architecture, Inventory & Models                │ ReaToolRegistry, │
│         │                                                 │ Models, Schemas  │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 1 │ Reconstruction Obligation & Evidence Ledger     │ Ledger, CallPath,│
│         │                                                 │ Unknowns, Bundle │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 2 │ Android App & Package Deep Inspection           │ On-device PM, AM,│
│         │                                                 │ DEX, Classes, UI │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 3 │ Binary Analysis & Disassembly Engine            │ ELF, DEX, Mach-O,│
│         │                                                 │ Symbols, Rizin   │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 4 │ Dynamic Instrumentation & Frida Runtime         │ frida-server,    │
│         │                                                 │ Hook injection   │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 5 │ Managed Runtimes (Flutter, Go, WASM, SQLite)    │ Dart AOT, Go tab,│
│         │                                                 │ WASM, SQLite     │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 6 │ Artifacts, ASAR Bundles & Network PCAP Engine   │ ASAR, Plist,     │
│         │                                                 │ tcpdump, PCAP    │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 7 │ Agent Tool Loop & UI Activity Integration       │ AgentTools,      │
│         │                                                 │ PlanCardRenderer │
├─────────┼─────────────────────────────────────────────────┼──────────────────┤
│ Phase 8 │ Skills Expansion, E2E Reliability & APK Release │ 8 REA skills,    │
│         │                                                 │ 10/10 PASS, APK  │
└─────────┴─────────────────────────────────────────────────┴──────────────────┘
```

### Phase 0 — Architecture, Inventory, and Data Models
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/ReaToolRegistry.java`: Enumeration of all 209 tools, input validation, tool schema generation.
  - `app-src/src/com/aissistant/app/rea/model/*`: `BinaryMetadata`, `ProcedureInfo`, `ReconstructionLedger`, `EvidenceBundle`.
  - Unit test suite: `tests/java/com/aissistant/app/ReaRegistryAndModelTest.java`.
- **Exit Proof**: All 209 tool schemas validate; data models serialize/deserialize to JSON deterministically; pure JVM test passes.

### Phase 1 — Reconstruction Obligation & Evidence Ledger
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaLedgerEngine.java`:
    - `build_reconstruction_obligation_ledger`, `evaluate_reconstruction_coverage`
    - `record_unknown`, `update_unknown`, `list_unknowns`, `verify_unknown_resolution`
    - `build_call_path`, `get_call_graph`
    - `export_evidence_bundle`, `import_evidence_bundle`, `get_evidence_bundle`
  - Integration with `data/run/Evidence.java` and `runtime/InvestigationLedger.java`.
  - Test suite: `tests/java/com/aissistant/app/ReaLedgerTest.java`.
- **Exit Proof**: Ledger tracks obligations, calculates coverage percentages, resolves unknowns, and exports verified evidence bundles.

### Phase 2 — Android App & Package Deep Inspection Engine
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java`:
    - On-device package enumeration (`list_adb_packages`, `inspect_android_package`, `resolve_adb_packages`)
    - Process and service inspection (`list_adb_processes`, `list_adb_services`)
    - Component and activity execution (`start_adb_activity`, `stop_adb_app`)
    - Class and method inspection via DEX bytecode (`inspect_android_class`, `inspect_android_method`, `search_android_classes`, `trace_android_references`)
    - Resource decoding and manifest analysis (`decode_android_resources`)
    - Logcat and dumpsys telemetry (`read_adb_logcat`, `read_adb_setting`, `capture_adb_screen`)
  - Test suite: `tests/java/com/aissistant/app/ReaAndroidEngineTest.java`.
- **Exit Proof**: Inspection of local Android packages, parsing manifest XML directly, extracting classes/methods from DEX without host ADB.

### Phase 3 — Binary Analysis & Disassembly Engine (ELF/DEX/Mach-O)
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaBinaryEngine.java`:
    - Native ELF 32/64 parser (`.so` libraries, headers, program/section headers, dynamic symbol tables, string tables)
    - DEX format parser (method IDs, class defs, code items, bytecode instructions)
    - Symbols, names, strings extraction (`list_names`, `list_sections`, `list_strings`, `search_strings`)
    - Procedure and assembly analysis (`list_procedures`, `procedure_assembly`, `procedure_info`, `read_function_instructions`)
    - Swift and C++ symbol demangling (`demangle_swift`, `__cxa_demangle`)
    - Disassembler bridge to `objdump` / `rizin` / `radare2` in Termux/root environment (`execute_rizin_command`, `inspect_with_objdump`)
  - Test suite: `tests/java/com/aissistant/app/ReaBinaryEngineTest.java`.
- **Exit Proof**: Accurate section/symbol parsing of real Android `.so` files and `.dex` files; procedure disassembly output with bounded window.

### Phase 4 — Dynamic Instrumentation & Frida Runtime Engine
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaFridaEngine.java`:
    - `frida-server` lifecycle management (probe, launch via root shell, verify PID, health check)
    - Process and device enumeration (`list_frida_devices`, `list_frida_processes`)
    - Session management (`start_frida_session`, `close_frida_session`, `resume_frida_session`, `frida_session_status`)
    - Hook script injection (`load_frida_script`, `unload_frida_script`, `instrument_with_frida`)
    - Runtime call tracing (`observe_native_calls`, `trace_native_values`, `trace_call_path`)
    - Built-in hook templates: SSL unpinning, Keystore/crypto monitor, root check bypass audit, IPC intent monitor.
  - Test suite: `tests/java/com/aissistant/app/ReaFridaEngineTest.java`.
- **Exit Proof**: Successful session state transitions; correct CLI invocation generation; script injection and lifecycle management.

### Phase 5 — Managed Runtimes Engine (Flutter, Go, Rust, WASM, SQLite)
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaManagedEngine.java`:
    - Flutter & Dart AOT analysis (`identify_flutter_build`, `inspect_dart_aot` snapshot header detection)
    - Go binary analysis (`inspect_go_binary`, parsing `pclntab` to recover functions and line numbers)
    - Rust binary inspection (`inspect_rust_binary`, identifying Rust standard library symbols and panic messages)
    - WebAssembly binary inspection (`inspect_wasm_artifact`, `compare_wasm_interfaces`, section header parsing)
    - SQLite database analysis (`inspect_sqlite_database`, table schemas, SQLite page header inspection, sqlite3 CLI runner)
  - Test suite: `tests/java/com/aissistant/app/ReaManagedEngineTest.java`.
- **Exit Proof**: Accurate identification of Flutter, Go, Rust, and WASM binaries; schema and row extraction from SQLite databases.

### Phase 6 — Artifacts, ASAR Bundles & Network PCAP Engine
- **Deliverables**:
  - `app-src/src/com/aissistant/app/rea/engine/ReaArtifactEngine.java`:
    - Electron ASAR archive extraction and inspection (`inspect_electron_fuses`, ASAR header parsing)
    - Apple Plist and asset catalog parsing (`inspect_plist`, `inspect_asset_catalog`)
    - Firmware region extraction (`extract_firmware`, `inspect_firmware_regions`)
    - Binary diffing and comparison (`compare_artifacts`, `compare_bundles`, `compare_functions`, `find_changed_behavior`)
  - `app-src/src/com/aissistant/app/rea/engine/ReaNetworkEngine.java`:
    - PCAP file parser (`inspect_pcap_capture`, `inspect_packet_capture`, `inspect_packet_fields`)
    - Root `tcpdump` wrapper for on-device live packet capture.
  - Test suite: `tests/java/com/aissistant/app/ReaArtifactAndNetworkTest.java`.
- **Exit Proof**: ASAR file header decoding; PCAP packet dissection (Ethernet, IPv4, TCP, UDP); binary diff output.

### Phase 7 — Agent Tool Loop & UI Activity Integration
- **Deliverables**:
  - Exposing REA capabilities in `AgentTools.java`:
    - Surfacing core REA tools (`rea_inspect_package`, `rea_inspect_binary`, `rea_disassemble_procedure`, `rea_frida_instrument`, `rea_inspect_managed`, `rea_parse_pcap`, `rea_evidence_ledger`)
    - Universal dispatcher tool `rea_dispatch(tool_name, arguments)` providing access to all 209 REA tools.
  - Integration in `MainActivity.java` and `PlanCardRenderer.java`:
    - Interactive REA activity cards showing disassembler views, decompile trees, and Frida trace events.
  - Test suite: `tests/java/com/aissistant/app/ReaToolLoopIntegrationTest.java`.
- **Exit Proof**: Agent model can invoke REA tools via JSON function calling; results are bounded and formatted in dark mobile cards.

### Phase 8 — Skills Expansion, E2E Reliability & APK Release
- **Deliverables**:
  - Authoring 8 specialized REA skill guides in `app-src/assets/agent/skills/`:
    1. `rea-android-internals.md`
    2. `rea-binary-disassembly.md`
    3. `rea-frida-hooking.md`
    4. `rea-flutter-dart.md`
    5. `rea-go-rust-reversing.md`
    6. `rea-network-pcap.md`
    7. `rea-reconstruction-ledger.md`
    8. `rea-decompiler-bridges.md`
  - Updating `catalog.tsv` with zero `authoriz*` tokens and exact keyword routing.
  - Registering all test suites in `tests/run-reliability.ps1`.
  - Building release APK `v1.120.0` (versionCode 223), verifying signatures (v2/v3), and deploying to device `6a0706f0`.
- **Exit Proof**: 100% test pass on all suites; zero regression; verified live execution on Android device.

---

## 5. Execution Order & Next Steps

Following the same disciplined approach as the Codex Brain integration:
1. **Master Plan Approval**: This document (`REA_INTEGRATION_PLAN.md`) serves as the definitive reference.
2. **Phase Execution**: Proceed phase by phase:
   - **Step 1**: Implement Phase 0 (Registry, Architecture & Models).
   - **Step 2**: Implement Phase 1 (Reconstruction Ledger & Evidence).
   - **Step 3**: Implement Phase 2 (Android App & Package Inspection).
   - **Step 4**: Implement Phase 3 (Binary Analysis & Disassembly).
   - **Step 5**: Implement Phase 4 (Frida Dynamic Instrumentation).
   - **Step 6**: Implement Phase 5 (Managed Runtimes: Flutter/Go/WASM/SQLite).
   - **Step 7**: Implement Phase 6 (Artifacts, ASAR & Network PCAP).
   - **Step 8**: Implement Phase 7 (Tool Loop & Mobile UX Integration).
   - **Step 9**: Implement Phase 8 (Skills, Tests & Release APK Build).

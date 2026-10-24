# REA Flutter and Dart AOT Reverse Engineering

Use when reversing Flutter mobile applications, analyzing Dart AOT snapshot binaries (`libapp.so`), or extracting Flutter engine artifacts.

## Core Directives
1. Detect Flutter framework presence and Dart compilation type via `rea_dispatch` with `identify_flutter_build`.
2. Inspect Dart AOT snapshot structures in `libapp.so` using `inspect_dart_aot`.
3. Locate VM snapshot data, isolate snapshot data, and snapshot hash signatures.
4. Extract assets and kernel blobs from `flutter_assets/`.

## Analysis Procedures
- **Detect Flutter Framework**:
  Call `rea_dispatch` with `{"tool": "identify_flutter_build", "target": "<apk_path>"}` to verify presence of `libflutter.so`, `libapp.so`, and determine supported ABIs.
- **Inspect Dart AOT Snapshot**:
  Call `rea_dispatch` with `{"tool": "inspect_dart_aot", "target": "<libapp_path>"}` to scan for Dart VM snapshot symbols (`kDartVmSnapshotData`, `kDartVmSnapshotInstructions`).
- **Snapshot Symbol Discovery**:
  Extract snapshot hash from Dart AOT binary to determine exact Flutter engine version for Doldrums or Dart dumper compatibility.

## Evidence Output
Record Flutter engine version, snapshot hash, ABI architectures, and isolate entry points in the session evidence ledger.

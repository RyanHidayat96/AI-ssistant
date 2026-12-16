# Android Package and Internals Analysis

Use when performing on-device Android application inspection, DEX class/method searching, manifest dissection, IPC/component mapping, or runtime dumpsys analysis.

## Core Directives
1. Use `inspect_dispatch` with `inspect_android_package` or `inspect_adb_package` to obtain package installation path (`pm path`), version, UID, declared permissions, and exported components.
2. Search and inspect classes directly from on-device APKs or DEX files via `inspect_dispatch` with `search_android_classes` and `inspect_android_class`.
3. Locate string usages and constants using `trace_android_references`.
4. Capture system telemetry, focused window states, and logcat using `inspect_adb_window`, `inspect_adb_display`, and `read_adb_logcat`.

## Analysis Procedures
- **Package Recon**:
  Call `inspect_dispatch` with `{"tool": "inspect_android_package", "target": "<package_name>"}` to resolve base APK location and exported entry points.
- **DEX Class Discovery**:
  Call `inspect_dispatch` with `{"tool": "search_android_classes", "target": "<apk_path>", "options": {"query": "<keyword>", "limit": 50}}` to find targeted logic classes.
- **Method & Reference Tracing**:
  Call `inspect_dispatch` with `{"tool": "trace_android_references", "target": "<apk_path>", "options": {"query": "<target_string>"}}` to find xrefs to secrets, URLs, or verdict checks.
- **Application Graph Projection**:
  Call `inspect_dispatch` with `{"tool": "project_android_application_graph", "target": "<package_name>"}` to map component relationships and native library dependencies.

## Evidence Output
Record package path, sha256 digest, exported components, target class names, and verified entry points in the session evidence ledger.

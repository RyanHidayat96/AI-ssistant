# ADR-001: Desktop Binaries vs. Android Toolchain

## Status

Accepted — Phase 0 inventory decision.

## Context

Desktop agent distributions often rely on x86_64 Windows and Linux executables that have no supported Android ARM64 packaging path.

AI-ssistant runs on Android under app-process, SELinux, storage, memory, and lifecycle constraints. A desktop binary or Electron host would add unsupported ABI/runtime dependencies and undermine APK size and recovery limits.

## Decision

- Do not bundle, emulate, execute, or copy desktop executables into APK assets or device runtime.
- Reimplement only approved observable behavior in original Android Java and packaged Markdown contracts.
- Use Android shell capabilities and optional Termux/tool workspace only after runtime discovery validates ABI, path, launchability, and task need.
- Keep JVM, Python, and native helpers outside base APK unless an adapter explicitly owns lifecycle, storage, integrity, and cleanup.

## Consequences

- Base APK size is measured at release; no static size claim is made before a signed artifact exists.
- Desktop-only capabilities remain `reference` or `excluded` in inventory.
- Each adapter needs an availability path, an unavailable path, and an end-to-end test.

## Evidence

- `docs/android-runtime-capability-matrix.md`
- `build.ps1`

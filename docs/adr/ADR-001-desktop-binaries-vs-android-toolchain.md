# ADR-001: Desktop Binaries vs. Android Toolchain

## Status

Accepted — Phase 0 inventory decision.

## Context

`docs/codex-brain-inventory.json` records native Windows and Linux executables in the local `codex-brain` snapshot. They target desktop/x86_64 environments and have no supported Android ARM64 packaging path. Their exact sizes and hashes are inventory data, not duplicated here.

AI-ssistant runs on Android under app-process, SELinux, storage, memory, and lifecycle constraints. A desktop binary or Electron host would add unsupported ABI/runtime dependencies and undermine APK size and recovery limits.

## Decision

- Do not bundle, emulate, execute, or copy desktop Codex executables into APK assets or device runtime.
- Reimplement only approved observable behavior in original Android Java and packaged Markdown contracts.
- Use Android shell capabilities and optional Termux/tool workspace only after runtime discovery validates ABI, path, launchability, and task need.
- Keep JVM, Python, and native helpers outside base APK unless an adapter explicitly owns lifecycle, storage, integrity, and cleanup.

## Consequences

- Base APK size is measured at release; no static size claim is made before a signed artifact exists.
- Desktop-only capabilities remain `reference` or `excluded` in inventory.
- Each adapter needs an availability path, an unavailable path, and an end-to-end test.

## Evidence

- `docs/codex-brain-inventory.json`
- `scripts/update-codex-brain-inventory.ps1`

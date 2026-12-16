# ADR-0009: Capability-Based Tool Adapters and Native Android Execution

## Status
Accepted — Implemented and verified in Phase 9.

## Context
Desktop tool ecosystems often rely on Node, Electron, and desktop automation runtimes. Bundling these runtimes into an Android APK is infeasible due to architecture incompatibility and APK size bloat.

## Decision
- Implement dynamic capability discovery via `DeviceCapabilities` (probing root shell, accessibility, browser CDP, network search, and native graphics).
- Adapt non-core plugins (`computer-use`, `browser`, `deep-research`, `visualize`) as lightweight `ToolAdapter` implementations using Android native APIs: Accessibility for UI input, lightweight CDP/intents for browser, keyless MCP for research, and VectorDrawable/SVG for visualization.
- Expose adapters through `CapabilityAdapterRegistry` only when device prerequisites are satisfied; reject unsupported invocations cleanly.

## Consequences
- Zero desktop Node/Electron/Playwright dependencies in APK.
- Clean capability-gated tool definitions.

## Evidence
- Unit test: `CapabilityAdaptersTest`

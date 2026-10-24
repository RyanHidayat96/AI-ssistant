# ADR-004: Desktop Office Runtimes vs. Optional Android File Adapters

## Status

Accepted — Phase 0 architecture decision.

## Context

The Codex snapshot contains document, PDF, presentation, and spreadsheet guidance. It does not justify bundling desktop Office, TeX, or converter runtimes into a mobile APK. These workflows vary by file format, architecture, installed tools, free storage, and device memory.

## Decision

- Keep document, PDF, presentation, spreadsheet, and visualization work optional adapters.
- Stage dependencies only in a bounded workspace or reusable verified tool cache after runtime capability discovery.
- Preserve source artifacts, hash generated outputs, and render or parse outputs where a verifier exists.
- Keep base APK independent from heavyweight desktop runtimes.

## Consequences

Availability is per adapter and device, never implied by a skill being listed. Unsupported formats produce a precise unavailable state with preserved task context.

## Evidence

- `docs/codex-brain-inventory.json`
- `docs/codex-brain-behavior-map.md`
- `app-src/src/com/aissistant/app/execution/ToolWorkspace.java`

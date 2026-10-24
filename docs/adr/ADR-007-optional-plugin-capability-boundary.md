# ADR-007: Optional Plugin Capability Boundary

## Status

Accepted — Phase 0 architecture decision.

## Context

The Codex snapshot contains bundled, primary-runtime, and curated-remote plugins. Plugin presence in a copied desktop distribution does not establish an Android implementation, license to copy code, network availability, provider permission, or acceptable storage/runtime cost.

## Decision

Every optional plugin-derived capability is represented by a descriptor: source behavior, provenance, Android adapter, availability probe, data boundary, storage budget, cleanup policy, test fixture, and disabled-state message. Discovery never downloads or activates a capability implicitly. Base APK contains only native contracts and lightweight metadata required for discovery.

## Consequences

Remote and heavy capabilities remain isolated, testable, removable, and unavailable by default. A missing adapter never blocks unrelated task recovery.

## Evidence

- `docs/codex-brain-inventory.json`
- `docs/codex-brain-behavior-map.md`
- `app-src/src/com/aissistant/app/AgentSkills.java`
- `app-src/src/com/aissistant/app/execution/ToolWorkspace.java`

# ADR-007: Optional Plugin Capability Boundary

## Status

Accepted — Phase 0 architecture decision.

## Context

Plugin presence in external desktop ecosystems does not establish an Android implementation, compatible license, network availability, provider permission, or acceptable storage/runtime cost.

## Decision

Every optional plugin-derived capability is represented by a descriptor: source behavior, provenance, Android adapter, availability probe, data boundary, storage budget, cleanup policy, test fixture, and disabled-state message. Discovery never downloads or activates a capability implicitly. Base APK contains only native contracts and lightweight metadata required for discovery.

## Consequences

Remote and heavy capabilities remain isolated, testable, removable, and unavailable by default. A missing adapter never blocks unrelated task recovery.

## Evidence

- `app-src/src/com/aissistant/app/AgentSkills.java`
- `app-src/src/com/aissistant/app/execution/ToolWorkspace.java`

# ADR-002: Windows UI Automation vs. Android Accessibility

## Status

Accepted — Phase 0 architecture decision.

## Context

Codex desktop computer use depends on Windows UI Automation and desktop input/capture facilities. Android exposes a different model through `AccessibilityService`; target content can be semantic, custom-rendered, unavailable, or filtered by platform policy. AI-ssistant also owns overlays and borders that must never become agent targets.

## Decision

- Use `AgentA11y` as the primary Android UI adapter.
- Observe target package/window first; prefer stable node semantics over coordinates.
- Re-observe after each action because node references and UI state can change.
- Filter AI-ssistant package, overlay, bubble, and border windows from observation and action selection.
- Permit coordinate fallback only when a target window is verified, a semantic path is unavailable, device capability allows it, and post-action evidence is captured.

## Consequences

Overlay isolation is a tested invariant, not an unconditional guarantee. Custom Canvas/OpenGL surfaces may provide no semantic tree. Root and non-root paths expose different capabilities but preserve the same observe-act-verify contract.

## Evidence

- `docs/codex-brain-inventory.json`
- `app-src/src/com/aissistant/app/AgentA11y.java`
- `app-src/src/com/aissistant/app/AgentWindowFilter.java`
- `tests/java/com/aissistant/app/AgentReliabilityTest.java`

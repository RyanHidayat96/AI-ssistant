# ADR-0004: Structured Tool Contract, Sandbox Containment, and Output Truncation

## Status
Accepted

## Context
Executing shell commands and file tools on Android (in both Non-Root and Root modes) requires containment to prevent path traversal escapes, destructive root wipes, and context flooding from oversized output.

## Decision
- Formally define tools and argument schemas in `AgentTools` (`aissistant-agent`).
- Classify all tool effects into `read_only`, `workspace_mutation`, `system_mutation`, and `network_egress`.
- Enforce sandbox boundary verification via `ToolWorkspace.isPathContained()` and `safeResolve()`, rejecting `..` traversal escapes.
- Apply bounded output truncation: 1,500 chars head + omission notice + 2,500 chars tail.
- Validate shell preflights against unbounded root wipes (`rm -rf /`) and fork bombs.

## Consequences
- Filesystem modifications stay strictly within designated workspace paths.
- Context windows remain bounded while preserving head error cues and tail results.

## Evidence
- Unit test: `ToolContractAndSandboxTest`

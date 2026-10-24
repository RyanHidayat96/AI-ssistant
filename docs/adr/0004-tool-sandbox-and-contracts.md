# ADR-0004: Structured Tool Contract, Sandbox Containment, and Output Truncation

## Status
Accepted — Implemented and verified in Phase 4.

## Context
Executing shell commands and tools on rooted Android requires strict containment to prevent directory traversal escapes, catastrophic root wipes, and context flooding from huge stdout.

## Decision
- Formally define tools and argument schemas in `AgentTools`.
- Classify all tool effects into `read_only`, `workspace_mutation`, `system_mutation`, and `network_egress`.
- Enforce sandbox boundary verification via `ToolWorkspace.isPathContained()` and `safeResolve()`, rejecting `..` traversal escapes.
- Apply standard Codex output truncation: 1,500 chars head + omission notice + 2,500 chars tail.
- Validate shell preflights against unbounded root wipes (`rm -rf /`) and fork bombs.

## Consequences
- Filesystem modifications stay strictly within designated workspace paths.
- Context windows remain bounded while preserving head error cues and tail results.

## Evidence
- Unit test: `ToolContractAndSandboxTest`

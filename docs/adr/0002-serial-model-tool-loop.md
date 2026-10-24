# ADR-0002: Serial Model and Tool Execution Loop

## Status
Accepted — Implemented and verified in Phase 2.

## Context
Running unconstrained parallel model calls or unbounded tool iterations drains mobile battery, wastes API token quota, and risks runaway execution loops.

## Decision
- Enforce an explicit 7-step serial cycle: assemble context, single model request, validate tool calls/plan, execute tool batch, persist results, evaluate token budget, continue/transition.
- Enforce strict budgets: max 40 iterations, max 8 tools per turn, 15m wall-time limit, 32KB output limit, and 95k char context budget.
- Use explicit transitions: `CONTINUE`, `WAIT`, `BLOCK`, `CANCEL`, `FINISH`.

## Consequences
- Predictable execution bounds.
- Deterministic handling of malformed tool calls, repeated probes, and user cancellations.

## Evidence
- Unit test: `DeterministicModelLoopTest`

# ADR-0002: Deterministic Model and Tool Execution Loop

## Status
Accepted

## Context
Running unconstrained parallel model calls or unbounded tool iterations drains mobile battery, wastes API token quota, and risks runaway execution loops.

## Decision
- Coordinate the turn cycle in `aissistant-runtime`: assemble context, run model inference, validate tool calls/plan state, execute bounded tool calls (or enforce read-only gating in Plan mode), persist results, check budgets, and transition.
- Enforce bounded iteration, tool-per-turn, wall-time, output truncation, and context character limits.
- Use explicit transitions: `CONTINUE`, `WAIT`, `BLOCK`, `CANCEL`, `FINISH`.

## Consequences
- Predictable execution bounds.
- Deterministic handling of malformed tool calls, repeated probes, and user cancellations.

## Evidence
- Unit test: `DeterministicModelLoopTest`

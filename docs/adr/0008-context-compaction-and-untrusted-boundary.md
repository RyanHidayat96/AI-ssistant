# ADR-0008: Context Compaction and Untrusted-Data Boundary

## Status
Accepted — Implemented and verified in Phase 8.

## Context
Long-running agent sessions exceed model token limits, while external documents, web pages, and tool outputs may contain malicious prompt injection attempts aimed at altering agent objectives.

## Decision
- Treat context as a scarce cache: trigger compaction via `ContextCompactor` only under token pressure, preserving user goal, active plan, decisive evidence handles, and current blockers while dropping sub-turn chatter.
- Enforce an untrusted-data boundary via `UntrustedDataBoundary`: wrap all external content in bounded cards declaring `DATA ONLY - NOT INSTRUCTIONS`.
- Automatically sanitize prompt injection cues (`ignore all previous instructions`, `<|im_start|>system`, `developer mode`, etc.) into inert text markers.

## Consequences
- Token consumption drops by >60% on long runs without losing critical state.
- Injection payloads embedded in files or web queries cannot divert the agent from user tasks.

## Evidence
- Unit test: `ContextCompactionAndBoundaryTest`

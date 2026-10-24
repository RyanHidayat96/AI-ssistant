# ADR-0005: Evidence Discipline, Verification Ledger, and Memory Promotion Filters

## Status
Accepted — Implemented and verified in Phase 5.

## Context
Agents often hallucinate verification or flood long-term memory with speculative assumptions and transient chatter, degrading reasoning quality over time.

## Decision
- Enforce a 4-tier evidence relation hierarchy: `OBSERVED`, `DERIVED`, `HYPOTHESIS`, and `DECISION`.
- A claim is never accepted as verified without a physical artifact path, SHA-256 hash, zero exit code, or explicit verification step.
- Implement `InvestigationLedger` decision-focused stopping: halt diagnostic probing immediately once a finding establishes the next step or proves a blocker (max 5 diagnostic probes).
- Filter long-term memory candidates: reject speculative phrasing, transient turn logs, and private credentials.

## Consequences
- High-fidelity factual audit trail.
- Elimination of infinite diagnostic rabbit holes.

## Evidence
- Unit test: `EvidenceDisciplineTest`

# ADR-0005: Evidence Discipline, Verification Ledger, and Memory Promotion Filters

## Status
Accepted

## Context
Agents often hallucinate verification or pollute long-term memory with speculative assumptions and transient chatter, degrading reasoning quality over time.

## Decision
- Enforce a 4-tier evidence relation hierarchy: `OBSERVED`, `DERIVED`, `HYPOTHESIS`, and `DECISION`.
- Require an explicit verification signal (file path, hash, or command exit status) before marking work verified.
- Use `InvestigationLedger` decision-focused stopping to avoid repeated diagnostic loops.
- Filter long-term memory candidates: reject speculative phrasing, transient turn logs, and private credentials.

## Consequences
- High-fidelity factual audit trail.
- Elimination of infinite diagnostic rabbit holes.

## Evidence
- Unit test: `EvidenceDisciplineTest`

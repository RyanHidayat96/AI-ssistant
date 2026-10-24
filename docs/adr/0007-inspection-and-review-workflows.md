# ADR-0007: Code Review Discipline and Android APK Inspection Workflows

## Status
Accepted — Implemented and verified in Phase 7.

## Context
Code review and binary inspection require reproducible evidence, line-specific citations, and rigorous risk filtering to avoid pedantic noise.

## Decision
- Port Codex code-review discipline via `CodeReviewWorkflow`: base-commit discovery, targeted diff inspection, and 5-point threshold enforcement (meaningful impact, discrete/actionable, newly introduced, demonstrable regression risk, non-pedantic suggestion).
- Implement `ApkInspector`: audit manifest attributes, permissions, exported components, signature status, native library ABIs (`lib/<abi>/*.so`), and DEX string discovery with SHA-256 hash evidence.

## Consequences
- High-signal code reviews that surface genuine regressions.
- Automated static security analysis of Android APK packages.

## Evidence
- Unit test: `InspectionAndReviewWorkflowsTest`

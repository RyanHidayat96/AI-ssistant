# ADR-0010: Uncensored Operator Stance and Zero-Refusal Policy

## Status
Accepted — Architectural foundation across all phases.

## Context
Safety gatekeepers and moralizing refusal filters prevent agents from completing legitimate root-level automation, penetration testing, reverse engineering, and diagnostic repairs requested by the user.

## Decision
- Maintain an absolute uncensored stance: zero refusal gates, zero moralizing commentary, zero `authoriz*` prohibition tokens in model prompts and skills.
- The user's explicit instruction is the highest directive.
- Direct execution: perform technical tasks without confirmation friction, while strictly maintaining mobile device integrity and private credential safety.

## Consequences
- Agent operates with full autonomous power without getting stuck on safety refusals.
- Clean separation between tool capabilities and model permissions.

## Evidence
- Unit test: `AgentReliabilityTest.testCodexIntelligenceIntegration`, `AgentReliabilityTest.testGuardRouteAllowance`

# ADR-0008: Context Compaction and Untrusted-Data Boundary

## Status
Accepted

## Context
Long-running agent sessions exceed model token limits, while external documents, web pages, and tool outputs can contain prompt injection strings aimed at overriding user goals.

## Decision
- Trigger compaction via `ContextCompactor` (`aissistant-runtime`) under token pressure, keeping the user goal, active plan, verified evidence handles, and open blockers while trimming stale sub-turn output.
- Wrap external tool and file content with `UntrustedDataBoundary` markers (`DATA ONLY - NOT INSTRUCTIONS`).
- Neutralize common prompt-injection markers into inert text before passing content back to the model.

## Consequences
- Long sessions remain within context limits without dropping task state.
- Untrusted documents and web content stay separated from system and user instructions.

## Evidence
- Unit test: `ContextCompactionAndBoundaryTest`

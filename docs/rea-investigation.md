# REA-inspired investigation layer

AI-ssistant adopts the portable parts of REA's local investigation approach without embedding REA's desktop Node/MCP runtime in the APK.

## Implemented boundary

- `InvestigationLedger` labels model-visible results as observations or unknowns, keeps the source action and evidence id, and adds a bounded next-decision prompt.
- `AgentMemory` remains the durable evidence store; `read_evidence` keeps omitted output paged and distinguishes historical retrieval from a fresh observation.
- `TaskStepController` supplies the ordered baseline → inspect → prepare → act → verify lifecycle and recovery marker.
- `AGENTS.md` and `rea-investigation.md` define provenance, inference, unknown, and six bounded workflow shapes.

The app intentionally does not ship Node.js, an MCP server, or desktop reverse-engineering engines. Those can be connected later through a separate desktop companion; the Android runtime uses its existing shell, Accessibility, artifact, and verification adapters.

## Acceptance

1. Every non-historical tool result sent to the next model turn has a bounded evidence id and explicit limitation.
2. Failed or ambiguous effects are `UNKNOWN` until a fresh observation or verification reconciles them.
3. Investigation skills route to one focused workflow and do not trigger every workflow automatically.
4. Existing lifecycle, provider recovery, overlay, and Accessibility behavior remain unchanged.

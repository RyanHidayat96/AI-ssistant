# Bounded on-device inspection layer

AI-ssistant runs a portable local binary and APK inspection layer inside the Android runtime without embedding desktop Node/MCP servers in the APK.

## Implemented boundary

- `InvestigationLedger` labels model-visible results as observations or unknowns, keeps the source action and evidence id, and adds a bounded next-decision prompt.
- `AgentMemory` remains the durable evidence store; `list_evidence` pages compact provenance and `read_evidence` retrieves one omitted range while distinguishing historical retrieval from a fresh observation.
- `TaskStepController` supplies the ordered baseline → inspect → prepare → act → verify lifecycle and recovery marker.
- `AGENTS.md` and `binary-inspection.md` define provenance, inference, unknown, and six bounded workflow shapes.

The app intentionally does not ship Node.js, an MCP server, or desktop reverse-engineering engines. Those can be connected later through a separate desktop companion; the Android runtime uses its existing shell, Accessibility, artifact, and verification adapters.

## Acceptance

1. Every non-historical tool result sent to the next model turn has a bounded evidence id and explicit limitation.
2. A model can page evidence provenance before it loads a raw historical result.
3. Failed or ambiguous effects are `UNKNOWN` until a fresh observation or verification reconciles them.
4. Investigation skills route to one focused workflow and do not trigger every workflow automatically.
5. Existing lifecycle, provider recovery, overlay, and Accessibility behavior remain unchanged.

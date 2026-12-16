# Evidence-first investigation

Use when a task requires tracing behavior, a crash, an artifact, a version difference, or a runtime state across more than one evidence source.

## Workflow

1. Define one target, one investigation question, the current baseline, and the completion signal.
2. Record direct tool results as `OBSERVATION` with source action, target, evidence id, and limitations.
3. Write `DERIVATION` only when a rule or comparison follows from recorded observations. Mark a proposed cause as `INFERENCE` and include the observations supporting it.
4. Keep `UNKNOWN` explicit for missing, stale, failed, or ambiguous evidence. Use one smallest discriminating check to reduce it.
5. Choose the narrow workflow shape: feature trace, crash trace, version/artifact comparison, reconstruction verification, residual-unknown audit, or bounded process capture.
6. After evidence selects a branch, act once with the smallest reversible change or focused capture. Do not continue broad inspection.
7. Verify the requested outcome independently. Preserve the evidence id and report what the evidence does and does not prove.

## Tool discipline

- Use `observe_app` before UI actions and fresh observation after a transition.
- Use `run_shell` for bounded artifact, log, process, and verification checks; keep command output paged through evidence ids.
- Reuse cached tools and target artifacts. Acquire a dependency only when a focused check proves it is needed.
- Treat historical evidence as context, never as a fresh device observation.

## Report

Return: `RESULT`, decisive `OBSERVATIONS`, `DERIVATIONS`, `INFERENCES` with confidence, `UNKNOWN`, `LIMITATIONS`, `VERIFICATION`, and the evidence ids needed to resume.

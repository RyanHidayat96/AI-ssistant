# Runtime and artifact analysis

Use when behavior must be understood from executable artifact, runtime state, native library, bytecode, or instrumentation evidence.

1. Preserve source artifact and record version, split/ABI layout, signing state, runtime entry point, and observed behavior anchor.
2. Start from concrete discriminator: visible state, resource ID, stack frame, symbol, protocol field, or controlled input. String hit alone is only lead.
3. Use smallest materialization or trace that can answer current hypothesis. Keep output in session workspace and record tool/version.
4. Read bounded line-numbered slices. Separate static inference from runtime observation and independently verify claimed behavior.

Stop broad inspection when evidence selects branch. Record anchor, hypothesis, evidence, next action, and verification route.

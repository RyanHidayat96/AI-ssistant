# Runtime and artifact analysis

Use when behavior must be understood from executable artifact, runtime state, native library, bytecode, or instrumentation evidence.

1. Preserve the source artifact; record version, split/ABI layout, signing state, runtime entry point, and the observed behavior anchor.
2. Start from a concrete discriminator: visible state, resource ID, stack frame, symbol, protocol field, or controlled input. A string hit alone is only a lead.
3. Use the smallest materialization or trace that can answer the current hypothesis; keep output in the session workspace and record the tool and version (`java -jar <decompiler>`, `baksmali`, `strings -n 6`).
4. Read bounded, line-numbered slices. Separate static inference from runtime observation and independently verify claimed behavior before relying on it.
5. When a decoder/decompiler branch fails repeatedly, pivot to a different evidence source (logcat, UI state, a second tool) rather than expanding bulk output.
6. Pair with artifact-analysis for extraction and observability-and-logs for runtime traces.

## Report
- Anchor, hypothesis, evidence, next action, verification route.

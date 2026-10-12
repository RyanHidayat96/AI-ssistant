# Artifact analysis

Use for binary, package, archive, bytecode, native library, or runtime artifact evidence.

1. Preserve original and record origin, hash when available, package/version, splits, ABI, signing, and runtime entry point.
2. Anchor analysis in visible behavior, stack frame, resource ID, symbol, protocol field, or controlled input.
3. Materialize smallest needed slice. Use bounded extraction, line-numbered reads, and session workspace; string hit is lead, not conclusion.
4. Record tool/version and independently verify any inferred behavior from another evidence source.

Do not widen extraction after current evidence identifies a smaller decisive query.

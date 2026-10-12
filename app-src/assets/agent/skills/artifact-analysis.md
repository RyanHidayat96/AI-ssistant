# Artifact analysis

Use for binary, package, archive, bytecode, native library, or runtime artifact evidence.

1. Preserve the original and record origin, hash when available, package/version, splits, ABI, signing state, and runtime entry point.
2. Anchor the analysis in visible behavior, a stack frame, resource ID, symbol, protocol field, or controlled input; a string hit is a lead, not a conclusion.
3. Materialize the smallest needed slice: `unzip -l` to list, `unzip -p <zip> <entry>` to extract one entry, bounded `head`/line-numbered reads to inspect. Keep output in the session workspace, and record the tool and version used.
4. Android-specific anchors: manifest/resources via `aapt2 dump badging` or `aapt2 dump xmltree`; DEX via a decompiler (jadx for Java view, baksmali for bytecode); native libraries by ABI directory under `lib/`.
5. Independently verify any inferred behavior from a second evidence source: runtime observation, a second tool, or a controlled input.
6. Do not widen extraction when current evidence already identifies a smaller decisive query.

## Report
- Anchor, hypothesis, evidence, verification route, next action.

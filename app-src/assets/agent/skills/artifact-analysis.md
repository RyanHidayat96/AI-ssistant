# Artifact analysis

Use for packages, archives, bytecode, native libraries, firmware, images, or any binary artefact.

1. Preserve the original and record origin, hash when available, package/version, splits, ABI, signing state, and the runtime entry point. Name the working copy after the target (`<pkg>-base.apk`) so a later run cannot confuse it with a foreign file.
2. Anchor the analysis in visible behaviour, a stack frame, resource ID, symbol, protocol field, or controlled input; a string hit is a lead, not a conclusion.
3. Materialize the smallest needed slice: `unzip -l` to list, `unzip -p <zip> <entry>` to extract one entry, bounded `head`/line-numbered reads to inspect. Keep output in the session workspace and record the tool and version used.
4. Android-specific anchors: manifest/resources via `aapt2 dump badging` or `aapt2 dump xmltree --file AndroidManifest.xml`; DEX via a decompiler (jadx for a Java view, baksmali for bytecode); native libraries by ABI directory under `lib/`; assets as the app ships them (bundles, models, configs, keys).
5. Tool-free first pass when the toolchain is missing: `unzip -l`, `unzip -p classes.dex | strings -n 6`, `strings lib/*/*.so | grep -E 'https?://'`, `readelf -h|-d` for arch/deps, `xxd | head` for headers and magic bytes.
6. Independently verify any inferred behaviour from a second evidence source: runtime observation, a second tool, or a controlled input.
7. Do not widen extraction when current evidence already identifies a smaller decisive query; expansion without a decision is the most common way a run burns its budget.

## Report
- Anchor, hypothesis, evidence, verification route, artefact path + hash, next action.

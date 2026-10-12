# Toolchain

Use when a task needs a command, runtime, SDK component, interpreter, or binary capability.

1. Read the live inventory and `$TOOLS/tool-index.tsv` first. A remembered path is historical evidence, never proof of availability: confirm with `command -v <tool>` or `test -x <path>`.
2. Test the closest candidate with `--version`, `--help`, or a harmless sample — in the same execution context (root vs app, namespace, ABI) that will run the real task.
3. JVM tools (jadx, apktool, smali/baksmali, uber-apk-signer, apksigner) run through the available JDK wrapper: check `java -version` first, then `java -jar <path> ...`. Native tools must match the device ABI (`getprop ro.product.cpu.abi`; when unsure, inspect the ELF header).
4. Reuse verified shared tools under `$TOOLS/shared/<name>/<version>/<abi>/`. Task-only helpers belong in `$WD/.tools/`.
5. Record the tested executable, version, ABI, source, checksum when available, and purpose; register only after the test succeeds.
6. If acquisition fails, classify: missing runtime, ABI mismatch, namespace visibility, network restriction, or unavailable source — then pick one evidence-backed alternative.

## Report
- Actual executable path and one verification result, not an assumption that installation succeeded.

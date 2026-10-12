# Toolchain

Use when a task needs a command, runtime, SDK component, interpreter, or binary capability.

1. Read live tool inventory and `$TOOLS/tool-index.tsv`; remembered path is historical evidence, never proof of current availability.
2. Test closest candidate with `--version`, `--help`, or harmless sample in execution context that will run task.
3. Reuse verified shared tools. Put reusable tools in `$TOOLS/shared/<name>/<version>/<abi>` and task-only helpers in `$WD/.tools`.
4. Record tested executable, version, ABI, source, checksum when available, and purpose. Register only after test succeeds.
5. If acquisition fails, classify missing runtime, ABI mismatch, namespace issue, network issue, or unavailable source; choose one evidence-backed alternative.

Finish with actual executable path and one verification result, not assumption installation succeeded.

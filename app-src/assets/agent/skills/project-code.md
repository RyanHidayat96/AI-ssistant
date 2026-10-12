# Project code

Use for changing, reviewing, debugging, or understanding a software repository.

1. Locate the authoritative source root, entry point, build/test command, ownership boundary, and current working-tree state (`git status`, recent file mtimes) before editing. Re-read a file immediately before patching it when another writer may have touched it.
2. Trace the reported behavior through the owning layer before editing: grep the symbol or string, read its definition and callers, then decide. Match local naming, lifecycle, and error conventions.
3. Keep the diff surgical: separate pre-existing user changes from task changes; no drive-by refactors, renames, or formatting churn. Every changed line must trace to the request.
4. Verify with the narrowest test first (the unit/spec covering the changed behavior), then the nearest integration or build check. Inspect the final diff and generated artifacts separately.
5. If a patch fails to apply twice in the same region, stop and re-read the current file; rewrite the enclosing function or file instead of a third retry.

## Report
- Changed files, rationale, verification evidence, material limitation or regression risk.

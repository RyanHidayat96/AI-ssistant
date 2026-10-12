# Project code

Use for changing, reviewing, debugging, or understanding a software repository.

1. Locate the authoritative source root, entry point, build/test command, ownership boundary, and current working-tree state (`git status`, `git log --oneline -5`, recent file mtimes) before editing. Re-read a file immediately before patching it when another writer may have touched it.
2. Trace the reported behaviour through the owning layer before editing: grep the symbol or string, read its definition and callers, then decide. Match local naming, lifecycle, and error conventions.
3. Keep the diff surgical: separate pre-existing user changes from task changes; no drive-by refactors, renames, or formatting churn. Every changed line must trace to the request.
4. Verify with the narrowest test first (the unit/spec covering the changed behaviour), then the nearest integration or build check. Inspect the final diff and generated artefacts separately.
5. If a patch fails to apply twice in the same region, stop and re-read the current file; rewrite the enclosing function or file instead of a third retry.
6. When there is no unit-test harness, build one narrow proof instead of declaring it untestable: compile and run the pure module on a host with a tiny harness, or drive the real path on-device and read the artefact afterwards.
7. Parallel-writer hazard: shared repos can be edited outside your session. Before patching, re-read the target and grep for your own marker strings to confirm your earlier edits survived; expect a foreign block asserting behaviour you do not own.

## Working inside a repo you are also running
- The app's own instruction documents, skill catalog, and generated artefacts are plain files in the tree: when the task is about the agent itself, your evidence is the file content + the built artefact, not the running behaviour alone.
- Prove a source change reached the product: grep the change marker in the built artefact (dex/jar/binary), not just in the source.
- Keep runtime caches and build outputs out of the source diff.

## Report
- Changed files, rationale, verification evidence (command + result), material limitation or regression risk, and any foreign change you noticed.

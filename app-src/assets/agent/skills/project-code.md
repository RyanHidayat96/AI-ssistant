# Project code

Use for changing, reviewing, debugging, or understanding a software repository.

1. Locate authoritative source root, entry point, build/test command, ownership boundary, and current working-tree state.
2. Trace reported behavior through owning layer before editing. Reuse local naming, lifecycle, and error conventions.
3. Keep diff surgical; separate user changes from task changes and avoid adjacent cleanup unless required by outcome.
4. Run narrow test first, then nearest integration/build check. Inspect final diff and generated artifacts separately.

Finish with changed files, rationale, verification evidence, and material limitation or regression risk.

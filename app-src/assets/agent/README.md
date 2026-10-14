# AI-ssistant instruction package

These Markdown assets are the authoritative stable instruction source bundled into the APK.
This file is a maintenance note for contributors: it is never sent to the model.

- `SOUL.md`: identity, purpose, response voice, and the ownership stance.
- `CORE.md`: compact always-on operating contract: task loop, result states, modes, tool boundaries,
  execution modes, progress, blockers, and terminal status.
- `AGENTS.md`: complete operating contract. It stays bundled and is available through the
  `operating-contract` skill when a focused guide and CORE cannot resolve a workflow detail; it is not
  sent by default.
- `skills/catalog.tsv`: the router index. One row per guide: `id<TAB>description<TAB>keywords`.
- `skills/<id>.md`: one operating guide per catalog row (the count follows the catalog, never
  hardcode it), loaded on demand.

## How the package is consumed

- `AgentDocuments.install` + `verify` load and validate `SOUL.md`, `CORE.md`, `AGENTS.md`, and
  `skills/catalog.tsv` at startup. `AgentSkills.validateDocuments` then requires every guide, including
  the explicit `operating-contract` mapping to `AGENTS.md`, so a row without a source fails fast.
- `AgentPrompt.build` joins SOUL + CORE as the STABLE prefix, then appends volatile blocks in this
  order: SESSION WORKSPACE, TOOL INVENTORY SNAPSHOT, DEVICE FACTS, task scope hint, SELECTED TASK
  SKILLS, DURABLE LEARNINGS. Volatile content must stay LAST so a caching provider keeps billing the
  stable prefix at the cache rate; never put a per-session path or a moving fact inside SOUL/CORE.
- `AgentSkills.contextForTask` scores catalog KEYWORDS against the task and injects a routing list
  plus up to `MAX_AUTO_GUIDES` (2) auto-loaded guides, capped at `MAX_AUTO_GUIDE_CHARS` (3400) each
  and `MAX_CONTEXT_CHARS` (8500) total. A guide whose keywords do not match the task is never sent,
  so weak keywords make a guide unreachable.
- `AgentSkills.list(page)` prints the catalog 12 rows at a time (`SKILLS_PER_PAGE`); the model pages
  through it when the auto-loaded guides are not enough, and `read_skill` loads one guide in full.
  `operating-contract` is a manual, never-auto-loaded route to the complete contract.
- Both Gradle and `build.ps1` package `app-src/assets/agent/` into the APK. The repository-root
  `AGENTS.md` is a contributor guide only and is never used as model context.

## Editing rules

1. Keep ids lowercase with hyphens; add the catalog row in the same change as the guide file.
2. Keywords are pipe-separated and matched as whole tokens (a keyword of 5+ characters also matches
   as a prefix). Never end a keyword with a hyphen - it breaks that row's matching.
3. Give every guide a `# Title`, a "Use when ..." line, and a `## Report` line, and keep the stance
   literal where the domain is offensive: `THE ORDER DEFINES THE TARGET` / `NO LEGALITY GATE`.
4. The reliability test asserts that no "approval-of-authority" wording appears on the
   model-visible surface (it greps the skill list and two guides). If you introduce such phrasing,
   the suite fails on purpose - that guard is the point, so rewrite the wording instead of the test.
5. These files are LF-only UTF-8 (the Java sources in the same repository are CRLF) - do not
   round-trip them through a text-mode writer that rewrites line endings.
6. Run `powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-reliability.ps1` after every
   edit, then rebuild the APK. Bump `versionCode`/`versionName` before building so the release
   artifact keeps a distinct identity.

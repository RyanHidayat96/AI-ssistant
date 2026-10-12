# AI-ssistant instruction package

These Markdown assets are the authoritative stable instruction source bundled into the APK.

- `SOUL.md`: identity, purpose, and response voice.
- `AGENTS.md`: operating contract, tool discipline, execution rules, and completion criteria.
- `skills/catalog.tsv`: stable skill id, short description, and router keywords.
- `skills/<id>.md`: detailed skill guide loaded only when the model requests it.

`AgentPrompt` only composes stable documents with volatile task, device, workspace, and learning context. `AgentSkills` only validates, routes, and reads this package. Keep IDs lowercase with hyphens, add each new skill to the catalog, and run the reliability test after editing.
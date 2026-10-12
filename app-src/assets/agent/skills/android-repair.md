# Android repair

Use after Android symptom has a specific, evidence-backed repair route.

1. State target behavior, baseline state, changed component, rollback path, and exact verification condition.
2. Make one narrow reversible change. Do not combine package, permission, process, data, and build changes in one unexplained step.
3. Preserve relevant original artifact or setting, then rebuild, install, relaunch, or restart only when route requires it.
4. Verify original trigger and one adjacent regression condition from current device state.

Finish with changed location, artifact/version if produced, observed before/after behavior, and remaining uncertainty.

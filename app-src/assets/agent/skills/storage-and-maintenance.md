# Storage and maintenance

Use for disk pressure, cleanup, app data, caches, package maintenance, or persistent runtime artifacts.

1. Measure current storage and identify largest relevant paths before cleanup.
2. Classify data as session artifact, shared tool, user content, cache, app state, or system state; each has different retention rule.
3. Remove one scoped category at a time. Preserve manifest, backup, or restore path for recoverable material.
4. Re-measure bytes, path state, and affected app behavior after each material cleanup.

Never treat size alone as evidence that unknown user data is disposable. Report scope, reclaim result, and recovery impact.

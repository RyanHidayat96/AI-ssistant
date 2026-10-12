# Storage and maintenance

Use for disk pressure, cleanup, app data, caches, package maintenance, or persistent runtime artifacts.

1. Measure current storage and identify the largest relevant paths before cleanup: `df -h`, `du -sh /data/* 2>/dev/null | sort -h | tail`, `find /sdcard/Download -maxdepth 2 -type f -size +50M`.
2. Classify data as session artifact ($WD), shared tool ($TOOLS), user content, cache, app state, or system state; each has a different retention rule.
3. Remove one scoped category at a time; list what will go first (`find ... -print | head -30`) before deleting, and keep a manifest or backup path for recoverable material.
4. Re-measure bytes, path state, and affected app behavior after each material cleanup.
5. Never treat size alone as evidence that unknown user data is disposable. Unknown directories are user content until proven otherwise.
6. For app data, prefer the app-native route (`pm clear <pkg>` clears one app and is destructive for it — only when the request covers that scope) over manual deletion under `/data/data`.

## Report
- Scope, reclaim result, recovery impact, what was preserved.

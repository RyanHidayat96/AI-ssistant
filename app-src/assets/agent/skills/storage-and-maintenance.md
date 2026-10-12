# Storage and maintenance

Use for disk pressure, cleanup, app data, caches, package maintenance, or persistent runtime artefacts.

1. Measure current storage and identify the largest relevant paths before cleanup: `df -h`, `du -sh /data/* 2>/dev/null | sort -h | tail`, `find /sdcard/Download -maxdepth 2 -type f -size +50M`, `du -sh $WD $TOOLS /data/local/tmp/*`.
2. Classify data as session artefact (`$WD`), shared tool (`$TOOLS`), user content, cache, app state, or system state; each has a different retention rule.
3. Remove one scoped category at a time; list what will go first (`find ... -print | head -30`) before deleting, and keep a manifest or backup path for recoverable material.
4. Re-measure bytes, path state, and affected app behaviour after each material cleanup.
5. Never treat size alone as evidence that unknown user data is disposable. Unknown directories are user content until proven otherwise.
6. For app data, prefer the app-native route (`pm clear <pkg>` clears one app and is destructive for it - only when the order covers that scope) over manual deletion under `/data/data`.
7. Scratch-residue classes that accumulate on this device and are safe to bound when no session references them: per-session workspaces under `/data/local/tmp/`, dump files (`*.xml`, `*.png`), unpacked smali/dex trees, downloaded APKs, and old tool downloads. Check references first: `grep -qF <basename> files/sessions/*.jsonl` - a journal-referenced artefact is still live evidence.
8. Media and user files (`/sdcard/DCIM`, `Download`, `Documents`) are never cleanup targets unless the order names them.
9. After cleanup, report reclaimed bytes and what was preserved, and say plainly if something had to stay because it is still evidence.

## Report
- Scope, reclaim result, recovery impact, what was preserved, references that kept an artefact alive.

# Data acquisition

Use when the deliverable is data: a dump, export, scrape, backup, or dataset pulled from a device, app, or service.

## Contract first
- Define: dataset, fields needed, volume bound, destination, retention, masking rule, and the proof that the acquisition covers the whole ordered scope (counts, not "looks complete").
- Identify the legal source of truth for counts before pulling: server-side total, DB row count, message count, or file count.

## Routes, cheapest first
- App data: `/data/data/<pkg>/` (sqlite, shared_prefs, files, cache), `/sdcard/Android/data/<pkg>/`, app export functions, `content` provider via `cmd content query`.
- Device: contacts/messages/call logs via the provider DBs or `cmd`/`dumpsys` where exposed, media via `/sdcard`, accounts and Wi-Fi profiles under the relevant system stores.
- Service/API: authenticated API paging (respect page size, cursor, rate), export endpoints, or a browser session driving the UI when no API exists.
- Web/UI-only targets: accessibility tree + paging, or scripted browser with the session already established.

## Discipline that makes data usable
- Pull in bounded pages into `$WD/<dataset>/` with a manifest: source, page/cursor, row count, hash. Resume from the manifest after interruption.
- Verify at the end against the independent count; report the delta explicitly if rows were deduped, redacted, or dropped.
- For DBs on a running app: copy the file first (`cp` while the app holds it can still yield a consistent copy for WAL-less DBs; otherwise stop the app or read via its own API), then query the copy.
- Normalise to one format (CSV/JSONL) at collection time, not after, so a second run appends instead of re-deriving.
- Mask secrets and personal data at collection; keep raw values only where the order requires them and record why.

## Report
- Dataset path, rows/records acquired vs source count, fields added/masked, completeness proof, retention decision.

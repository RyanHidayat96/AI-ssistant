# Data and files

Use for files, directories, structured documents, databases, import/export, or transformations.

1. Identify source, ownership, format, encoding, schema, size, sensitivity, and required output path before reading.
2. Read bounded slices before loading a large input (`head -c`, `head -n`, `sqlite3 ... 'select count(*)'`). Preserve the original; write to a temporary file and replace atomically (`mv`) when a mutation is required.
3. Validate after write: counts (`wc -l`), schema or parseability, representative values, and a hash for byte-exact outputs. For structured text, re-parse the output with the same reader the consumer will use.
4. For JSON, prefer a real parser or `jq` when present; a regex over JSON is a lead, not validation. For SQLite, check availability first (`command -v sqlite3`); if absent, a Termux/usr-space sqlite3 or a python one-liner beats hand-parsing the binary.
5. Keep secrets and personal data out of logs; report paths and summary rather than dumping contents, and mask values in the same command that prints them.
6. Make recovery explicit for replacements, migrations, or destructive transformations (backup path or original kept in place).

## Format-specific notes
- XML/plist: preserve encoding and indentation when patching a config another tool will re-read; a broken `shared_prefs` file makes the app silently reset.
- CSV/TSV: quote fields that contain the delimiter; verify the delimited count per row after a transform.
- Binary/DB copies of running state: copy first, then analyse the copy. A live WAL or unflushed buffer is the usual reason "the change did not appear".
- Large archives: list before extracting (`unzip -l`), extract members, never the whole tree, when only a few files are needed.
- Line endings and encodings are data too: state which you preserved or changed.

## Report
- Input/output paths, transformation applied, validation result, recovery route, sensitivity handling.

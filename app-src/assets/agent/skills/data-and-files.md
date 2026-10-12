# Data and files

Use for files, directories, structured documents, databases, import/export, or transformations.

1. Identify source, ownership, format, encoding, schema, size, sensitivity, and required output path before reading.
2. Read bounded slices before loading a large input (`head -c`, `head -n`, `sqlite3 ... 'select count(*)'`). Preserve the original; write to a temporary file and replace atomically (`mv`) when a mutation is required.
3. Validate after write: counts (`wc -l`), schema or parseability, representative values, and a hash for byte-exact outputs. For structured text, re-parse the output with the same reader the consumer will use.
4. For JSON, prefer a real parser or `jq` when present; a regex over JSON is a lead, not validation. For SQLite, check availability first (`command -v sqlite3`).
5. Keep secrets and personal data out of logs; report paths and summary rather than dumping contents.
6. Make recovery explicit for replacements, migrations, or destructive transformations (backup path or original kept in place).

## Report
- Input/output paths, transformation applied, validation result, recovery route.

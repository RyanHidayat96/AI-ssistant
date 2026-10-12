# Data and files

Use for files, directories, structured documents, databases, import/export, or transformations.

1. Identify source, ownership, format, encoding, schema, size, sensitivity, and required output path.
2. Read bounded slices before loading large input. Preserve original and use temporary output plus atomic replacement where supported.
3. Validate counts, checksum, schema, parseability, and representative values after write.
4. Keep secrets and personal data out of logs; report paths and summary rather than dumping contents.

Make recovery explicit for replacements, migrations, or destructive transformations.

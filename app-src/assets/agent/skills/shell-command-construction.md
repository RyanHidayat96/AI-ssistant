# Shell command construction

Use when composing a `run_shell` step, especially multi-step scripts, pipelines, or anything that failed a parser.

1. One decision per call. Keep independent decisions in separate calls; combine only steps that form one indivisible script.
2. Quote every path (`"$WD/x"`), set the working directory explicitly, and bound output (`head -c 4000`, `head -n 50`).
3. Android `sh` is mksh: no bashisms, no `pipefail`, no arrays. Validate a multi-line script with `sh -n` before running it.
4. End the script with a bounded success check — one line that prints a decisive fact (`echo "rc=$?"; ls -l <path>`), not a wall of output.
5. After an argument/parser error, simplify to one command and validate its `--help`, `--version`, path, or input before combining steps again.
6. Avoid interactive forms: `-y`/`--yes` where supported, `</dev/null` for prompts, and `timeout <sec>` for anything that can hang.
7. Never let a user-space PATH prefix shadow system binaries: keep `/system/bin` reachable ahead of custom prefixes (`getprop`, `pm`, `am`, `input` live there).
8. Nesting quotes: prefer single quotes outside, double inside; when a command must pass quotes through `su -c`, wrap the whole script in single quotes and escape internal single quotes as `'"'"'`.

## Report
- The exact command, its decisive output line, and exit status.

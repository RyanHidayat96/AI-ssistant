# Shell command construction

Use when composing a `run_shell` step, especially multi-line scripts, pipelines, or anything that already failed a parser.

1. One decision per call. Keep independent decisions in separate calls; combine only steps that form one indivisible script.
2. Quote every path (`"$WD/x"`), set the working directory explicitly, and bound output (`head -c 4000`, `head -n 50`).
3. Android `sh` is mksh: no bashisms, no `pipefail`, no arrays, no `[[ ]]`. Validate a multi-line script with `sh -n` before running it.
4. End the script with a bounded success check - one line that prints a decisive fact (`echo "rc=$?"; ls -l <path>`), not a wall of output.
5. After an argument/parser error, simplify to one command and validate its `--help`, `--version`, path, or input before combining steps again.
6. Avoid interactive forms: `-y`/`--yes` where supported, `</dev/null` for prompts, and `timeout <sec>` for anything that can hang. `timeout` from toybox exists on most builds - verify once with `command -v timeout`.
7. Never let a user-space PATH prefix shadow system binaries: keep `/system/bin` reachable ahead of custom prefixes (`getprop`, `pm`, `am`, `input` live there).
8. Nesting quotes: prefer single quotes outside, double inside; when a script must pass quotes through `su -c`, wrap the whole script in single quotes and escape internal single quotes as `'"'"'`.
9. Pass data through files, not through nested quoting. A value that must survive several shell layers goes into a file in `$WD` and is read with `$(cat file)`.
10. When a command comes from an LLM, the risky part is usually structure, not vocabulary: check that every `if`/`for`/`case` is closed, that no line ends with a dangling operator, and that a heredoc terminator starts at column 0.
11. Long pipelines are fine on-device as long as each stage is cheap: `grep -c`, `head`, `cut -c1-160`, `sort -u`. Prefer many narrow greps over one giant dump.
12. Give any detached or slow step a marker: write a pid file, a log path, and a completion marker so the next call can check state without guessing (see background-job-orchestration).

## Report
- The exact command, its decisive output line, exit status, and the path(s) it touched.

# Tool recovery

Use when a required capability is unavailable, misconfigured, incompatible, or failed at runtime - and whenever the task cannot finish with the tools the device already has.

## 0. Missing capability is a research problem, not a stop

The moment you notice the requested outcome needs a tool, library, or method you do not have, run this loop inside the same task:

1. Search for the exact problem, not the goal: the error text, the file format, the protocol, or the name of the thing you are trying to do (`search_reference`).
2. Read the most official result far enough to name the concrete tool and where its official release lives - the release page, the package, or the repository (`read_reference`). A search hit is a lead; only the official artefact counts.
3. Prefer `agent_tool_acquire_known <name>` for curated tools, `agent_tool_pkg_install` when Termux/pip/npm is present, or set up any official Android-compatible release (Android Bionic, static-musl, or JAR matching `getprop ro.product.cpu.abi`) with `agent_tool_setup <name> <version> <abi> <https-url> auto [entry]` (use `auto` on trusted release hosts such as GitHub, Maven Central, Adoptium, F-Droid, Termux, Alpine; provide explicit 64-char SHA-256 for unknown external hosts). When `xz=no`, prefer `.tar.gz`, `.zip`, `.jar`, or standalone static binaries.
4. Verify it harmlessly (`--version`, `--help`, a sample input) with `agent_tool_exec`, never by assuming the download worked.
5. Register it (`agent_tool_register_shared`) and continue the original task with it.

If the search route itself is unreachable, skip step 1 (name the tool from what you know) and go straight to its official release page. Never end a run at "I do not have tool X"; end it at "X is installed, verified, and the task continued", or at a proven external requirement with the evidence you gathered while trying.

## 1. Order of work

- Read the live inventory, KNOWN TOOL MEMORY, and `$TOOLS/tool-index.tsv` first. A remembered path is historical evidence, never proof: confirm with `command -v <tool>` / `test -x <path>` / `agent_tool_require <name>`.
- Test the closest installed candidate with a harmless `--version`/`--help`/sample, in the same context (root, namespace, ABI) the real task will run in.
- Classify the failure before retrying: missing binary, missing runtime (JVM/Python), ABI mismatch, permission/SELinux, namespace visibility, network, or bad input. Each class has a different fix.
- Acquire only into the shared cache, unpack only there, verify, then register. Never guess a cache path; never re-download what the registry already has.

## 2. Verification and provenance

- A download that succeeds is not a trusted or working tool. The setup path requires HTTPS plus `<sha256|auto>` (`auto` on trusted release hosts; explicit SHA-256 on external hosts), verifies magic bytes (ELF / zip-jar / ar / gzip / xz / zstd / shell text), rejects HTML or Windows PE pages, chmods and symlinks `bin/` tools into `$TOOLS/bin` (and `$TOOLS/jdk` for JDKs), and records SHA-256 provenance.
- Registration records `name/version/abi/path/kind` in `tool-index.tsv`; `tool-sources.tsv` records source URL and expected SHA-256. Keep both: later runs can re-verify cache bytes instead of re-downloading.
- Verify with the runtime that will actually execute it: a JAR needs the Java wrapper (`agent_tool_exec`), a native binary must match the device ABI, and a script needs its interpreter present.
- Keep the launch context in the registration note (wrapper vs direct exec, required env, working dir) - "which command actually worked" is the part a later run cannot reconstruct.

## 3. When it still fails

- Pivot on changed evidence: different candidate, different runtime, different namespace, different mirror. Never re-run the same acquisition or invocation unchanged.
- These helpers are shell functions in the command environment; if a registered name still resolves to "not found", confirm the call runs in the normal shell context (they are not exported into a fresh `sh -c`) and fall back to the registered path from `tool-index.tsv`.
- A tool that needs a runtime the device lacks (no JVM, no Python, wrong ABI) is a *different* acquisition: install the runtime first, or choose a route that does not need it.
- Two identical failures on the same route mean the route is wrong, not the tool. Say what it proved and change layer.

## Report
- Capability needed, how it was found (search → official source), artefact + version + ABI, verification command and result, registration line, remaining gap or proven external requirement.

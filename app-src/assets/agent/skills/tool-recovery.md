# Tool recovery

Use when a required capability is unavailable, misconfigured, incompatible, or failed at runtime.

1. Read the live inventory and the shared registry before searching or downloading anything; test the closest installed candidate with a harmless `--version`/`--help`/sample.
2. Classify the failure before retrying: missing binary, missing runtime (JVM/Python), ABI mismatch, permission/SELinux, namespace visibility, network, or bad input. Each class has a different fix.
3. Acquisition happens inside the shared cache only: `agent_tool_find <name>` -> `agent_tool_resolve <name>` -> `agent_tool_list` once -> `agent_tool_acquire_known` for a curated source, or `agent_tool_setup <name> <version> <abi> <official-url> [entry]` for an unlisted executable/JAR/zip/tar/tar.gz. The helper unpacks, finds the entry, and registers it; verify a harmless command afterward with `agent_tool_exec`, then reuse the registered route. Use `agent_tool_acquire` only when a custom package-manager/setup command is required. Never guess a cache path; never re-download what is already registered.
4. These helpers are shell functions in the command environment. If a name resolves to "not found" even though registration succeeded, check that the call runs in the normal shell context (they are not exported to a fresh `sh -c`), and fall back to `command -v` plus the registered path from `tool-index.tsv`.
5. After any failure, pivot on changed evidence: different candidate, different runtime, different namespace. Never re-run the same acquisition or invocation unchanged.
6. Keep the verified launch context with the registration (java wrapper vs direct exec, required env, working directory), because "which command actually worked" is the part a later run cannot reconstruct.
7. A download that succeeds is not a working tool: the registration step exists to force one real execution first.

## Report
- Candidate tested, failure class, chosen alternative, verified path, registration line, remaining gap.

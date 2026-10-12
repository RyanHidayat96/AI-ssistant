# Tool recovery

Use when a required capability is unavailable, misconfigured, incompatible, or failed at runtime.

1. Read the live inventory and the shared registry before searching or downloading anything; test the closest installed candidate with a harmless `--version`/`--help`/sample.
2. Classify the failure before retrying: missing binary, missing runtime (JVM/Python), ABI mismatch, permission/SELinux, namespace visibility, network, or bad input. Each class has a different fix.
3. Acquisition happens inside the shared cache only: `agent_tool_find <name>` -> `agent_tool_list` -> `agent_tool_acquire` -> unpack inside `$TOOLS/shared/...` -> verify a harmless command -> `agent_tool_register_shared`. Never guess a cache path; never re-download what is already registered.
4. After any failure, pivot on changed evidence: different candidate, different runtime, different namespace. Never re-run the same acquisition or invocation unchanged.
5. Keep the verified launch context with the registration (java wrapper vs direct exec, required env, working dir).

## Report
- Candidate tested, failure class, chosen alternative, verified path.

# Tool recovery

Use when a required capability is unavailable, misconfigured, incompatible, or failed at runtime.

1. Read live inventory and shared registry before searching/downloading. Test closest installed candidate with harmless version/help/sample.
2. Check executable bit, ABI, dynamic libraries, runtime namespace, Android user, and input compatibility separately.
3. Reuse verified compatible candidate. Store reusable installation in shared cache; task-only helper stays in session workspace.
4. Register tested path with version, source, checksum when available, launch context, and purpose.

After failure, pivot on changed evidence. Never retry same acquisition or invocation unchanged.

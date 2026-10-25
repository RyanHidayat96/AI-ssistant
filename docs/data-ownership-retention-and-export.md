# Data Ownership, Retention, and Export Contract

## Store ownership

| Store | Owner | Durable truth | Retention/cleanup rule |
|---|---|---|---|
| Run ledger/checkpoint | `DurableRunRepository` | Run events, plan, tools, evidence, recovery | Preserve active and recent runs; migration and backup before destructive cleanup. |
| Session/transcript | `SessionStore`, `SessionLog`, `SessionRepository` | User/assistant/tool history and session metadata | Page lazily; archive/tombstone before purge. |
| Provider/model settings | `ModelStore`, `ModelRepository`, `AndroidKeystoreProviderSecretStore` | User-selected provider/model configuration; opaque credential reference | Android Keystore holds credential value; metadata/transcript/export keep only reference or redaction. |
| Skill documents | assets plus `AgentDocuments`/`AgentSkills` | Versioned static instruction package | Package manifest; catalog lazy-load; never copy into every context. |
| Memory | `AgentMemory`, `ToolMemory` | Scoped reusable fact/path/tool knowledge | Freshness, provenance, invalidation, selected cleanup. |
| Tool source/workspace | `ToolSourceRegistry`, `ToolWorkspace` | Shared validated dependencies and isolated run artifacts | Never delete active/shared validated tool with per-run cleanup. |
| Attachments/evidence | Future typed evidence repository | Blob metadata, hash, redaction, relation to run | Quota and explicit payload export option. |
| UI state | Future durable UI-state store | Draft, pins, tags, folder, filters, viewport, expansion | Disposable projection may reset; transcript/run truth may not. |
| Diagnostics/audit | Future bounded diagnostic store | Correlation, status, timing, redacted audit | No raw secret/private body by default. |

## Export contract

The target portable export is versioned JSON first, Markdown companion second.

JSON bundle must contain manifest, schema version, redacted session metadata, ordered event index, payload/blob references, artifact/evidence index, hashes, truncation/omission markers, capability snapshot, run outcome, and limitations. It must not contain provider secret, auth cookie, raw private storage dump, or executable replay instruction.

Current v2 export indexes every saved transcript bubble and every durable run event. Each index row
has immutable source coordinates; durable rows preserve run ID, epoch, sequence, event type, and
payload reference. Full records remain in `session` and `durable_runs`, so index rendering never
needs to infer chronology from a current UI layout.

Import opens an inert diagnostic session. Imported command/tool/action records cannot execute because they are displayed or indexed.

## Migration rules

1. Read old schema before writing new schema.
2. Make backup snapshot and journal migration state before mutation.
3. Use versioned adapter or explicit safe rollback state.
4. Preserve valid prefix/events when record/blob is malformed.
5. Report skipped/corrupt material visibly; never silently delete it.
6. Cleanup order preserves active run, checkpoint, evidence index, session metadata, and shared validated tool before cache, preview, completed workspace, or export copies.

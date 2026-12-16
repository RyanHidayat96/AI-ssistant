# Desktop-to-Android Replacement Matrix

| Wrapper/runtime domain | Desktop reference responsibility | AI-ssistant owner | Phase | Acceptance proof |
|---|---|---|---|---|
| App-server/runtime | Long-lived live turn authority | `AgentService`, `AgentRunCoordinator`, `DurableRunRepository` | 2 | Process kill/restart rehydrates one run. |
| Browser cache | Fast non-authoritative session cache | View state plus durable repository | 2, 7 | Cache loss never loses durable transcript. |
| Event mapping | Normalize live notifications | Canonical `RunEvent` projector | 1 | Deterministic replay test. |
| WebSocket request replay | Request ID and parameter-hash dedupe | Coordinator intent dispatcher | 2, 10 | Retry conflict/dedupe test. |
| Session summary/transcript | Summary first, page history/detail | `SessionRepository` and transcript controller | 7 | Recent-page/older-cursor test. |
| Queue/draft/preset | Backend-owned UI state | Durable queue/draft/settings repositories | 7, 10 | Restart and draft-precedence test. |
| Terminal | Buffered long-lived shell process | Execution adapter plus `ToolWorkspace` | 6 | Detach/cancel/exit/output-cap test. |
| Workspace/file/Git | Selected project, diff, review | Workspace/Git adapters | 6 | Path boundary/diff/unavailable test. |
| Attachments | Upload, quota, durable relation | Attachment/evidence repository | 8 | Retry/quota/recovery test. |
| Catalog/plugin/MCP | Skills, tools, integrations lifecycle | Capability catalog and source registry | 5 | Page/reload/failed-server isolation test. |
| Auth/profile/config | Per-profile state and secure credentials | Settings/profile/Keystore boundary | 7 | Profile isolation and secret-redaction test. |
| Notifications/automation | Durable task visibility and schedules | Task center, notification, scheduler | 10 | Restart and overlap-prevention test. |
| Computer use | Visual/input capability | `AgentA11y`, capture adapter, target lease | 11 | Own-overlay exclusion and action routing test. |
| CSS/component system | Chat/workspace stateful UI | Native token and component system | 9 | Snapshot, accessibility, font-scale, RTL test. |
| Health/metrics/audit | Operator visibility | Diagnostics/audit/health repository | 12 | Low-storage/corruption/redaction test. |
| Build/distribution | Signed desktop distribution | APK build/sign/install/upgrade contract | 13 | Clean build and upgrade/rollback test. |

## Non-portability decisions

- No browser, Rust gateway, desktop runtime, desktop terminal, external binary, session payload, or credentials are packaged into AI-ssistant.
- Android replaces browser owner/viewer roles with local profile ownership and Android platform permission state. Remote multi-user hosting is not silently implied.
- `WorkManager` is only for deferred idempotent maintenance. It is not an interactive target-operation executor.
- Android accessibility/capture limitations are evidence states. They are not treated as successful observation/action.

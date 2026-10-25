# Android Runtime Capability Matrix

## Capability states

Every runtime capability must expose `available`, `unavailable`, `validating`, `degraded`, or `failed`, with evidence timestamp, probe source, remediation, and expiry. A missing capability never becomes assumed truth in model context.

| Capability | Non-root baseline | Root variants | Current anchor | Required later proof |
|---|---|---|---|---|
| Model/provider network | Standard app network | Same | `AiClient`, `ProviderRetryPolicy` | Offline, 429, reconnect, manual retry. |
| Durable execution | Foreground-capable service when needed | Same | `AgentService`, coordinator | Doze, process kill, notification permission. |
| Shell command | App-UID or supported bridge | Magisk, KernelSU, APatch, other granted shell | `RootShell`, `ToolWorkspace` | Exact adapter/source/exit evidence. |
| Reusable tool | App/tool workspace if valid | Shared root-visible only if validated | `ToolMemory`, `ToolSourceRegistry` | Source hash/version/reuse/cleanup. |
| Accessibility observation/action | Requires user-enabled service | Same | `AgentA11y`, `AgentWindowFilter` | Bound/unbound, empty/custom UI, own-overlay filter. |
| Overlay and border | Requires overlay grant | Same | `OverlayHub`, `AgentBorder` | Operation lease, user takeover, target switch. |
| Screenshot/capture | Android and target restrictions apply | Same | capture adapter future | `FLAG_SECURE`, custom surface, redaction evidence. |
| Storage/workspace | App-private and SAF where granted | Additional roots only if capability proves it | `ToolWorkspace` | Path containment, low storage, cleanup. |
| Voice/STT | Microphone/runtime recognizer available | Same | `MainActivity` voice methods | Permission, audio focus, interruption, bilingual fallback. |
| Notifications | Android channel/permission state | Same | `MainActivity`, `AgentService` | Denied/granted and background task status. |

## Lifecycle inputs

Later phases must test these independently: Activity recreation, configuration change, background/foreground, process kill, force stop, reboot policy, network switch, Doze/app standby, notification denial, battery restriction, low storage, low RAM, provider outage, Accessibility disconnect, overlay denial, and target-app user takeover.

## Target-operation rules

1. A target lease records target package/window, observation revision, intended action, focused field, action result, and last verified postcondition.
2. AI-ssistant overlay, border, composer, and windows are excluded before target observation/action/evidence reaches model or tool loop.
3. Border state follows target-operation lease, not generic thinking.
4. Text injection verifies target package/window/focus immediately before action; it must not route into AI-ssistant composer.
5. Secure/custom/Unity/no-node UI creates an explicit limitation evidence record, never a fabricated observation.

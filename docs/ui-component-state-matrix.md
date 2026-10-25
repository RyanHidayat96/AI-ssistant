# UI Component and State Matrix

| Component | Source of truth | Required states | Heavy detail policy |
|---|---|---|---|
| Session row/drawer | Session summary projection | active, waiting, paused, failed, complete, archived, attention | Summary only; transcript detail on open. |
| User message | Immutable intent event | pending, acknowledged, queued, edited/forked | Attachment preview bounded. |
| Assistant final | Terminal run projection | complete, stopped, failed, partial | Expand raw activity and evidence. |
| Live activity card | Active ledger projection | planning, running, waiting provider, waiting target, paused, recovering, stopping | Latest meaningful milestone visible; plan/commands/files/evidence lazy. |
| Command group | Correlated tool/command events | queued, running, detached, exit, timed out, cancelled, failed | Output tail by default; complete output explicit. |
| Tool/evidence card | Typed evidence record | available, unavailable, redacted, truncated, failed | Load payload only on expansion. |
| File/diff/artifact card | Workspace/artifact index | changed, generated, verified, unavailable, binary | Preview capped; full detail separate. |
| Composer | Durable draft plus active intent state | idle, sending, queued, steering, stopped, retry available | Never overwritten by late hydration. |
| Task center/notification | Queue/run/notification store | unread, active, waiting, failed, scheduled, completed | Deep-link to immutable run projection. |
| Target-operation indicator | Target lease projection | observing, acting, short operational reasoning, user takeover, ended | Border never represents generic model thinking. |

## UI invariants

- Every visual item keys expansion/collapse and selection by stable event/item ID.
- Incoming stream update never removes a committed milestone while run remains active.
- Final report replaces live *presentation* only; activity details remain expandable.
- Auto-scroll only when user is already near newest content. Otherwise show a newest/unread control and preserve anchor.
- Large code, table, command, diff, image, and transcript data are lazy, bounded, and recycled.
- Every state has dark/light, large-font, RTL, TalkBack, copy feedback, loading, retry, and error behavior.

# Target operation manual matrix

Run this matrix on a real Android device after each release that changes Accessibility, overlay, border, or task recovery. The border frame is an activity indicator only and must not steal focus or appear in target observations (only its dedicated Stop button accepts click input to cancel an active run).

| Scenario | Setup | Expected result |
| --- | --- | --- |
| Non-root Accessibility action | Enable AI-ssistant Accessibility, open an ordinary target app, observe then click/input/scroll a node | Target action succeeds through its node. AI-ssistant overlay and border are absent from observation/action candidates. |
| Root raw-input fallback | Root enabled; target has canvas UI with no actionable nodes | Overlay enters short isolation only for raw input/capture, then restores. Input never lands in AI-ssistant composer. |
| Own overlay exclusion | Keep user overlay visible over target; request `observe_app` | Output contains only target application tree. `dumpsys` diagnostics passed to model omit every AI-ssistant owned window block. |
| Border action phase | Perform click, text entry, scroll, and target launch | Translucent border + status pill appear for active target operation alongside the clickable Stop button; own overlay/border views stay excluded from Accessibility |
| Short planning phase | Execute a target action then allow one short next-step decision | Target remains foreground with dim reserved border. No AI-ssistant foreground bounce occurs. |
| Long/non-target phase | Let agent switch to long reasoning, build, or unrelated shell work | Border clears and session returns only after target operation lease is idle. |
| Home or user app switch | While task runs, press Home or open another app | Agent remains background; no forced AI-ssistant foreground. Border is not recreated without an active/reserved target lease. |
| Stop | Stop during target operation | Border clears. Lease is terminal/released. Target action is not replayed on resume. |
| Process recovery | Interrupt app after successful target observation; reopen session | Durable lease restores only dim target reservation when still fresh. No target launch, input, or focus change is replayed. |
| Accessibility reconnect | Toggle service off/on during scroll | Operation reports reconnect/target change safely. New observation is required before a later action. |

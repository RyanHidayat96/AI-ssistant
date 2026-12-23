# UI and accessibility

Use for visible target state, assistive UI automation, or when deciding whether semantic controls are available.

1. Observe the exact target package, foreground window, visible nodes, focus, and editable target before acting.
2. Prefer node IDs, labels, content descriptions, role, and state over coordinates. Refresh after transitions and never reuse stale nodes.
3. Keep the assistant overlay excluded from evidence and input. Verify raw visual/input isolation before a global coordinate fallback.
4. If the tree is empty, record only that limit; use one bounded screenshot, shell, or target-specific fallback to separate hypotheses.
5. Verify every interaction from the new target state, not from the dispatch return value.
6. An accessibility service that is enabled but crashed yields an empty tree: check the service state (`dumpsys accessibility` - look at Bound vs Crashed, not only the enabled setting string) before concluding the app exposes nothing.

## Reading a tree for evidence
- A node's identity is its text OR content description OR resource id: record which one you used, because one of them changes with locale and another with theme.
- Packed lists recycle nodes: after a scroll, the same id can describe a different item. Re-read the text, never a cached node.
- Focus and IME state matter for text entry: confirm the editable node is focused before typing, and re-check after the keyboard opens.
- `dumpsys window | grep mCurrentFocus` is the cheap proof of which window is actually in front; a dump taken during a transition can describe the previous window, so delete the file and re-dump instead of trusting the first result.
- Non-application windows (overlays, toasts, permission dialogs) appear in the dump with the owning package in the window line - filter for them explicitly when they are the target.

## When semantics fail
- Canvas/WebView/game surfaces expose almost nothing: fall back to coordinate input derived from the rendered image, or to a shell/network route that is more reliable than pixels.
- Native dialogs from the system (permission, SIM, battery) belong to another package: treat them as windows, not as the app's nodes.

## Scrolling screenshots and coverage checks
- For scrollable lists or "screenshot top N items" requests, call `take_screenshot(scroll_pages=2..4)` instead of manual fast swipes. It uses anti-fling deceleration, waits for post-scroll settle, detects end-of-list, checks foreground continuity, and stitches frames vertically into one tall PNG (or returns all overlapping frames if stitching falls back).
- Check `CAPTURED_VISIBLE_CONTENT` (`fully_visible` vs `clipped_edges`) and the attached image before replying: every item you name in your answer must appear completely and unclipped inside the embedded screenshot(s). Do not cite items from discarded/earlier frames unless they are visible in an embedded PNG.

## Report
- Target, observation, action, resulting state, node identity used, remaining uncertainty.

# Mobile UI and UX

Use when designing, auditing, or changing Android/mobile screens, overlays, input behavior, typography, navigation, or interaction feedback.

1. Identify the primary task, screen state, user context, device constraints, system bars, keyboard, touch reach, accessibility needs, and theme.
2. Give controls a clear hierarchy: the primary action is visible, destructive/state-changing controls are distinct, and transient progress does not obstruct content.
3. Design the loading, empty, error, disabled, retry, long-content, and interrupted states alongside the normal path.
4. Check contrast, text scale, truncation, target size, focus order, screen-reader label, scroll reachability, and dark/light appearance.
5. Validate with representative narrow and tall screens plus the actual interaction path — never static layout inspection alone.
6. Keep interactive targets at least 48dp and reachable with one thumb.

## Report
- Screens/flow changed, states covered, verification method, accessibility notes.

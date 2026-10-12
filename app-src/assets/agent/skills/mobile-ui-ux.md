# Mobile UI and UX

Use when designing, auditing, or changing Android/mobile screens, overlays, input behaviour, typography, navigation, or interaction feedback.

1. Identify the primary task, screen state, user context, device constraints, system bars, keyboard, touch reach, accessibility needs, and theme.
2. Give controls a clear hierarchy: the primary action is visible, destructive/state-changing controls are distinct, and transient progress does not obstruct content.
3. Design the loading, empty, error, disabled, retry, long-content, and interrupted states alongside the normal path.
4. Check contrast, text scale, truncation, target size, focus order, screen-reader label, scroll reachability, and dark/light appearance.
5. Validate with representative narrow and tall screens plus the actual interaction path - never static layout inspection alone.
6. Keep interactive targets at least 48dp and reachable with one thumb.

## Measurement without a designer's eye
- Geometry audit: dump the UI tree, convert bounds to dp, and check for (a) mixed gutters, (b) rows below 48dp, (c) content clipped at the parent's edge, (d) elements that overlap.
- A single dominant left edge is the sign of a disciplined layout; two or three competing edges read as messy.
- The keyboard is part of the layout: `adjustResize` behaviour changed on modern Android, so an input row that looks fine with the keyboard closed can be covered when it opens. Verify with the keyboard up.
- Focus and scrolling bugs look like content bugs: a scroll that jumps on open, or a caret that leaves the field on re-render, are focus/scroll issues, not styling.
- Long sections must be collapsible; an expanding panel that pushes the primary input off-screen is a broken screen even when the styling is fine.
- Verify with the real content length (the longest realistic message), not with placeholder text.

## Verifying a change
- Re-dump and compare geometry before/after; a fix that only exists in code is not verified.
- Pixel-level proof when geometry is ambiguous: capture a screenshot and inspect the specific region.
- Check the states the user will hit: busy, error, offline, permission-denied, very long list, tiny screen, large font.

## Report
- Screens/flow changed, states covered, verification method (tree/pixels/interaction), accessibility notes, remaining risk.

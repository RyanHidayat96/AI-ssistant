# Computer use and UI

Use when automating applications, windows, and graphical user interfaces across desktop and mobile environments.

## Target selection discipline

1. Never guess window handles or process IDs. Always query the running application list and window tree first.
2. Require exactly one target window: filter candidate windows by package name, executable path, and window title regex. If zero or multiple windows match, resolve the ambiguity before dispatching input.
3. Window state activation:
   - Before interacting, bring the target window to the foreground and activate it.
   - Check window state: if minimized or off-screen, restore it to visible viewport bounds.
   - Verify that the target window has input focus before sending keyboard or touch events.

## Two-cell interaction loop

Follow a strict sequential cycle for UI operations:
1. Observe: inspect the accessible node tree or capture screen state. Identify target elements by stable selectors (resource ID, accessibility label, text content, class role).
2. Act: dispatch exactly one focused action (click node, type text, scroll element, press key).
3. Refresh: re-observe immediately to confirm the visual or structural state change.

Node IDs, element indices, and coordinates are valid ONLY for the observation that produced them. Never reuse coordinates across page transitions or after window resize.

## Hierarchy: Accessibility tree before coordinates

1. Semantic node action: always prefer accessibility node actions (`click`, `setText`, `scroll`) over raw coordinate taps. Node actions bypass physical hit-testing and avoid overlay interference.
2. Coordinate fallback: when an element is unexposed in the accessibility tree (e.g., custom Canvas, OpenGL game view, custom web view), compute coordinates relative to the verified target window bounds.
3. Verification: verify the resulting state after every action; never treat event dispatch success as proof of the intended application change.

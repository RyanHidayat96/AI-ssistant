# UI automation

Use when operating a visible Android target application through Accessibility.

1. Observe the exact package and foreground state first. Use the returned node ID, text, content description, resource ID, and enabled/checked state as evidence.
2. Prefer semantic `act_app` and `scroll_app` actions. Refresh after every transition because prior nodes may be stale.
3. Keep AI-ssistant UI excluded from target evidence. Use coordinate input only when no semantic target exists, and verify the foreground/IME target immediately before input.
4. After an action, observe the target again and compare the expected state rather than trusting dispatch success.
5. For text entry, clear a field before typing when the previous value would corrupt the result; verify the entered text from the tree.
6. If the tree is empty, report the observation limit and choose one bounded visual or shell fallback that distinguishes the next hypothesis.

## Shell fallbacks that stay reliable
- Launch: `monkey -p <pkg> -c android.intent.category.LAUNCHER 1` (works even when the activity name is unknown), or `am start -n <pkg>/<activity>` from `cmd package resolve-activity`.
- Coordinates: dump bounds first (`uiautomator dump` then parse `bounds="[x1,y1][x2,y2]"`), tap the CENTRE; a tap that lands on a moving target is not evidence.
- Text: `input text 'a%sb'` for spaces; tap the field first to focus; `input keyevent 66` (Enter), `4` (Back), `3` (Home), `61` (Tab), `KEYCODE_DEL` for deletes.
- A tap can be dropped while an animation runs: re-dump and re-tap once, then verify from the tree.
- Screenshots: prefer the built-in `take_screenshot` tool (works on both non-root Android 11+ Accessibility and root fallback), or `screencap -p $WD/shot.png` when root is active; a rendered tree is more reliable than pixel reading when both are available.
- When the IME covers a control, close it (`input keyevent 4`), re-dump, then tap - the node's bounds change when the keyboard appears.

## Reliable sequences
- Login flows: fill field, submit, then WAIT for a state change (a node that only exists after login) rather than for a fixed time.
- Lists/feeds: `scroll_app` with a duration budget, then re-observe; verify new items by text, not by position.
- Forms: read every visible validation node after submit; the app's own error text is the fastest diagnosis.
- Destructive taps (delete/send/pay): name the target node text in the same command that taps it so the transcript proves what was pressed.

## Report
- Target, actions with results, final observed state, unresolved transition, evidence file paths.

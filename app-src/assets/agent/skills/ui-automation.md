# UI automation

Use when operating a visible Android target application through Accessibility.

1. Observe the exact package and foreground state first. Use the returned node ID, text, content description, resource ID, and enabled/checked state as evidence.
2. Prefer semantic `act_app` and `scroll_app` actions. Refresh after every transition because prior nodes may be stale.
3. Keep AI-ssistant UI excluded from target evidence. Use coordinate input only when no semantic target exists, and verify the foreground/IME target immediately before input.
4. After an action, observe the target again and compare the expected state rather than trusting dispatch success.
5. For text entry, clear a field before typing when the previous value would corrupt the result; verify the entered text from the tree.
6. If the tree is empty, report the observation limit and choose one bounded visual or shell fallback that distinguishes the next hypothesis.

## Report
- Target, actions with results, final observed state, unresolved transition.

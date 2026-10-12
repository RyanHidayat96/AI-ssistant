# UI automation

Use when operating visible Android target application through Accessibility.

1. Observe exact package and foreground state first. Use returned node ID, text, content description, resource ID, and enabled/checked state as evidence.
2. Prefer semantic `act_app` and `scroll_app` actions. Refresh after every transition because prior nodes may be stale.
3. Keep AI-ssistant UI excluded from target evidence. Use coordinate input only when no semantic target exists and verify foreground/IME target immediately before input.
4. After action, observe target again and compare expected state rather than trusting dispatch success.

If tree is empty, report observation limit and choose one bounded visual or shell fallback that distinguishes next hypothesis.

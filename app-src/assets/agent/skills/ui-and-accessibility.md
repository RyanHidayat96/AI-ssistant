# UI and accessibility

Use for visible target state, assistive UI automation, or when deciding whether semantic controls are available.

1. Observe the exact target package, foreground window, visible nodes, focus, and editable target before acting.
2. Prefer node IDs, labels, content descriptions, role, and state over coordinates. Refresh after transitions and never reuse stale nodes.
3. Keep the assistant overlay excluded from evidence and input. Verify raw visual/input isolation before a global coordinate fallback.
4. If the tree is empty, record only that limit; use one bounded screenshot, shell, or target-specific fallback to separate hypotheses.
5. Verify every interaction from the new target state, not from the dispatch return value.
6. An accessibility service that is enabled but crashed yields an empty tree: check the service state before concluding the app exposes nothing.

## Report
- Target, observation, action, resulting state, remaining uncertainty.

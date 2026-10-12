# UI and accessibility

Use for visible target state, assistive UI automation, or when deciding whether semantic controls are available.

1. Observe exact target package, foreground window, visible nodes, focus, and editable target before acting.
2. Prefer node IDs, labels, content descriptions, role, and state over coordinates. Refresh after transitions and never reuse stale nodes.
3. Keep assistant overlay excluded from evidence and input. Verify raw visual/input isolation before global coordinate fallback.
4. If tree is empty, record only that limit; use one bounded screenshot, shell, or target-specific fallback to separate hypotheses.

Verify every interaction from new target state, not from dispatch return value.

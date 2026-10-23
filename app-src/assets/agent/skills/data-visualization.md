# Data visualization

Use when creating in-conversation interactive tools, dynamic charts, reactive simulations, visual parameter tuners, or interface previews.

## When to visualize

- Create an inline visual when the user needs to explore 'what happens when', compare multi-scenario data, understand spatial or state relationships, or tune interactive parameters.
- For simple tabular data, return a clean Markdown table directly. Do not generate visualization files for simple tables.
- For static software architectures, dependencies, or sequential flows, prefer a standard Mermaid diagram block.
- For dynamic data, interactive exploration, sliders, animations, or UI mockups, produce a self-contained HTML visual fragment.
- Never create a visualization merely because data is mentioned; create it only when visual interaction materially improves comprehension or decision-making.

## Technical contract for inline HTML

1. Fragment shape: author a clean HTML fragment without `<!doctype>`, `<html>`, `<head>`, or `<body>` wrappers.
2. Self-contained styling:
   - Use CSS variables that inherit the host dark theme: `var(--foreground)`, `var(--muted-foreground)`, `var(--background)`, `var(--accent)`, `var(--border)`, `var(--card)`.
   - Ensure high contrast (WCAG AA compliant, at least 4.5:1 for body text and 3:1 for graphical controls).
   - Lay content flush left; avoid fixed full-bleed wrappers that break auto-sizing.
3. Pure client-side execution:
   - Use vanilla JavaScript. Do not depend on external CDNs or network fetches.
   - Attach interactive listeners to elements scoped under a unique root element ID.
   - For interactive controls (sliders, toggles, number inputs), update the rendered visual state immediately upon input.
4. Data efficiency:
   - Keep total fragment size under 1 MB.
   - For large datasets, downsample, bin, or aggregate data before injecting it into the markup. Drop unused precision and metadata fields.
5. Delivery:
   - Write the HTML file to a durable path in the session workspace: `$WD/<title>.html`.
   - Reference the artifact cleanly in the final response using the platform's preview tag or media link.

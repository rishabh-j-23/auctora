# Auctora Design System

Operate-mode dashboard: flat, restrained, dense enough to scan, quiet enough to use repeatedly.
Guided by Impeccable (Operate / Restrained) and Improve Dashboard UI (data drives form).

## Tokens (`frontend/src/index.css`)
- Surfaces: `--color-ink-950` `#090b10` (content), `--color-ink-900` `#0d1016` (sidebar/topbar), `--color-surface-raised` `#11151e` (cards/tables).
- Text: `--color-text-primary` `#e8ecf3`, `--color-text-secondary` `#98a4b8`, `--color-text-muted` `#7c8aa3` (≥4.5:1 on dark surfaces).
- Border: `--color-border-subtle` `rgba(148,163,184,0.13)` — elevation declared once (border, no wide shadow or gradient).
- Accent: emerald (`emerald-400`) for primary actions, active nav, and semantic success only. Status chips use semantic tones (mint/amber/rose/sky/violet).
- Font: Inter for UI; JetBrains Mono for IDs, code, schemas, hashes, and numeric readouts.

## Layout & patterns
- `PageHeader`: title + one-line description left; right-aligned action group (secondary then primary), bottom hairline.
- Cards (`.panel`): `.card-header` (title left, actions right), `.card-body`, `.card-footer` (right-aligned actions). No nested cards.
- Tables (`.table-wrap` / `.data-table`): compact rows, uppercase headers, `.num` right-aligned tabular numerals, `.actions` right-aligned row controls, expandable detail rows for schemas/payloads/notes, horizontal scroll on narrow viewports.
- Progressive disclosure: primary workflow actions always visible; row-level edit/delete/copy in the right action cell; optional details and decision notes behind row expansion.
- Responsive: sidebar collapses to a full mobile drawer with all routes, workspace switcher, pending badge and sign out.

## Don't
- No decorative gradients, two-axis background grids, hero-metric card grids, equal-size icon+heading card walls, or section-numbered step cards.
- No raw hex or palette classes in components; use the semantic tokens above.

# UI Redesign Technical & Visual Design

## 1. Component & File Scope (`apps/web/**` Only)

| File | Responsibility |
| :--- | :--- |
| `src/style.css` & `index.html` | Semantic `--ph-*` CSS custom properties for Light (`#FCFCF9`) & Dark (`#191A1A`), Tailwind v4 `@custom-variant dark`, `tabular-nums` helper, focus-visible ring, `prefers-reduced-motion`, clean page title & fonts |
| `src/App.vue` | Responsive Quiet-UI shell: desktop left `240px` rail (`<aside>` + `<nav aria-label="Primary">` + theme/login footer) + mobile compact header/nav strip |
| `src/views/PlazaView.vue` | Centered editorial Discover feed (`max-w-[960px]`), `/` keyboard shortcut search bar, channel pills, segmented sort toggle, featured lead card + crisp feed cards, pagination, skeleton/empty/error states |
| `src/views/EventDetailView.vue` | Desktop `lg:grid-cols-12` split (`lg:col-span-8` reading canvas + `lg:col-span-4` sticky citation drawer), top horizontal source strip, Markdown download, on-demand summarize & bounded polling preserved untouched in behavior |
| `src/components/event/CiteChip.vue` | Compact monospace `[A1-S1]` interactive badge with active teal highlight & accessible `aria-pressed` |
| `src/components/event/KeyMetricsGrid.vue` | Hairline metric tiles with prominent `tabular-nums` values and `[cite_id]` |
| `src/components/event/SourceMosaicList.vue` | Clean complementary angle cards with source badge & `[cite_id]` |
| `src/components/event/CitationTimeline.vue` | Minimal 1px vertical timeline rail, neutral `node_type` badge, `tabular-nums` timestamp, `[cite_id]` |
| `src/components/event/CitationSourceList.vue` | Sticky-drawer-ready citation cards scrolling smoothly via `scrollIntoView({ behavior: 'smooth', block: 'nearest' })` inside the sticky container (no abrupt full-page jumps on desktop!) |
| `src/components/ViewPlaceholder.vue` | Aligned with `--ph-*` tokens for `/radars`, `/notifications`, `/admin`, `/login` |

## 2. Key UX Details
- **Zero-Jump Citation Highlight on Desktop**: Because `CitationSourceList` sits inside `lg:sticky lg:top-6 lg:max-h-[calc(100vh-3rem)] lg:overflow-y-auto`, calling `el.scrollIntoView({ block: 'nearest', behavior: prefersReduced ? 'auto' : 'smooth' })` scrolls *only* the right citation drawer when needed while preserving the user's exact reading line on the left.
- **Keyboard `/` Search Focus**: Pressing `/` in `PlazaView` (when not typing in an input) focuses the search box; `Escape` blurs it. Listener cleaned up in `onUnmounted`.
- **Theme Continuity**: Existing `useThemeStore` (`src/stores/theme.ts`) already manages `html.dark` + `localStorage` + `prefers-color-scheme`; new `--ph-*` variables react automatically with zero store rewrite.

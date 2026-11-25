# UI Redesign Implementation Checklist

1. Update `apps/web/src/style.css` & `apps/web/index.html` with `--ph-*` dual-theme semantic tokens, typography defaults, focus rings, and reduced-motion rules.
2. Redesign `apps/web/src/App.vue` into the Perplexity-style slim left sidebar rail (desktop) + compact top header (mobile) with WCAG 1.4.1 active indicators and theme toggle.
3. Redesign `apps/web/src/views/PlazaView.vue` into the editorial Discover feed (centered canvas, `/` search focus, channel pills, segmented sort, featured top card + clean event stream, pagination, skeletons).
4. Redesign `apps/web/src/views/EventDetailView.vue` and `apps/web/src/components/event/{CiteChip,KeyMetricsGrid,SourceMosaicList,CitationTimeline,CitationSourceList}.vue` into the 8/4 desktop split with top horizontal source strip and sticky right citation drawer (preserving all summarize/polling/export/404 behavior).
5. Refresh `apps/web/src/components/ViewPlaceholder.vue` to match `--ph-*` tokens.
6. Run quality gates: `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build`.

# PRD — Slice 8: Global AI Copy, Citation UX & Anti-Robot-Speak Overhaul

## 1. Goal

Eliminate robotic AI phrasing, raw machine citation codes (`[A2-S1]`), broken jump links, and leaked engineering jargon across the entire PulseHub stack (`apps/worker-py`, `apps/api-java`, `apps/web`, `contracts/`) so every AI answer, event summary, radar digest, email, export, and UI surface reads like a crisp, trustworthy, Perplexity-grade human editorial product.

## 2. Evidence Baseline

Based on the 3-track read-only audit reports under `.trellis/tasks/12-10-ai-copy-citation-ux-audit/research/`:
- `01-py-ai-prompts-audit.md`: Audited prompts + live DB (`375` events, `9` QAs, `2` digests) — found broken Chinese sentence splitting (`45.7%` giant quotes up to 959 chars), missing `event_id` on `50/50` QA & `16/16` digest citations, `66.7%` QA robot openings (`根据已审核语料`/`总体而言`), `55.5%` events copying hardcoded `2026-11-25T08:00:00Z` into timelines, `21.6%` Stage-2 essay clichés (`凸显了`/`折射出`/`现实意义`), and hidden `"Stage-2" in system_prompt` `max_tokens` coupling.
- `02-web-ai-ux-copy-audit.md`: Found 12 frontend AI text surfaces dumping raw `{{ ... }}` with unclickable `[A2-S1]` codes, buried/collapsed citations without top source-chip strips, unclickable `<h3>` citation titles, literal `cite_id` shown to users, duplicate `id="citations-heading"`, and pervasive compliance/NLP jargon.
- `03-fullstack-product-copy-audit.md`: Confirmed 0 banned legacy words, found raw English Java class names (`DevLogMailSender`) & Bean Validation messages leaking to Chinese UI toasts, raw `[A1-S1]`/enums in `MarkdownBriefRenderer` & RSS, and cross-page naming drift.

## 3. In Scope (P0 + P1 Full Remediation)

1. **Contracts (`1.3.1`, backward-compatible)**:
   - Add optional nullable `event_id` to `CitationItem` in `contracts/openapi-skeleton.yaml` so Global/Channel/Radar Q&A and Radar Digest citations support direct in-app `/events/:id` links alongside external source `url`.
2. **Python AI Engine (`apps/worker-py`)**:
   - Fix Chinese sentence splitter in `citations.py` (split on Chinese punctuation without requiring spaces, cap quote length cleanly).
   - Feed real article `published_at` into `build_numbered_corpus`, populate `event_id` on hydrated citations, and remove hardcoded `2026-11-25T08:00:00Z` example bait from Stage-2 prompt.
   - Decouple `max_tokens` selection in `safety.py` from `"Stage-2" in system_prompt` string checks.
   - Rewrite QA, Stage-2 Summary, and Radar Digest prompts to enforce natural journalistic Chinese: ban robotic openers (`根据已审核语料`, `综上所述`, `总体而言`, `值得注意的是`, `凸显了`, `折射出`, `现实意义`), ban bare `(A1、A2)` references, prevent forced length padding / fake metrics, deduplicate `source_mosaic`, and eliminate repetitive digest bullets.
   - Polish cold compliance/fallback copy in `qa_engine.py`, `digest_engine.py`, and channel descriptions (`stores.py`) while preserving all fail-closed safety invariants.
3. **Java Control Plane (`apps/api-java`)**:
   - Extend `CitationItemResponse` with optional `event_id` (preserving 6-arg compatible constructor) and propagate `event_id` through `QaService`, `RadarWorkspaceService`, and `EventQueryService`.
   - Localize channel-test messages (`DevLogMailSender`, `SmtpMailSender`, `WebhookClient`) and polish email/webhook templates (`AuthService`, `RadarMatchDeliveryService`, `NotificationChannelService`) to natural Chinese without leaking Java class names.
   - Upgrade `MarkdownBriefRenderer` (Chinese channel/status labels, readable timestamps, clickable `[1](url)` citation links instead of bare `[A1-S1]`) and `PersonalRssService` (strip bare `[A1-S1]` from RSS text).
4. **Vue 3 Web SPA (`apps/web`)**:
   - Build reusable safe-rendered citation utilities & components (`utils/citations.ts`, `CitedText.vue`, `SourceChipStrip.vue`) with zero `v-html` XSS risk: map `cite_id` to sequential `[1]`, `[2]`, render structured paragraphs/lists/bold, show top Perplexity-style clickable source chips, and strip raw `[Ax-Sy]` from feed card previews.
   - Upgrade `CiteChip.vue` (display sequential `[1]` + hover title/source tooltip, `whitespace-nowrap`) and `CitationSourceList.vue` (sequential numbering, clickable `<a>` title to original URL, in-app `<RouterLink>` to `/events/:id` when `event_id` present, unique heading IDs).
   - Wire `CitedText` + `SourceChipStrip` across all 12 AI rendering surfaces (`QaAskPanel`, `RadarWorkspaceView`, `EventDetailView`, `CitationTimeline`, `SourceMosaicList`, `KeyMetricsGrid`, and 4 card previews).
   - Unify product terminology & humanize all P0/P1 UI copy across `App.vue`, `PlazaView`, `EventDetailView`, `RadarsView`, `RadarWorkspaceView`, `NotificationsView`, `LoginView`, `AccountView`, `services/api.ts`, `services/events.ts`, and `utils/format.ts` (zero raw English errors, zero `cite_id`/`语料`/`安全门控`/`RSS Token` jargon on public views).

## 4. Out of Scope

- Re-running paid LLM regeneration across all 375 historical MongoDB events automatically (users can trigger fresh summaries/Q&A on demand; we will verify live with a fresh Q&A call).
- Changing safety/compliance fail-closed enforcement logic or HTTP/business error codes.
- Visual re-layout of `/admin` ops tables beyond fixing any leaked error strings (admin ops technical terms like DLQ remain acceptable inside `/admin`).

## 5. Acceptance Criteria

1. No public UI surface (`QaAskPanel`, `EventDetailView`, `RadarWorkspaceView`, `PlazaView`, `RadarsView`, `NotificationsView`) displays raw `[A2-S1]` machine codes or broken line-wrapped citation brackets.
2. Every AI Q&A answer and Radar Digest shows a top horizontal clickable **参考来源** chip strip with direct links to original source URLs (and in-app `/events/:id` links whenever `event_id` is available), plus clickable numbered inline badges `[1]` `[2]` with hover preview and scroll-to-highlight sync.
3. Chinese sentence splitting in `citations.py` splits standard Chinese punctuation without whitespace; `verbatim_quote` no longer dumps entire 900-char articles; `build_numbered_corpus` includes `published_at` and Stage-2 prompt contains no hardcoded example date.
4. `safety.py` chooses `max_tokens` via explicit parameter rather than checking `"Stage-2" in system_prompt`.
5. Channel test toasts, `MarkdownBriefRenderer` exports, `PersonalRssService` feeds, and frontend API error messages contain zero Java class names, raw `[A1-S1]` codes, or untranslated developer error strings.
6. Product terminology is consistent across all views (`AI 问答`, `主题简报`, `公测免费版`/`专业版`, `重置订阅链接`, intuitive radar match modes), and 0 banned legacy words exist.
7. All 7 offline quality gates pass (`docker compose config`, OpenAPI YAML, `mvn test`, `pytest`, `cli health`, `pnpm type-check`, `pnpm build`) plus live local API/Worker verification confirming real Q&A returns `event_id` in citations and zero robot openers.

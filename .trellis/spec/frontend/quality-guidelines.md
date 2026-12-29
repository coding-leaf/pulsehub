---
covers:
  - apps/web/**
watch: []
---

# Frontend Quality Guidelines

> Executable code quality, UX consistency, and reliability standards for `apps/web` (Vue 3 + TypeScript + Vite + Tailwind CSS v4 + Pinia).

---

## Core Design Philosophy

1. **KISS & Deep Focused Components**:
   - Keep views and child components single-purpose and readable (e.g., `CiteChip.vue`, `KeyMetricsGrid.vue`, `SourceMosaicList.vue`, `CitationTimeline.vue`, `CitationSourceList.vue`). Avoid speculative generic abstractions until a pattern repeats ≥ 3 times.
2. **Low-Parameter Props & Typed API Contracts**:
   - Align `src/types/*.ts` strictly 1:1 with `contracts/openapi-skeleton.yaml` using `snake_case` payload fields and typed `ApiResponseEnvelope<T>` decoding (`requestApi<T>`).
   - Group multi-field query parameters into typed request objects (`EventListQuery`) rather than positional argument lists.
3. **Clean Public vs. Admin Separation**:
   - Keep public views (`/`, `/events/:id`, `/radars`, `/notifications`) focused on low-noise reading and topic tracking. Safety blocking counters, crawl health, and AI cost telemetry belong exclusively in `/admin`.

---

## Forbidden Patterns

- **Adversarial Legacy Copy**: Never introduce banned legacy wording (`真相脉冲`, `辟谣` as a product claim, `打假`, `反转`, `口径分歧`, `盲区预警`) in UI labels or headings. Keep event timeline badges strictly neutral (`首发`, `权威发布`, `跟进`, `补充细节`).
- **Unbounded Polling Loops**: Never start `setInterval` polling for async backend jobs (`generating`) without a bounded maximum attempt cap, stale-snapshot grace handling (so a pre-claim `pending`/`failed` poll does not prematurely abort), and `onUnmounted` cleanup.
- **Inaccessible Navigation**: Never attach `role="menubar"` to standard site navigation `<nav aria-label="Primary">` (desktop `64px` `<aside>` icon rail on `sm+` and mobile `<header>`), and never rely solely on color to indicate the active route (always combine `aria-current="page"` + structural accent bar/tint + weight per WCAG 1.4.1).
- **Direct Backend URL Hardcoding**: Always call relative `/api/v1/*` paths so Vite dev proxy and production reverse-proxy work seamlessly.

---

## Required Patterns

- **Tailwind v4 Class-Based Dark Mode**: Declare `@custom-variant dark (&:where(.dark, .dark *));` in `src/style.css` and manage theme state via `useThemeStore` (`prefers-color-scheme` fallback + `localStorage` persistence + `<html class="dark">`).
- **Interactive Citation Traceability**: Render all AI prose, summaries, Q&A answers, and radar digests via safe structured-token components (`CitedText.vue` + `SourceChipStrip.vue`, zero `v-html`)—never dump raw `[A2-S1]` machine codes or literal `cite_id` to users. Map `cite_id` to sequential `[1]`/`[2]` non-wrapping clickable badges with hover tooltips, deduplicate top `SourceChipStrip` cards by article/URL via `groupCitationsByArticle` (showing compact index ranges like `1–3` while keeping sentence-level 1:1 indices in `CitedText` and `CitationSourceList`), surface external URLs and non-self-linking `/events/:id` links, use `stripInlineCiteTags` on feed card previews, and keep public copy natural and jargon-free (`AI 问答`, `主题简报`, localized API error translation via `formatApiErrorMessage`).
- **Per-Scope Q&A History & Self-Service Delivery Retry**: In `QaAskPanel.vue`, load recent persisted `qa_logs` for the active `(scopeType, scopeId)` when authenticated so page reloads never discard Q&A results; in `NotificationsView.vue`, separate `站内收件箱` from `外部推送异常` (`channel_scope=external`) with clear failure reason, `attempt_count / 3`, and retry controls without polluting in-app unread counts.
- **Graceful Empty / 404 / Error States**: Every public view must handle loading skeletons, empty states, retryable network errors, and `404` responses (for missing or unpassed events) cleanly without exposing internal stack traces.
- **Precision-Safe Numeric Inputs & Non-Empty Refresh Error Feedback**: In `/admin` configuration forms, use `step="1"` for arbitrary integer caps and `step="any"` for decimal rates/prices (paired with explicit JS bounds validation) rather than coarse steps (`step="1000"` / `step="0.01"`) that trigger browser native validation rejections on valid contract values; when refreshing or switching date ranges (e.g., `7d`/`30d`) with existing data already rendered, always surface request errors via inline feedback/toast instead of gating errors behind `!data`.
- **Context-Specific Auth Error Mapping**: In auth/account forms (`LoginView.vue`, `AccountView.vue`), intercept `503 / 50301` (`DEPENDENCY_UNAVAILABLE`) before falling back to `formatApiErrorMessage` (whose generic 503 copy describes AI budget saturation), and match narrower validation phrases (e.g. same-password `same|identical|differ`) ahead of broader keywords (`current`) so distinct backend `40001` messages are never mislabeled.
- **Advisory Preflight Checks Fail-Open & Radar Zero-Match Gate**: Non-core advisory calls (`checkEventsCohesion`, `fetchLibraryGroups`, `fetchLibrarySuggestions`, `fetchRadarWorkspace`) must guard against stale responses via request sequencing (and debounce high-frequency toggles like event selection), failing open silently on transient errors so they never block primary submit flows; disable radar-based report submission **only** when `fetchRadarWorkspace` succeeds and explicitly returns `items.length === 0`.

---

> Run the frontend acceptance commands (`type-check` and `build`) listed in `AGENTS.md` before completion.

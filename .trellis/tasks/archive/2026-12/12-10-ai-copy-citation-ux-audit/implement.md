# Implementation Plan — Slice 8

## Stage A + B — 4-Way Parallel Swarm Implementation (Strictly Disjoint Directories)

1. **`s8-contracts`** (ONLY `contracts/**`):
   - Upgrade `contracts/openapi-skeleton.yaml` (`1.3.1`): add optional nullable `event_id` to `CitationItem`.
   - Update `contracts/README.md` version summary.
   - Validate OpenAPI YAML via `yaml.safe_load`.

2. **`s8-worker-py`** (ONLY `apps/worker-py/**`):
   - `ai/citations.py`: fix Chinese sentence splitting, cap quote length, include `published_at` in `build_numbered_corpus`, populate `event_id` on hydrated citations.
   - `ai/safety.py`: add explicit `max_tokens` parameter to `complete_json`, decoupling from `"Stage-2" in system_prompt`.
   - `ai/qa_engine.py`, `ai/summarizer.py`, `ai/digest_engine.py`, `storage/stores.py`: rewrite prompts to remove robot openers / forced fluff / hardcoded timestamps / bare `(A1)` refs, deduplicate `source_mosaic`, backfill missing timeline `ts`, pass `event_id` onto citations, polish fallback & channel descriptions.
   - Add/update offline pytest tests covering Chinese sentence splitting, `published_at` corpus inclusion, `event_id` citation hydration, explicit `max_tokens`, `source_mosaic` dedup, and anti-robot prompt constraints; pass `pytest` and `cli health`.

3. **`s8-api-java`** (ONLY `apps/api-java/**`):
   - Extend `CitationItemResponse` with optional `event_id` (keep 6-arg compatible constructor) and propagate in `QaService`, `RadarWorkspaceService`, `EventQueryService`.
   - Localize channel-test results (`DevLogMailSender`, `SmtpMailSender`, `WebhookClient`) and polish email/webhook copy (`AuthService`, `RadarMatchDeliveryService`, `NotificationChannelService`).
   - Upgrade `MarkdownBriefRenderer` (Chinese labels, readable time, clickable `[1](url)` links) and `PersonalRssService` (strip bare `[Ax-Sy]`).
   - Update/add JUnit 5 tests and pass `mvn -f apps/api-java/pom.xml test`.

4. **`s8-web-vue`** (ONLY `apps/web/**`):
   - Add `event_id?: string | null` to `CitationItem` in `src/types/events.ts`.
   - Create `src/utils/citations.ts`, `src/components/event/CitedText.vue`, `src/components/event/SourceChipStrip.vue`.
   - Upgrade `CiteChip.vue`, `CitationSourceList.vue` (sequential numbers, clickable `<a>` titles, in-app `/events/:id` links, unique heading IDs), `CitationTimeline.vue`, `SourceMosaicList.vue`, `KeyMetricsGrid.vue`.
   - Upgrade `QaAskPanel.vue`, `EventDetailView.vue`, `RadarWorkspaceView.vue`, `PlazaView.vue`, `RadarsView.vue`, `NotificationsView.vue`, `AccountView.vue`, `LoginView.vue`, `App.vue`, `services/api.ts`, `services/events.ts`, `utils/format.ts` per `design.md`.
   - Pass `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build`.

## Stage C — Independent Audit, 7 Offline Gates & Live End-to-End Verification
1. Dispatch independent reviewer (`s8-audit`, read-only verifier requesting author fixes if needed) to check cross-layer parity, zero raw `[A*-S*]` leaks, zero `v-html` XSS, zero banned words, backward compatibility, and run all 7 offline quality gates.
2. Restart local Java API (`:8080`) and Python Consumer (`worker-1`) with new Slice 8 code, then run a live HTTP verification calling `POST /api/v1/qa/ask` (global scope) and `GET /api/v1/events/{id}/export.md` to confirm:
   - Real AI Q&A answer has zero robot opener (`根据已审核语料`), citations carry `event_id` + `url`, and quotes are concise sentences.
   - `export.md` contains Chinese labels and clickable citation links with zero raw `[A1-S1]`.
3. Capture lessons into `.trellis/spec/`, confirm batched commits, archive task, and push.

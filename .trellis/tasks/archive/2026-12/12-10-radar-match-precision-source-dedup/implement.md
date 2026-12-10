# Implementation Plan — Slice 9

## Stage A — 3-Way Parallel Swarm Implementation (Strictly Disjoint Directories)

1. **`s9-api-java`** (ONLY `apps/api-java/**`):
   - Upgrade `RadarWorkspaceService.java`: raise `MAX_RADAR_NAME_LEN` to 60; rewrite `deriveKeywords` to prioritize acronyms/compound entities and clean title terms over generic `key_metrics.label`, filtering pure numbers, dates, percentages, and standalone broad stopwords.
   - Add JUnit 5 tests in `RadarWorkspaceServiceTest.java` (including the exact `"美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至3.8%"` case) and pass `mvn -f apps/api-java/pom.xml test`.

2. **`s9-worker-py`** (ONLY `apps/worker-py/**`):
   - Upgrade `radar_matcher.py`: add noise/numeric/stopword keyword filter, ASCII word-boundary matching, and semantic-gated hybrid scoring (preserving embedder-fallback multi-keyword matching and existing safety fail-closed gates).
   - Add pytest regression tests in `test_radar_matcher.py` (exact PCE vs Dec-10 DJI/Xiaomi anti-cases, word boundary, single-keyword semantic gate, embedder-fallback compatibility) and pass `python -m pytest apps/worker-py/tests` + `cli health`.

3. **`s9-web-vue`** (ONLY `apps/web/**`):
   - Add `groupCitationsByArticle` and `formatCitationIndexRanges` to `src/utils/citations.ts`.
   - Upgrade `src/components/event/SourceChipStrip.vue` to render one deduplicated card per article/URL with compact range badges (`1–3` / `1, 4`), active-state highlight across child `citeIds`, and external + in-app `/events/:id` links.
   - Pass `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build`.

## Stage B — Independent Audit, 7 Offline Gates & Local Cleanup
1. Dispatch `s9-audit` (read-only verifier) to review all 3 workers' diffs, check compatibility/edge cases, request fixes if needed, and run all 7 offline quality gates.
2. Restart local Java API (`:8080`) and Python Consumer (`worker-1`) with new Slice 9 code.
3. Run one-off local MongoDB/Qdrant cleanup script to sanitize polluted radar keywords (`rad_089a301d5acf4a89` etc.), purge `# 10` false-positive `delivery_logs`, and backfill missing `qdrant_point_id` vectors; verify via live API (`GET /api/v1/radars/rad_089a301d5acf4a89/workspace`).
4. Update `.trellis/spec/`, confirm batched commits, archive task, and push.

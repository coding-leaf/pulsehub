# PRD — Slice 9: Radar Keyword Precision, Semantic-Gated Matching & Source Card Dedup

## 1. Goal

Eliminate false-positive radar matches (e.g., `"美国10月核心PCE..."` matching all December 10th news via noisy keyword `"10"` and broad `"美国"`), deduplicate repeated article cards in the top Perplexity-style `SourceChipStrip`, and clean polluted local radar rules/delivery logs so topic tracking is accurate and trustworthy.

## 2. Root Causes (Verified from `research/radar-matching-audit.md`)

1. **Java `RadarWorkspaceService.deriveKeywords` & `deriveRadarName`**:
   - Fills the first 5 of 8 keyword slots with generic `key_metrics.label` values (e.g., `"数据发布时点"`), then tokenizes the title with `[A-Za-z0-9.+-]{2,32}|[\u4e00-\u9fff]{2,12}`—extracting `"美国"`, `"10"`, `"月核心"` before hitting `MAX_KEYWORDS=8` and dropping core terms like `"PCE"`.
   - `deriveRadarName` hard-truncates at 40 chars (cutting `"3.8%"`), even though the DTO allows 60 chars.
2. **Python `radar_matcher.py`**:
   - Substring match `term.lower() in haystack` has no ASCII word-boundary check and no numeric/generic stopword filter.
   - `lexical_score = min(1.0, 0.55 + 0.15 * n)` awards `0.70` for a single noisy keyword match, and `final = max(sem, lexical_score)` lets a single keyword bypass `threshold=0.62` even when semantic similarity `sem == 0.0`.
3. **Frontend `SourceChipStrip.vue`**:
   - Renders one chip per `cite_id` instead of grouping multiple sentence citations from the same article/URL, showing 3 identical `"IT之家"` cards for 3 sentences of the same article.
4. **Local MongoDB Polluted State**:
   - `rad_089a301d5acf4a89` lacks `qdrant_point_id` (`sem` always `0.0`), has 23/24 false-positive `delivery_logs` driven by `["10"]` / `["美国"]`, and 5 other event-tracked radars contain similar keyword noise.

## 3. In Scope

1. **Java (`apps/api-java`)**:
   - Upgrade `RadarWorkspaceService.deriveKeywords` to prioritize core entities/acronyms/meaningful phrases from title & summary before filtered metric labels; drop pure numbers, date fragments (`10`, `11月`, `2026`), percentages, 1-char tokens, and generic stopwords (`美国`, `中国`, `数据发布时点`, `同比`, `环比`, `新高`, etc.) so `"美国10月核心PCE同比升至3.3%..."` produces clean high-signal keywords (`PCE`, `核心PCE`, `个人消费支出`, `通胀`, `美联储`).
   - Raise `MAX_RADAR_NAME_LEN` from 40 to 60 (matching DTO limit) with clean boundary truncation.
   - Add offline JUnit 5 regression tests in `RadarWorkspaceServiceTest`.
2. **Python (`apps/worker-py`)**:
   - Upgrade `radar_matcher.py`:
     - Filter invalid/noisy keywords at match time (pure digits/numbers/percentages, <2 chars, generic standalone stopwords).
     - Enforce ASCII word boundaries (`(?<![A-Za-z0-9])term(?![A-Za-z0-9])`) for alphanumeric terms (e.g., `PCE`, `AI`, `10`).
     - Replace zero-semantic-gate `max(sem, 0.55 + 0.15*n)` with semantic-gated fusion:
       - Single keyword hit alone NEVER crosses threshold without semantic support (`sem >= 0.45` -> `min(1.0, sem + 0.12)`; otherwise capped at `0.50`).
       - Multi-keyword hit (`n >= 2` distinct valid keywords): if vector similarity is available and strongly unrelated (`sem < 0.35`), cap lexical score at `0.58`; if `sem >= 0.35` or embedder/vector fallback is active (`vector_available=False`), allow `min(1.0, 0.55 + 0.15 * n)` so offline embedder-failure degradation tests remain valid.
   - Add offline pytest regression tests in `test_radar_matcher.py` covering the exact `"美国10月核心PCE"` vs `"12月10日大疆无人机/小米净水器"` anti-case, word boundaries, single-keyword semantic gating, and embedder-fallback multi-keyword matching.
3. **Frontend (`apps/web`)**:
   - Keep sentence-level `buildCitationIndex` unchanged so inline `[1]` `[2]` `[3]` map 1:1 to `CitationSourceList`.
   - Add `groupCitationsByArticle` + `formatCitationIndexRanges` in `src/utils/citations.ts`, and update `SourceChipStrip.vue` to render **one** card per distinct article/URL displaying compact range badges (`1–3` or `1, 4`), active highlight when any child citation is active, external URL link, and in-app `/events/:id` link.
4. **Local Data Cleanup (Post-Implementation)**:
   - Run a one-off safe cleanup script against local MongoDB/Qdrant to re-derive clean keywords & names on polluted event-tracked radars (including `rad_089a301d5acf4a89`), purge false-positive `delivery_logs` matched only by noisy keywords (`["10"]`, `["美国"]`, etc.), and backfill missing `qdrant_point_id` embeddings.

## 4. Out of Scope

- Changing OpenAPI REST schemas (`contracts/openapi-skeleton.yaml` remains `1.3.1`).
- Adding scheduled/cron auto-regeneration for Radar Digests.

## 5. Acceptance Criteria

1. `deriveKeywords` on `"美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至3.8%"` extracts `"PCE"` / `"核心PCE"` / `"通胀"` / `"美联储"` and NEVER outputs `"10"`, `"月核心"`, `"数据发布时点"`, or standalone `"美国"`; radar name preserves up to 60 chars cleanly.
2. In `radar_matcher.py`, a radar with keywords `["10", "美国", "PCE"]` NEVER matches `"12月10日大疆农业发布无人机"` or `"12月10日小米净水器"` (`score < threshold`), while genuinely related `"美联储关注PCE通胀走势"` matches cleanly; existing embedder-fallback 2-keyword test still passes.
3. `SourceChipStrip.vue` merges multiple sentence citations from the same article/URL into a single card showing compact index ranges (e.g., `1–3`) without duplicating identical source cards.
4. Local `rad_089a301d5acf4a89` has clean keywords, real `qdrant_point_id` synced in Qdrant, and zero `# 10` unrelated noise deliveries.
5. All 7 project offline quality gates pass (`docker compose config`, OpenAPI YAML, `mvn test`, `pytest`, `cli health`, `pnpm type-check`, `pnpm build`).

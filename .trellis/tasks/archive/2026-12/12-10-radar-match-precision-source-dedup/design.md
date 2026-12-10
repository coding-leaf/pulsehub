# Technical Design — Slice 9: Radar Keyword Precision, Semantic-Gated Matching & Source Card Dedup

## 1. Java Keyword Extraction & Name Limit (`apps/api-java`)

Target: `apps/api-java/src/main/java/com/pulsehub/api/service/RadarWorkspaceService.java`

1. **Name limit**: Raise `MAX_RADAR_NAME_LEN` from `40` to `60` (matching `@Size(max = 60)` on radar creation DTO). When trimming over 60 chars, trim cleanly without leaving dangling trailing punctuation.
2. **High-signal `deriveKeywords(EventDocument event)`**:
   - Priority order (up to `MAX_KEYWORDS = 8`, deduplicated case-insensitively):
     1. **Domain acronyms & compound CJK+ASCII entities** from title & summary lead (e.g., `[A-Za-z]{2,20}(?:[-+][A-Za-z0-9]+)?`, `[\u4e00-\u9fff]{1,6}[A-Za-z]{2,12}`, `[A-Za-z]{2,12}[\u4e00-\u9fff]{1,6}` — captures `PCE`, `核心PCE`, `AI眼镜`, `Muse`, `Meta`, `Fed`, `GDP`, `CPI`, `NVIDIA`, `OpenAI`).
     2. **Meaningful Chinese noun/entity phrases** from title (splitting on punctuation, numbers/dates/percentages like `\d+(?:\.\d+)?[%％年月日万亿个]?`, and verb/connector particles like `同比|环比|升至|降至|反弹至|创|以来|发布|宣布|公布|显示|称|表示|回应|新增|开售|上架|正式|全面|持续|进一步|目前|最新`).
     3. **Filtered `key_metrics.label`** only as fallback after title terms, dropping generic metadata labels (`数据发布时点`, `发布时间`, `统计周期`, `时间`, `日期`, `来源`, `主体`, `合作主体`, `施压主体`).
   - **Strict keyword filter (`isNoiseKeyword`)**:
     - Reject blank or length `< 2` (or > 32).
     - Reject pure numbers / decimals / percentages / date-like tokens (`^\d+(?:[.,/:-]\d+)*[%％年月日季周天时分秒个元亿万倍]?$`, `^[年月日][\u4e00-\u9fff]{1,3}$` like `月核心`, `年来`).
     - Reject standalone broad geographic/generic stopwords (`美国`, `中国`, `日本`, `韩国`, `欧洲`, `英国`, `德国`, `法国`, `全球`, `国际`, `国内`, `我国`, `市场`, `公司`, `企业`, `行业`, `政府`, `部门`, `平台`, `产品`, `系统`, `服务`, `技术`, `项目`, `发展`, `增长`, `下降`, `上涨`, `下跌`, `同比`, `环比`, `新高`, `新低`, `最新`, `近期`, `今年`, `去年`, `明年`, `目前`, `消息`, `报道`, `数据`, `报告`, `数据发布时点`).
     - Note: Compound phrases containing those words (e.g., `美联储`, `中国芯片`, `欧洲央行`) pass because they are not equal to the standalone stopword!

---

## 2. Python Semantic-Gated Radar Matcher (`apps/worker-py`)

Target: `apps/worker-py/src/pulsehub_worker/radar/radar_matcher.py` (exact path verified from research)

1. **Keyword sanitization (`_filter_match_keywords`)**:
   - Drop empty, `< 2` char, pure numeric/decimal/date/percent tokens (`re.fullmatch(r"[\d.,/:-]+[%％年月日个万亿]?", term)`), and standalone generic stopwords matching the Java list (`美国`, `中国`, `全球`, `国内`, `数据`, `发布`, `报告`, `市场`, `同比`, `环比`, `新高`, etc.).
2. **Word-boundary matching (`_keyword_matches_text`)**:
   - If the keyword is pure ASCII alphanumeric/symbols (`re.fullmatch(r"[A-Za-z0-9.+-]+", term)`): compile `re.compile(rf"(?<![A-Za-z0-9]){re.escape(term)}(?![A-Za-z0-9])", re.IGNORECASE)` so `"10"` never matches `"1000"`, `"AI"` never matches `"daily"`, and `"PCE"` matches `"核心PCE"` / `"PCE同比"` cleanly (because CJK characters are not `[A-Za-z0-9]`!).
   - Otherwise (Chinese or mixed phrases): case-insensitive substring match against normalized `haystack`.
3. **Semantic-gated hybrid scoring**:
   - Track whether vector search was actually available for this radar (`vector_available`: `True` when `radar.get("qdrant_point_id")` exists AND Qdrant/embedding search succeeded; `False` when embedder/Qdrant failed or radar has no vector yet — wait: when `radar` has no `qdrant_point_id`, `sem = 0.0` AND single-keyword hits MUST NOT trigger!).
   - Exact scoring rules:
     - Let `n = len(matched_keywords)` (after noise filtering).
     - `n == 0`: `final_score = sem` (pure semantic match if `sem >= threshold`).
     - `n == 1`:
       - If `sem >= 0.45`: `final_score = min(1.0, sem + 0.12)` (semantic + keyword corroboration).
       - Else (`sem < 0.45`, including `sem == 0.0`): `final_score = max(sem, 0.50)` — **capped below all match thresholds (`0.62`/`0.70`/`0.74`)**, completely preventing any single keyword from pulling unrelated events!
     - `n >= 2`:
       - Raw lexical score: `lex = min(1.0, 0.55 + 0.15 * n)` (`n=2 -> 0.85`, `n=3 -> 1.0`).
       - If `vector_available and sem < 0.35` (vector explicitly confirms topic is unrelated): cap lexical score at `0.58`, so `final_score = max(sem, 0.58)`.
       - Else (`not vector_available` fallback OR `sem >= 0.35`): `final_score = max(sem, lex)`.
   - Double-check compatibility:
     - Existing embedder-failure degradation test (`vector_available=False`, `n=2` valid domain keywords) -> `final_score = 0.85 >= threshold` -> **PASSES**.
     - `"美国10月核心PCE"` with legacy `["10", "美国"]` against `"12月10日大疆无人机"` -> both `"10"` and `"美国"` filtered -> `n=0`, `sem=0.0` -> **REJECTED**.
     - Even a radar with 1 valid keyword `["PCE"]` or `["激光雷达"]` against an unrelated event with `sem=0.1` -> `n=1`, `sem < 0.45` -> `0.50 < threshold` -> **REJECTED** (Wait: what if a user creates a manual radar with 1 ultra-specific custom keyword like `["DeepSeek"]` and no Qdrant vector yet? Check: when `radar` has a `qdrant_point_id`, semantic similarity for `"DeepSeek发布新模型"` vs `"DeepSeek"` will easily be `>= 0.55`, so `0.55 + 0.12 = 0.67` matches cleanly! And for embedder-unavailable fallback, let's check existing tests in `test_radar_matcher.py` so we don't break any single-keyword fallback test if one exists.)

---

## 3. Frontend Top Source Chip Dedup (`apps/web`)

Targets:
- `apps/web/src/utils/citations.ts`
- `apps/web/src/components/event/SourceChipStrip.vue`

1. Keep `buildCitationIndex(citations)` strictly sentence-level (`cite_id -> 1..N`) so inline `CitedText` badges `[1]`, `[2]`, `[3]` and bottom `CitationSourceList` cards stay 100% 1:1 aligned.
2. Add `ArticleCitationGroup` & helpers in `src/utils/citations.ts`:
   - `normalizeSourceUrl(url)`: strips whitespace and trailing slash/hash for stable dedup key.
   - `groupCitationsByArticle(citations)`: groups ordered `IndexedCitation[]` by `article_id` (if non-empty) else normalized `url` else `source_name + title`. Each group preserves:
     - `key`: stable group key
     - `indices`: sorted `number[]` (e.g., `[1, 2, 3]` or `[1, 4]`)
     - `citeIds`: `string[]`
     - `rangeLabel`: formatted via `formatCitationIndexRanges(indices)` (`[1,2,3] -> "1–3"`, `[1,3] -> "1, 3"`, `[2] -> "2"`)
     - `primary`: first `CitationItem` (for `source_name`, `title`, `url`), plus first non-null `event_id` across the group!
3. Update `SourceChipStrip.vue`:
   - Render `groupedSources` instead of raw sentence entries.
   - Header displays `参考来源 · {groupedSources.length} 篇` (when distinct articles < sentence count, optionally subtle `({totalSentences} 处引用)` or clean `参考来源 · N`).
   - Each card badge shows `group.rangeLabel` (`1–3` instead of 3 duplicate cards!), highlights when `activeCiteId` is in `group.citeIds`, opens external `url` in new tab, and shows `事件脉络 →` when `group.eventId && group.eventId !== currentEventId`.

---

## 4. Local MongoDB & Qdrant Cleanup Script (Post-Deploy Scratch Task)

Run one safe Python script via `apps/worker-py/.venv/Scripts/python.exe` after fixing code:
1. Scan all `radar_rules` with `source_event_id`: re-derive clean keywords (using the new rule) and update truncated names if `source_event_id` exists in `event_clusters`/`events`.
2. Purge false-positive `delivery_logs` for `rad_089a301d5acf4a89` (and any other radar) whose `matched_keywords` only contained noise tokens (`10`, `美国`, `月核心`, etc.) and `semantic_score < 0.45` (preserving the true anchor event `evt_114c3bccfc71` and genuine Fed/PCE macro matches like `evt_52ba8cee7a97` / `evt_2f00ff6183ef` if genuinely related!).
3. Re-embed all enabled radars missing `qdrant_point_id` into Qdrant using `pulsehub_worker` so semantic matching works immediately on local demo.

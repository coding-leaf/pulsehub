# Technical Design — Slice 8: Global AI Copy, Citation UX & Anti-Robot-Speak Overhaul

## 1. Cross-Layer Terminology & Tone Standard

| Old Robotic / Jargon Copy | Unified Human-Friendly Copy |
| :--- | :--- |
| 库内有据 AI 追问 / 全站已审校语料追问 | **AI 问答**（范围徽章：`全站资讯` / `当前频道` / `当前事件` / `当前雷达`） |
| 雷达阶段 AI 简报 / 追踪简报 | **主题简报** |
| Beta 免费版 / 公测版（混用） | **公测免费版** / **专业版** |
| 重置 RSS Token | **重置订阅链接** |
| 站内已审核语料依据不足 | **暂未找到足够的相关报道** |
| 系统已按安全策略拒绝生成回答 | **当前问题超出资讯客观整理范围，暂不支持回答** |
| 正在检索站内已审核信源并整理溯源回答… | **正在检索相关报道并整理回答…** |
| 灵敏度 0.74 精准（反直觉数值） | **匹配策略**：`精准匹配` / `均衡覆盖` / `宽泛发现`（底层 threshold 数值不变） |
| 每日 UTC 00:00 重置 | **每日 08:00（北京时间）重置** |
| 派发多源综述任务失败 / 轮询综述状态超时 | **脉络生成请求未能提交，请稍后重试** / **脉络仍在后台整理中，稍后刷新即可查看** |

---

## 2. Contracts (`contracts/openapi-skeleton.yaml` `1.3.1`)

- In `components.schemas.CitationItem.properties`, add optional nullable:
  ```yaml
  event_id:
    type: string
    nullable: true
    description: Optional in-app event_id (evt_*) enabling direct navigation to /events/{event_id} from Q&A or Radar Digest citations.
  ```
- Bump `info.version` to `1.3.1` and update `contracts/README.md`. Strictly backward-compatible with `1.3.0` clients and legacy Mongo documents without `event_id`.

---

## 3. Python AI Engine (`apps/worker-py`)

### 3.1 Chinese Sentence Splitting & Corpus Timestamps (`ai/citations.py`)
- Replace `_SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？!?\.])\s+")` with a Chinese-aware splitter that splits on Chinese terminal punctuation (`。`, `！`, `？`, `；` when long) even without following whitespace, while keeping closing quotes/brackets (`”`, `’`, `」`, `』`, `）`, `)`) attached and preserving decimal numbers / English abbreviations (`.` only splits when followed by whitespace or EOL).
- Cap individual indexed sentence snippet length (e.g., max 220 chars with clean boundary trimming) so `verbatim_quote` stays concise and focused.
- In `build_numbered_corpus`: include each article's formatted `published_at` (e.g. `发布时间: 2026-12-09T06:30:00Z` or `未知`) so Stage-2 timeline extraction uses real article timestamps instead of hallucinating prompt examples.
- In `hydrate_citations` / citation construction: attach `event_id` from `article.get("cluster_id") or article.get("event_id")` whenever present (preserving `None` if absent).

### 3.2 Explicit `max_tokens` & Anti-Robot Prompt Rewrite (`ai/safety.py`, `ai/summarizer.py`, `ai/qa_engine.py`, `ai/digest_engine.py`)
- **`safety.py` (`OpenAICompatibleLLMClient.complete_json`)**: add optional explicit `max_tokens: int | None = None` parameter. Pass `self._stage2_max_tokens` explicitly from `summarizer.py`, `qa_engine.py`, and `digest_engine.py` instead of sniffing `"Stage-2" in system_prompt`. Keep default fallback to `stage1_max_tokens` for Stage-1 callers.
- **`qa_engine.py`**:
  - Rewrite `_QA_SYSTEM_PROMPT` to produce clean, direct Chinese editorial answers:
    - Start directly with the substantive answer — **forbid** meta-phrases (`根据已审核语料`, `从已审核语料看`, `站内已审核信源`, `综上所述`, `总体而言`, `值得注意的是`).
    - **Forbid** bare source labels like `（A1、A2）` or `与A1一致`; cite claims solely using bracketed `[Ax-Sy]` at sentence end (at most 2 tags per sentence).
    - Keep `key_points` concise (2–5 non-redundant bullets) with exact valid `cite_id`.
    - Populate `event_id` on every returned citation from the underlying article's `cluster_id`.
  - Soften fallback messages (`insufficient_evidence` / `refused` / budget blocked) into calm reader-facing Chinese while keeping exact `safety_status` / `insufficient_evidence` / error codes intact.
- **`summarizer.py`**:
  - Rewrite `_STAGE2_SYSTEM_PROMPT`:
    - Remove hardcoded `"2026-11-25T08:00:00Z"` example timestamp; instruct model to use actual `发布时间` from corpus headers (or article `published_at` fallback in post-processing).
    - Replace rigid `220-380字` + `行业/现实意义` essay rule with natural density-adaptive writing (`80-260字`, concise for brief news, no padding, no clichés like `凸显了`/`折射出`/`标志着`/`现实意义`, no untranslated English words mixed into Chinese prose).
    - Allow `key_metrics` to be `0-4` genuinely reported quantitative facts (empty list allowed when sources have no concrete metrics — never invent `合作主体`/`施压主体` filler cards).
    - Deduplicate `source_mosaic` by `source_name` in post-processing and backfill `ts` from cited article's `published_at` if model still emits missing/blank timestamp.
- **`digest_engine.py`**:
  - Rewrite `_DIGEST_SYSTEM_PROMPT`: concise editorial briefing tone, no robot openers, at most 1–2 distinct `key_changes` per event (no repeating the same event 7–9 times), propagate `event_id` onto citations.
- **`storage/stores.py`**:
  - Clean channel seed descriptions (remove parenthetical compliance warning `（严禁投顾与个股推荐）` from user-facing `business` channel description while keeping compliance enforcement untouched).

---

## 4. Java Control Plane (`apps/api-java`)

1. **`CitationItemResponse` & Propagators**:
   - Add `@JsonProperty("event_id") String eventId` to `CitationItemResponse` with a backward-compatible 6-arg constructor delegating `eventId = null`.
   - Read `event_id` (falling back to `cluster_id`) in `QaService`, `RadarWorkspaceService`, and `EventQueryService`.
2. **Localized Channel Test & Email/Webhook Templates**:
   - `DevLogMailSender`: return user-friendly Chinese `detail` (`"本地演示模式：测试邮件已记录（当前未配置 SMTP）"`).
   - `SmtpMailSender`: return `"测试邮件已通过 SMTP 发送"` / friendly Chinese failure message (logging technical detail server-side).
   - `WebhookClient`: return `"Webhook 推送成功"` / `"Webhook 目标返回异常状态（HTTP ...）"` / `"Webhook 连接超时或网络不可达"`.
   - `AuthService`, `RadarMatchDeliveryService`, `NotificationChannelService`: polish email subjects & bodies (warm, crisp PulseHub branding; strip raw `[Ax-Sy]` from alert summaries).
3. **`MarkdownBriefRenderer` & `PersonalRssService`**:
   - `MarkdownBriefRenderer`: map `channel_key` (`ai_tech` -> `AI 与科技`, etc.) and `summary_status` to Chinese; format timestamps into readable `YYYY-MM-DD HH:mm (UTC+8)`; convert `[A1-S1]` in summary/timeline into sequential clickable Markdown links `[1](url)` (or `[1]` if URL absent) matching a numbered `## 参考来源` section.
   - `PersonalRssService`: strip inline `[Ax-Sy]` codes cleanly from RSS item descriptions.

---

## 5. Vue 3 Frontend (`apps/web`)

### 5.1 Safe Citation Parsing & Display Utilities (`src/utils/citations.ts`)
- `buildCitationMap(citations: CitationItem[])`: assigns stable 1-based `index` (`1, 2, 3...`) per unique `cite_id`, returning lookup map `{ cite_id -> { index, item } }` and ordered list.
- `stripInlineCiteTags(text: string): string`: removes `[A1-S1]`, `[A1-S1, A2-S2]`, stacked `[A1-S1][A2-S1]`, and stray bare `（A1、A2）` cleanly without leaving broken spaces/punctuation. Used in feed card previews (`PlazaView`, `RadarsView`, `NotificationsView`, `RadarWorkspaceView` matched event cards).
- `parseCitedParagraphs(text: string, citeMap)`: splits text into structured blocks (normal paragraphs, numbered/bullet list items), parsing inline `**bold**` and `[Ax-Sy]` (including comma/space-separated `[A1-S1, A2-S1]`) into typed tokens `{ type: 'text' | 'strong' | 'cite', ... }`. Zero `v-html`.

### 5.2 Perplexity-Style Components
- **`src/components/event/SourceChipStrip.vue`** (new):
  - Compact horizontal scrollable/wrapping strip rendered **above** AI Q&A answers and Radar Digests.
  - Each chip shows sequential badge `1`, `source_name`, truncated article `title`, and direct actions: clicking opens original `url` in a new tab (`target="_blank" rel="noopener noreferrer"`), with an optional compact `事件脉络` link when `cite.event_id` is present (and differs from current route `event_id`).
- **`src/components/event/CitedText.vue`** (new):
  - Renders `parseCitedParagraphs(text, citeMap)` with clean list/paragraph spacing and inline `CiteChip` buttons (`whitespace-nowrap`, sequential `[1]` `[2]`, hover tooltip showing `source_name · title`).
  - Clicking an inline chip triggers `select(cite_id)` (scroll & highlight in `CitationSourceList`). Unrecognized/stripped machine tags are safely hidden rather than leaked raw.
- **`src/components/event/CiteChip.vue`** (upgraded):
  - Accepts optional `displayNumber?: number`, `sourceName?: string`, `title?: string`; displays `[displayNumber]` when provided (fallback to `citeId`), `whitespace-nowrap`, native `title` tooltip `来源 · 标题`.
- **`src/components/event/CitationSourceList.vue`** (upgraded):
  - Displays sequential index `1`, `2`, `3` instead of `A2-S1`.
  - Renders each citation's `title` as a clickable external link `<a>` (`target="_blank" rel="noopener noreferrer"`).
  - When `cite.event_id` exists (and `currentEventId !== cite.event_id`), renders an in-app `<RouterLink :to="'/events/' + cite.event_id">查看事件脉络 →</RouterLink>` action alongside `打开原文 ↗`.
  - Fixes duplicate `id="citations-heading"` by using `${idPrefix}-heading`.

### 5.3 Global Copy & Error Polish
- Apply `CitedText` + `SourceChipStrip` to `QaAskPanel.vue` and `RadarWorkspaceView.vue` (default cached digest citations visible or surfaced via top `SourceChipStrip`).
- Apply `CitedText` / sequential numbers to `EventDetailView.vue` (including clickable top source badges), `CitationTimeline.vue`, `SourceMosaicList.vue`, `KeyMetricsGrid.vue`.
- Apply `stripInlineCiteTags` to card previews in `PlazaView.vue`, `RadarsView.vue`, `NotificationsView.vue`, and `RadarWorkspaceView.vue`.
- Upgrade `services/api.ts` (`formatApiErrorMessage`) to translate common English backend/validation messages to natural Chinese and wire `services/events.ts`, `EventDetailView.vue`, `PlazaView.vue`, `QaAskPanel.vue` through it consistently.
- Clean all P0/P1 robotic/jargon wording across `App.vue`, `PlazaView.vue`, `EventDetailView.vue`, `RadarsView.vue`, `RadarWorkspaceView.vue`, `NotificationsView.vue`, `LoginView.vue`, `AccountView.vue`, and `utils/format.ts`.

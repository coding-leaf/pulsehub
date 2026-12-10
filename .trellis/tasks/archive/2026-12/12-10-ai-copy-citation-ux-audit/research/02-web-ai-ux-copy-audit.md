# Frontend AI Copy, Citation UX & Anti-Robot-Speak Audit (`apps/web`)

> **Scope**: All components, views, types, services, and utilities under `apps/web/src/**` (read-only audit).
> **Design Alignment**: Checked against `.trellis/spec/frontend/design-system.md` (Perplexity-style editorial research canvas) and `.trellis/spec/frontend/quality-guidelines.md`.

---

## 1. Executive Summary

PulseHub's visual shell (`design-system.md`) is clean, calm, and Perplexity-inspired—**but the actual AI text rendering, citation UX, and product copy severely undermine that polish**:

1. **Zero inline `[A*-S*]` parsing anywhere in `apps/web/src`**: Every single AI text field (`result.answer`, `kp.text`, `latest_digest.summary`, `kc.fact`, `detail.summary_lead`, `node.fact`, `item.angle`, `metric.context`, card previews) is interpolated via raw Vue `{{ ... }}`. Any inline `[A2-S1]` or Markdown (`**bold**`, `- list`) emitted by the LLM leaks verbatim as unclickable text, splits across line wraps (`[A2-` / `S1]`), and creates unreadable walls of text.
2. **Internal IDs (`A2-S1`, `cite_id`) exposed directly to end users**: `CiteChip.vue:25` and `CitationSourceList.vue:65` display raw `A2-S1` machine IDs instead of sequential `[1]` / `[2]` badges, and `utils/format.ts:47` literally tells users *"正在汇聚多源原文并校验逐句 cite_id 溯源索引"*.
3. **Broken Perplexity citation loop & missing jump links**:
   - In `QaAskPanel.vue` and `RadarWorkspaceView.vue`, sources are buried at the bottom (and **collapsed by default** on cached Radar Digests!) with no top source-chip strip and no inline hover preview.
   - `CitationSourceList.vue:84-86` renders article titles as non-clickable `<h3>` text; only a tiny `原文 ↗` link opens the external URL.
   - `CitationItem` (`types/events.ts:67-74`) lacks `event_id`, so global/channel/radar Q&A answers offer **zero in-app navigation** to `/events/:id`.
   - `EventDetailView.vue:558-572` renders the top Perplexity-style source strip as static, unclickable `<span>` pills.
4. **Heavy "compliance / engineering robot-speak" across public UI**: Public screens repeatedly expose internal pipeline concepts (`语料`, `安全门控`, `已审校`, `已过审`, `派发任务`, `轮询`, `缓存`, `公共预算`, `结构化量化指标`, `自然语言关注描述`) and contradict themselves on feature names (`AI 问答` vs `库内 AI 追问` vs `库内有据 AI 追问`; `雷达简报` vs `AI 阶段脉络综述`).

### AI Rendering Surface Inventory

| Surface | File & Line(s) | Rendered Field(s) | Parses `[A*-S*]`? | Parses Markdown / Paragraphs? | Inline Click / Hover Preview? | Jump to Source URL / `/events/:id`? | Severity |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| Q&A main answer | `components/QaAskPanel.vue:350-352` | `result.answer` | No | `whitespace-pre-line` only | No | Buried bottom list / No event link | **P0** |
| Q&A insufficient-evidence text | `components/QaAskPanel.vue:343` | `result.answer` | No | No | No | Buried bottom list / No event link | **P0** |
| Q&A key points | `components/QaAskPanel.vue:362-370` | `kp.text`, `kp.cite_id` | No | No | Raw `A*-S*` scroll chip | Scroll only / No event link | **P0** |
| Radar digest summary | `views/RadarWorkspaceView.vue:598-600` | `latest_digest.summary` | No | **No** (not even `pre-line`) | No | Collapsed by default / No inline link | **P0** |
| Radar digest key changes | `views/RadarWorkspaceView.vue:613-629` | `kc.fact`, `kc.cite_id`, `kc.event_id` | No | No | Raw `A*-S*` scroll chip | Scroll + `关联事件 →` | **P0** |
| Event detail lead summary | `views/EventDetailView.vue:602-607` | `detail.summary_lead` | No | No | No | None inline | **P0** |
| Event timeline facts | `components/event/CitationTimeline.vue:67-76` | `node.fact`, `node.cite_id` | No | No | Raw `A*-S*` scroll chip | Scroll to sidebar | **P0** |
| Event source perspectives | `components/event/SourceMosaicList.vue:44-52` | `item.angle`, `item.cite_id` | No | No | Raw `A*-S*` scroll chip | Scroll to sidebar | **P0** |
| Event key metrics | `components/event/KeyMetricsGrid.vue:56-69` | `metric.value`, `metric.context`, `metric.cite_id` | No | No | Raw `A*-S*` scroll chip | Scroll to sidebar | **P0** |
| Plaza featured & list cards | `views/PlazaView.vue:722, 826` | `summary_lead` | No (should strip) | N/A (2–3 line clamp) | N/A | Card links to `/events/:id` | **P0** |
| Radar list digest preview | `views/RadarsView.vue:457` | `latest_digest_summary` | No (should strip) | N/A (2 line clamp) | N/A | Card links to `/radars/:id` | **P0** |
| Radar feed & notification cards | `views/RadarWorkspaceView.vue:770`, `views/NotificationsView.vue:598` | `summary_lead`, `event_summary_lead` | No (should strip) | N/A (2 line clamp) | N/A | Card links to `/events/:id` | **P0** |
| Citation chip component | `components/event/CiteChip.vue:13-26` | `citeId` | Displays raw `A*-S*` | N/A | Scroll-only `<button>` | No direct URL / no tooltip | **P0** |
| Citation source list | `components/event/CitationSourceList.vue:44-91` | `cite_id`, `title`, `url`, `verbatim_quote` | Displays raw `A*-S*` | Plain text | N/A | Tiny `原文 ↗` only; title unclickable; no `/events/:id` | **P0** |

---

## 2. P0 — Severe UX, Leakage & Broken-Interaction Findings

### P0-1. Raw `[A2-S1]` / Markdown Leakage & Wall-of-Text Rendering in `QaAskPanel.vue`
- **Location**: `apps/web/src/components/QaAskPanel.vue:341-372`
- **Verbatim Markup**:
  ```html
  <!-- Line 343 -->
  <p class="mt-1">
    {{ result.answer || '当前已收录并通过安全门控的报道中暂无足够证据直接回答该问题，请尝试调整关键词或扩大检索范围。' }}
  </p>

  <!-- Lines 350-352 -->
  <p class="whitespace-pre-line text-sm leading-[1.78] text-[var(--ph-text)]">
    {{ result.answer }}
  </p>

  <!-- Lines 362-370 -->
  <span class="min-w-0 flex-1 text-[var(--ph-text)]">
    {{ kp.text }}
  </span>
  <CiteChip
    v-if="kp.cite_id && validCiteIds.has(kp.cite_id)"
    :cite-id="kp.cite_id"
    ...
  />
  ```
- **Why a normal reader hates it**:
  1. Inline citations emitted by the LLM (e.g. `[A2-S1]`, `[A1-S3][A4-S2]`) render as ugly, unclickable raw bracket strings inside the paragraph—and because hyphens allow browser line breaks, narrow viewports or the `compact` sidebar split `[A2-` at the end of one line and `S1]` onto the next.
  2. Markdown emphasis (`**关键数据**`) and bullet lists (`- ...` or `1. ...`) render as raw asterisks/hyphens inside a single `<p class="whitespace-pre-line">` block with no paragraph spacing (`space-y-3`) or visual hierarchy.
  3. If `kp.text` also includes `[A2-S1]`, the reader sees `[A2-S1]` raw inside the sentence **and** a duplicate `A2-S1` chip on the right.
- **Redesign**: Replace raw `{{ result.answer }}` and `{{ kp.text }}` with a shared safe `<CitedText>` renderer that parses paragraphs, bullet/numbered lists, `**bold**`, and inline `[A*-S*]` tokens into `whitespace-nowrap` clickable numeric badges (`1`, `2`, ...) with instant hover/focus source tooltips. On `kp.text`, strip or convert inline `[A*-S*]` tags and deduplicate against `kp.cite_id`.

### P0-2. Raw `latest_digest.summary` Collapse & Collapsed-by-Default Citations in `RadarWorkspaceView.vue`
- **Location**: `apps/web/src/views/RadarWorkspaceView.vue:38, 133, 598-650`
- **Verbatim Markup**:
  ```ts
  // Line 38 & 133
  const digestCitationsOpen = ref(false);
  ```
  ```html
  <!-- Lines 598-600 -->
  <p class="border-l-2 border-[var(--ph-accent)] pl-4 text-sm leading-[1.78] text-[var(--ph-text)]">
    {{ workspace.latest_digest.summary }}
  </p>

  <!-- Line 613 -->
  <span class="min-w-0 flex-1 text-[var(--ph-text)]">{{ kc.fact }}</span>
  ```
- **Why a normal reader hates it**:
  1. `latest_digest.summary` does not even have `whitespace-pre-line`—all newlines collapse into a single dense block of text, and any `[A1-S1]` or Markdown leaks raw.
  2. When opening a radar workspace with an existing digest, `digestCitationsOpen` defaults to `false` (line 38/133), hiding all sources behind a tiny `展开综述原文出处 (N)` link at the bottom. Only freshly triggered regeneration sets it to `true` (line 182).
- **Redesign**: Render `latest_digest.summary` and `kc.fact` through `<CitedText>`, surface a compact Perplexity-style horizontal `<SourceChipStrip>` directly above the digest summary, and allow clicking any inline `[1]` badge to preview/open the original article or jump to the source drawer/list.

### P0-3. Raw Machine IDs (`A2-S1`) Exposed as User-Facing Badges in `CiteChip.vue` & `CitationSourceList.vue`
- **Location**:
  - `apps/web/src/components/event/CiteChip.vue:13-26`
  - `apps/web/src/components/event/CitationSourceList.vue:57-66`
- **Verbatim Markup**:
  ```html
  <!-- CiteChip.vue:16-25 -->
  <button
    type="button"
    :aria-pressed="Boolean(active)"
    :aria-label="`定位溯源引用 ${citeId}`"
    ...
  >
    {{ citeId }}
  </button>

  <!-- CitationSourceList.vue:64-66 -->
  <span>{{ cite.cite_id }}</span>
  ```
- **Why a normal reader hates it**: `A2-S1`, `A10-S4` looks like a database coordinate or spreadsheet cell, not a news citation. Readers expect clean sequential numbers (`1`, `2`, `3`) or compact media pills (`财新 · 1`), never internal article-sentence indices.
- **Redesign**: Build a deterministic display index map (`cite_id -> 1..N`) from `citations` order (`buildCitationIndexMap(citations)`). Show `1`, `2`, `3` (or pill `财新` / `1` depending on context) in both `CiteChip` and `CitationSourceList`, keeping `cite_id` strictly internal for keying and DOM anchors.

### P0-4. Missing Jump Links, Buried Sources & Non-Clickable Titles in `CitationSourceList.vue` & `QaAskPanel.vue`
- **Location**:
  - `apps/web/src/components/event/CitationSourceList.vue:72-86`
  - `apps/web/src/components/QaAskPanel.vue:348-395`
  - `apps/web/src/types/events.ts:67-74` & `apps/web/src/types/qa.ts:13-29`
- **Verbatim Markup**:
  ```html
  <!-- CitationSourceList.vue:72-86 -->
  <a v-if="isSafeHttpUrl(cite.url)" :href="cite.url" target="_blank" rel="noopener noreferrer" ...>
    <span>原文</span><span aria-hidden="true">↗</span>
  </a>
  ...
  <h3 class="mt-2 text-xs font-semibold leading-snug text-[var(--ph-text)]">
    {{ cite.title }}
  </h3>
  ```
- **Why a normal reader hates it**:
  1. **No Perplexity source strip above the answer**: In `QaAskPanel.vue`, readers have to scroll past the full answer and bullet list just to discover which media outlets backed the answer.
  2. **Non-clickable titles**: Clicking an article title in `CitationSourceList.vue:84-86` does nothing—users must hunt for the tiny `11px` `原文 ↗` link in the corner.
  3. **No in-app event navigation from Q&A or citation cards**: In global/channel/radar Q&A (`PlazaView`, `RadarWorkspaceView`), users reading an answer about an event cannot click into `/events/:id` to read the full event page, because `CitationItem` (`types/events.ts:67-74`) and `QaKeyPoint` (`types/qa.ts:13-16`) do not carry `event_id` (unlike `RadarDigestKeyChange` which has `event_id?: string | null`).
  4. **Click-to-scroll fails silently on mobile/short viewports or when citations are hidden**: Clicking `CiteChip` only calls `scrollIntoView` without showing a popover preview or direct external link.
- **Redesign**:
  - Add a Perplexity-style horizontal `<SourceChipStrip>` right at the top of `QaAskPanel` answers and `RadarWorkspaceView` digests (each chip opens external URL or jumps to source, showing media badge + `[1]` + truncated title).
  - Make `cite.title` inside `CitationSourceList.vue` a direct external `<a :href="cite.url" target="_blank" rel="noopener noreferrer">` (when `isSafeHttpUrl(cite.url)`), and render an inline `<RouterLink :to="/events/...">查看事件详情 →</RouterLink>` whenever optional `cite.event_id` is present (coordinate backend contract to populate `event_id` on `CitationItem`).
  - Add hover/focus/click popover on inline numeric `[1]` citations showing `source_name`, `title`, excerpt, `阅读原文 ↗`, and optional `查看事件 →`.

### P0-5. Unparsed `summary_lead`, `node.fact`, `item.angle`, `metric.context`, and Feed Card Previews
- **Location**:
  - `apps/web/src/views/EventDetailView.vue:602-607` (`detail.summary_lead`)
  - `apps/web/src/components/event/CitationTimeline.vue:74-76` (`node.fact`)
  - `apps/web/src/components/event/SourceMosaicList.vue:50-52` (`item.angle`)
  - `apps/web/src/components/event/KeyMetricsGrid.vue:62-69` (`metric.value`, `metric.context`)
  - `apps/web/src/views/PlazaView.vue:722, 826` (`featuredItem.summary_lead`, `item.summary_lead`)
  - `apps/web/src/views/RadarsView.vue:457` (`radar.latest_digest_summary`)
  - `apps/web/src/views/RadarWorkspaceView.vue:770` (`item.summary_lead`)
  - `apps/web/src/views/NotificationsView.vue:598` (`item.event_summary_lead`)
- **Why a normal reader hates it**: Even if the LLM prompt discourages bracket tags in `summary_lead` or `fact`, any single slip emits raw `[A1-S2]` straight onto the homepage card feed, notification inbox, or event detail lead.
- **Redesign**:
  - **Detail surfaces** (`EventDetailView` lead, `CitationTimeline.vue`, `SourceMosaicList.vue`, `KeyMetricsGrid.vue`): render through `<CitedText>` (converts any valid `[A*-S*]` into clickable `[1]` badges, strips orphan/invalid `[A*-S*]` cleanly).
  - **Card preview surfaces** (`PlazaView`, `RadarsView`, `RadarWorkspaceView` feed, `NotificationsView`): pass through a lightweight `stripInlineCiteTags(text)` utility so 2–3 line card excerpts stay crisp editorial prose with zero bracket clutter or stray Markdown symbols (`**`).

### P0-6. Literal `cite_id` & Internal Job Jargon Exposed in `SUMMARY_STATUS_META` (`utils/format.ts`)
- **Location**: `apps/web/src/utils/format.ts:38-63` (rendered in `EventDetailView.vue:542, 612`)
- **Verbatim Text**:
  - Line 41 (`pending.hint`): `'该事件已通过安全门控，进入详情页可按需生成多源客观综述。'`
  - Line 47 (`generating.hint`): `'正在汇聚多源原文并校验逐句 cite_id 溯源索引，请稍候...'`
  - Line 53 (`ready.hint`): `'多源综述与逐句溯源索引已生成。'`
  - Line 59 (`failed.hint`): `'本次多源综述未成功完成，可点击重试重新派发生成任务。'`
- **Why a normal reader hates it**: Showing raw variable name `cite_id` plus `安全门控` and `重新派发生成任务` breaks the illusion of a polished consumer product and reads like an internal debug log.
- **Redesign**:
  - `pending`: label `待整理摘要` / hint `点击上方「生成深度摘要」，即可整合多方报道并附上原文出处。`
  - `generating`: label `摘要整理中` / hint `正在整合多方报道并核对原文出处，请稍候…`
  - `ready`: label `摘要已就绪` / hint `已整合多方报道并附上原文出处。`
  - `failed`: label `摘要生成失败` / hint `本次摘要生成未能完成，请点击上方按钮重试。`

### P0-7. Duplicate Hardcoded `id="citations-heading"` Across Coexisting `CitationSourceList` Instances
- **Location**: `apps/web/src/components/event/CitationSourceList.vue:21, 24`
- **Verbatim Markup**:
  ```html
  <section aria-labelledby="citations-heading" class="space-y-3">
    <h2 id="citations-heading" ...>参考来源</h2>
  ```
- **Why it breaks accessibility & DOM validity**: Both `EventDetailView.vue` (main sticky sidebar + `QaAskPanel`) and `RadarWorkspaceView.vue` (digest citations + `QaAskPanel`) render **two** `CitationSourceList` instances on the same page simultaneously, producing duplicate `#citations-heading` IDs even though `CitationSourceList` already accepts `idPrefix`.
- **Redesign**: Bind `:aria-labelledby="`${props.idPrefix}-heading`"` and `:id="`${props.idPrefix}-heading`"`.

---

## 3. P1 — Robotic, Compliance-Heavy & Engineering-Jargon Copy Findings

### 3.1 `apps/web/src/components/QaAskPanel.vue`

| Line(s) | Verbatim Current Copy | Why Readers Dislike It | Suggested Human-Friendly Copy |
| :--- | :--- | :--- | :--- |
| `25` | `title: '库内有据 AI 追问'` | Clunky 8-char engineering phrase ("库内有据" sounds like a legal/RAG spec). | `'AI 追问'` (or `'基于报道提问'`) |
| `26` | `placeholder: '围绕已审核信源提问，每条结论均附原文溯源…'` | Compliance jargon ("已审核信源") + bureaucratic ("原文溯源"). | `'针对相关报道提问，回答均附原文出处…'` |
| `57-63` | `'当前事件语料'` / `'当前雷达命中语料'` / `'当前频道已审校语料'` / `'全站已审校语料'` | **"语料"** and **"已审校"** are NLP/dataset-engineering terms, never consumer language. | `'仅限本事件报道'` / `'仅限本雷达报道'` / `'当前频道报道'` / `'全站报道'` |
| `114` | `'请先登录后再使用库内有据 AI 追问功能。'` | Repeats "库内有据". | `'请先登录后使用 AI 追问。'` |
| `159` | `'AI 公共服务预算已达上限或当前忙碌，请稍后再试。'` | Leaks internal billing/ops ("公共服务预算"). | `'当前提问人数较多，服务暂时繁忙，请稍后再试。'` |
| `167` | `'当前追问对象尚未通过安全审核或暂不可用。'` | Leaks moderation pipeline ("尚未通过安全审核"). | `'该内容暂不可用，请换个话题试试。'` |
| `214` | `仅检索站内已过审信源 · 每条结论附带原文出处核验` | "已过审信源" sounds like censorship/audit plumbing. | `基于站内收录报道回答 · 每条结论可直达原文` |
| `228` | `登录后即可围绕站内已审核信源发起有据 AI 追问并查看溯源引文。` | Wordy, robotic ("已审核信源", "有据 AI 追问", "溯源引文"). | `登录后即可针对相关报道随时提问，并直接查看原文出处。` |
| `257` | `loading ? '整理回答中…' : '发起追问'` | "发起追问" is slightly formal; acceptable, or cleaner: | `loading ? '生成中…' : '提问'` |
| `306` | `正在检索站内已审核信源并整理溯源回答…` | Exposes RAG retrieval + moderation wording. | `正在翻阅相关报道并整理回答…` |
| `332` | `当前问题超出客观信息检索范围或触及内容合规限制，系统已按安全策略拒绝生成回答。` | Cold, scolding bureaucratic refusal ("触及内容合规限制", "按安全策略拒绝"). | `这个问题暂不支持回答（本工具仅基于新闻报道提供客观事实整理，不提供投资建议或主观研判）。` |
| `341-343` | `站内已审核语料依据不足` + `当前已收录并通过安全门控的报道中暂无足够证据直接回答该问题，请尝试调整关键词或扩大检索范围。` | Triple jargon combo: **"语料"**, **"已审核"**, **"安全门控"**. | Title: `暂未找到足够的相关报道` / Fallback: `目前收录的报道中暂无足够信息回答这个问题，可以换个问法或切换至更大范围再试试。` |
| `383` | `收起原文溯源` / `展开原文溯源` | "原文溯源" is heavy. | `收起参考报道` / `查看全部参考报道` |

### 3.2 `apps/web/src/views/RadarWorkspaceView.vue`

| Line(s) | Verbatim Current Copy | Why Readers Dislike It | Suggested Human-Friendly Copy |
| :--- | :--- | :--- | :--- |
| `187` | `'今日阶段脉络综述配额已达上限，请明日再试。'` | "阶段脉络综述" is verbose and robotic. | `'今日阶段总结次数已用完，请明天再试。'` |
| `191` | `'AI 公共服务预算已达上限或当前忙碌，请稍后再试。'` | Leaks internal cost budget. | `'AI 服务暂时繁忙，请稍后再试。'` |
| `461` | `digestLoading ? '综述整理中…' : '刷新阶段综述'` | Heavy ("综述"). | `digestLoading ? '整理中…' : '更新阶段总结'` |
| `546` | `AI 阶段脉络综述` | Mouthful ("AI 阶段脉络综述") and disagrees with `AccountView.vue:19` ("雷达简报"). | `阶段进展总结` (or `AI 阶段简报`) |
| `549` | `综合近期已过审命中事件提炼演变脉络，并核验原文引文出处` | Jargon stack ("已过审命中事件", "核验原文引文出处"). | `汇总近期相关事件的核心变化，每条要点均附原文出处` |
| `558` | `已复用最新缓存` | Exposes backend caching implementation! Normal readers don't care about cache hits. | **Remove badge** (timestamp `更新于 MM-DD HH:mm` already communicates freshness). |
| `569` | `强制重新生成` | "强制" is engineer-speak (`force=true`). | `重新生成` |
| `589` | `正在综合该专题近期过审报道并校验原文溯源…` | Exposes "过审报道", "校验原文溯源". | `正在汇总近期进展并核对原文出处…` |
| `640` | `收起综述原文出处` / `展开综述原文出处` | Redundant/clunky. | `收起参考报道` / `展开参考报道` |
| `655, 663` | `尚未生成该雷达的阶段脉络综述。点击右侧按钮可基于当前已命中过审事件提炼趋势演变与溯源结论。` / `生成阶段脉络综述` | "已命中过审事件", "溯源结论". | `还没有生成阶段总结。点击右侧按钮，即可快速梳理近期最新变化与关键依据。` / `生成阶段总结` |
| `728-731` | `暂未命中新的过审事件` / `新事件形成多源综述并通过安全门控后，匹配结果会按时间倒序呈现于此。` | Exposes "过审事件", "多源综述", "安全门控". | `暂时还没有新的相关动态` / `当有匹配该主题的新事件更新时，会按时间顺序第一时间出现在这里。` |
| `816, 821` | `雷达专属 AI 追问` / `'不同信源对这一专题的关注重点有何差异？'` | "信源" is journalistic/pipeline jargon. | `针对本主题追问` / `'不同媒体的关注重点有哪些差异？'` |
| `881` | `自然语言关注描述` | ML term ("自然语言"). | `想追踪什么内容` (or `关注说明`) |

### 3.3 `apps/web/src/views/EventDetailView.vue`

| Line(s) | Verbatim Current Copy | Why Readers Dislike It | Suggested Human-Friendly Copy |
| :--- | :--- | :--- | :--- |
| `148` | `'多源综述生成耗时较长，请稍后刷新页面或重试。'` | "多源综述". | `'深度摘要生成耗时较长，请稍后刷新页面查看。'` |
| `167` | `'综述任务等待超时，请确认后台服务运行后重试。'` | **Leaks ops/deployment instruction** ("确认后台服务运行") to regular end users! | `'摘要生成等待超时，请稍后再试。'` |
| `191` | `'轮询综述状态超时，请稍后刷新重试。'` | **Leaks frontend implementation** ("轮询"). | `'获取摘要状态超时，请刷新页面重试。'` |
| `284` | `'派发多源综述任务失败'` | **Leaks async job queue jargon** ("派发...任务"). | `'发起摘要生成失败，请稍后重试'` |
| `428` | `该事件可能尚未通过安全门控或已被归档，请返回探索广场浏览其他脉络。` | Exposes **"安全门控"**. | `该事件可能已下线或暂未公开，返回首页看看其他热点吧。` |
| `645, 648` | `placeholder="围绕本事件已核验报道提问…"` / `'不同信源的报道侧重点有什么区别？'` | "已核验报道", "信源". | `'针对本事件提问，例如时间线、关键数据或各方表态…'` / `'不同媒体的报道侧重点有什么区别？'` |

### 3.4 `apps/web/src/views/PlazaView.vue`

| Line(s) | Verbatim Current Copy | Why Readers Dislike It | Suggested Human-Friendly Copy |
| :--- | :--- | :--- | :--- |
| `412` | `库内 AI 追问` | "库内" sounds like warehouse/database software. | `AI 问答` (or `AI 追问`) |
| `417` | `作用范围：{{ selectedChannel ? ... : '全站已审校语料' }}` | "作用范围" + "已审校语料" sounds like a database query builder. | `提问范围：{{ selectedChannel ? `${selectedChannelLabel}频道` : '全站报道' }}` |
| `551-552` | `title="库内有据 AI 追问"` / `placeholder="提问近期热点动态，系统仅检索站内已过审报道并附原文溯源…"` | "库内有据", "已过审报道", "原文溯源". | `title="AI 问答"` / `placeholder="问问近期热点进展，每条回答均附原文出处…"` |
| `999` | `覆盖 {{ ... }} 家信源 · 收录 {{ ... }} 起事件` | "信源" vs line 758/860 which cleanly says `家媒体`. | `覆盖 {{ ... }} 家媒体 · 收录 {{ ... }} 起事件` |

### 3.5 Other Public Components & Shared Utilities

| File & Line(s) | Verbatim Current Copy | Why Readers Dislike It | Suggested Human-Friendly Copy |
| :--- | :--- | :--- | :--- |
| `components/event/KeyMetricsGrid.vue:42` | `暂未提取到结构化量化指标。` | Heavy NLP/ETL jargon ("提取到结构化量化指标"). | `本事件暂无可对比的关键数据。` |
| `components/event/SourceMosaicList.vue:22` | `{{ items.length }} 个信源视角` | "信源视角". | `{{ items.length }} 家媒体视角` |
| `components/event/CiteChip.vue:16` | `:aria-label="\`定位溯源引用 ${citeId}\`"` | Robotic + raw ID. | `:aria-label="\`查看第 ${displayIndex} 条参考来源：${sourceName}\`"` |
| `views/NotificationsView.vue:668` | `聚合命中你个人雷达且已通过安全审核的事件动态，可导入任意 RSS 阅读器使用。` | Leaks moderation ("已通过安全审核"). | `汇总你追踪雷达的最新事件更新，支持导入任意 RSS 阅读器订阅。` |
| `views/RadarsView.vue:387` | `...PulseHub 会在新事件形成多源综述时自动为你匹配提醒。` | "形成多源综述时". | `...有相关新事件更新时，PulseHub 会自动为你匹配并提醒。` |
| `views/RadarsView.vue:451` | `最新阶段综述` | Inconsistent with `AccountView` ("雷达简报") and heavy. | `最新阶段总结` |
| `views/RadarsView.vue:623, 634` | `自然语言关注描述` / `...支持跨语言语义匹配` | ML jargon ("自然语言", "跨语言语义匹配"). | `想追踪什么内容` / `用一句话描述你关心的主题，支持中英文智能匹配` |
| `services/api.ts:166` | `'AI 服务当前忙碌或今日公共预算已达上限，请稍后再试'` | Exposes internal "公共预算". | `'AI 服务当前繁忙，请稍后再试'` |
| `views/AccountView.vue:23` | `description: '个人账户每日受控接口调用'` | Backend jargon ("受控接口调用"). | `'个人账户每日 API 请求次数'` |

---

## 4. P2 — Polish, Consistency & Visual Ergonomics Findings

1. **Static, Non-Clickable Top Source Strip on `EventDetailView.vue:554-573`**:
   - The header renders a Perplexity-style horizontal row of `detail.source_names` chips, but they are plain `<span>` elements. Clicking a media pill does nothing.
   - **Polish**: Turn each pill into a `<button>` (or `<a href>`) that selects/highlights the first citation from that `source_name` (or opens its article URL if unique), creating a cohesive Perplexity source bar.
2. **Terminology Drift Across Pages**:
   - Q&A feature is named 5 different ways: `AI 问答` (`AccountView.vue:18`), `库内 AI 追问` (`PlazaView.vue:412`), `库内有据 AI 追问` (`QaAskPanel.vue:25`, `PlazaView.vue:551`), `针对该事件深入追问` (`EventDetailView.vue:644`), `雷达专属 AI 追问` (`RadarWorkspaceView.vue:816`).
   - Radar summary feature is named 4 ways: `雷达简报` (`AccountView.vue:19`), `AI 阶段脉络综述` (`RadarWorkspaceView.vue:546`), `刷新阶段综述` (`RadarWorkspaceView.vue:461`), `最新阶段综述` (`RadarsView.vue:451`).
   - Event detail CTA switches between `查看详情 →` (`PlazaView.vue:779`, `RadarWorkspaceView.vue:804`) and `查看脉络 →` (`NotificationsView.vue:626`).
   - **Polish**: Standardize globally: **`AI 追问`** (or **`AI 问答`**), **`阶段总结`** (or **`阶段简报`**), **`查看详情 →`**, **`参考报道`** / **`参考来源`**, and **`媒体`** (instead of mixing `媒体` and `信源`).
3. **Footer Compliance Disclaimer Tone (`App.vue:499`)**:
   - Current: `PulseHub 脉络智汇 · 客观热点摘要与主题追踪，不做真伪裁定，严禁任何证券投顾与个股推荐。`
   - "严禁任何..." sounds like an internal policy rule pasted into the footer rather than a user-facing disclaimer.
   - **Polish**: `PulseHub 脉络智汇 · 基于公开报道整理事件脉络与主题追踪，仅供参考，不构成投资建议。`
4. **`CitationSourceList.vue:28` Subtitle Copy**:
   - Current: `点击正文中的引用编号，即可定位对应原文`
   - Once inline `[1]` badges support direct hover previews & opening sources, update to `点击正文中的数字角标可预览或直达原文` (and omit the subtitle when `citations.length === 0`).
5. **Radars Rule Drawer "核心实体" (`RadarsView.vue:685` & `RadarWorkspaceView.vue`)**:
   - "核心实体" is NER/NLP terminology; `关注对象 (公司、机构或产品名)` is immediately clearer to regular users.

---

## 5. Concrete Frontend UX & Component Redesign Blueprint

> Fits the existing zero-extra-dependency Vue 3.5 + TypeScript + Tailwind CSS v4 stack (`apps/web/package.json`) and honors `design-system.md` (clean solid light/graphite tokens, zero glow, accessible focus rings).

### 5.1 Shared Citation & Lightweight Safe Markdown Utility (`apps/web/src/utils/citations.ts`)
- `buildCitationIndexMap(citations: CitationItem[]): Map<string, { index: number; cite: CitationItem }>`
  - Assigns stable 1-based display indices (`1, 2, 3...`) in `citations` array order.
- `parseCitedBlocks(raw: string, citeMap)`:
  - Splits text into structured **blocks** (`paragraph`, `unordered_list`, `ordered_list`)—no `v-html` needed (eliminates XSS completely!).
  - Within each block, tokenizes inline segments:
    - `**bold text**` -> `<strong>`
    - `[A2-S1]` / `[A1-S2, A3-S1]` / `【A2-S1】` -> **if valid in `citeMap`**: renders interactive numeric badge (`1`); **if unknown/orphan**: silently stripped (never leaks raw `[A9-S9]` to users!).
- `stripInlineCiteTags(raw: string): string`:
  - Strips `[A\d+-S\d+]` (and full-width `【A\d+-S\d+】`) plus stray Markdown `**` / leading list markers for single-paragraph 2–3 line card previews (`PlazaView`, `RadarsView`, `RadarWorkspaceView` feed, `NotificationsView`).

### 5.2 Shared `<CitedText.vue>` Component (`apps/web/src/components/common/CitedText.vue`)
- Props: `text: string`, `citations: CitationItem[]`, `activeCiteId?: string | null`, `inline?: boolean` (for single-line bullets like `kp.text` / `kc.fact` / `node.fact`).
- Renders paragraphs with clean vertical rhythm (`space-y-3`), proper `<ul>`/`<ol>` indentation, bold spans, and inline superscript/pill numeric badges:
  - Uses `inline-flex align-baseline whitespace-nowrap` so `[1]` **never** splits across lines.
  - Hover / keyboard focus opens a lightweight anchored popover (`--ph-surface`, 1px `--ph-border`, subtle shadow) showing:
    - Badge `1` + `source_name`
    - Clickable `title` (`target="_blank" rel="noopener noreferrer"`)
    - Truncated `verbatim_quote` (2–3 lines)
    - Action links: `打开原文 ↗` + (when `cite.event_id` is available) `查看站内事件 →` (`/events/:id`) + `在来源列表高亮`.
  - Clicking the badge emits `selectCite(cite_id)` (and on touch devices toggles the popover cleanly).

### 5.3 Perplexity-Style `<SourceChipStrip.vue>` (`apps/web/src/components/event/SourceChipStrip.vue`)
- Placed **above** the answer body in `QaAskPanel.vue` and **above** the digest summary in `RadarWorkspaceView.vue` (mirroring Perplexity's "Sources" row above the answer).
- Renders a compact horizontal scrollable/wrapping strip of source cards (up to 4–5 visible + `+N 更多` toggle):
  - Each chip shows numbered index `1`, media monogram/name (`source_name`), and 1-line truncated `title`.
  - Primary click opens `cite.url` in a new tab (or scrolls/highlights in the citation list), with an optional secondary `事件` jump badge when `cite.event_id` exists.

### 5.4 Upgrades to Existing Citation Components
- **`CiteChip.vue`**:
  - Accept `displayIndex?: number` (or `label?: string`) + optional `cite?: CitationItem` so every call site (`KeyMetricsGrid`, `SourceMosaicList`, `CitationTimeline`, `QaAskPanel`, `RadarWorkspaceView`) renders `1` (or `财新 · 1`) instead of raw `A2-S1`.
  - Support native tooltip/popover preview and direct external link without forcing a long scroll.
- **`CitationSourceList.vue`**:
  - Replace hardcoded `id="citations-heading"` with `:id="`${props.idPrefix}-heading`"`.
  - Display sequential badge `{{ idx + 1 }}` instead of `{{ cite.cite_id }}`.
  - Wrap `<h3>{{ cite.title }}</h3>` in `<a v-if="isSafeHttpUrl(cite.url)" :href="cite.url" target="_blank" rel="noopener noreferrer">` so the title itself is clickable.
  - Render `<RouterLink v-if="cite.event_id" :to="`/events/${encodeURIComponent(cite.event_id)}`">站内事件 →</RouterLink>` alongside `原文 ↗`.

### 5.5 Cross-Layer Contract Recommendation (`api-java` + `worker-py` + `contracts/openapi-skeleton.yaml`)
- Extend `CitationItem` (`apps/web/src/types/events.ts:67-74`) with optional backward-compatible fields:
  ```ts
  export interface CitationItem {
    cite_id: string;
    article_id: string;
    url: string;
    source_name: string;
    title: string;
    verbatim_quote: string;
    event_id?: string | null;       // Enables direct jump to /events/:id from QA & Radar Digest
    event_title?: string | null;    // Optional tooltip context when citation spans multiple events
  }
  ```
- This unlocks true dual-jump Perplexity UX in global/channel/radar Q&A and Radar Digests: users can click either **external original article** (`cite.url`) OR **PulseHub event detail page** (`/events/${cite.event_id}`).

---

## 6. Discovered `.trellis/spec/` Paths (for `implement.jsonl` / `check.jsonl` Curation)

- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/quality-guidelines.md`
- `.trellis/spec/frontend/directory-structure.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

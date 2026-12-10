# Python Worker AI Prompts, Citation Pipeline & Live Output Audit (`apps/worker-py`)

> **Task**: `12-10-ai-copy-citation-ux-audit` (Slice 8)  
> **Scope**: `apps/worker-py/src/pulsehub_worker/ai/**`, related copy in `storage/stores.py` & `bus/streams.py`, shared contracts (`contracts/openapi-skeleton.yaml`, `contracts/mongodb-schema.md`, `contracts/fixtures/qa_answer_sample.json`), and live MongoDB samples (`events` n=375, `radar_digests` n=2, `qa_logs` n=9).  
> **Audit Mode**: Read-only; all metrics and excerpts verified directly from source files and live local MongoDB (`pulsehub`).

---

## 1. Executive Summary & Live MongoDB Metrics

Quantitative scan across all currently persisted AI outputs in local MongoDB (`pulsehub`):

| Collection / Metric | Verified Count | Rate / Impact | Root Cause (`file:line`) |
|---|---:|---:|---|
| `events` (`safety_status="passed"`) | 375 docs | — | `summarizer.py:422` (`event_clusters` stores metadata only, not `summary_lead`) |
| Timeline nodes leaking hardcoded prompt timestamp `2026-11-25T08:00:00Z` | **341 / 796 nodes** (**208 / 375 events**) | **42.8% nodes / 55.5% events** | `summarizer.py:54` + `citations.py:54-57` (missing `published_at` in corpus header) |
| Event `citations[].verbatim_quote` broken into multi-sentence Chinese blobs (`>= 2 。`, max 959 chars) | **409 / 895 quotes** | **45.7%** | `citations.py:15` (`(?<=[。！？!?\.])\s+` requires whitespace after Chinese punctuation) |
| Event `summary_lead` with AI-essay clichés (`凸显了`/`折射出`/`标志着`/`体现出`/`对…而言`/`现实意义`) | **81 / 375 events** | **21.6%** | `summarizer.py:43,51` (mandates 220–380 chars & "行业/现实意义", forcing fluff on short briefs) |
| Event prose referencing internal meta-terms (`信源`/`该报道`/`首篇报道`/`第二篇报道`/`两篇文章`) | **38 / 375 events** | **10.1%** | `summarizer.py:53` + `citations.py:55` |
| Event `source_mosaic` with duplicate `source_id` rows | **28 / 375 events** | **7.5%** | `summarizer.py:53,56` (no per-source dedup instruction or post-check) |
| `qa_logs` containing corpus/system jargon (`根据已审核语料`/`从已审核语料看`/`站内已审核信源`/`总体而言`) | **6 / 9 logs** | **66.7%** | `qa_engine.py:31-37,45,384` |
| `qa_logs` with bare internal ID leaks (`（A1、A2）`, `（A3）`, `与A1一致`) | **1 / 9 logs** (`qa_fb465d50fd4d`) | **11.1%** | `qa_engine.py:47` + `citations.py:55,180` |
| `qa_logs` / `radar_digests` with back-to-back stacked `[A1-S1][A2-S1]` | **3 / 8 answered QA**, **2 / 2 digests** | **37.5% QA / 100% digests** | `qa_engine.py:47,53`, `digest_engine.py:35,40` |
| `citations[]` containing `event_id` (needed for in-app `/events/:id` jump) | **0 / 50 QA cites**, **0 / 16 digest cites** | **0%** | `citations.py:64-71`, `qa_engine.py:379,435-440` |

---

## 2. Severity-Classified Findings

### P0 — Severe Robot-Speak, Data Corruption & Broken Citation UX

#### P0-1. Broken Chinese Sentence Splitter Produces Giant Paragraph Quotes & Overloaded `[A1-S1]`
- **Location**: `apps/worker-py/src/pulsehub_worker/ai/citations.py:15`
  ```python
  _SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？!?\.])\s+|\n+")
  ```
- **Verbatim Live Example** (`qa_2063a79328e1`, `dg_815a786f8ad0`, `citations[0]`):
  > `"cite_id": "A1-S1"`, `"verbatim_quote"`: `"北京时间11月25日晚间，美股三大指数集体低开，标普500指数跌2.26%，道指跌1.5%，纳指跌3.28%。截至发稿，三大指数跌幅均在扩大，纳指已跌超4%。大型科技股方面，微软跌2.09%，Meta跌3.36%，亚马逊跌4.03%，特斯拉跌4.98%，谷歌A跌5.02%，SpaceX跌6.79%，超威半导体跌7.16%，英伟达跌7.61%。"`
- **Why It Hurts Readers**: Chinese prose has no space after `。！？`, so entire paragraphs (up to **959 chars** in `events`, affecting **45.7%** of all stored citations) collapse into a single `A1-S1`. In `qa_2063a79328e1` and `dg_815a786f8ad0`, 3–4 completely different `key_points`/`key_changes` all point to the same `[A1-S1]`, turning citation hover/drawer verification into reading a wall of text.
- **Fix Recommendation**: Split Chinese sentence-ending punctuation without requiring trailing whitespace (while protecting decimals/abbreviations for ASCII `.` and closing quotes `”’》」` after `。！？`):
  ```python
  _SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？])[”’」』】）)]*\s*|(?<=[!?])\s+|(?<=\.)\s+|\n+")
  ```
  *(Also strip leading wire datelines like `【...】` only in display if desired, keeping `verbatim_quote` accurate to the original sentence.)*

#### P0-2. `citations[]` Drops `event_id` Across QA and Radar Digests — Users Cannot Jump to In-App `/events/:id`
- **Locations**:
  - `apps/worker-py/src/pulsehub_worker/ai/citations.py:64-71` (`build_numbered_corpus` builds `lookup[cite_id]` without `event_id` / `cluster_id`, even though `art.get("cluster_id")` is already read at line 50!).
  - `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:379` calls `build_numbered_corpus(articles)` with `include_cluster_header=False`.
  - `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:435-440` calls `audit_cited_text_and_items(...)` without `allowed_event_ids` or `article_cluster_map`, so `qa_logs.key_points[]` also has no `event_id`.
  - `contracts/openapi-skeleton.yaml:1244-1254` (`CitationItem`) and `contracts/openapi-skeleton.yaml:2127-2133` (`QaKeyPoint`) lack optional `event_id`.
- **Verified Live Data**: `0 / 50` citations in `qa_logs` and `0 / 16` citations in `radar_digests` have `event_id`. Only external `url` is stored.
- **Why It Hurts Readers**: In Global Q&A (`qa_4626cca5b4de`, `qa_6dd0890bd2ba`), Channel Q&A (`qa_cd1003393e90`), Radar Q&A (`qa_d49edbd80607`), and Radar Digest citations (`dg_021299cf83c0`), users see an answer referencing multiple PulseHub events and can only leave the site to an external URL instead of clicking into PulseHub's own `/events/{event_id}` timeline & multi-source view.
- **Fix Recommendation**:
  1. Always include `"event_id": str(art.get("cluster_id") or "")` (or `None` if empty) in `lookup[cite_id]` inside `citations.py:64-71`.
  2. In `qa_engine.py`, pass `article_cluster_map` and `allowed_event_ids` (for `global`/`channel`/`radar` scopes, or `scope_id` for `event` scope) so `key_points[]` also carries `event_id` back-hydrated deterministically from `cite_id` (no extra LLM burden).
  3. Add optional `event_id` to `CitationItem` and `QaKeyPoint` in `contracts/openapi-skeleton.yaml` & `contracts/mongodb-schema.md` (and Java DTOs/Web types).

#### P0-3. QA Prompt Induces Severe Robot-Speak ("根据已审核语料") & Bare Internal ID Leakage (`A1`, `A2`, `A3`)
- **Locations**:
  - `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:43-57` (`_QA_SYSTEM_PROMPT`)
  - `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:381-385` (`user_prompt`: `"编号站内已审核语料：\n{corpus}"`)
  - `apps/worker-py/src/pulsehub_worker/ai/citations.py:55` (`"### A{a_idx} | ..."`)
  - `contracts/fixtures/qa_answer_sample.json:6` (`"根据已审核信源，..."`)
- **Verbatim Live Examples**:
  - `qa_cd1003393e90`: `"根据已审核语料，近期可关注的政策或宏观动态包括：\n\n1. ..."`
  - `qa_4626cca5b4de`: `"根据站内已审核语料，近期科技动态包括：在生物医学工程领域... [A1-S2]，... [A1-S3]... [A1-S21]。"` (1 unbroken 280-char paragraph dumping 9 raw `[A1-S*]` tokens!)
  - `qa_1d806434fbd0`: `"根据已审核语料，亚马逊对 Meta 旗下 AI 智能体 Muse 的态度出现转变..."`
  - `qa_d49edbd80607`: `"根据已审核语料，该雷达追踪的主题核心动态集中在..."`
  - `qa_fb465d50fd4d`:
    > `answer`: `"从已审核语料看，不同信源的报道侧重点存在以下差异：\n\n1. 东方财富产业的两条语料（A1、A2）侧重整体通胀数据... [A1-S1][A2-S1]。\n\n2. 东方财富政策的语料（A3）侧重核心PCE... [A3-S1]。\n\n总体而言，产业类信源覆盖整体与核心两项指标，政策类信源则聚焦核心PCE，并引入环比和市场预期作对照 [A1-S1][A3-S1]。"`  
    > `key_points[1]`: `"东方财富产业另一条语料内容与A1一致，同样覆盖整体与核心PCE同比数据"`
- **Why It Hurts Readers**:
  - Calling news articles `"已审核语料"` / `"两条语料"` exposes backend ML pipeline terminology directly to end users.
  - Because `user_prompt` labels the input `"编号站内已审核语料"` and `### A1`, DeepSeek mimics those exact words AND emits bare `（A1、A2）` / `与A1一致` which `_INLINE_CITE_RE` (`citations.py:16`) cannot parse or convert into clickable badges.
  - Rule 3 (`"每个核心事实句子必须在句内附带 [A{i}-S{j}] 引用标记"`) causes stacked raw brackets `[A1-S1][A3-S1][A6-S1]` mid-sentence and at clause boundaries.
- **Human-Editor Rewrite Recommendation**:
  - Rename prompt input framing from `"编号站内已审核语料"` to `"参考报道素材"` (keep Fail-Closed grounding rules strictly enforced in the system prompt).
  - Add explicit **Writing Style & Anti-Jargon Rules** to `_QA_SYSTEM_PROMPT`:
    - 像资深新闻编辑直接回答读者：开门见山给结论，先讲核心事实再分点展开，控制篇幅简洁清晰；禁止以“根据已审核语料”“从站内已审核信源看”“综上所述”“总体而言”“值得注意的是”等机器套话开头或收尾。
    - 正文中严禁提及“语料”“A1”“A2”“首篇报道”“系统编号”等内部标签；如需点名媒体，直接使用媒体名称（如“东方财富”“The Verge”）。
    - 引用规范：`[A1-S1]` 仅作为机器可解析的脚注标记，必须放在句末标点之前（如 `……[A1-S1]。`），每句最多附带 1–2 个最核心引用，禁止在句中频繁打断阅读或堆叠 3 个以上连续标记。
    - `key_points` 提炼 3–5 条最关键的不重复事实，每条 1 句话，不要逐字复述 `answer`。
  - Update `contracts/fixtures/qa_answer_sample.json:6` to remove `"根据已审核信源，"` so tests/docs don't propagate robot-speak.

#### P0-4. Stage-2 Timeline Leaks Hardcoded Prompt Example Timestamp `2026-11-25T08:00:00Z` in 55.5% of All Events
- **Locations**:
  - `apps/worker-py/src/pulsehub_worker/ai/summarizer.py:54`:
    ```
    "timeline": [{"ts": "2026-11-25T08:00:00Z", "node_type": "首发|权威发布|跟进|补充细节", ...}]
    ```
  - `apps/worker-py/src/pulsehub_worker/ai/citations.py:54-57`: `build_numbered_corpus()` omits `published_at` from each article header (`### A1 | source_id=... | source_name=... | title=...`).
- **Verbatim Live Examples**:
  - `evt_f23c4109f14b`: `timeline[0].ts = "2026-11-25T08:00:00Z"`
  - `evt_ea1337c18380`: both timeline nodes have `"ts": "2026-11-25T08:00:00Z"`
  - `evt_118b13a4c977`: all 3 timeline nodes have `"ts": "2026-11-25T08:00:00Z"`
  - Across all 375 events: **341 / 796 timeline nodes (42.8%)**, impacting **208 / 375 events (55.5%)**.
- **Why It Hurts Readers**: Every second event on PulseHub displays a fake `08:00 UTC` (16:00 CST) timestamp copied from the prompt schema example, destroying timeline credibility.
- **Fix Recommendation**:
  1. Include `published_at=<ISO-8601 UTC>` in `build_numbered_corpus()` header (`citations.py:54-57`) and in `lookup[cite_id]` (or a separate `published_at_by_cite` map).
  2. Replace the concrete date in `_STAGE2_SYSTEM_PROMPT` (`summarizer.py:54`) with `"ISO-8601 UTC时间（须取自素材中明确提及的时间或对应文章的 published_at，严禁编造）"`.
  3. In `audit_summary_items()` (`citations.py:138`), if the LLM returns an unparseable/missing `ts` (or matches a banned placeholder), deterministically fall back to the cited article's `published_at` rather than `ref_now`!

---

### P1 — Awkward Copy, Bureaucratic Jargon, Fluff Padding & Hidden Coupling

#### P1-1. Stage-2 Prompt Mandates Word-Count Padding & "行业/现实意义", Causing Hallucinated AI-Essay Fluff & Fake Metrics
- **Location**: `apps/worker-py/src/pulsehub_worker/ai/summarizer.py:40-56`
  - Line 43: `"严禁敷衍一两句草草带过"`
  - Line 51: `"4-6句充实的深度核心摘要（约220-380字），完整交代事件背景、核心事实、关键进展、重要数据与行业/现实意义"`
  - Line 56: `"尽量提取 3-6 项高价值 key_metrics、覆盖所有输入媒体的 source_mosaic 以及 2-6 个按时间排序的 timeline 节点"`
- **Verbatim Live Examples**:
  - `evt_f23c4109f14b` (only 1 input sentence of 10 chars: `"贯通具⾝智能研发流程"`):
    - `summary_lead` padded to 260+ chars of textbook fluff: `"仿真训练与测试是具身智能机器人从算法验证走向真实场景部署的关键环节，对算力规模、稳定性与调度效率有较高要求……该合作反映出具身智能领域研发范式正在向“算力基础设施+机器人本体”协同分工演进，仿真环节的算力保障成为缩短研发周期的重要支撑。"`
    - `key_metrics` padded with 3 non-metrics: `合作主体` / `合作核心内容` / `研发链条目标`.
  - `evt_d85cf337c491` (short 1-sentence diplomatic wire):
    - `summary_lead`: `"……体现出双方保持双边对话渠道畅通、就共同关切议题交换意见的意愿……为外界观察中荷关系近期互动节奏提供了权威信息节点……对双边政治互信与后续各领域沟通具有现实意义，具体成果与后续安排有待双方进一步披露。"`
  - `evt_118b13a4c977` (2 one-sentence BBC snippets):
    - `title` leaks untranslated English: `"特朗普称“说服”英伟达重新任命黄仁勋，引发政治 backlash 与利益绑定争议"`
    - `summary_lead` appends pure AI essay tail: `"对英伟达而言，管理层稳定与政治关联同时构成资产与风险；对市场与监管观察者而言，这一案例凸显了科技巨头在政治压力下的治理弹性及其潜在代价。"`
    - `key_metrics`: `施压主体: 美国总统特朗普`, `核心人物: 英伟达CEO黄仁勋`.
  - `evt_ea1337c18380`:
    - `summary_lead`: `"此类报道在重大航天任务窗口期发布，具有凝聚航天队伍士气、传递国家战略重视、营造社会关注氛围的现实意义。"`
- **Why It Hurts Readers**:
  - When source material is a 1–2 sentence wire flash, forcing 220–380 chars + "行业/现实意义" directly causes the model to invent pompous corporate/editorial boilerplate (`凸显了`, `折射出`, `标志着`, `对…而言`, `具有重要/现实意义` — found in **81/375 = 21.6%** of events).
  - Forcing 3–6 `key_metrics` on articles with no numbers turns the metrics grid into absurd label-value spam (`表态主体`, `合作主体`, `政策定调`).
  - No language-consistency rule allows untranslated English words like `"backlash"` into Chinese headlines.
- **Human-Editor Rewrite Recommendation**:
  - Replace fixed length/padding pressure with **evidence-proportional depth**:
    - `"按素材信息量自然成文：素材充实时写 3–5 句（约 150–300 字）讲清背景、核心事实、关键数据与各方表态；若素材本身仅为简讯，如实精炼写 1–3 句即可，严禁为了凑字数自行扩写“行业意义”“现实意义”“标志着……”“折射出……”“对……而言”等空泛评论。"`
    - `"标题与正文统一使用自然流畅的简体中文，专有名词/型号可保留英文，严禁夹杂未翻译的英文普通词汇（如 backlash）。"`
    - `"key_metrics 仅提取素材中明确出现的量化数据、日期节点、规模/比例或官方明确结论（宁缺毋滥，若无实质指标可返回 0–2 项，严禁编造‘合作主体’‘表态主体’‘事件核心’等充数项）。"`
    - `"source_mosaic 按媒体去重（同一 source_id 合并为 1 条），直接说明该媒体提供了什么信息增量或报道视角，禁止使用‘首篇报道’‘第二篇报道’‘该报道’‘语料’等元话语。"`
    - `"timeline 仅在存在明确推进节点时输出（若为单条快讯输出 1 条即可，不要把同一句话拆成‘首发+跟进+补充细节’凑数）。"`
  - Also run a lightweight sanitizer on `title`, `summary_lead`, `angle`, and `fact` in `summarizer.py` / `citations.py` to strip any accidental stray `[A\d+-S\d+]` tokens from Stage-2 prose fields (since Stage-2 uses structured `cite_id` fields, not inline brackets).

#### P1-2. Radar Digest Prompt Encourages Stacked Raw `[A1-S1][A2-S1]` & Redundant `key_changes` on Single-Event Radars
- **Location**: `apps/worker-py/src/pulsehub_worker/ai/digest_engine.py:31-44` (`_DIGEST_SYSTEM_PROMPT`) and `189-194` (`user_prompt`: `"编号站内已审核语料：\n{corpus}"`).
- **Verbatim Live Examples**:
  - `dg_021299cf83c0` (`covered_event_count: 1`):
    > `"summary"`: `"……如今双方已就 Muse 直接接入亚马逊电商平台开展多轮磋商 [A1-S1][A1-S3]，讨论可能结束这一持续两个月的封锁 [A3-S1][A2-S1]。谈判目前卡在商品搜索结果如何展示与广告业务如何安排两个核心议题上 [A1-S3][A2-S2]，亚马逊的主要顾虑是第三方购物智能体冲击其广告收入 [A1-S4][A2-S3]，并担心削弱其直接触达用户的能力 [A1-S6]。"`
    - Followed by **7 `key_changes` items** all pointing to the exact same `evt_fb1a8f079062`, repeating every single clause of `summary` almost word-for-word!
  - `dg_815a786f8ad0` (`covered_event_count: 1`):
    > `"summary"`: `"……纳指从开盘跌3.28% [A1-S1] 逐步扩大至跌4.32% [A5-S1]，标普500和道指同步下挫 [A5-S1]……美光科技、闪迪跌超8% [A4-S1][A6-S1]……共同触发本轮科技股回调 [A1-S1][A2-S1]。"`
    - Followed by **9 `key_changes` items** all on `evt_167e2ab1ad4e`!
- **Why It Hurts Readers**:
  - Inline `[A1-S1]` appearing mid-clause (`跌3.28% [A1-S1] 逐步扩大`) and stacked pairs (`[A1-S3][A2-S2]`) break reading cadence severely — especially if rendered verbatim or even as superscript pills.
  - Dumping 7–9 duplicate `key_changes` underneath a 3-sentence `summary` for a 1-event radar wastes screen height and feels like a mechanical transcript.
- **Human-Editor Rewrite Recommendation**:
  - Replace `"编号站内已审核语料"` with `"追踪事件参考素材"`.
  - Add style & citation cadence rules:
    - 像专题主编撰写进展简报：先交代最新变化，再串联前因后果；禁止使用“根据已审核语料”“该追踪主题近期围绕……持续演进”“综上所述”等官腔套话。
    - 引用标记 `[A1-S1]` 仅放在句末标点前，每句最多 1–2 个最权威引用，禁止在句子中间插入或连续堆叠。
    - `key_changes` 精选 2–5 条最核心变化（单事件聚焦 2–3 条增量要点，多事件按时间/重要度合并去重，不要逐句复写 `summary`）。

#### P1-3. Hardcoded Fallback, Refusal & Error Messages Use Cold System/Compliance Jargon
- **Locations & Verbatim Strings**:
  1. `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:31-33`:
     - Current: `"当前站内已审核信源中暂无足够相关资料回答该问题，请尝试更换关键词或等待后续采集更新。"`
     - Issue: `"站内已审核信源"` + `"后续采集更新"` are internal pipeline terms; reads like a database error rather than a helpful editorial assistant.
     - Rewrite: `"目前收录的报道中暂时没有足够信息回答这个问题，可以换个关键词试试，或稍后再来看看最新进展。"`
  2. `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:35-37`:
     - Current: `"根据平台合规规范，本系统仅提供基于站内已审核资讯的客观事实梳理，不提供投资建议、个股推荐或主观推测。"`
     - Issue: `"根据平台合规规范，本系统仅提供基于站内已审核资讯的……"` is classic bureaucratic legalese.
     - Rewrite: `"我只能基于已收录的新闻报道帮你梳理客观事实，无法提供投资建议、个股推荐或价格预测。如果你关心相关公司的财报、公告或行业动态，可以换个角度问我。"`
  3. `apps/worker-py/src/pulsehub_worker/ai/digest_engine.py:27`:
     - Current: `"该雷达暂无已审核进展事件，暂无法生成阶段综述"`
     - Issue: Exposes internal `"已审核"` gating jargon.
     - Rewrite: `"这个追踪主题暂时还没有匹配到新动态，等有新进展后再来生成阶段简报吧。"`
  4. `apps/worker-py/src/pulsehub_worker/ai/digest_engine.py:29`:
     - Current: `"综述内容触发合规风控限制，未予展示"`
     - Issue: Sounds like a punitive security alert (`触发合规风控限制`).
     - Rewrite: `"本次阶段简报涉及投顾或敏感内容限制，暂无法展示，请直接查看下方原报道进展。"`
  5. `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:34` & `digest_engine.py:28`:
     - Current: `"今日全局 AI 预算已达上限，请明日再试"`
     - Issue: Exposes internal cost control jargon (`全局 AI 预算`).
     - Rewrite: `"今日 AI 解读额度已用完，明天零点后将自动恢复，欢迎届时再试。"`
  6. `apps/worker-py/src/pulsehub_worker/storage/stores.py:38`:
     - Current: `"企业财报、产业链供应链、商业并购与行业数据披露（严禁投顾与个股推荐）"`
     - Issue: Internal compliance rule parenthetical `（严禁投顾与个股推荐）` leaks into the public `business_industry` channel description!
     - Rewrite: `"企业财报、产业链供应链、商业并购与行业数据披露（仅提供客观资讯，不构成投资建议）"` or simply `"企业财报、产业链供应链、商业并购与行业数据披露"`.
  - **Test Coupling Note**: `apps/worker-py/tests/test_slice5_ai_rpc.py:12,17-19` imports the constants (`INSUFFICIENT_EVIDENCE_ANSWER`, `SAFETY_REFUSED_ANSWER`, `BUDGET_EXCEEDED_MESSAGE`, `NO_PASSED_EVENTS_MESSAGE`) by symbol rather than hardcoding the Chinese strings — so rewriting the constants cleanly preserves offline unit tests!

#### P1-4. Hidden `max_tokens` Coupling to `"Stage-2"` Substring in System Prompt (`safety.py:93-96`)
- **Location**: `apps/worker-py/src/pulsehub_worker/ai/safety.py:93-96`
  ```python
  is_stage2 = model == self.settings.stage2_model and "Stage-2" in system_prompt
  max_tokens = (
      self.settings.stage2_max_tokens if is_stage2 else self.settings.stage1_max_tokens
  )
  ```
- **Why It Matters**:
  1. If `_STAGE2_SYSTEM_PROMPT` (`summarizer.py:40`) is rewritten to remove the robotic `"你是 PulseHub Stage-2 深度客观报道整理与全文安全复核引擎"` persona, `is_stage2` silently flips to `False`, cutting Stage-2 `max_tokens` in half (4096 → 2048) and risking JSON truncation!
  2. Today, `qa_engine.py:388` and `digest_engine.py:197` also call `complete_json(..., model=settings.stage2_model)` without `"Stage-2"` in their prompts, silently capping them at `stage1_max_tokens` (2048).
- **Fix Recommendation**: Add an optional `max_tokens: int | None = None` parameter to `LlmClient.complete_json()` / `DeepSeekLlmClient.complete_json()` (defaulting to `stage2_max_tokens` when `model == self.settings.stage2_model` or explicitly passed by callers), removing the fragile `"Stage-2" in system_prompt` check.

---

### P2 — Polish & Editorial Refinement

#### P2-1. `qa_engine.py` & `digest_engine.py` Mechanical Numbered-Dump Tendency & Redundant Error Phrases
- **Locations**:
  - `qa_engine.py:53` (`"客观中立、结构清晰的中文回答"`) — combined with open-ended questions (`"近期有哪些值得关注的重要政策或宏观动态？"` in `qa_cd1003393e90`, `"这件事的核心事实和关键信息有哪些？"` in `qa_2063a79328e1`), DeepSeek defaults to `"该事件的核心事实是……具体关键信息如下：\n\n1. … 2. … 3. …"` and then repeats all 5–12 items AGAIN in `key_points` (e.g., `qa_cd1003393e90` has 12 `key_points`; `qa_2063a79328e1` has 9 `key_points`).
  - `qa_engine.py:411`: `"AI 追问服务暂时不可用，请稍后重试"` -> `"AI 暂时开小差了，请稍后再试"` / `"暂时无法生成回答，请稍后重试"`.
  - `digest_engine.py:220`: `"阶段综述生成失败，请稍后重试"` -> `"阶段简报暂时生成失败，请稍后重试"` (align terminology with Web UI: `阶段综述` vs `阶段简报`).
  - `bus/streams.py:591`: `"AI 服务处理异常，请稍后重试"` -> `"AI 响应超时或暂时异常，请稍后重试"`.
- **Rewrite Recommendation**: Instruct QA to keep `answer` conversational yet crisp (short lead + concise bulleted takeaways only when covering 3+ distinct topics) and limit `key_points` to **3–5 highest-signal facts** that complement rather than duplicate the full prose.

#### P2-2. `citations.py` Post-Audit Cleanup for Punctuation & Whitespace After Stripping Hallucinated Citations
- **Location**: `apps/worker-py/src/pulsehub_worker/ai/citations.py:174-182`
  ```python
  cleaned_text = _INLINE_CITE_RE.sub(_replace_inline, str(text or "")).strip()
  cleaned_text = re.sub(r"[^\S\n]{2,}", " ", cleaned_text)
  ```
- **Issue**: When a hallucinated `[A9-S9]` is stripped before Chinese punctuation (e.g., `"普及率已达85% [A9-S9]。"`), line 181 collapses double spaces but leaves an awkward stray space before `。`/`，` (`"普及率已达85% 。"`). Also, duplicate identical adjacent citations (`[A1-S1][A1-S1]`) are not deduplicated.
- **Fix Recommendation**: Add post-strip cleanup `re.sub(r"\s+([，。！？；：、])", r"\1", cleaned_text)` and deduplicate consecutive identical `[Ai-Sj]` citations in `audit_cited_text_and_items()`.

#### P2-3. Stage-1 Safety Prompt (`safety.py:44-49`) — Internal Only, Low Risk
- `_STAGE1_SYSTEM_PROMPT` only emits structured classification JSON (`safety_status`, `channel_key`, `safety_reason`) and is not directly shown to end readers. No copy rewrite required unless `safety_reason` is surfaced in an admin UI.

---

## 3. Cross-Layer Citation Schema Gap Summary

| Surface | Inline Cite Syntax in Prose | Structured Item Fields | `citations[]` Fields Today | Missing for In-App Jump |
|---|---|---|---|---|
| **Stage-2 Event Summary** (`summarizer.py`) | None (should stay none; add strip guard) | `key_metrics`, `source_mosaic`, `timeline` all have `cite_id` | `cite_id, article_id, url, source_name, title, verbatim_quote` | Already on `/events/:id` (OK, though `event_id` for uniformity is harmless) |
| **AI Q&A** (`qa_engine.py`) | `[A1-S1]` inline in `answer` (raw if Web doesn't render badges; stacked `[A1-S1][A2-S1]` in 37.5% of live QAs) | `key_points[{ text, cite_id }]` — **missing `event_id`** | Same 6 fields — **missing `event_id`** | **HIGH (P0)**: Add `event_id` to `citations[]` and `key_points[]` so Global/Channel/Radar Q&A can link to `/events/:id` |
| **Radar Digest** (`digest_engine.py`) | `[A1-S1]` inline in `summary` (stacked `[A1-S1][A2-S1]` in 100% of live digests) | `key_changes[{ fact, event_id, cite_id }]` — has `event_id` | Same 6 fields — **missing `event_id`** | **HIGH (P0)**: Add `event_id` to `citations[]` so inline citation clicks & source cards can also jump to `/events/:id` |

---

## 4. Discovered `.trellis/spec/` Paths for Phase 2 Curation

For `implement.jsonl` / `check.jsonl` curation in this layer:
- `D:/code/Workspace/pulsehub/.trellis/spec/backend/index.md`
- `D:/code/Workspace/pulsehub/.trellis/spec/backend/directory-structure.md`
- `D:/code/Workspace/pulsehub/.trellis/spec/backend/database-guidelines.md`
- `D:/code/Workspace/pulsehub/.trellis/spec/backend/quality-guidelines.md`
- `D:/code/Workspace/pulsehub/.trellis/spec/guides/cross-layer-thinking-guide.md`
- Shared contracts to update in lockstep if adding `event_id` to `CitationItem` / `QaKeyPoint`:
  - `D:/code/Workspace/pulsehub/contracts/mongodb-schema.md`
  - `D:/code/Workspace/pulsehub/contracts/openapi-skeleton.yaml`
  - `D:/code/Workspace/pulsehub/contracts/fixtures/qa_answer_sample.json`

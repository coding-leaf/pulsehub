# Research: Radar Keyword Extraction, Matching Engine, Source Strip Dedup & Local DB Audit

- **Query**: Read-only audit of (1) Java radar keyword extraction (`trackFromEvent`) & name truncation, (2) Python radar matching & scoring engine (`radar_matcher.py`) + Java delivery consumption, (3) Frontend `SourceChipStrip.vue` & `citations.ts` duplicate card rendering, and (4) Local MongoDB state for `rad_089a301d5acf4a89` and all existing radars.
- **Scope**: `apps/api-java`, `apps/worker-py`, `apps/web`, local MongoDB (`pulsehub`).
- **Date**: 2026-12-10

---

## 1. Java 关键词提取与雷达名称截断 (`trackFromEvent`)

### 精确位置与实现
- **入口控制器**: `apps/api-java/src/main/java/com/pulsehub/api/api/RadarController.java:54-60` → 调用 `radarWorkspaceService.trackFromEvent(user, eventId)`。
- **核心业务**: `apps/api-java/src/main/java/com/pulsehub/api/service/RadarWorkspaceService.java:66-79, 150-207, 554-605`。
- **手动创建/更新清洗**: `apps/api-java/src/main/java/com/pulsehub/api/service/RadarService.java:58-145, 174-183`（`sanitizeList` 仅做 `trim` + 去空 + `distinct`，无数字/停用词/长度过滤）。

### 当前常量与正则规则 (`RadarWorkspaceService.java`)
- `DEFAULT_MIN_SCORE = 0.62` (`:67`)
- `MAX_RADAR_NAME_LEN = 40` (`:68`) — 而 `RadarUpsertRequest.java:11` / `RadarPatchRequest.java:10` 允许 `@Size(min = 1, max = 60)`。
- `MAX_SEMANTIC_QUERY_LEN = 300` (`:69`)
- `MAX_KEYWORDS = 8` (`:70`)
- `TOKEN_PATTERN` (`:75`):
  ```java
  Pattern.compile("[A-Za-z0-9.+-]{2,32}|[\\u4e00-\\u9fff]{2,12}")
  ```
- `STOP_TOKENS` (`:76-79`): 仅 22 个中文词（`"的","了","和","与","及","在","对","将","向","从","为","被","发布","宣布","表示","回应","消息","今日","最新","正式","关于","持续"`），**不包含**纯数字、日期/月份、泛化国家/泛词（如 `"美国"`, `"中国"`, `"数据发布时点"` 等）。

### 精确复现：为何 `rad_089a301d5acf4a89` 抽出 `"美国"`、`"10"`、`"月核心"` 且丢掉 `"PCE"`
对源事件 `evt_114c3bccfc71`：
- 标题：`美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至3.8%`（44 字符）
- `key_metrics`（5 项）：`10月PCE同比`、`10月核心PCE同比`、`10月核心PCE环比`、`核心PCE同比前值`、`数据发布时点`

`deriveKeywords(EventDocument event)` (`RadarWorkspaceService.java:575-594`) 执行路径：
1. **先无差别吞入全部 `event.keyMetrics()` 的 `metric.label()`** (`:577-586`)，占满前 5 个槽位：
   `["10月PCE同比", "10月核心PCE同比", "10月核心PCE环比", "核心PCE同比前值", "数据发布时点"]`（其中 `"数据发布时点"` 属于纯结构化元标签，其他 4 个带日期/统计后缀极难在新事件中原文命中）。
2. **剩余 3 个槽位用 `TOKEN_PATTERN` 从左到右扫描 `event.title()`** (`:587-592`)：
   - Match 1: `"美国"` → 命中 `[\u4e00-\u9fff]{2,12}`，不在 `STOP_TOKENS` → **入库（槽位 6）**。
   - Match 2: `"10"` → 命中 `[A-Za-z0-9.+-]{2,32}`（纯数字无过滤！）→ **入库（槽位 7）**。
   - Match 3: `"月核心"` → 命中 `[\u4e00-\u9fff]{2,12}`（跨 `"10月"` 与 `"核心"` 的错误切词碎片！）→ **入库（槽位 8）**。
   - `keywords.size() == MAX_KEYWORDS (8)` 提前终止循环，真正的核心专业词 **`"PCE"`** 根本来不及进入关键词列表！
3. **跨全库同类污染**：`deriveKeywords` 在其他事件追踪雷达上同样抽出泛化指标标签与切词碎片，例如 `"屏蔽时长"`、`"谈判核心议题"`、`"亚马逊与"`、`"拟解除对"`、`"市值增量"`、`"施压主体"`、`"特朗普称"`、`"习近平总书记深情寄语航天"` 等。

### 雷达名称截断核实
- **未少首字，是尾部硬截断**：MongoDB 中 `rad_089a301d5acf4a89.name` 为：
  `"美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至"`（恰好 **40 字符**，原 44 字符标题尾部的 `"3.8%"` 被硬截断且无省略号）。
- 根因在 `RadarWorkspaceService.deriveRadarName(String title)` (`:554-563`)：
  `cleaned.substring(0, MAX_RADAR_NAME_LEN)`（`MAX_RADAR_NAME_LEN = 40`，比 DTO 允许上限 60 更短，且直接生硬切片无语义断句或省略号）。
- 前端展示核实：`RadarsView.vue:413`、`RadarWorkspaceView.vue:495`、`NotificationsView.vue:576` 均直接输出 `radar.name` / `item.radar_name`，无任何前端切首字逻辑。

---

## 2. Python 雷达匹配打分引擎 (`radar_matcher.py`) 与 Java 投递消费

### 完整匹配与打分链路 (`apps/worker-py/src/pulsehub_worker/pipeline/radar_matcher.py`)
1. **规则同步与回填 (`sync_radar_rule`, `:210-297`)**:
   - 消费 `pulse:radar_sync`（`radar.upserted` / `radar.deleted`）。
   - 用 `build_radar_text(radar)` (`:70-85`: `name + semantic_query + keywords + entities` 截断 500 字符) 生成向量并写入 Qdrant `radars_vec`，同时回写 MongoDB `radar_rules.qdrant_point_id` (`:241-260`)。
   - **关键隐患**：若 `SiliconFlow` Key 缺失或调用异常，`_embed_single` (`:105-127`) 仅打印 warning 并返回 `None`，导致 `qdrant_point_id` 留空，但后续仍照常执行 72h 回填与匹配。
   - 72h 回填取最近 40 条已过审事件 (`:262`)，算分后发布 top-5 到 `pulse:radar_matches`。
2. **新事件实时匹配 (`match_event_against_radars`, `:300-375`)**:
   - 仅处理 `safety_status == "passed"` 事件 (`:312-314`)。
   - 用 `event.centroid_vector`（或 fallback 现算 embedding）在 Qdrant `radars_vec` 检索 top-50 得到 `semantic_by_radar_id` (`:317-340`)。
   - **关键放大器** (`:341-345`): 无论 Qdrant 是否命中，都会从 MongoDB 拉取**全部启用雷达** `mongo_store.list_enabled_radars(channel_key=channel_key)`！
   - 对未进入 Qdrant 检索结果（或根本没有 `qdrant_point_id`）的雷达，`semantic_by_radar_id.get(rid, 0.0)` 传入 **`0.0`** (`:358`)，依然进入 `compute_hybrid_score`。
3. **综合打分公式 (`compute_hybrid_score`, `:130-176`)**:
   - **Fail-Closed 门禁** (`:136-144`): `safety_status != "passed"` / `enabled is False` / `channel_keys` 不匹配 → 返回 `matched=False, score=0.0`。
   - **子串词法匹配（无词边界）** (`:157-158`):
     ```python
     haystack = f"{event.get('title') or ''}\n{event.get('summary_lead') or ''}".lower()
     matched_terms = [term for term in unique_terms if term.lower() in haystack]
     ```
     - **致命缺陷 A（无词边界）**：`"10"` 会命中 `"1000万辆"`、`"100"`、`"2010"`、`"10月"`、`"10%"`、`"10亿"` 等任意含 `"10"` 的子串；短英文词（如 `"AI"`, `"US"`）也会误命中 `"email"`, `"said"`, `"business"`。
   - **词法分数公式** (`:160`):
     ```python
     lexical_score = min(1.0, 0.55 + 0.15 * len(matched_terms)) if matched_terms else 0.0
     ```
     - **致命缺陷 B（单关键词直接 0.70）**：命中 1 个词即 `0.55 + 0.15 * 1 = 0.70`；命中 2 个词即 `0.85`；直接高于默认阈值 `DEFAULT_MIN_MATCH_SCORE = 0.62` (`:34`)！
   - **融合公式（无语义门槛）** (`:161-171`):
     ```python
     sem = max(0.0, min(1.0, float(semantic_score or 0.0)))
     final = max(sem, lexical_score)
     if matched_terms and sem > 0.0:
         final = max(final, min(1.0, 0.65 * sem + 0.35 * lexical_score + 0.12))
     matched = round(final, 4) >= threshold
     ```
     - **致命缺陷 C（零语义门槛直接放行）**：因为 `final = max(sem, lexical_score)`，即使 `semantic_score == 0.0`（完全不相关事件或雷达未入 Qdrant）或极低（如 `0.15`），只要有**任意 1 个脏关键词子串命中**，就会以 `0.70 >= 0.62` 无条件放行！
     - 当 `matched_terms` 非空且 `sem > 0` 时，还有额外 `+0.12` 固定加分（例如 `sem=0.50, lex=0.70 -> 0.65*0.50 + 0.35*0.70 + 0.12 = 0.69`）。

### 现有单元测试覆盖 (`apps/worker-py/tests/test_radar_matcher.py`)
- `test_compute_hybrid_score_gates_and_fusion` (`:139-208`): 校验了 `safety_status` / `channel_keys` 门禁、双词融合 (`sem=0.75, lex=0.85 -> 0.905`)、纯语义 (`sem=0.72, 0 terms -> 0.72`)。
- `test_match_event_against_radars_graceful_degradation_and_fail_closed` (`:316-386`): **特意断言**在 `_FailingEmbedder()`（无向量，即 `sem=0.0`）时，命中 2 个词 (`["C919", "中国商飞"]`) 仍能通过 MongoDB 词法降级匹配成功！**设计改造时须区分“向量不可用时的强词法降级（例如需命中多词或高区分度专有名词，且必须词边界匹配）”与“语义可用但语义分极低（如 `sem < 0.35`）时的语义门控拦截”**，并同步更新该测试断言。

### Java 投递侧消费链路
- `RadarMatchesStreamPoller.java:59-154` 定时拉取 Redis Stream `pulse:radar_matches`（消费者组 `cg-api-notifications`），交给 `RadarMatchDeliveryService.processMatchEnvelope(envelope)` (`:129`)。
- `RadarMatchDeliveryService.java:87-200`:
  - 仅校验：`events.safety_status == "passed"` (`:103-111`)、`radar.enabled == true` (`:114-118`)、`user.status == "active"` (`:120-124`)、通道幂等键 (`:132-139`) 与 `RADAR_MATCHES` 配额 (`:141-149`)。
  - **不做** `match_score >= radar.minMatchScore` 二次校验或脏词拦截；直接写入 `delivery_logs`（保存 `match_score`、`matched_terms`、`radar_name` 等字段，`schema_version="0.3"`），更新 `radar_rules.last_matched_at` (`:151`)，并推送站内信/Webhook/邮件。
  - **注意**：系统中不存在 `radar_matches` 集合，所有命中记录统一落盘在 `delivery_logs`。

---

## 3. 前端顶部来源胶囊去重 (`SourceChipStrip.vue` & `citations.ts`)

### 当前重复渲染根因
- `CitationItem` (`apps/web/src/types/events.ts:67-75`) 为**句子级引用结构**，包含 `cite_id`（如 `A1-S1`, `A1-S2`, `A1-S3`）、`article_id`、`url`、`source_name`、`title`、`verbatim_quote`、`event_id?`。
- `buildCitationIndex(citations)` (`apps/web/src/utils/citations.ts:37-63`) 仅按 `cite_id.toUpperCase()` 去重，依次分配 1-based 角标序号 `1, 2, 3...`。
- `SourceChipStrip.vue:30, 55, 69-70` 直接遍历 `buildCitationIndex(props.citations).ordered`，以 `entry.item.cite_id` 为 `:key` 为每一句引用渲染一张完整来源卡片。
- **MongoDB 实测证据**（同一篇文章被多次引用极为普遍）：
  - 事件详情 `evt_3e4fdf373b66`：7 条 citations 全部来自同 1 篇 `article_id=art_be940fa1ddc618f7`（IT之家），`unique_urls=1`。
  - 雷达简报 `rad_31a52161a65c4d3c`：9 条 citations 实际仅 3 篇文章（IT之家 4 条、The Verge 3 条、TechCrunch 2 条）。
  - 语料库问答 `qa_bd729f0ba81e`：14 条 citations 实际仅 5 篇文章（MIT Technology Review 单独占 7 条）。
- **挂载点核实**：`SourceChipStrip.vue` 当前被 2 处使用：`RadarWorkspaceView.vue:612`（雷达阶段简报）与 `QaAskPanel.vue:364`（事件内/全库问答）；`EventDetailView.vue` 未使用 `SourceChipStrip`（右侧直接用 `CitationSourceList.vue`）。

### 推荐去重与交互设计方案
1. **保持 `buildCitationIndex` 句子级索引不变**：
   - 正文 `CitedText.vue` 的 `[1][2][3]` 角标与底部 `CitationSourceList.vue`（按 `cite_id` 展示不同句子的 `verbatim_quote` 并用 `#cite-A1-S2` 锚点高亮）必须维持 1:1 映射，不受顶部合并影响。
2. **在 `apps/web/src/utils/citations.ts` 新增纯函数 `groupCitationsByArticle`（或 `buildGroupedSources`）与 `formatCitationIndexRanges`**：
   - **分组归并键策略**（保持首次出现顺序）：
     - 优先使用规范化 `url`（去首尾空白、去 `#hash`、去末尾 `/`、scheme+host 小写）与非空 `article_id` 双向索引归并（若新条目的 `article_id` 或规范化 `url` 命中已有分组即合并）；两者皆缺失时回退 `${source_name}::${title}`，最后回退 `cite_id`。
   - **分组数据结构 `GroupedCitationSource`**:
     ```ts
     export interface GroupedCitationSource {
       key: string;
       primary: IndexedCitation;        // 首条引用（提供 source_name, title, url, event_id）
       entries: IndexedCitation[];      // 该文章下所有句子引用（按 index 升序）
       citeIds: string[];               // 全部 cite_id（用于 activeCiteId 高亮判定）
       indices: number[];               // 排序去重后的 1-based 角标序号
       indexLabel: string;              // 紧凑序号标签：如 "1"、"1, 2"、"1–3"、"1–3, 7"
       eventId: string | null;          // 组内首个非空 event_id
     }
     ```
   - **序号压缩规则 (`formatCitationIndexRanges`)**：连续 ≥ 3 个序号压缩为范围（如 `[1,2,3]` → `"1–3"`，`[1,2,3,7]` → `"1–3, 7"`），2 个相邻或非连续序号用逗号分隔（`[1,2]` → `"1, 2"` 或 `"1–2"`，建议连续 ≥ 2 均可用 `"1–2"` / `"1–3"` 以节省胶囊宽度，保持极简一致）。
3. **更新 `SourceChipStrip.vue`**：
   - 标题计数显示去重后的文章数：`{{ label }} · {{ groupedSources.length }}`（`maxVisible` 与 `展开全部 (+N)` 均基于去重文章数计算，避免 1 篇文章占满全部 5 个可见位）。
   - 高亮态：`isGroupActive(group)` 在 `activeCiteId` 命中 `group.citeIds` 中任意一项时高亮整张来源卡片。
   - 点击外链 `<a>` 或 fallback `<button>` 时 `emit('selectCite', resolveTargetCiteId(group))`（若当前 `activeCiteId` 在组内则保持之，否则取 `group.primary.item.cite_id`），既打开原文又联动定位底部第一条引文。
   - 底部 `事件脉络 →` 使用 `group.eventId`。

---

## 4. 本地 MongoDB 只读体检结果

- **集合核实**：数据库 `pulsehub` 共有 18 个集合；**不存在 `radar_matches` 集合**，命中记录全部位于 `delivery_logs`（全库共 **55 条**）。

### 全部 `radar_rules` 体检汇总（共 9 条）

| `radar_id` | 类型 | `min_match_score` | `qdrant_point_id` | `delivery_logs` 数 | `keywords` 问题诊断 |
|---|---|---|---|---|---|
| `rad_a0b7f7d4d31c4644` | 手动 | 0.58 | 有 | 24 | 干净：`["核电","华为","中欧"]` + `entities` |
| `rad_890fbf6f5edd4838` | 手动 | 0.62 | 有 | 0 | 空关键词（纯语义 `GTA6最近动向`） |
| `rad_1b0ed4c10c0c4307` | 手动 | 0.62 | **缺失** | 0 | 空关键词（`TEST`，未入 Qdrant） |
| `rad_07c536a4f1d64316` | 事件追踪 (`evt_167e2ab1ad4e`) | 0.62 | 有 | 1 | 含长指标标签与短语碎片（`"美股集体跳水"`, `"纳指跌超"`） |
| `rad_31a52161a65c4d3c` | 事件追踪 (`evt_fb1a8f079062`) | 0.62 | 有 | 1 | 含泛化标签（`"屏蔽时长"`, `"谈判核心议题"`, `"亚马逊与"`, `"拟解除对"`） |
| `rad_ed7bca72c3e740f5` | 事件追踪 (`evt_118b13a4c977`) | 0.62 | 有 | 2 | 含泛化标签（`"市值增量"`, `"施压主体"`, `"核心人物"`, `"特朗普称"`） |
| `rad_cc006549271d487f` | 事件追踪 (`evt_118b13a4c977`) | 0.62 | 有 | 2 | 同上（另一用户对同一事件创建） |
| `rad_cfcacc5e35344966` | 事件追踪 (`evt_ea1337c18380`) | 0.62 | **缺失** | 1 | 含泛化标签与 12 字切段（`"天地通话次数"`, `"习近平总书记深情寄语航天"`） |
| **`rad_089a301d5acf4a89`** | 事件追踪 (`evt_114c3bccfc71`) | 0.62 | **缺失** | **24** | **重度污染**：`["10月PCE同比","10月核心PCE同比","10月核心PCE环比","核心PCE同比前值","数据发布时点","美国","10","月核心"]` |

### `rad_089a301d5acf4a89` 脏命中分布（`delivery_logs` 共 24 条）
- **雷达本体**：
  - `name`：`"美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至"`（40 字符，尾部 `"3.8%"` 被截断）
  - `origin_cluster_id`：`evt_114c3bccfc71`（注意 schema 字段名为 `origin_cluster_id`，无 `source_event_id` 字段）
  - `min_match_score`：`0.62`（注意 schema 字段名为 `min_match_score`，无 `threshold` 字段）
  - `qdrant_point_id`：**缺失**（从未成功写入 Qdrant，因此所有匹配时 `semantic_score == 0.0`！）
- **24 条 `delivery_logs` 分布**：
  - **1 条锚点日志**：`evt_114c3bccfc71`，`match_score=1.0`，`matched_terms=["源事件锚点"]`。
  - **15 条仅命中 `["10"]`**（`match_score=0.7`）：全部为无关噪音（北京越野 BJ40、大疆农业无人机、小米净化器、小米 AI 眼镜、红果短剧、米家净水器、追风者机箱、中国汽车出口、哈萨克斯坦 GDP、山西寿阳玉米、商务部贸易顺差、韩国弹劾案、入世 25 周年、国内有色期货、欧洲三大股指）。
  - **1 条命中 `["美国", "10"]`**（`match_score=0.85`）：`Sensor Tower预测：2027年App Store新应用将达290万款`（无关噪音）。
  - **7 条仅命中 `["美国"]`**（`match_score=0.7`）：其中 4 条完全无关（雷神参展 CES 2027、美众议院禁股法案、霍尔木兹海峡油轮触雷、英国 Poundland 破产），3 条泛宏观相关（美联储加息 2 条、美国 7 年期国债收益率 1 条）。
- **结论**：23 条非锚点投递中，**20 条（87%）为彻底无关误报**，且 100% 由纯词法命中（`score=0.70 / 0.85`，`sem=0.0`）直接放行；全库 `delivery_logs` 中 `matched_terms` 出现 `"10"` 共 16 次、`"美国"` 共 8 次，**全部集中在 `rad_089a301d5acf4a89`**。

---

## Files Found

| Path | Role |
|---|---|
| `apps/api-java/src/main/java/com/pulsehub/api/service/RadarWorkspaceService.java` | `trackFromEvent`、`deriveRadarName`、`deriveKeywords`、`TOKEN_PATTERN`、`STOP_TOKENS` |
| `apps/api-java/src/main/java/com/pulsehub/api/service/RadarService.java` | 手动雷达 CRUD 与 `sanitizeList` 清洗 |
| `apps/api-java/src/main/java/com/pulsehub/api/api/dto/RadarUpsertRequest.java` | 雷达名称/关键词校验约束（name max=60, keywords max=20×32） |
| `apps/api-java/src/main/java/com/pulsehub/api/api/dto/RadarPatchRequest.java` | 雷达更新校验约束（同上） |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/RadarMatchDeliveryService.java` | 消费 `pulse:radar_matches` 并落盘 `delivery_logs` |
| `apps/api-java/src/main/java/com/pulsehub/api/messaging/RadarMatchesStreamPoller.java` | Redis Stream `pulse:radar_matches` 轮询器 |
| `apps/api-java/src/test/java/com/pulsehub/api/service/RadarWorkspaceServiceTest.java` | Java 雷达工作台与 `trackFromEvent` 单元测试 |
| `apps/worker-py/src/pulsehub_worker/pipeline/radar_matcher.py` | Qdrant 检索、Mongo 词法兜底与 `compute_hybrid_score` 融合打分 |
| `apps/worker-py/tests/test_radar_matcher.py` | 雷达匹配、同步回填与降级路径单元测试 |
| `apps/web/src/components/event/SourceChipStrip.vue` | 顶部 Perplexity 风格来源胶囊条（挂载于雷达简报与问答面板） |
| `apps/web/src/utils/citations.ts` | `buildCitationIndex`、角标解析与待新增的文章分组函数 |
| `apps/web/src/components/event/CitationSourceList.vue` | 底部句子级参考来源列表（需保持 `cite_id` 1:1 映射） |
| `apps/web/src/types/events.ts` | `CitationItem` 类型定义 |
| `apps/web/src/views/RadarWorkspaceView.vue` | 雷达详情页（名称展示 + `SourceChipStrip` 挂载点 1） |
| `apps/web/src/components/QaAskPanel.vue` | 语料库问答面板（`SourceChipStrip` 挂载点 2） |

## Relevant `.trellis/spec/` Files

- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/frontend/quality-guidelines.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

## Caveats / Open Questions

1. **向量缺失雷达的降级与补同步**：本地库有 3 条雷达（含 `rad_089a301d5acf4a89`）缺失 `qdrant_point_id`。若在 `compute_hybrid_score` 强制要求语义门槛，需明确两种场景：
   - **语义向量存在时**（`semantic_available=True`）：强制语义门控（例如 `sem < MIN_SEMANTIC_GATE` 禁止单靠关键词放行，或要求词法高置信多词命中且无泛词）。
   - **向量服务降级/雷达未入库时**（`semantic_available=False`）：`test_match_event_against_radars_graceful_degradation_and_fail_closed` 期望降级可用，需避免单弱词放行（如提高词法降级门槛或要求 ≥2 个有效非泛化词命中，或单强专有名词），同时清洗本地脏数据时应重新发布 `radar.upserted`（或脚本重建 Qdrant 向量）补齐缺失的 `qdrant_point_id`。
2. **`RadarWorkspaceService.deriveKeywords` 的设计取舍**：
   - `key_metrics.label` 多数是 LLM 生成的元属性名（`"数据发布时点"`、`"屏蔽时长"`、`"市值增量"`），直接当作关键词会污染匹配并挤占 `MAX_KEYWORDS`；应大幅降权、严格过滤或仅从中抽取实体/专有英文词（如 `PCE`、`VIX`、`CEO` 过滤后保留 `PCE`、`VIX`），优先从 `title` 提取专有英文缩写/实体/高区分度中文词，彻底剔除纯数字/小数/百分比/日期/泛化词。
3. **本地脏数据清理范围**：清理 `rad_089a301d5acf4a89` 的脏 `delivery_logs`（保留 `origin` 锚点及真实高相关事件或重算匹配）时，也建议一并修复其他 5 条事件追踪雷达的脏 `keywords`、截断的 `name` 及缺失的 `qdrant_point_id`，并同步刷新 `radar_rules.last_matched_at`。

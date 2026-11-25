# Design — Slice 5: Radar Workspace, Qstheory Adapter & In-Corpus Cited AI Q&A

## 1. 架构总览与跨服务边界

严格维持 PulseHub 既有纯 3-NoSQL 架构边界（**Java 不直连 Qdrant/DeepSeek，Python 不暴露对外 HTTP 服务**），零新增 Maven / Python 第三方依赖，零新增生产 Compose 端口与跨容器密钥泄露。

### 1.1 Java <-> Python 交互式 AI 桥接：`pulse:ai_requests` Redis RPC

```
Vue Web ──HTTP POST (/api/v1/qa/ask | /api/v1/radars/{id}/digest)──▶ api-java (Auth + RateLimit + Quota + Ownership/Safety Precheck)
                                                                           │
                                                   XADD pulse:ai_requests  │  BLPOP pulse:rpc:reply:{request_id} (timeout 40s)
                                                                           ▼
                                                                      Redis 7
                                                                           │
                                             Dedicated Daemon Thread (cg-worker-ai) inside `worker-py cli consume`
                                                                           ▼
                                                  Qdrant (articles_vec) + MongoDB (double Fail-Closed) + BudgetGuard + DeepSeek
                                                                           │
                                            RPUSH pulse:rpc:reply:{request_id} (EXPIRE 60s) + XACK + persist Mongo
```

- **为什么用独立消费线程（Daemon Thread）**：现有 `consume_worker_streams` 在单线程中顺序处理 `summary_requests`、`radar_sync` 与 `ops_commands`（其中 `crawl.trigger` 会同步执行 20–60s）。在 `cli.py consume` 中为 `pulse:ai_requests`（消费组 `cg-worker-ai`）单独拉起一条专用守护线程（独立 `MongoStore` / `QdrantStore` / `Redis` 连接或线程安全客户端），确保抓取任务绝不阻塞交互式 AI 追问与阶段综述！
- **超时与降级**：Java 侧阻塞等待 `40s`（低于 Nginx `proxy_read_timeout 60s`）。超时返回 `HTTP 504`（业务码 `50401`，友好提示「AI 分析耗时较长，请稍后重试」）；AI 预算熔断返回 `HTTP 503`（业务码 `50302`）；配额耗尽返回 `HTTP 429`（业务码 `42902`）。

---

## 2. 契约升级（`contracts/` v1.0 -> v1.1，向后兼容）

### 2.1 MongoDB Schema 增量（`contracts/mongodb-schema.md`）
1. **`radar_rules` 新增可选字段**：
   - `origin_cluster_id: string | null`（一键追踪源事件 ID）
   - `last_viewed_at: datetime | null`（上次查看追踪台水位线，用于计算未读新增数）
   - `latest_digest: { digest_id, summary, key_changes: [{ fact, event_id, cite_id }], citations: [...], covered_event_count, source_event_ids: [string], generated_at } | null`
   - 新增索引：`idx_user_origin: { user_id: 1, origin_cluster_id: 1 }`
2. **`delivery_logs` 新增复合索引**：
   - `idx_user_radar_inapp: { user_id: 1, radar_id: 1, channel_type: 1, created_at: -1 }`（支撑 `/radars/:id/workspace` 进展流与未读数 O(log N) 查询）
3. **`sources` 扩展枚举**：
   - `connector_type`: `rss | eastmoney_json | qstheory_html`
   - 新增默认源 `qstheory`（`求是网`，`channel_key: "policy_macro"`，`feed_url: "https://www.qstheory.cn/"`，`use_proxy: false`，`max_items_per_run: 10`）。
4. **新增审计集合（TTL 自动清理）**：
   - `radar_digests`：`digest_id`（unique）、`radar_id`、`user_id`、`summary`、`key_changes`、`citations`、`covered_event_count`、`source_event_ids`、`model`、`created_at`（90 天 TTL）。
   - `qa_logs`：`qa_id`（unique）、`user_id`、`scope_type`（`global | channel | event | radar`）、`scope_id`、`question`、`answer`、`key_points`、`citations`、`insufficient_evidence`、`safety_status`（`passed | refused`）、`model`、`latency_ms`、`created_at`（30 天 TTL）。
5. **`quota_usage.metric` 新增枚举**：
   - `ai_qa`（默认配额：`beta_free: 20/日`，`pro: 200/日`）
   - `radar_digests`（默认配额：`beta_free: 10/日`，`pro: 100/日`）

### 2.2 Redis Streams 增量（`contracts/redis-streams.md`）
- 新增 Stream：`pulse:ai_requests`（Consumer Group `cg-worker-ai`，最大重试 1 次，交互式请求失败不阻塞重试，超时直接回写错误响应到 `pulse:rpc:reply:{request_id}`）。
- Payload 契约：
  - `event_type = "qa.ask"`：`{ request_id, reply_key, user_id, scope_type, scope_id, question, channel_key?, radar_event_ids? }`
  - `event_type = "radar.digest"`：`{ request_id, reply_key, user_id, radar_id, radar_name, semantic_query, event_ids, force }`
- Reply 格式（JSON 字符串写入 `pulse:rpc:reply:{request_id}`，`EXPIRE 60`）：
  - `{ ok: true, data: { ... } }` 或 `{ ok: false, error_code: "AI_BUDGET_EXCEEDED" | "SAFETY_REFUSED" | "INTERNAL_ERROR", message: "..." }`

### 2.3 REST OpenAPI 增量（`contracts/openapi-skeleton.yaml`）
1. `POST /api/v1/radars/from-event/{event_id}`（`@RequireAuth`）：一键从已过审事件创建/复用雷达，返回 `{ radar, already_tracked }`。
2. `GET /api/v1/radars/{radar_id}/workspace`（`@RequireAuth`）：返回 `{ radar, origin_event?, unread_count, total_matched_count, activity_7d: [{ date, count }], items: [RadarFeedItem] }`（仅返回 `safety_status == "passed"` 的命中事件，含 `is_new: boolean` 标记）。
3. `POST /api/v1/radars/{radar_id}/mark-viewed`（`@RequireAuth`）：更新 `radar_rules.last_viewed_at = now`，并将该雷达未读站内投递记为已读。
4. `POST /api/v1/radars/{radar_id}/digest`（`@RequireAuth`，可选 body `{ force?: boolean }`）：生成或返回缓存的 AI 阶段脉络综述（无新增事件且 `force != true` 时直接返回 `latest_digest` 且不扣配额）。
5. `POST /api/v1/qa/ask`（`@RequireAuth`）：库内有据 AI 追问，请求 `{ question, scope_type, scope_id? }`，返回 `{ qa_id, scope_type, scope_id, question, answer, key_points, citations, insufficient_evidence, safety_status, created_at }`。
6. `GET /api/v1/radars` 列表项增强：向后兼容新增 `origin_cluster_id`、`last_viewed_at`、`unread_count`、`total_matched_count`、`latest_digest_summary`、`latest_digest_at` 字段。

---

## 3. 各层详细设计

### 3.1 Python Worker (`apps/worker-py`)
1. **Qstheory 直连 HTML 适配器（`connectors/fetcher.py` & `storage/stores.py`）**：
   - `STARTER_SOURCES` 追加 `qstheory`（`policy_macro`，`connector_type="qstheory_html"`，`max_items_per_run=10`）。
   - `SourceConfig.connector_type` 扩展为 `Literal["rss", "eastmoney_json", "qstheory_html"]`。
   - 新增 `_fetch_qstheory_html(source, client)`：
     - 拉取 `source.feed_url`（`https://www.qstheory.cn/`），正则+BS4 提取 `https://www.qstheory.cn/YYYYMMDD/<hex>/c.html`（及相对路径规范化）链接，按 URL 日期倒序去重截取前 `source.max_items_per_run` 篇；
     - 逐篇请求详情页（单篇 10s 超时，单篇异常 warn 跳过不中断整源），提取 `<meta name="publishdate">`（兜底 URL `YYYYMMDD`）、`<meta name="source">`、`<meta name="description">`、`og:image` / 首张正文图（经 `sanitize_image_url`）、并提取正文（`trafilatura` 优先 + `<p>` 文本兜底 + 复用 `cleaner.py` 的 `_QSTHEORY_TAIL_RE` 去尾噪）；
     - 构造标准 `FetchedArticle` 返回，零改动接入后续去重、聚类、向量化、摘要与安全门禁。
2. **Qdrant 过审检索与引文共享（`storage/stores.py` & `ai/citations.py` 或复用 `ai/summarizer.py`）**：
   - `QdrantStore.search_passed_articles(vector, limit=12, channel_key=None, cluster_ids=None, score_threshold=0.35)`：强制附带 `FieldCondition(key="safety_status", match=MatchValue(value="passed"))`，支持可选 `channel_key` / `cluster_id` 过滤。
   - 抽取/复用 `_build_numbered_corpus` 与 `_audit_items_and_build_citations`（遵循 DRY 与深模块原则，避免在 `summarizer.py`、`qa_engine.py`、`digest_engine.py` 中复制三遍引文核验逻辑）。
3. **AI 追问引擎（`ai/qa_engine.py`）**：
   - 输入 `QaRequest(user_id, scope_type, scope_id, question, channel_key, radar_event_ids)`。
   - **双重 Fail-Closed 检索**：
     - `event`：按 `cluster_id == scope_id` 查 MongoDB `event_clusters`（必须 `passed`）+ `raw_articles`（必须 `passed`），按 `published_at` 排序取前 8 篇；
     - `radar`：按 `radar_event_ids` 过滤 `event_clusters`（必须 `passed`），用 `question` 向量对这些事件对应的 `passed` 文章做语义重排（若未配置嵌入模型则退化为关键词/时间排序），取前 8 篇；
     - `global` / `channel`：用 `SiliconFlowEmbedder` 编码 `question` -> `QdrantStore.search_passed_articles(..., score_threshold=0.38)` -> 回查 MongoDB 核验 `raw_articles.safety_status == "passed"` 与父 `event_clusters.safety_status == "passed"`（若 Embedding 失败则安全回退 MongoDB 正则/文本检索 `passed` 事件，不崩溃）。
   - 语料不足短路：候选文章为 0 时直接返回 `insufficient_evidence=True`，零 LLM 费用。
   - 调用 `BudgetGuard.check_and_allow` -> `DeepSeekLlmClient`（JSON 模式，客观中立、严格基于给定编号句回答、禁止投资建议与主观臆测）-> 核验 `citations` -> `has_investment_advice_signal` 检测（命中则 `safety_status="refused"` 并清空违规正文）-> 记录 `BudgetGuard` 用量与 `qa_logs`。
4. **雷达阶段综述引擎（`ai/digest_engine.py`）**：
   - 输入 `RadarDigestRequest(user_id, radar_id, radar_name, semantic_query, event_ids)`。
   - 仅加载 `event_ids` 中 `safety_status == "passed"` 的最新最多 12 条事件及其关联已过审 `raw_articles`；若无已过审事件则返回空态提示不调 LLM。
   - 调用 `BudgetGuard.check_and_allow` -> DeepSeek 生成结构化阶段综述（`summary` + `key_changes: [{ fact, event_id, cite_id }]`）-> 引文核验 + 违规检测 -> 写入 `radar_digests` 并原子 `$set` 更新 `radar_rules.latest_digest`。
5. **独立 AI RPC 消费线程（`bus/streams.py` & `cli.py`）**：
   - 新增 `consume_ai_requests_forever(...)` 监听 `pulse:ai_requests`（`cg-worker-ai`），分发 `qa.ask` / `radar.digest`，将结果 JSON `RPUSH` + `EXPIRE 60` 到 `reply_key` 并 `XACK`。
   - `cli.py consume` 启动该守护线程与主消费循环并行运行，互不阻塞。

### 3.2 Java Control Plane (`apps/api-java`)
- **严格遵守 `.trellis/spec/backend/quality-guidelines.md`**：
  - 严禁在用户 `@Component`/`@Configuration` 上使用 `@ConditionalOnBean`/`@ConditionalOnMissingBean`；
  - MongoDB 部分字段投影严禁映射到含 primitive 字段的 Java `record`（使用 `org.bson.Document`）；
  - 幂等判重 / 缓存命中必须发生在配额扣减之前。
- **核心类设计（<=3 参数，Typed Record）**：
  - `AiRpcClient`（`messaging/AiRpcClient.java`）：负责向 `pulse:ai_requests` 写 `StreamEnvelope` 并 `leftPop("pulse:rpc:reply:" + requestId, Duration.ofSeconds(40))`，反序列化响应并映射 `AI_BUDGET_EXCEEDED` / 超时异常。
  - `RadarWorkspaceService`（`service/RadarWorkspaceService.java`）：
    - `trackFromEvent(AuthenticatedUser, String eventId)`：校验 `event.safety_status == "passed"`（否则 404）；先查 `(user_id, origin_cluster_id)` 幂等返回；否则自动提取标题/关键词/语义描述创建 `RadarRuleDocument`（受 `RADAR_CREATE` 限流与雷达上限保护），立即写入 1 条 `delivery_logs` 锚点记录（`channel_type="in_app"`, `match_score=1.0`）避免首屏空态，并发布 `radar.upserted` 触发后台向量建索引与 72h 回溯。
    - `getWorkspace(AuthenticatedUser, String radarId)`：校验归属；查询该雷达最新 50 条 `in_app` 投递记录，批量查 `events` 过滤 `safety_status == "passed"`（Fail-Closed 二次兜底），基于 `radar.last_viewed_at` 标注 `is_new` 与 `unread_count`，聚合近 7 日每日命中数 `activity_7d`。
    - `markViewed(AuthenticatedUser, String radarId)`：更新 `radar_rules.last_viewed_at = now` 并批量标记对应 `delivery_logs.read_at = now`。
    - `generateDigest(AuthenticatedUser, String radarId, boolean force)`：收集该雷达已过审事件 ID 列表；若非 `force` 且 `latest_digest` 已覆盖全部当前最新事件，直接返回缓存（**不扣 `RADAR_DIGESTS` 配额**）；否则先检查限流与扣减 `QuotaMetric.RADAR_DIGESTS` 配额，再经 `AiRpcClient` 调用 Python `radar.digest`。
  - `QaService` & `QaController`（`service/QaService.java`, `api/QaController.java`）：
    - `POST /api/v1/qa/ask`（`@RequireAuth`）：校验 `question`（2–300 字）与作用域权限（`event` 必须 `passed` 否则 404；`radar` 必须归属当前用户否则 404，并提取其 `passed` 命中事件 ID 传给 Python）；通过 `RateLimitPolicies.AI_QA` 与 `QuotaMetric.AI_QA` 后调用 `AiRpcClient` 返回结果。
  - `MongoIndexInitializer`：新增 `radar_rules.idx_user_origin`、`delivery_logs.idx_user_radar_inapp`、`radar_digests`（90d TTL）、`qa_logs`（30d TTL）索引。

### 3.3 Vue 3 Web (`apps/web`)
- 严格遵循 `.trellis/spec/frontend/design-system.md`（浅色为主 `#F8F9FA`/`#FFFFFF`/`#1F7A8C`，克制稳重，无霓虹光晕，64px 左侧导航栏）。
- **新增 / 升级组件与页面**：
  1. `components/QaAskPanel.vue`（高内聚复用组件）：接收 `scopeType`（`global | channel | event | radar`）、`scopeId`、`placeholder`、`starterQuestions`；展示简洁提问框、推荐问题胶囊、带可点击 `CiteChip` 的客观回答与可展开 `CitationSourceList` 原句溯源，以及「语料不足 / 需登录 / 配额提示」友好状态。
  2. `views/RadarWorkspaceView.vue`（路由 `/radars/:id`）：
     - 顶部面包屑（返回我的雷达）+ 雷达名 + 来源事件跳转 + `标记已阅` + `刷新阶段综述` + `配置规则` 抽屉开关；
     - **AI 阶段综述卡**（含结论、`key_changes` 演进列表与点击高亮溯源）；
     - **7 日追踪活跃度条形/折线迷你图** + **进展事件时间流**（`is_new` 醒目标签、匹配度、匹配词、点击进详情）；
     - **雷达专属 AI 追问**（复用 `QaAskPanel`，`scopeType="radar"`）；
     - 右侧抽屉（`配置规则`）复用于修改关键词/语义描述/推送渠道/个人 RSS 链接。
  3. `views/RadarsView.vue`：卡片升级为可点击进入 `/radars/:id` 的追踪入口卡（展示未读新增数徽标、累计命中数、最新阶段综述摘要），保留顶部「新建自定义雷达」弹窗/表单与快捷启停。
  4. `views/EventDetailView.vue` & `views/PlazaView.vue`：
     - 详情页顶部与广场卡片增加**「持续追踪」**按钮（一键调用 `POST /api/v1/radars/from-event/{eventId}`，已追踪显示「进入追踪台」）；
     - 详情页综述下方嵌入事件级 `QaAskPanel`（`scopeType="event"`，附 2 个客观推荐追问）；
     - 广场搜索栏右侧新增「库内 AI 追问」模式切换，展开内联 `QaAskPanel`（`scopeType="global"` 或当前选中频道）。
  5. `App.vue` & `router/index.ts`：添加 `/radars/:id` 路由，`App.vue` 左侧雷达导航补 `matchPrefix: '/radars'`。

# Slice 3 PRD: 25+ 白名单信源扩容、封面图图文卡片、零 LLM 趋势看板与 AI 预算熔断

> **任务标识**：`11-25-slice3-sources-covers-trends-budget`  
> **所属里程碑**：PulseHub V1（脉络智汇）4-Slice 垂直闭环 · **Slice 3**  
> **前置基线**：Slice 1（脉络闭环）、UI 设计系统重构与 Slice 2（账号/RBAC/配额/个人雷达/多渠道投递）均已归档（`36b6c1c`）

---

## 1. 目标与价值

彻底解决产品目前“骨架齐全但内容略空、视觉纯文字偏素”的体验痛点，在 **100% 坚持可控白名单信源 + Fail-Closed 安全合规红线** 的前提下，将 PulseHub 升级为内容丰满、图文并茂、有趋势纵深感与成本安全阀的成熟资讯脉络平台：

1. **25+ 白名单可控信源矩阵 + 单源熔断器**：
   - 将默认信源从 5 家扩充至 **26 家经实测验证的海内外权威/垂直信源**，均匀覆盖全部 5 个频道（`ai_tech`、`business_industry`、`policy_macro`、`global_pulse`、`general_hot`）；
   - 海外源采用“配置 `OUTBOUND_PROXY_URL` 时走代理隔离，未配置时允许带严格超时的直连尝试”策略，并实现真实**按源连续失败熔断器**（连续失败 ≥ 3 次自动 `circuit_state = "open"` + 30 分钟冷却半开探测），绝不拖慢整轮抓取。
2. **封面图抓取 + 广场零裂图图文新闻卡片**：
   - 采集期提取 `cover_image_url`（RSS `media:content` / `media:thumbnail` / `enclosure` / 正文首张合规大图 / `eastmoney_json` 配图）；对无图事件簇在 Stage-2 汇总前做一次轻量 3s/32KB `og:image` 补抓（带 SSRF 校验，绝不访问内网地址）；
   - 广场页焦点头条升级为 16:9 图文大图卡，事件流升级为左文右图混排卡；前端所有图片强制 `referrerpolicy="no-referrer"` + `@error` 无痕迹降级，保证 **0 裂图图标**。
3. **零 LLM 热度趋势与突发热词看板（ECharts）**：
   - 正式启用 MongoDB 原生 Time-Series 集合 `heat_timeseries` 与 Redis 预计算热词缓存 `pulse:cache:hot:{channel_key}`；
   - 零大模型成本计算全站/分频道 **7 天热度走势** 与 **Top 12 突发热词（Burst）**；
   - 广场页在宽屏右侧（分屏顶部轻折叠条）展示突发热词与 ECharts 热度趋势图，点击热词直筛广场事件；事件详情页支持查看单事件热度走势（有数据点时展示）。
4. **全局 AI 每日预算与 Token 熔断保护（`ai_budget_daily`）**：
   - 扩源后文章量与事件量大幅增长，必须上线 `ai_budget_daily` 原子累计账本（按日记录 `prompt_tokens`、`completion_tokens`、`total_cost_usd`）；
   - 超过 `AI_DAILY_BUDGET_USD` 或 `AI_DAILY_TOKEN_LIMIT` 自动开启 `circuit_open = true`，熔断新 LLM 放行/综述请求（严守 Fail-Closed：未审核簇保持 `pending`，绝不放行未审内容）。

---

## 2. 范围界定（In / Out of Scope）

### In Scope
- **Contracts `v0.4`**：升级 `contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`contracts/README.md` 与 `contracts/fixtures/event_detail_sample.json`（新增 `cover_image_url` 与 Trends API 契约）。
- **Data & AI Plane (`apps/worker-py`)**：
  - 26 家实测白名单信源种子目录 + 幂等增量种子更新（`init-db` 自动补入新源而不覆盖人工配置）；
  - 按源熔断状态机（`closed` / `open` + `circuit_open_until` 冷却自动半开恢复）与单源抓取限额（`MAX_ARTICLES_PER_SOURCE_PER_RUN = 15` 防止单源刷屏）；
  - 封面图提取器（`pipeline/cover_image.py`）：RSS media/enclosure/正文图片 + Stage-2 轻量 `og:image` 补抓（SSRF 过滤私有 IP/非 http(s) + 过滤像素统计图与 logo）；将最佳封面图沉淀至 `raw_articles.cover_image_url`、`event_clusters.cover_image_url` 与 `events.cover_image_url`；
  - `heat_timeseries` 原生 Time-Series 集合创建与每轮 `run-once` 写入；
  - 零 LLM 突发热词（Burst）与 7d/30d 趋势聚合器（`pipeline/trends.py`），写入 Redis `pulse:cache:hot:{channel_key}`；
  - `ai_budget_daily` 全局预算熔断器（`ai/budget.py`），接入 Stage-1 与 Stage-2 LLM 调用前守卫与调用后原子记账。
- **Control Plane (`apps/api-java`)**：
  - `EventClusterDocument`、`EventDocument`、`EventListItemResponse`、`EventDetailResponse` 新增 `cover_image_url`；
  - 新增 Trends 公开只读接口：
    - `GET /api/v1/trends/overview?channel_key=&days=7`（优先读 Redis `pulse:cache:hot:{channel_key}`，miss 时安全回退 MongoDB `heat_timeseries` + `events` 实时聚合，仅统计 `safety_status == "passed"`）；
    - `GET /api/v1/events/{event_id}/trend?days=7`（先核验 `safety_status == "passed"`，未通过返 404，返回该事件热度序列）；
  - `AdminOverviewResponse` 顺带补充今日 AI 预算状态（`ai_budget_used_usd`, `ai_budget_limit_usd`, `ai_circuit_open`, `sources_enabled_total`, `sources_open_circuit_total`），为 Slice 4 运维台铺路。
- **Web SPA (`apps/web`)**：
  - 广场页 [PlazaView.vue](file:///d:/code/Workspace/pulsehub/apps/web/src/views/PlazaView.vue) 升级为**图文新闻卡片 + 轻量趋势侧栏**：
    - 焦点头条支持 16:9 封面大图；列表卡片支持右侧 16:10 缩略图；无图或加载失败时平滑无痕退回纯文字布局（`referrerpolicy="no-referrer"`, `@error`）；
    - 宽屏（`xl:`）右侧增加克制的「热点脉搏」栏：Top 12 突发热词胶囊（带热度突增标识，点击一键检索广场）+ 7 天热度趋势 ECharts 折线面积图；分屏（`960px`）自动收拢为简洁热词横条，绝不挤压新闻流；
  - 事件详情页 [EventDetailView.vue](file:///d:/code/Workspace/pulsehub/apps/web/src/views/EventDetailView.vue) 支持展示可选题图（有合法封面图且加载成功时展示）与轻量热度走势图（有 ≥ 2 个趋势点时展示）；
  - 严格遵守 `.trellis/spec/frontend/design-system.md`（浅色默认 `#F8F9FA`/`#FFFFFF`/`#1F7A8C`，零波光/零深黑，自然中文文案）。

### Out of Scope（留待后续）
- 库内 AI 追问问答（Slice 2.5，如后续需要可基于已丰满的白名单安全库单独开切片）；
- `/admin` 完整操作台（手动触发抓源、复位熔断器、`pulse:ops_commands`、全栈生产 Dockerfile — Slice 4）。

---

## 3. 安全与合规红线

1. **可控白名单信源**：仅采集配置在 `sources` 白名单集合中的公开媒体/技术博客，不做开放互联网爬取。
2. **封面图 SSRF 与防盗链安全**：
   - `cover_image_url` 提取与 `og:image` 回源抓取仅允许 `http://` / `https://` 公网域名，严禁访问回环/私有内网 IP，响应体严格限读 32KB、超时 3s；
   - 前端强制 `referrerpolicy="no-referrer"`，且严禁渲染 `javascript:` / `data:` 协议图片 URL。
3. **趋势与热词 Fail-Closed**：`heat_timeseries` 仅对 `safety_status == "passed"` 的事件簇写入与聚合，绝不让被拦截内容贡献热词或热度曲线。
4. **预算熔断 Fail-Closed**：`ai_budget_daily.circuit_open == true` 时停止调用 LLM，未审事件簇保留 `safety_status = "pending"`，绝不跳过安全审核直接放行。

---

## 4. 验收标准（Definition of Done）

1. **6 项离线质量门禁全绿**：Docker Compose config、Java `mvn test`、Python `pytest` + `health`、Web `type-check` & `build`。
2. **真实 26+ 信源实抓冒烟**：
   - 执行 `init-db` 确认 26 家信源 + `heat_timeseries` Time-Series 集合就绪；
   - 执行一轮 `run-once` 真实抓取，确认成功拉取覆盖全部 5 个频道的大量新鲜文章、多个事件簇自动提取到有效 `cover_image_url`、`heat_timeseries` 写入趋势样本、`ai_budget_daily` 真实记录 Token 与成本估算、`GET /api/v1/trends/overview` 返回真实 7 天走势与突发热词；
3. **双视口浏览器视觉验收（`960x900` / `1440x900`）**：
   - 广场页焦点大图卡 + 图文混排卡正常加载、0 裂图（`complete && naturalWidth > 0` 或已优雅降级隐藏）、热词点击联动筛选、ECharts 折线图在浅/深色模式下清晰美观无溢出；
   - 事件详情页题图与信息层级清爽克制，无控制台报错与 4xx/5xx 请求。

# PRD — Slice 5: 雷达追踪台重构、求是网信源接入与库内有据 AI 追问

## 1. 背景与目标

V1（Slices 1–4）已跑通多源采集、客观综述、基础雷达订阅通知、27 源矩阵与后台控制面。但当前「雷达」偏向后台告警规则表单，用户在广场看到感兴趣的新闻时无法一键持续追踪，点进雷达也看不到事件连续演变与阶段总结；同时「政策与宏观」频道缺少高权威深度信源，且用户无法针对已审校语料进一步追问。

Slice 5 聚焦三大高价值产品升级，全部严守**纯白名单可控信源 + Fail-Closed 合规门禁 + 零外部野源搜索**红线：

1. **雷达追踪台重构（一键持续追踪 + 专属工作台）**：
   - 在广场卡片和事件详情页提供**「持续追踪」**一键入口，自动基于事件主题与关键信息创建个人雷达（幂等去重，已追踪则直达雷达工作台），并立即将源事件锚定到该雷达进展流，消除初始空态。
   - 升级 `/radars` 为带未读新增数与阶段综述预览的追踪卡片入口，新增专属工作台 `/radars/:id`：展示进展时间流（高亮「上次查看后新增」）、匹配活跃度趋势、**AI 阶段脉络综述**（带 `[cite_id]` 原文溯源与按需刷新）、以及规则配置抽屉。
2. **求是网（`qstheory.cn`）权威信源直连接入**：
   - 新增直连 HTML 适配器 `qstheory_html`（不依赖第三方不可控 RSS 中转），收录求是网首页最新权威文章（`policy_macro` 频道，27 源扩展至 28 源），完整接入去重、正文清洗、封面图安全校验、断路器与 Fail-Closed 安全审校流水线。
3. **库内有据 AI 追问（In-Corpus Cited Q&A）**：
   - 支持 **全局/频道（广场）**、**单事件（事件详情页）** 与 **单雷达（雷达追踪台）** 三种作用域的 AI 追问。
   - 严格只检索 `safety_status == "passed"` 的库内已审校语料（Qdrant `articles_vec` + MongoDB 双重校验），每条事实结论附带经核验的 `[cite_id]` 原文出处；语料不足时明确拒答而非编造；受登录态、用户每日配额（`ai_qa`）、滑窗限流与全局 `ai_budget_daily` 熔断器保护。

---

## 2. 功能范围与用户故事

### 2.1 一键持续追踪与雷达追踪台
- **US-1 一键追踪任意事件**：登录用户在广场事件卡片或事件详情页点击「持续追踪」，调用 `POST /api/v1/radars/from-event/{event_id}`，自动生成以该事件为主题的雷达（记录 `origin_cluster_id`），即时写入锚点记录并触发后台向量建索引与 72h 回溯；若已追踪同一事件，直接返回已有雷达并提示「进入追踪台」。未登录用户点击时跳转 `/login?redirect=...`。
- **US-2 雷达列表升级（`/radars`）**：每张雷达卡片显示追踪名称、未读新增进展数徽标（基于 `last_viewed_at`）、最新匹配时间、最新阶段综述摘要（若有），点击卡片直接进入 `/radars/:id`；保留手动新建自定义雷达与启停/删除操作。
- **US-3 雷达专属追踪台（`/radars/:id`）**：
  - 顶部展示雷达标题、状态、来源事件快捷跳转（若有）、未读新增计数、`标记全部已阅`、`刷新阶段综述`、`配置规则` 按钮。
  - **AI 阶段综述卡**：展示该雷达近期多篇已过审事件的演变结论、关键变化要点（带可点击 `[cite_id]`）与覆盖事件数；若自上次生成后无新增匹配事件，点击刷新默认复用缓存，支持强制重新生成（受每日 `radar_digests` 配额与 AI 预算保护）。
  - **进展时间流**：按时间倒序展示命中的已过审事件（Fail-Closed 过滤），对 `created_at > last_viewed_at` 的条目显示「新进展」标签；展示 7 日匹配活跃度迷你趋势图。
  - **规则配置抽屉**：可编辑关键词、语义描述、匹配阈值、频道与通知渠道（站内/Webhook/邮件/RSS），不干扰主阅读流。

### 2.2 求是网（`qstheory.cn`）直连 HTML 接入
- **US-4 权威信源入库**：`sources` 表自动幂等写入 `source_id = "qstheory"`（`求是网`, `channel_key = "policy_macro"`, `connector_type = "qstheory_html"`, `use_proxy = false`, `max_items_per_run = 10`）。
- **US-5 稳定抓取与正文清洗**：直接拉取 `https://www.qstheory.cn/` 提取 `YYYYMMDD/<hash>/c.html` 权威文章链接，按日期倒序最多抓取 `max_items_per_run` 篇正文，提取 `publishdate`、`source`、`description`、安全封面图与干净正文（复用 `_QSTHEORY_TAIL_RE`），单篇失败隔离不拖垮整源，并在 `/admin` 28 源矩阵中支持启停、手动单源触发与断路器重置。

### 2.3 库内有据 AI 追问
- **US-6 广场 / 事件 / 雷达三入口追问**：
  - 广场顶部搜索区提供「检索事件 / 库内追问」切换，输入问题后展开内联有据回答卡（含引文胶囊与右侧/下方可展开原句溯源列表）。
  - 事件详情页与雷达追踪台提供上下文预置追问（点击推荐问题或自定义输入），作用域自动锁定当前 `event` 或 `radar`。
- **US-7 严格可信与合规兜底**：
  - 仅检索 `raw_articles.safety_status == "passed"` 且父 `event_clusters.safety_status == "passed"` 的语料；禁止任何外网实时搜索。
  - 若命中语料为空或相似度低于阈值，直接返回 `insufficient_evidence: true` 与友好说明，不消耗 DeepSeek Token。
  - 输出经引文白名单审计（剔除幻觉 `cite_id`，回填真实原句与出处 URL）与投资建议/违规词 Fail-Closed 检测。

---

## 3. 非目标（Explicit Out-of-Scope）
- 不接入任何外部开放网页搜索（如 DuckDuckGo / Exa / 百度搜索）。
- 本迭代不做流式 SSE 逐字打字机输出（采用统一 40s 同步 RPC 请求-应答，避免新增 Python HTTP 端口和运维复杂度；若后续需要流式再单独演进）。
- 不做定时日报/周报邮件批量推送（留作后续 Slice）。
- 不做跨事件自动知识图谱可视化。

---

## 4. 验收标准（Acceptance Criteria）
1. **契约与离线质量门禁全绿**：
   - `contracts/` 升级至 `v1.1`（向后兼容 `v1.0`），同步更新 `mongodb-schema.md`、`redis-streams.md`、`openapi-skeleton.yaml` 与 fixture。
   - `docker compose`（dev + prod）、`mvn test`、`pytest`、`cli health`、`pnpm type-check` 与 `pnpm build` 全部通过，且新增单元测试覆盖所有核心路径。
2. **求是网端到端实测通过**：
   - 在线运行单源抓取 `qstheory` 成功拉取真实求是网文章入库 `raw_articles`（正文干净、日期准确、无乱码），并在 `/admin` 源矩阵正常展示 28 源。
3. **雷达追踪台端到端实测通过**：
   - API 验证 `POST /api/v1/radars/from-event/{event_id}` 创建与幂等复用、`GET /api/v1/radars/{radar_id}/workspace` 返回锚点与未读增量、`POST /api/v1/radars/{radar_id}/mark-viewed` 清零未读、`POST /api/v1/radars/{radar_id}/digest` 通过 `pulse:ai_requests` 生成带真实 `cite_id` 的阶段综述并持久化。
4. **库内 AI 追问端到端实测通过**：
   - API 验证 `POST /api/v1/qa/ask` 在 `event`、`radar`、`global` 作用域下均返回带核验 `citations` 的回答；对站内无关冷门问题返回 `insufficient_evidence: true`；对 `pending`/`blocked` 事件返回 404 不泄密；配额扣减与预算熔断逻辑经单测与接口验证。
5. **合规与设计红线检查**：
   - 全量代码与文案零违禁旧词（无 `真相脉冲` / `辟谣` / `打假` / `反转` / `盲区预警` / 荐股表述）；前端严守浅色主视觉（`#F8F9FA`/`#FFFFFF`/`#1F7A8C`）与 `64px` 左侧导航规范，不引入缓慢的人工逐步浏览器点测。

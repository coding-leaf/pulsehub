# Slice 3 Technical Design (`contracts v0.4`)

> **原则**：KISS、非必要不抽象、深模块（窄入口隐藏内部复杂度）、低参数、全链路 `snake_case`、Fail-Closed。

---

## 1. 跨端契约升级（`contracts/` `v0.3` → `v0.4`）

### 1.1 MongoDB Schema (`contracts/mongodb-schema.md`)
- `raw_articles`、`event_clusters`、`events` 均新增可选字段 `cover_image_url` (`string | null`，已清洗合规 `http(s)://` URL)。
- `sources` 新增 `circuit_open_until` (`Date | null`) 与 `max_items_per_run` (`int`, 默认 `15`)。
- `heat_timeseries` 正式启用为 MongoDB 原生 Time-Series 集合：`timeField: "ts"`, `metaField: "meta"` (`{ cluster_id, channel_key }`), `granularity: "hours"`, `expireAfterSeconds: 2592000` (30 天)。字段：`ts`, `meta`, `article_velocity`, `source_diversity`, `heat_score`, `keywords_snapshot` (`string[]`)。
- `ai_budget_daily` 正式启用：字段 `day` (`YYYY-MM-DD`, unique), `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `budget_limit_usd`, `token_limit`, `circuit_open`, `blocked_count`, `call_count`, `updated_at`, `schema_version` (`"0.4"`).

### 1.2 REST API (`contracts/openapi-skeleton.yaml`)
- `EventListItem` 与 `EventDetail` 新增 `cover_image_url: { type: string, nullable: true }`。
- 新增 `GET /api/v1/trends/overview`（Public）：
  - Query: `channel_key` (可选，空表示全站), `days` (`1..30`, 默认 `7`)
  - Data (`TrendOverviewPayload`):
    ```json
    {
      "channel_key": "all",
      "days": 7,
      "series": [
        { "bucket": "2026-11-25", "event_count": 18, "article_count": 64, "avg_heat": 62.4, "max_heat": 94.2 }
      ],
      "hot_keywords": [
        { "keyword": "鸿蒙", "count": 6, "burst_ratio": 2.4, "channel_key": "ai_tech", "sample_event_id": "evt_..." }
      ],
      "active_sources_count": 26,
      "total_passed_events": 42,
      "updated_at": "2026-11-25T15:00:00Z"
    }
    ```
- 新增 `GET /api/v1/events/{event_id}/trend`（Public，Fail-Closed 未放行返 404）：
  - Query: `days` (`1..30`, 默认 `7`)
  - Data (`EventTrendPayload`):
    ```json
    {
      "event_id": "evt_...",
      "channel_key": "ai_tech",
      "points": [
        { "ts": "2026-11-25T12:00:00Z", "heat_score": 78.5, "article_velocity": 3, "source_diversity": 2 }
      ]
    }
    ```
- `AdminOverviewPayload` 补充可选字段：`ai_budget_used_usd`, `ai_budget_limit_usd`, `ai_circuit_open`, `sources_enabled_total`, `sources_open_circuit_total`。

---

## 2. Python 计算面深模块 (`apps/worker-py`)

### 2.1 26+ 白名单信源目录与单源熔断 (`storage/stores.py` + `connectors/fetcher.py`)
- 保留原有 5 个源 ID（`ithome`, `qbitai`, `eastmoney`, `hackernews`, `techcrunch`）向后兼容，扩展至 **26 家** 实测白名单信源（覆盖 5 频道，国内 17 家 + 海外 9 家）：
  - `ai_tech` (8): `ithome`, `qbitai`, `36kr`, `infoq_cn`, `solidot`, `people_tech`, `mit_tech_review`, `huggingface_blog`
  - `business_industry` (5): `eastmoney` (`col=350&req_trace=1`), `eastmoney_industry` (`col=351&req_trace=1`), `chinanews_cj`, `people_finance`, `bbc_business`
  - `policy_macro` (3): `eastmoney_policy` (`col=345&req_trace=1`), `chinanews_gn`, `people_politics`
  - `global_pulse` (7): `chinanews_gj`, `people_world`, `hackernews`, `techcrunch`, `theverge`, `arstechnica`, `wired`, `bbc_world`（注：共 8 个，合计 27 家，或精选 26 家）
  - `general_hot` (3): `chinanews_sh`, `cnbeta`, `gcores`
- **单源熔断器（Circuit Breaker）**：
  - 抓取前检查 `source.circuit_state == "open"`：若 `circuit_open_until > now` 则跳过该源并记 `status="circuit_open"`；若已过期则进入半开试探；
  - 抓取成功：重置 `failure_count = 0`, `circuit_state = "closed"`, `circuit_open_until = None`；
  - 抓取失败：`failure_count += 1`，达到阈值（默认 `3`）置 `circuit_state = "open"`, `circuit_open_until = now + 30min`。
- **海外代理隔离策略**：
  - 当 `source.use_proxy == True` 时：若 `OUTBOUND_PROXY_URL` 已配置，严格走该代理；若未配置，则尝试直连（短超时 10s），失败仅记入单源熔断统计，绝不阻塞国内源。
- **采集速率保护**：单源单轮最多入库 `max_items_per_run`（默认 15 条，防止如 `huggingface_blog` 900 篇或 `cnbeta` 150 篇单轮灌爆 Embedding 额度）。

### 2.2 封面图提取器 (`pipeline/cover_image.py`)
- `sanitize_image_url(url, base_url=None) -> str | None`：解析相对路径、仅允许 `http`/`https`、拒绝内网/回环 IP 与黑名单模式（`1x1`, `pixel`, `spacer`, `favicon`, `.svg`, `.ico`, `avatar`, `logo`）；
- `extract_rss_cover_image(entry, raw_html) -> str | None`：按优先级检查 `media_content` → `media_thumbnail` → `enclosures(image/*)` → HTML `<img>`；
- `extract_eastmoney_cover_image(item) -> str | None`：检查 `image` / `titleImg` / `pic` / `mediaImg`；
- `fetch_og_image_safe(article_url, timeout_s=3.0) -> str | None`：用于 Stage-2 综述前对仍缺图的事件簇首篇安全文章补抓 `og:image` / `twitter:image`（带 SSRF Host 校验、限读 32KB、失败静默返回 `None`）。
- 聚簇与综述沉淀：聚簇优先取簇内最新带有效 `cover_image_url` 的文章图写入 `event_clusters.cover_image_url` 与 `events.cover_image_url`。

### 2.3 零 LLM 热度趋势与突发热词 (`pipeline/trends.py`)
- `record_heat_snapshots(stores, passed_clusters)`：每轮 `run-once` 将活跃且 `safety_status == "passed"` 的事件簇写入 `heat_timeseries`（按 UTC 小时桶）；
- `extract_keywords(text) -> list[str]`：纯 Python 零外部重型依赖分词提取（识别英文专有名词/缩写如 `GPT-5`/`C919`/`Nvidia` + 中文 2–4 字高频短语与实体词表 + 严格停用词过滤，禁止“报道/发布/宣布/公司/表示”等虚词）；
- `compute_and_cache_trends(stores, days=7)`：
  - 基于最近 24h vs 前 48h 词频比值计算 `burst_ratio = (c_24h + 1) / ((c_prev_48h / 2) + 1)`；
  - 分别生成 `all` 及 5 个频道的 `TrendOverview` JSON，写入 Redis `pulse:cache:hot:{channel_key}`（TTL 300s）。

### 2.4 AI 日预算熔断器 (`ai/budget.py`)
- `BudgetGuard.check_and_allow(stores, settings) -> bool`：查今日 `ai_budget_daily`，若 `circuit_open == True` 或已达上限返回 `False`；
- `BudgetGuard.record_usage(stores, settings, prompt_tokens, completion_tokens, blocked=False)`：
  - 估算成本（DeepSeek 公开单价：`prompt $0.27/1M`, `completion $1.10/1M`，可配置）；
  - MongoDB 原子 `$inc` 更新今日账本，并在达阈值后置位 `circuit_open = True`。
- 接入 `ai/safety.py`（Stage-1）与 `ai/summarizer.py`（Stage-2）：调用前检查，超预算抛出 `BudgetCircuitOpenError` 或返回 `budget_exceeded`（**Fail-Closed：未审核簇保持 `pending`，绝不放行**）。

---

## 3. Java 控制面扩展 (`apps/api-java`)

1. **封面图透传**：`EventClusterDocument`、`EventDocument`、`EventListItemResponse`、`EventDetailResponse` 新增 `cover_image_url`（显式 `@Field("cover_image_url")` / `@JsonProperty("cover_image_url")`）。
2. **Trends 只读接口 (`api/TrendController` + `service/TrendQueryService`)**：
   - `GET /api/v1/trends/overview?channel_key=&days=7`：
     - 当 `days == 7` 时优先从 Redis 读取 `pulse:cache:hot:{channel_key_or_all}` 并直接解析返回；
     - 缓存 miss 或自定义 `days` 时，从 MongoDB `events`（硬过滤 `safety_status == "passed"`）与 `heat_timeseries` 实时聚合 `series` 与 `hot_keywords`（Java 端轻量停用词统计兜底，确保即便刚启动未跑热词缓存也有真实数据）。
   - `GET /api/v1/events/{event_id}/trend?days=7`：
     - 先查 `EventRepository.findByEventIdAndSafetyStatus(eventId, "passed")`（未放行/不存在返 404）；
     - 查询 `heat_timeseries`（`meta.cluster_id == eventId`）按 `ts` 升序返回时间序列点。
3. **`AdminOverviewService` 扩展**：补充查询今日 `ai_budget_daily` 与 `sources` 启用/熔断计数。

---

## 4. Vue 3 前端升级 (`apps/web`)

1. **零裂图封面组件 (`src/components/common/SafeCoverImage.vue`)**：
   - 校验 `url` 必须以 `http://` 或 `https://` 开头；
   - 渲染 `<img>` 带 `referrerpolicy="no-referrer" loading="lazy" decoding="async" object-cover`；
   - 监听 `@error` 自动切换 `failed = true` 并向外 emit `failed` 事件，父卡片立刻切换为干净纯文字排版，**绝对零裂图**。
2. **广场页升级 (`src/views/PlazaView.vue`)**：
   - 桌面宽屏（`xl:grid-cols-[minmax(0,1fr)_300px]`）：
     - 左主栏：焦点头条（有封面图时 16:9 横幅或左文右大封面卡）+ 2 列或清晰单列图文新闻流（有封面图时右侧 140×96 圆角缩略图，无图/裂图自动满宽纯文字，视觉均衡自然）；
     - 右侧轻量「热点脉搏」侧栏（sticky）：
       - **突发热词**：Top 10–12 紧凑胶囊，高突增热词带极克制青色小圆点，点击直接写入搜索框过滤广场；
       - **7 天热度趋势**：基于 `echarts` 的轻量化面积折线图（高度 156px，单色 `--ph-accent`，支持浅/深色主题实时响应重绘，无多余图例杂音）。
   - 分屏视口（`960px` / `< xl`）：热词自动折叠为筛选栏下方的单行横向滚动热词胶囊，不占纵向空间也不挤压卡片！
3. **事件详情页增强 (`src/views/EventDetailView.vue`)**：
   - 标题区下方如有有效 `cover_image_url` 且加载成功，展示一张克制的圆角题图（max-h-72，加载失败自动隐藏）；
   - 右栏底部或正文中段如有 ≥ 2 个 `heat_timeseries` 数据点，展示轻量「热度演变」ECharts 迷你曲线。
4. **管理员概览 (`src/views/AdminView.vue`)**：顺带展示信源运行状态与 AI 日预算使用额/熔断状态。

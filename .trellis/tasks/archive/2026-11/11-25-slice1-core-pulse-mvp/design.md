# Slice 1 Technical Design — Deep Modules, KISS & Contract-First

> **设计哲学**：KISS · 非必要不抽象（Rule of Three）· 深模块（窄接口封装复杂内部实现）· 低参数低心智负担（公开入口参数 ≤ 3 个，多参数收敛为不可变配置/请求对象）。

---

## 1. Slice 1 端到端数据流与状态机

```mermaid
flowchart TD
    S["MongoDB sources (5 首发配置源)"] --> ING["worker-py: IngestionModule<br/>run_ingestion_cycle(config)"]
    ING -->|"URL归一化 + Mongo-first 去重"| RAW[("MongoDB: raw_articles<br/>safety_status=pending")]
    ING -->|"可选代理失败优雅降级"| RUNS[("MongoDB: pipeline_runs")]

    RAW --> CLU["worker-py: ClusteringModule<br/>run_clustering_cycle(config)"]
    CLU -->|"BAAI/bge-m3 1024d"| QDR[("Qdrant: articles_vec")]
    CLU -->|"72h 窗口质心/近邻增量聚簇<br/>稳定 evt_{uuid}"| CLUS[("MongoDB: event_clusters<br/>safety_status=pending")]

    CLUS --> S1["worker-py: SafetyGateway<br/>screen_pending_clusters(limit)"]
    S1 -->|"Fail-Closed 拦截<br/>不可逆下沉"| BLK["event_clusters/raw_articles/Qdrant<br/>safety_status=blocked"]
    S1 -->|"显式 passed + channel_key"| PASS["event_clusters<br/>safety_status=passed"]

    PASS -->|"自动 Top N (可设0关闭)"| S2["worker-py: SummarizerModule<br/>summarize_cluster(cluster_id)"]
    REQ["Redis Stream: pulse:summary_requests"] -->|"Java 按需触发 / 重试"| S2
    S2 -->|"Redis 锁 pulse:lock:summary:{id}<br/>二次安全复核 + cite_id 代码审计"| EVT[("MongoDB: events")]
    S2 -->|"广播状态"| DONE["Redis Stream: pulse:summary_completed"]

    EVT --> API["api-java: EventController<br/>仅查 safety_status=passed"]
    DONE -->|"cg-api-events 失效缓存"| API
    API -->|"REST /api/v1/*"| WEB["apps/web: Plaza & EventDetail<br/>cite_id 联动高亮 + MD导出"]
```

### 显式有限状态机（杜绝脏状态与拦截复活）

1. **`safety_status` 状态机**（`raw_articles` / `event_clusters` / `events` / Qdrant Payload 统一语义）：
   - 合法迁移：`pending -> passed`，`pending -> blocked`，`passed -> blocked`（Stage-2 全文复核拦截）。
   - **不可逆红线**：一旦进入 `blocked`，任何自动重聚类或重新抓取均**禁止**将其改回 `pending` 或 `passed`；拦截必须同步将簇内所有关联 `raw_articles` 及 Qdrant `articles_vec` Payload 标记为 `blocked`。
2. **`summary_status` 状态机**（`event_clusters`）：
   - 合法迁移：`pending -> generating -> ready | failed | blocked`；`failed -> generating`（允许重试）；`ready -> generating`（仅在新增报道达到刷新阈值或显式刷新时）。
   - 并发保护：进入 `generating` 前必须抢占 Redis 锁 `pulse:lock:summary:{cluster_id}`（TTL 120s），防重复调 DeepSeek。

---

## 2. 深模块划分与窄接口设计（低参数契约）

严格拒绝“10 个小类套壳 + 每个函数 8 个参数”的浅模块设计；每个子域收敛为 **1 个深模块入口 + 强类型不可变入参/结果对象**：

### 2.1 `apps/worker-py`（Python 3.11+）

| 深模块路径 | 对外唯一窄接口（≤ 2 参数） | 内部隐藏的复杂性（调用方零心智负担） |
| :--- | :--- | :--- |
| `storage/stores.py` | `StorageContext.from_settings(settings)`<br>`stores.ensure_indexes_and_seeds()` | MongoDB/Redis/Qdrant 连接复用、全部索引与 5 频道 + 5 信源幂等初始化、Qdrant Payload 索引创建 |
| `connectors/fetcher.py` | `fetch_source(source: SourceConfig, proxy_url: str \| None) -> FetchResult` | 按 `connector_type`（`rss` / `eastmoney_json` / `hn_api`）分派、按 `use_proxy` 隔离代理、超时/指数退避重试、无代理或海外超时优雅降级返回错误摘要不抛未捕获异常 |
| `pipeline/cleaner.py` | `clean_article(raw: RawCandidate) -> CleanArticle` | `trafilatura` + BeautifulSoup 双引擎抽取、站点去噪正则、数值毫秒/跨年 UTC 时间归一化、URL 去追踪参数归一化与 SHA-256 指纹 |
| `pipeline/clustering.py` | `cluster_new_articles(stores, embedder) -> ClusterRunStats` | `bge-m3` 批量向量化、Qdrant 写入、72h 滑动窗口活跃簇匹配（防雪球合并，单簇最大吸收阈值保护）、稳定 `evt_{uuid}` 分配与原子 Upsert |
| `ai/safety.py` | `screen_clusters(stores, llm, limit=25) -> ScreenStats` | Stage-1 批量安全与频道门控、商业频道投顾/个股红线规则、Fail-Closed 兜底、拦截不可逆下沉至 `raw_articles` 与 Qdrant |
| `ai/summarizer.py` | `summarize_cluster(stores, llm, cluster_id: str) -> SummaryOutcome` | Redis 分布式锁、多样性选稿（≤6 篇）与 `[A{i}-S{j}]` 分句编号、Stage-2 全文二次安全复核、代码级 `cite_id` 审计与幻觉剔除、`events` 原子写入与 `pulse:summary_completed` 广播 |
| `bus/streams.py` | `publish_event(redis, topic, envelope)`<br>`consume_summary_requests(stores, llm)` | 统一 `StreamEnvelope` 序列化、`XREADGROUP` / `XACK` / `XAUTOCLAIM` 恢复、超 3 次转入 `pulse:dlq` |
| `pipeline/runner.py` | `run_once(stores, settings) -> PipelineRunReport` | 串联 `采集 -> 向量聚簇 -> Stage-1 -> 自动 Top N Stage-2` 单轮闭环，异常隔离并落库 `pipeline_runs` |

> **KISS / 非必要不抽象检查**：
> - 5 个首发信源中，`ithome`、`qbitai`、`techcrunch`、`hackernews`（可用 `hnrss.org/frontpage` 或官方 Firebase API，用 RSS 则 4 个源复用同一个 `fetch_rss` 函数！）、`eastmoney` 用 `fetch_eastmoney_json`——**全模块只需 2 个解析函数**，不建 5 层抽象基类继承树！

### 2.2 `apps/api-java`（Java 21 + Spring Boot 3.4）

| 深模块路径 | 对外窄接口 | 内部隐藏的复杂性 |
| :--- | :--- | :--- |
| `config/MongoBootstrap.java` | 启动自动幂等执行（仅在线 Profile 生效，离线测试禁用） | 校验并确保 Slice 1 集合索引存在（不与 `worker-py` 冲突，双端幂等） |
| `service/ChannelService.java` | `listEnabledChannels()` | 查询 `channels(enabled=true)` 按 `sort_order` 排序并做短时缓存 |
| `service/EventQueryService.java` | `listEvents(EventQuery query)`<br>`getEventDetail(String eventId)` | 强制叠加 `safety_status == "passed"` 过滤器（不可绕过）、处理 `channel_key`/`q`/`sort`/分页（单一 `record EventQuery` 入参，拒绝 6 个平铺方法参数）、合并 `event_clusters`（未综述放行簇）与 `events`（已综述完整读模型）、被拦截或不存在统一抛 `EVENT_NOT_FOUND (40401)` |
| `service/EventSummaryCommandService.java` | `requestSummary(String clusterId, String traceId)` | 校验簇存在且 `safety_status == "passed"`、检查当前 `summary_status` 避免重复派发、封装 `StreamEnvelope` 投递 `pulse:summary_requests` |
| `service/MarkdownBriefRenderer.java` | `render(EventDetailResponse detail) -> String` | 零外部依赖纯函数，将导语、指标卡、多源拼图、带 `[cite_id]` 溯源时间线与原始引用表渲染为标准 Markdown |
| `messaging/SummaryCompletedListener.java` | 消费 `pulse:summary_completed` | `cg-api-events` 消费并按 `channel_key` 失效 `pulse:cache:hot:{channel_key}` 缓存 |

### 2.3 `apps/web`（Vue 3 + TypeScript + Tailwind）

- **`stores/theme.ts`**：封装明暗主题切换（跟随 `prefers-color-scheme` + `localStorage` 持久化 + `<html class="dark">`）。
- **`services/events.ts`**：封装 5 个强类型 REST API 调用，自动解包 `ApiResponseEnvelope<T>` 并统一错误处理。
- **`views/PlazaView.vue`**：频道 Tabs（动态来自 `/api/v1/channels`）+ 关键词搜索 + 排序 + 分页卡片流 + 骨架屏/空态。
- **`views/EventDetailView.vue`**：
  - 头部元信息 + 导出 Markdown 简报 + 按需生成/重试按钮（`generating` 时 3s 轻轮询，页面卸载自动清理定时器）；
  - 模块化子组件：`KeyMetricsGrid.vue`、`SourceMosaicList.vue`、`CitationTimeline.vue`、`CitationSourceList.vue`；
  - `activeCiteId` 响应式联动：点击时间线/拼图/指标卡上的 `[A1-S2]` 胶囊 → 平滑滚动至对应引用卡片并短暂高亮描边。

---

## 3. 契约 `v0.2` 精确变更清单

1. **`contracts/mongodb-schema.md`**：
   - 新增第 13 个集合 `pipeline_runs`（`run_id`, `trigger`, `started_at`, `finished_at`, `status`, `sources_stats[]`, `articles_fetched`, `articles_new`, `clusters_updated`, `stage1_passed`, `stage1_blocked`, `stage2_ready`, `error_summary`, `schema_version`，TTL 索引 90 天）。
   - `events` 与 `event_clusters` 补充 `summary_status` 联合查询约定与 `citations[].verbatim_quote` 字段（支撑详情页原句溯源高亮）。
2. **`contracts/redis-streams.md`**：
   - 新增 `pulse:radar_sync`（`radar.upserted` / `radar.deleted`，Consumer Group `cg-worker-radars`）与 `pulse:ops_commands`（`crawl.trigger` / `source.reset_circuit`，Consumer Group `cg-worker-ops`）。
   - 明确 `pulse:summary_requests` 与 `pulse:summary_completed` 在 Slice 1 的精确 Payload 字段。
3. **`contracts/openapi-skeleton.yaml`**：
   - 补齐 `GET /api/v1/events` 参数（`channel_key`, `q`, `sort`, `page`, `page_size`）与完整 Response Schema；
   - 新增 `POST /api/v1/events/{cluster_id}/summarize`（返回 `202` + `{ cluster_id, summary_status, accepted }`）；
   - 补齐 `EventListItem`、`EventDetail`（含 `key_metrics`, `source_mosaic`, `timeline`, `citations`）、`ChannelItem` Schema 定义。
4. **`contracts/fixtures/`**：
   - `event_detail_sample.json`、`stream_summary_request.json`、`stream_summary_completed.json`（三端单测共同消费校验）。

---

## 4. 关键权衡与风险控制

1. **为什么 `hackernews` 优先走 `hnrss.org/frontpage`（或官方 RSS）而非重写专有抓取？**
   - KISS 与低维护：标准 RSS 让 5 个首发源中有 4 个复用同一个 `fetch_rss` 路径，仅 `eastmoney` 使用 JSON API，代码量减半且离线 Fixture 测试极稳。
2. **如何保证广场列表既能展示已综述事件，也能展示刚通过 Stage-1 的待综述热点？**
   - `EventQueryService.listEvents` 查询 `event_clusters(safety_status="passed")` 并左连接/批量查 `events` 读模型（单次 `$in` 批量查询，无 N+1），已综述事件优先展示结构化标题与 `summary_lead`，待综述簇展示 `representative_title` + `summary_status` 胶囊，点进详情页可触发按需综述。
3. **离线测试与在线联调完全解耦**：
   - Java 单测沿用 `@WebMvcTest` / 纯单元 Mock（无需启动 Docker）；
   - Python 单测全部用内存 Mock Store + 本地 HTML/RSS/JSON Fixture（无需真 API Key 或外网）；
   - 真库联调通过 `worker-py` CLI 命令（`init-db`、`run-once`、`consume`）按需触发，支持 `DRY_RUN` 或 `AUTO_SUMMARIZE_TOP_N=0` 零费验证。

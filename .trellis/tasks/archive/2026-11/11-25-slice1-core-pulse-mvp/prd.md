# Slice 1: Core Pulse End-to-End MVP（端到端核心脉络垂直切片）

## Goal

基于 PulseHub V1 Monorepo（`apps/api-java` + `apps/worker-py` + `apps/web` + `contracts/` + 纯三模 NoSQL），先合入已许可的 **6 项契约补强（`v0.2`）**，再以 **垂直切片 MVP（Tracer Bullet）** 方式一次性打通「5 源配置驱动采集 → 正文清洗与去重 → `bge-m3` 向量化 → 72h 增量聚簇 → Stage-1 Fail-Closed 安全与频道门控 → Stage-2 客观综述与 `cite_id` 审计 → 双向 Redis Streams → Java 广场/详情/导出 API → Vue 3 广场与事件详情页」，交付第一个可现场运行、端到端可验收的完整活版本。

---

## Confirmed Roadmap & Engineering Principles

### 1. 4-Slice 垂直切片总体路线
- **Slice 1（本任务）**：契约 `v0.2` 补强 + 5 源（3 国内 + 2 海外）端到端打通「采集 → 三模 NoSQL → 两级 AI 安全综述 → 双向 Redis Streams → 广场与脉络详情页」。
- **Slice 2**：账号鉴权（邮箱+密码 + 开发态 Mock 邮件）、原子配额与限流 + 个人主题雷达（`pulse:radar_sync` 写入 `radars_vec` + 跨语言混合匹配）+ 多渠道推送/专属 RSS。
- **Slice 3**：全量 25+ 国内外信源扩容（按源代理隔离与单源熔断）+ 零 LLM 词云/Burst/30 天趋势图 + `ai_budget_daily` 全局每日成本熔断。
- **Slice 4**：`/admin` 风控运维看板（脱敏安全统计、`pipeline_runs`、`pulse:ops_commands`、`pulse:dlq`）+ 全栈生产 Docker 部署验收。

### 2. 核心工程与编码美学（强约束，执行期将同步沉淀进 `.trellis/spec/`）
- **KISS & 非必要不抽象（Rule of Three / YAGNI）**：保持简单直接；不为想象中的未来扩展提前搭建多层工厂/策略/泛型基类，同类重复模式真正出现 ≥3 次再抽取公共组件；只做极轻数据字段预留（`schema_version`、`workspace_id`）。
- **深模块（Deep Modules）**：每个模块对外只暴露极窄、高内聚的入口，把重试、限流、代理切换、去重、分布式锁、状态跃迁与降级策略封装在内部。
- **低参数低心智负担**：公开函数、方法与服务接口严禁暴露过多平铺参数或布尔开关；超过 3 个相关参数统一收敛为强类型不可变入参对象（Pydantic Model / Java `record` / TS interface）并提供合理默认值。
- **契约先行 + 显式状态机 + 反例验收**：三端强制 `snake_case` 对齐 `contracts/`；`safety_status` 与 `summary_status` 严格受状态机约束；关键安全与幂等红线必须配套离线反例单测。

### 3. 硬合规红线
- 仅做客观多源汇总、关键数据提炼与逐句可溯源时间线（`cite_id`）；严禁辟谣/真伪裁定，严禁任何证券投顾与个股推荐。
- 全链路 **Fail-Closed**：Stage-1 与 Stage-2 任何缺字段、JSON 解析失败、超时或网络异常一律判拦截或失败不对外放行；公开接口仅返回 `safety_status == "passed"`，严禁暴露被拦截标题或链接。
- 安全统计、采集健康度与成本监控归属 `/admin`（Slice 4），前台公共页面保持纯净低噪阅读体验。

---

## Requirements (Slice 1 Scope)

### R1. 共享契约升级（`contracts/` → `v0.2`）
- **`contracts/mongodb-schema.md`**：新增第 13 个集合 `pipeline_runs`（记录单轮采集/聚簇/安全门耗时、新增数与单源错误，配置 TTL 保留期）；明确 `safety_status = blocked` 为**不可逆终态**（重聚类禁止覆盖，且同步下沉更新 `raw_articles.safety_status` 与 Qdrant `articles_vec` Payload）；补齐 Slice 1 涉及集合的精确索引清单。
- **`contracts/redis-streams.md`**：新增预留主题 `pulse:radar_sync`（Java → Python，统一把 Qdrant 写入归口 `worker-py`）与 `pulse:ops_commands`（Java → Python，运维触发/熔断重置）；细化 `pulse:summary_requests` ↔ `pulse:summary_completed` 在 Slice 1 的载荷字段与重试/DLQ 规则。
- **`contracts/openapi-skeleton.yaml`**：细化 Slice 1 实际落地的 5 个接口契约：`GET /api/v1/channels`、`GET /api/v1/events`（支持 `channel_key`、`q`、`sort`、`page`、`page_size`）、`GET /api/v1/events/{event_id}`、`POST /api/v1/events/{cluster_id}/summarize`、`GET /api/v1/events/{event_id}/export.md`。
- **`contracts/fixtures/`**：沉淀跨语言共享 JSON Fixture 样本（事件文档、Streams 封套），供 Java/Python/Web 单测共同验证 `snake_case` 字段一致性。

### R2. 基础设施初始化与配置种子（MongoDB / Redis / Qdrant）
- 提供幂等索引与种子初始化器（启动或 CLI `init-db` 自动幂等执行）：
  - 创建 5 个首批合规频道（`ai_tech`、`business_industry` [显式标记禁投顾/禁个股推荐]、`policy_macro`、`global_pulse`、`general_hot`）；
  - 写入首批 **5 个配置驱动信源**（3 国内直连：`ithome`、`qbitai`、`eastmoney`；2 海外一手科技/商业 RSS：`hackernews`、`techcrunch`，标记 `region="overseas"` 与 `use_proxy=true`）；
  - 初始化 MongoDB 全部 Slice 1 唯一/查询索引与 Qdrant `articles_vec`（1024 维 Cosine + `safety_status`/`channel_key`/`published_at_ts` Payload 索引）。

### R3. Python 计算面：5 源采集、清洗、去重、向量化与 72h 增量聚簇（`apps/worker-py`）
- **配置驱动采集**：从 MongoDB `sources` 表读取启用源；海外源按 `use_proxy` 读取 `OUTBOUND_PROXY_URL`，未配置代理或海外不可达时单源优雅降级记录错误并跳过，绝不阻塞国内源主流程；内置单源重试退避与礼貌超时。
- **清洗与 Mongo-first 去重**：双引擎正文抽取（`trafilatura` + BeautifulSoup 回退）+ 站点去噪 + 修复已知时间解析坑（支持数值毫秒时间戳、跨年无年份日期保护）；URL 归一化（剔除 `utm_*`/fragment）后计算 SHA-256 指纹；强制 **MongoDB Upsert 成功后才写 Redis 去重集**。
- **增量向量化与 72h 聚簇**：调用 SiliconFlow `BAAI/bge-m3` 写入 Qdrant `articles_vec`（确定性 Point ID）；基于近 72h 窗口活跃簇质心/近邻做增量聚簇，分配不可变 `cluster_id`（`evt_{uuid}`），原子 Upsert 更新 `event_clusters`（严禁 `delete_many({})`）；每轮写入 `pipeline_runs` 审计记录。

### R4. Python 计算面：两级 AI 安全门、客观综述与双向 Redis Streams 闭环
- **Stage-1 批量安全与频道门控（Fail-Closed）**：批量对新聚簇判定 `safety_status`（`passed | blocked`）、归属 `channel_key` 与 `safety_reason`；缺字段/JSON 畸形/超时/异常一律判 `blocked`；商业频道额外校验禁止证券投顾/个股推荐；拦截时不可逆写入 `event_clusters` 并同步下沉更新关联 `raw_articles` 与 Qdrant Payload 为 `blocked`。
- **Stage-2 客观多源综述与引文审计**：
  - 后台每轮自动为新放行跨源 Top N 簇触发（默认 `AUTO_SUMMARIZE_TOP_N=5`，`.env` 设 `0` 可完全关闭零消耗）；
  - 同时消费 `pulse:summary_requests` 响应按需/重试请求，使用 `pulse:lock:summary:{cluster_id}` 分布式锁防重；
  - 执行二次全文安全复核（Fail-Closed），生成 `summary_lead`、`key_metrics`、`source_mosaic`、`timeline`、`citations`；代码级核验每条 `cite_id` 均存在于真实分句索引并回填原句与 URL，**自动剔除越界幻觉引用**；
  - 完成后原子更新 `events` 与 `event_clusters.summary_status`，并向 `pulse:summary_completed` 发布完成/失败/拦截消息；消费失败超 3 次转入 `pulse:dlq`。

### R5. Java 控制面：公共读接口、按需综述派发与简报导出（`apps/api-java`）
- 实连 MongoDB 7.0 与 Redis 7（离线单测保持零外部容器依赖），所有 BSON 与 JSON 严格遵守 `snake_case` 与 `ApiResponse<T>`。
- 提供 5 个公开接口（全部硬过滤 `safety_status == "passed"`，被拦截或不存在统一返回 404，绝不暴露被拦截标题）：
  - `GET /api/v1/channels`：返回已启用频道列表（按 `sort_order` 排序）；
  - `GET /api/v1/events`：支持 `channel_key`、关键词 `q`、`sort`（`heat|latest`）、`page`/`page_size` 分页，返回事件摘要卡片（含 `summary_status`、来源列表、导语等）；
  - `GET /api/v1/events/{event_id}`：返回完整脉络详情（导语、指标卡、多源拼图、溯源时间线、原始引用索引）；
  - `POST /api/v1/events/{cluster_id}/summarize`：校验簇已放行后向 `pulse:summary_requests` 投递异步任务（幂等防重，返回 `202` 与状态）；
  - `GET /api/v1/events/{event_id}/export.md`：生成并下载带 `[cite_id]` 溯源引用与原站外链的 Markdown 简报。
- 消费 `pulse:summary_completed`（Consumer Group `cg-api-events`）以失效广场热点缓存。

### R6. Vue 3 前端：公共事件广场 `/` 与事件脉络详情 `/events/:id`（`apps/web`）
- 顶部导航提供干净的明暗双主题切换（延续 WCAG 1.4.1 可访问导航规范，不展示任何运维/拦截统计）。
- **`/` 公共事件广场**：加载真实 `GET /api/v1/channels` 实现频道切换，支持关键词搜索 `q`、热度/最新排序、分页加载、骨架屏/空态/错误态提示，点击事件卡片跳转详情。
- **`/events/:id` 事件脉络详情页**：
  - 头部展示标题、频道、更新时间、信源覆盖与「导出 Markdown 简报」按钮；若处于 `pending`/`failed` 展示「生成/重试多源综述」按钮，触发后进入 `generating` 状态并轻量轮询直至 `ready`；
  - 主体依次呈现：一句话客观导语、关键数据指标卡、多源互补拼图、逐句可溯源时间线（点击 `[cite_id]` 自动滚动并高亮底部对应原始信源与原句摘录 + 原站外链）。
- `/radars`、`/notifications`、`/admin`、`/login` 在 Slice 1 保持整洁占位页，不做假功能按钮。

---

## Out of Scope (Deferred to Slice 2–4)

- 用户注册/登录、JWT 鉴权、邮箱发信与原子配额/限流引擎（Slice 2）；
- 个人主题雷达 CRUD、`radars_vec` 跨语言匹配与 Webhook/邮件/RSS 推送（Slice 2）；
- 全量 25+ 国内外信源扩容、零 LLM 词云/Burst/30 天 ECharts 趋势图、全局每日 AI 预算熔断（Slice 3）；
- `/admin` 风控运维看板、`pulse:ops_commands` 消费与生产环境全栈 Docker 打包（Slice 4）。

---

## Acceptance Criteria

- [ ] **AC1（契约与共享样本）**：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml` 已更新至 `v0.2`（含 `pipeline_runs`、`pulse:radar_sync`、`pulse:ops_commands`、`blocked` 不可逆下沉约束与 Slice 1 精确接口）；`contracts/fixtures/` 存在共享校验样本。
- [ ] **AC2（离线门禁全绿）**：6 项标准离线门禁全部通过：`docker compose -f deploy/docker-compose.yml config -q`、`mvn -f apps/api-java/pom.xml test`、`python -m pytest apps/worker-py/tests`、`worker cli health`、`pnpm --dir apps/web type-check`、`pnpm --dir apps/web build`。
- [ ] **AC3（安全与不变量反例单测）**：离线单元测试覆盖：Stage-1/Stage-2 缺字段/畸形 JSON/超时均 Fail-Closed 判拦截；商业频道含个股推荐词被拦截；`blocked` 同步下沉 `raw_articles` 与 Qdrant Payload 且不被重聚类恢复；Stage-2 幻觉 `cite_id` 被代码剔除；Java 公开接口对 `pending`/`blocked` 事件返回 404 零标题泄漏。
- [ ] **AC4（采集清洗与去重单测）**：离线单测覆盖 5 源解析（含海外源无代理优雅降级不阻塞国内源）、数值毫秒时间戳与跨年日期修复、URL 归一化指纹与 Mongo-first 去重顺序、72h 增量聚簇稳定 `cluster_id`。
- [ ] **AC5（双向 Streams 契约单测）**：离线验证 Java 投递 `pulse:summary_requests` 与 Python 消费/抢锁/广播 `pulse:summary_completed` / 毒丸入 `pulse:dlq` 的封套字段 `snake_case` 完全一致。
- [ ] **AC6（代码美学审查）**：核心模块符合 KISS、深模块与低参数原则（无空壳抽象层，公开入口参数 ≤ 3 个或使用强类型入参对象）。
- [ ] **AC7（可选真库端到端验收）**：本地拉起 `deploy/docker-compose.yml` 后，执行 `worker-py` 一次初始化与单轮流水线，启动 `api-java` 与 `apps/web`，可在浏览器 `/` 看到真实事件卡片、点进 `/events/:id` 查看多源拼图与点击 `[cite_id]` 高亮溯源并成功下载 Markdown 简报。

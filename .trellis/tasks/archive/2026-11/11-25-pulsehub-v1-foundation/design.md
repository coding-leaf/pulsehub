# PulseHub V1 High-Level System Architecture & Foundation Design

> **设计阶段**：V0.1 顶层架构与骨架基线（用于固化系统边界、存储分工、跨语言契约方向与 Monorepo 结构；各业务模块字段与算法细节将在后续子任务中逐一细化对齐）。

---

## 1. 系统全景架构

系统采用 **「双后端异构分层 + Vue 3 SPA + 纯三模 NoSQL」** 架构，仅拆分为 **2 个后端进程**（控制面与计算面），拒绝过度微服务化：

```mermaid
flowchart LR
    U["Web 用户 / 管理员"] --> WEB["apps/web<br/>Vue 3 + TS + Tailwind + ECharts"]
    WEB -->|"REST / SSE (/api/v1/*)"| API["apps/api-java<br/>Spring Boot 3 (Java 21)<br/>控制面: 鉴权/配额/查询/雷达/推送/RSS/Admin"]

    API <-->|"读模型 / 账号 / 雷达 / 投递日志"| MONGO[("MongoDB 7.0<br/>文档库 + 原生 Time-Series")]
    API <-->|"缓存 / 限流 / 分布式锁"| REDIS[("Redis 7<br/>KV / ZSET / SET / Streams")]
    API -->|"异步任务派发 (Streams)"| REDIS
    REDIS -->|"消费任务 / 广播完成事件"| WORKER["apps/worker-py<br/>Python 3.11+ Worker<br/>计算面: 采集/清洗/向量/聚簇/两级AI/统计"]

    WORKER <-->|"原文 / 簇 / 综述 / 时序 / 预算"| MONGO
    WORKER <-->|"指纹去重 / 缓存 / Streams"| REDIS
    WORKER <-->|"1024维 bge-m3 向量"| QDRANT[("Qdrant<br/>语义向量库")]
    API -.->|"后续混合检索 / 雷达向量查重"| QDRANT

    WORKER -->|"直连"| DOM["国内公开信源"]
    WORKER -->|"按源可选 OUTBOUND_PROXY_URL"| OVS["海外非敏感一手科技/商业源"]
    WORKER -->|"Embedding / Stage-1 & 2"| LLM["SiliconFlow bge-m3 + DeepSeek"]
    API -->|"Webhook / SMTP"| PUSH["飞书 / 钉钉 / 企微 / 邮件 / RSS"]
```

---

## 2. 边界与职责划分

| 组件 | 技术栈 | 核心职责 | 严禁越界 |
| :--- | :--- | :--- | :--- |
| **`apps/api-java`** | Java 21, Spring Boot 3.4, Maven | 用户鉴权与配额/限流、频道与事件读 API、个人主题雷达 CRUD、推送调度与幂等投递、个人 RSS、`/admin` 监控与风控查询、向 Redis Streams 投递异步计算任务 | 不直接跑网页爬虫、不做 `jieba` 分词/文本清洗、不直接承载重型 LLM 编排流水线 |
| **`apps/worker-py`** | Python 3.11+, Pydantic, httpx, APScheduler | 定时/按需多源采集（信源级可选代理+单源熔断）、正文抽取清洗、`bge-m3` 向量化、72h 滑动窗口增量聚簇、Stage-1 安全与频道门控、Stage-2 深度综述+全局预算熔断、零 LLM 热点统计、消费 Redis Streams 异步任务 | 不对外暴露面向终端用户的公网业务 API，不管用户登录态与浏览器会话 |
| **`apps/web`** | Vue 3, TypeScript, Vite, Tailwind CSS, Pinia, Vue Router, ECharts | 公网专业阅读与雷达工作台（`/`、`/events/:id`、`/radars`、`/notifications`、`/login`）+ 系统风控与可观测管理台（`/admin`） | 不直连数据库或第三方大模型 API，所有请求经由 `/api/v1/*` |

---

## 3. 纯三模 NoSQL 分工与一致性策略

为同时满足 **公网多用户 SaaS 一致性** 与 **课设 NoSQL 考核要求**，三套引擎各司其职：

1. **MongoDB 7.0（主业务与时序持久化）**
   - **配置与内容集合**：`channels`、`sources`、`raw_articles`、`event_clusters`、`events`（结构化多源综述文档）、`heat_timeseries`（原生 Time-Series 集合）。
   - **SaaS 控制面集合**：`users`（含 `workspace_id` 预留字段）、`radar_rules`、`notification_channels`、`delivery_logs`、`quota_usage`、`ai_budget_daily`。
   - **一致性保障（无 RDBMS 下的工程约束）**：
     - 所有自然主键与去重维度强制建立唯一索引（如 `users.email`、`raw_articles.fingerprint`、`delivery_logs.idempotency_key`、`quota_usage.(user_id, day, metric)`）；
     - 配额扣减与全局 AI 预算控制采用单文档原子条件更新（`findAndModify` / `updateOne` 带 `$lt` 上限条件），避免超发；
     - 跨集合状态推进采用幂等事件驱动（Redis Streams + 状态机 `pending -> generating -> ready | failed`）。
2. **Redis 7（高速缓冲、风控限流与跨语言总线）**
   - `SET`：采集 URL/标题指纹毫秒级去重；
   - `STRING / HASH`：热点词云/广场列表缓存、Stage-2 单事件并发分布式锁、API 滑动窗口限流；
   - `ZSET`：实时加权热度排行与 Burst 窗口辅助索引；
   - `STREAMS`：Java 控制面与 Python Worker 之间的跨语言异步事件总线（Consumer Group + ACK + 死信重试）。
3. **Qdrant（1024 维跨语言语义向量）**
   - `articles_vec`：存储清洗后正文向量（Payload 绑定 `article_id`、`source_id`、`cluster_id`、`published_at_ts`、`safety_blocked`），支撑 72h 滑动窗口增量跨源聚簇；
   - `radars_vec`（规划）：存储用户自定义主题雷达的语义描述向量，实现“中文雷达描述跨语言命中海外英文科技事件簇”。

---

## 4. 跨语言契约管理（`contracts/`）

Java 与 Python 共享 MongoDB 集合及 Redis Streams 消息体，字段漂移是双语言架构的最大风险。因此设立独立目录 `contracts/` 作为单一真相源：

- `contracts/mongodb-schema.md`：约定集合名称、核心字段类型、命名风格（统一 `snake_case` JSON/BSON 字段名，Java 侧通过 `@Field("...")` 显式映射，彻底消除驼峰/下划线不一致）、索引清单与 `schema_version`。
- `contracts/redis-streams.md`：约定 Stream 名称、消息封套（`event_id`、`event_type`、`schema_version`、`occurred_at`、`trace_id`、`payload`）、Consumer Group 命名及幂等重试规则。
- `contracts/openapi-skeleton.yaml`：约定 `/api/v1` REST 路由域、统一响应信封（`code / message / data / trace_id`）及错误码分段。

---

## 5. Monorepo 目录结构规划

```text
pulsehub/
├── AGENTS.md
├── README.md
├── .gitignore
├── .env.example
├── contracts/                      # 跨 Java/Python/Web 共享契约（v0.1 草案）
│   ├── README.md
│   ├── mongodb-schema.md
│   ├── redis-streams.md
│   └── openapi-skeleton.yaml
├── deploy/
│   └── docker-compose.yml          # MongoDB 7.0 + Redis 7 + Qdrant 基础设施编排
├── apps/
│   ├── api-java/                   # Spring Boot 3 (Java 21 + Maven) 控制面骨架
│   │   ├── pom.xml
│   │   └── src/
│   │       ├── main/java/com/pulsehub/api/
│   │       │   ├── PulseHubApiApplication.java
│   │       │   ├── api/            # Controllers & DTOs
│   │       │   ├── common/         # ApiResponse, ErrorCode, ExceptionHandler
│   │       │   ├── config/         # Mongo/Redis/CORS/OpenAPI config
│   │       │   ├── domain/         # Domain models / enums
│   │       │   ├── messaging/      # Redis Streams producer/consumer adapters
│   │       │   ├── repository/     # Mongo repositories
│   │       │   └── service/        # Application services
│   │       ├── main/resources/application.yml
│   │       └── test/java/com/pulsehub/api/
│   ├── worker-py/                  # Python 3.11+ 数据与 AI 计算面骨架
│   │   ├── pyproject.toml
│   │   ├── src/pulsehub_worker/
│   │   │   ├── __init__.py
│   │   │   ├── cli.py              # health / worker 入口占位
│   │   │   ├── config.py           # 环境变量与代理/预算配置模型
│   │   │   ├── connectors/         # 国内与海外信源采集器占位
│   │   │   ├── pipeline/           # 清洗、增量聚簇、热点统计占位
│   │   │   ├── ai/                 # 两级安全网关与综述编排占位
│   │   │   ├── storage/            # Mongo/Redis/Qdrant 适配占位
│   │   │   └── bus/                # Redis Streams 消费与发布占位
│   │   └── tests/
│   └── web/                        # Vue 3 + TS + Vite + Tailwind + ECharts 骨架
│       ├── package.json
│       ├── tsconfig.json
│       ├── vite.config.ts
│       ├── index.html
│       └── src/
│           ├── main.ts
│           ├── App.vue
│           ├── router/index.ts
│           ├── services/api.ts
│           ├── stores/
│           └── views/              # 6 个核心占位视图
└── .trellis/
```

---

## 6. 关键工程权衡与风险控制

1. **为什么本阶段不做完整业务代码？**
   - 用户已明确要求先做“大体构建”，后续逐模块对齐细节（如具体信源清单、Prompt 细则、雷达匹配阈值、UI 交互细节）。先把三端骨架、共享契约与门禁跑通，能防止过早写死未对齐的业务逻辑导致大面积返工。
2. **离线构建与单测隔离**
   - Java 控制面在 Spring Boot 自动配置 MongoDB/Redis 时，单元测试（`@WebMvcTest` 或禁用外部连接）必须能在**未启动 Docker 数据库**的环境下毫秒级通过，确保 CI 与本地开发门禁稳定。
3. **本机端口避让**
   - 沿用非冲突端口映射（如 MongoDB `27019` 或环境变量可配，默认 `27019` / Redis `6381` / Qdrant `6335`，避免与本机可能运行的旧 `truth-pulse-demo` 容器 `27018/6380/6333` 冲突），全部通过 `.env` 控制。
4. **回滚点**
   - 当前仓库为全新 `git init` 空仓，所有文件均为新增；如骨架需调整，直接修改或 `git clean` 回退无历史数据风险。

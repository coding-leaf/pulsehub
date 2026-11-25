# Slice 4 Technical Design (`contracts v1.0`)

> **原则**：KISS、深模块、全链路 `snake_case`、严格 RBAC 与脱敏、无 `@ConditionalOnBean` 陷阱、单字段/部分投影使用 `org.bson.Document`。

---

## 1. 跨端契约冻结（`contracts/` `v0.4` → `v1.0`）

### 1.1 `pulse:ops_commands` 契约 (`contracts/redis-streams.md` + `fixtures/stream_ops_command.json`)
- **Stream Key**: `pulse:ops_commands`（Java → Python，Consumer Group `cg-worker-ops`）
- **Event Types**:
  - `crawl.trigger`: `{ "command_id": "cmd_...", "source_id": "ithome" | null, "operator_id": "usr_..." }`
  - `source.reset_circuit`: `{ "command_id": "cmd_...", "source_id": "36kr", "operator_id": "usr_..." }`
  - `trends.refresh`: `{ "command_id": "cmd_...", "days": 7, "operator_id": "usr_..." }`

### 1.2 Admin REST API (`contracts/openapi-skeleton.yaml` `v1.0.0`)
全部挂载在 `/api/v1/admin/**` 下，要求 `Authorization: Bearer <admin_jwt>`（`@RequireAuth(roles = {"admin"})`）：

| 方法与路径 | 说明 | 核心返回字段（`snake_case`） |
| :--- | :--- | :--- |
| `GET /api/v1/admin/overview` | 运维总览 | 保留既有 10 字段 + `dlq_count`, `recent_runs_failed_24h` |
| `GET /api/v1/admin/sources` | 27 家信源状态列表 | `[{ source_id, name, region, connector_type, default_channel_key, use_proxy, max_items_per_run, enabled, circuit_state, failure_count, circuit_open_until, last_fetched_at, last_error }]` |
| `PATCH /api/v1/admin/sources/{source_id}` | 启停信源 | Req `{ enabled }` → 返回更新后 `AdminSourceItem` |
| `POST /api/v1/admin/sources/{source_id}/reset-circuit` | 复位单源熔断 | 同步写库复位 + 发 `source.reset_circuit` → `{ source_id, circuit_state, accepted }` |
| `GET /api/v1/admin/pipeline-runs` | 最近流水线审计（`limit=1..50`, 默认 `20`） | `[{ run_id, trigger, trace_id, started_at, finished_at, status, articles_fetched, articles_new, clusters_updated, stage1_passed, stage1_blocked, stage2_ready, error_summary, sources_stats }]` |
| `POST /api/v1/admin/ops/crawl` | 手动触发抓源（受 30s 滑窗限流） | Req `{ source_id?: string }` → 发 `crawl.trigger` → `{ command_id, event_type, source_id, accepted }` |
| `GET /api/v1/admin/safety-stats` | 脱敏安全门控统计（`days=1..30`, 默认 `7`） | `{ days, total_passed, total_blocked, total_pending, reason_counts: [{ reason, count }], daily_series: [{ day, passed, blocked }] }`（**零标题/正文/URL**） |
| `GET /api/v1/admin/dlq` | 查看死信队列（`limit=1..50`, 默认 `30`） | `{ total_count, items: [{ entry_id, origin_stream, origin_entry_id, error, attempts, occurred_at, trace_id }] }` |
| `POST /api/v1/admin/dlq/{entry_id}/replay` | 重放单条死信回原流并移除死信 | `{ entry_id, origin_stream, replayed_entry_id, replayed }` |
| `POST /api/v1/admin/ai-budget/reset-circuit` | 复位当日 AI 预算熔断开关 | `{ day, circuit_open, total_cost_usd, budget_limit_usd }` |

---

## 2. Java 控制面设计 (`apps/api-java`)

- **`messaging/OpsCommandPublisher.java`**：构造 `StreamEnvelope`（`schema_version="1.0"`, `producer="api-java"`）并发布至 `pulse:ops_commands`（`MAXLEN ~ 10000`）。
- **`service/AdminOpsService.java`**：
  - 使用 `MongoTemplate` + `org.bson.Document`（避免对非核心只读集合建冗余实体类，且天然免疫原始类型投影 NPE）安全查询 `sources`、`pipeline_runs`、`event_clusters`（仅聚合状态与 `safety_reason` 计数，绝不读取 `representative_title`/`url`）、`ai_budget_daily`；
  - 信源启停与熔断复位直接原子更新 `sources` 文档并同步派发 `pulse:ops_commands`；
  - 手动触发抓源接入 `SlidingWindowRateLimiter`（`admin_crawl` 30 秒内最多 2 次）；
  - DLQ 查看（`redisTemplate.opsForStream().reverseRange(StreamTopics.DLQ, ...)` + `size`）与安全重放：校验 `origin_stream` 在白名单 `Set.of(SUMMARY_REQUESTS, RADAR_SYNC, RADAR_MATCHES, OPS_COMMANDS)` 内，从 `raw_envelope` 还原字段写入原流后执行 `opsForStream().delete(StreamTopics.DLQ, entryId)`。
- **`api/AdminController.java`**：类级 `@RequireAuth(roles = {"admin"})`，挂载上述 10 个 REST 端点。

---

## 3. Python 计算面设计 (`apps/worker-py`)

- **`bus/streams.py`**：
  - 新增 `CONSUMER_GROUP_OPS = "cg-worker-ops"` 与 `consume_ops_commands(...)`；
  - 扩展 `consume_worker_streams(...)` 支持可选 `ops_handler`，单进程循环轮询 `pulse:summary_requests`、`pulse:radar_sync` 与 `pulse:ops_commands`（每流 500–800ms 短阻塞，高响应低开销）。
- **`pipeline/ops_handler.py`**：
  - `handle_ops_command(stores, settings, envelope)`：
    - `crawl.trigger`：调用 `run_pipeline_once(stores, settings, trigger="manual", trace_id=envelope.trace_id, only_source_id=payload.get("source_id"))`；
    - `source.reset_circuit`：幂等重置 `sources` 中该源的 `circuit_state="closed"`, `failure_count=0`, `circuit_open_until=None`, `last_error=None`；
    - `trends.refresh`：调用 `compute_and_cache_trends(stores, days=payload.get("days", 7))`；
    - 未知 `event_type` 记录告警并优雅跳过（不污染 DLQ）。
- **`pipeline/runner.py`**：`run_pipeline_once` 新增可选参数 `only_source_id: str | None = None`（用于管理员触发单源抓源，避免重跑全部 27 源）。
- **`cli.py`**：
  - `consume` 自动注册 `handle_ops_command`；
  - 新增 `run-scheduler --interval <seconds> [--max-runs <n>]` 定时采集守护命令（支持 `SIGTERM`/`SIGINT` 优雅退出）。

---

## 4. Vue 3 `/admin` 控制台 (`apps/web`)

- `src/types/admin.ts` + `src/services/admin.ts`：完整类型与 API 封装（全部 `snake_case`）。
- `src/views/AdminView.vue`：保持极简浅色 Solid 表面与 4-Tab 结构：
  - 顶栏：页面标题「运维控制台」+ 右侧「立即全量抓取」按钮（带 loading 态与成功 toast 提示）+ 6 张核心状态卡（注册用户、活跃雷达、24h 投递、已放行事件、启用/熔断信源、AI 今日预算与熔断状态）；
  - **Tab 1「总览与安全」**：AI 预算进度条 +（熔断时展示）「解除当日熔断」按钮；脱敏安全门控 7 天统计卡（仅展示放行/拦截/待审计数与原因分布条，明确提示“仅统计脱敏计数，不展示被拦截原文”）；
  - **Tab 2「信源矩阵」**：按全部 / 国内 / 海外 / 熔断异常快速筛选 27 家信源表，每行展示名称、频道、区域、状态徽标、失败数、最近抓取与错误摘要，操作列支持「启/停」「复位熔断」「单源抓取」；
  - **Tab 3「流水线审计」**：`pipeline_runs` 表格（触发方式、状态、拉取/新增、Stage-1 通过/拦截、Stage-2 综述、耗时），点击行展开展示本轮异常源明细；
  - **Tab 4「死信队列」**：`pulse:dlq` 列表（原流、重试次数、错误原因、时间），每条带「重放」按钮；空队列展示干净的“当前无积压死信”状态。

---

## 5. 全栈生产 Docker 部署 (`deploy/` + 3x `Dockerfile`)

- 根目录 `.dockerignore`（排除 `.git`、`.env`、`node_modules`、`.venv`、`target`、`dist`、`.trellis`）。
- `apps/api-java/Dockerfile`：多阶段构建（`maven:3.9.9-eclipse-temurin-21-alpine` → `eclipse-temurin:21-jre-alpine`，创建 `pulsehub` 非 root 用户，暴露 8080，内置 `/api/v1/health` healthcheck）。
- `apps/worker-py/Dockerfile`：`python:3.11-slim` 安装项目与依赖，创建 `pulsehub` 非 root 用户，默认命令 `python -X utf8 -m pulsehub_worker.cli consume`，内置 `cli.py health` healthcheck。
- `apps/web/Dockerfile` + `deploy/nginx/default.conf`：多阶段（`node:22-alpine` + `corepack enable pnpm` 构建静态产物 → `nginx:1.27-alpine` 监听 8080 非特权端口，静态托管 + `/api/` 反向代理至 `http://api-java:8080` + SPA history fallback + gzip + 安全响应头）。
- `deploy/docker-compose.prod.yml`：统一编排 `mongo`、`redis`、`qdrant`、`api-java`、`worker-consumer`、`worker-scheduler`、`web` 共 7 个服务（共享内部 `pulsehub-net`，无宿主机 DB 端口强暴露冲突，仅暴露 `WEB_PORT` 默认 `8088` 或可配端口与可选 `API_PORT`），并校验 `docker compose -f deploy/docker-compose.prod.yml config -q` 零警告通过。
- `deploy/README.md`：简明生产部署指南、必填环境变量、管理员引导与安全清单。

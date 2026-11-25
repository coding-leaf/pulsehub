# Slice 4 PRD: `/admin` 完整运维控制台、`pulse:ops_commands`、DLQ 重放与生产 Docker 一键部署

> **任务标识**：`11-25-slice4-admin-ops-prod-docker`  
> **所属里程碑**：PulseHub V1（脉络智汇）4-Slice 垂直闭环 · **Slice 4（V1 终章收官）**  
> **前置基线**：Slice 1–3 与 UI 设计系统重构全部归档（`78c6215`）

---

## 1. 目标与价值

完成 PulseHub V1 最后一公里，让系统从“开发机可跑”升级为**可观测、可操控、可自愈、可一键容器化交付的完整 V1 SaaS 成品**：

1. **`/admin` 完整运维可观测台（严格 RBAC 隔离）**：
   - 仅 `role == "admin"` 可见与访问，覆盖信源矩阵监控与启停/熔断复位、流水线运行审计（`pipeline_runs`）、**严格脱敏的安全门控统计**、AI 每日预算与熔断控制、`pulse:dlq` 死信队列检查与一键重放。
2. **`pulse:ops_commands` 跨语言异步运维指令闭环**：
   - 管理员在后台点击「立即抓取」或「复位熔断 / 刷新趋势」时，Java 控制面发布指令至 `pulse:ops_commands`，Python Worker `cg-worker-ops` 消费并异步执行，全程记录 `pipeline_runs` 审计与 `trace_id`。
3. **全栈生产容器化一键部署**：
   - 为 `apps/api-java`、`apps/worker-py`、`apps/web` 提供多阶段、非 root、带健康检查的生产 `Dockerfile` 与 Nginx SPA + `/api/` 反向代理配置；
   - 提供 `deploy/docker-compose.prod.yml` 与 `deploy/README.md`，支持一条命令拉起全栈服务（MongoDB + Redis + Qdrant + Java API + Python Consumer + Python Scheduler + Web/Nginx）。

---

## 2. 范围界定（In / Out of Scope）

### In Scope
- **Contracts `v1.0`**：冻结 `contracts/openapi-skeleton.yaml`（全部 Admin 运维接口）、`contracts/redis-streams.md`（冻结 `pulse:ops_commands` 与 `cg-worker-ops`）、`contracts/README.md` 与 `contracts/fixtures/stream_ops_command.json`。
- **Control Plane (`apps/api-java`)**：
  - 所有 `/api/v1/admin/**` 接口严格 `@RequireAuth(roles = {"admin"})`；
  - `GET /api/v1/admin/overview`（补 `dlq_count`、`recent_runs_failed_24h`）；
  - `GET /api/v1/admin/sources`、`PATCH /api/v1/admin/sources/{source_id}`、`POST /api/v1/admin/sources/{source_id}/reset-circuit`；
  - `GET /api/v1/admin/pipeline-runs?limit=20`；
  - `POST /api/v1/admin/ops/crawl`（可选 `source_id`，发布 `crawl.trigger` 至 `pulse:ops_commands`，带 Redis 滑窗限流防连点）；
  - `GET /api/v1/admin/safety-stats?days=7`（**严格脱敏**：仅返回状态计数、拦截原因分类计数、按日趋势计数，绝不返回被拦截文章标题/内容/URL）；
  - `GET /api/v1/admin/dlq?limit=30` 与 `POST /api/v1/admin/dlq/{entry_id}/replay`（白名单校验 `origin_stream`，安全重放并 `XDEL` 原死信）；
  - `POST /api/v1/admin/ai-budget/reset-circuit`（复位当日 `circuit_open = false`）。
- **Data & AI Plane (`apps/worker-py`)**：
  - `bus/streams.py` 扩展 `CONSUMER_GROUP_OPS = "cg-worker-ops"` 与 `consume_ops_commands(...)`，`cli.py consume` 单进程三流交替轮询（`pulse:summary_requests` + `pulse:radar_sync` + `pulse:ops_commands`）；
  - 新增 `pipeline/ops_handler.py` 执行 `crawl.trigger`（支持指定单源或全量）、`source.reset_circuit`、`trends.refresh`；
  - `cli.py` 新增 `run-scheduler` 定时采集守护命令（支持 `--interval` / `WORKER_POLL_INTERVAL_SECONDS` 与 `--max-runs` 方便测试）。
- **Web Admin Console (`apps/web`)**：
  - 将 `AdminView.vue` 升级为浅色克制的完整运维台（4 个清晰分区 Tab：「总览与安全」「信源矩阵」「流水线审计」「死信队列」），支持手动触发抓取、启停信源、复位熔断、解除 AI 熔断与重放死信；
  - 普通用户仍完全不可见左侧「管理」图标且直访 `/admin` 自动跳转 `/`。
- **Production Docker (`deploy/` + 3x `Dockerfile`)**：
  - `apps/api-java/Dockerfile`、`apps/worker-py/Dockerfile`、`apps/web/Dockerfile`、`deploy/nginx/default.conf`、`deploy/docker-compose.prod.yml`、`deploy/README.md`、`.dockerignore`。

### Out of Scope
- 多租户组织/团队成员管理与计费支付；
- K8s Helm Charts / 云厂商 Terraform 脚本；
- 库内 AI 追问问答（保留为独立可选增强 Slice 2.5）。

---

## 3. 安全与合规红线

1. **严格脱敏**：`/api/v1/admin/safety-stats` 与前端安全统计面板**严禁返回或展示任何被拦截事件的标题、正文片段或外链 URL**，仅允许聚合计数与脱敏原因枚举。
2. **RBAC 铁壁**：所有 `/api/v1/admin/**` 接口必须通过 `@RequireAuth(roles = {"admin"})` 鉴权，普通用户一律返回 `40301`，未登录返回 `40101`。
3. **DLQ 重放白名单**：仅允许将死信重放至 4 条合法业务 Stream（`pulse:summary_requests`、`pulse:radar_sync`、`pulse:radar_matches`、`pulse:ops_commands`），拒绝任意 Key 注入。
4. **容器最小权限**：3 个生产镜像均以非 root 用户运行，严禁打包 `.env` 或密钥进镜像层。

---

## 4. 验收标准（Definition of Done）

1. **全栈离线质量门禁（7/7 全绿）**：
   - `docker compose -f deploy/docker-compose.yml config -q`
   - `docker compose -f deploy/docker-compose.prod.yml config -q`
   - `mvn -f apps/api-java/pom.xml test`
   - `python -m pytest apps/worker-py/tests`
   - `worker-py cli.py health`
   - `pnpm --dir apps/web type-check` & `pnpm --dir apps/web build`
2. **真实管理员端到端联调**：
   - 用临时环境变量引导管理员账号重启本地服务 → 验证普通用户访问全部 `/api/v1/admin/**` 返回 `40301`；
   - 管理员登录 → 验证 `/api/v1/admin/overview`、`/sources`（27 源）、`/pipeline-runs`、`/safety-stats`（脱敏无标题）、`/dlq` 全部返回 200；
   - 管理员触发 `POST /api/v1/admin/ops/crawl`（单源）→ 验证 `pulse:ops_commands` 被 Python Worker 真实消费并写入一条 `trigger="manual"` 的新 `pipeline_runs` 记录；
   - 浏览器双视口（`1440x900` / `960x900`）实测管理员登录后的 `/admin` 全部 4 个 Tab（浅/深色无撕裂、零报错、零溢出），并切回普通用户验证「管理」图标隐藏。

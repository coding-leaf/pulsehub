# Plan: slice14-observability-ops-suite

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
补齐 PulseHub 生产级**可观测性、主动告警、DLQ 完整处置、后台运维指令触发与数据留存/备份能力**：
1. **真实依赖探活、Worker 心跳与内网 Prometheus 指标**：
   - `GET /api/v1/health` 真实探测 MongoDB 与 Redis 连通性并返回 `dependencies`（无依赖 bean 的切片单测优雅降级）；Worker `cli health --deep` 探测 Mongo/Redis/Qdrant（默认 `health` 保持离线兼容）。
   - Worker `consume` 与 `run-scheduler` 定期写 Redis 心跳 `pulse:heartbeat:worker:{consumer|scheduler}`（TTL 90s）。
   - 新增 `GET /api/v1/admin/system-health` 返回依赖延迟、Worker 心跳在线状态、6 条核心 Redis Streams 长度/pending 积压与告警状态。
   - Java 引入 `spring-boot-starter-actuator` + `micrometer-registry-prometheus` 暴露内网 `/actuator/prometheus`，并在 `deploy/nginx/default.conf` 明确屏蔽 `/actuator` 对外访问。
2. **轻量主动运维告警（带冷却防风暴）**：
   - 新增 `AdminOpsAlertService`（定时巡检 AI 熔断/急停、24h 流水线失败、DLQ 积压超阈值、Worker 心跳离线，通过 `pulse:ops:alert_cd:{key}` 30 分钟冷却防风暴），复用现有 `WebhookClient` / `MailSender` 投递至 `PULSEHUB_OPS_ALERT_WEBHOOK_URL` 或 `PULSEHUB_OPS_ALERT_EMAIL`；新增 `POST /api/v1/admin/ops/alerts/test` 支持后台一键测通。
3. **DLQ 完整管理 & 后台接入 Worker 运维指令**：
   - `GET /api/v1/admin/dlq` 附带脱敏截断的 `raw_payload`；新增 `DELETE /api/v1/admin/dlq/{entryId}`、`POST /api/v1/admin/dlq/batch-replay`、`POST /api/v1/admin/dlq/batch-delete`。
   - 新增 `POST /api/v1/admin/ops/refresh-trends` 与 `POST /api/v1/admin/ops/hydrate-short-articles`（Worker `ops_handler.py` 消费 `content.hydrate_short_articles` 复用 `hydrate_short_articles`）。全部写操作写入 `admin_audit_logs`。
4. **数据留存（Retention）与备份恢复脚本**：
   - `delivery_logs`（90d）与 `quota_usage`（180d）补齐 TTL 索引（Java 与 Python 双向同步）。
   - Worker 新增 `cli prune-stale --days 90 [--dry-run]` 清理过期冷事件/原始文章与 Qdrant 孤儿向量（保留活跃雷达关联事件）。
   - 新增 `deploy/scripts/backup.sh` 与 `deploy/scripts/restore.sh`，同步 `.env.example` 与 `deploy/README.md`。
5. **前端 `/admin` 面板集成**：新增 `AdminSystemHealthPanel.vue`（依赖/心跳/Stream Lag/测试告警/趋势刷新/短正文补全），升级 DLQ Tab（详情展开、单条删除、勾选批量重放/删除），同步审计日志动作标签。

- **留待后续切片**（本片完结即止步交验收，不顺手连做）：
  - **Slice 15**：信源与频道后台完整 CRUD（新增/编辑/删除信源、单源测试抓取、频道文案/排序/启停管理）。

## 不动区与风险
- **不动区**：不改公开广场/事件/雷达/通知主链路、不改 `deploy/docker-compose.yml` 开发免密编排、不开放任何 `/actuator` 公网访问、不改变 `worker-py cli health` 默认无参数离线行为。
- **风险与缓解**：
  - `pom.xml` 新增 Actuator/Micrometer 后须确保离线 `mvn test` 能解析本地仓库依赖（或正常拉取）且不影响现有 `@WebMvcTest` 配置。
  - `prune-stale` 必须保护被活跃 `radar_rules.origin_cluster_id` 引用的事件簇且要求 `days >= 7`，避免误删近期活跃事件。

## 验证方式
1. `docker compose -f deploy/docker-compose.yml config -q && docker compose -f deploy/docker-compose.prod.yml config -q`
2. `python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'], 'paths=' + str(len(d['paths'])))"`
3. `mvn -f apps/api-java/pom.xml test`
4. `python -m pytest apps/worker-py/tests && python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`
5. `pnpm --dir apps/web type-check && pnpm --dir apps/web build`

## 关键文件与接力
- **并行文件组（零重叠，共享契约先行）**：
  - Group A (`java-sec`): `contracts/**`、`apps/api-java/**`
  - Group B (`py-ops`): `apps/worker-py/**`
  - Group C (`web-sec`): `apps/web/**`
  - Group D (`deploy-ops`): `deploy/nginx/default.conf`、`deploy/docker-compose.prod.yml`、`deploy/scripts/backup.sh`、`deploy/scripts/restore.sh`、`deploy/README.md`、`.env.example`
- **关键文件**：
  - `contracts/{mongodb-schema.md,redis-streams.md,openapi-skeleton.yaml}`
  - `apps/api-java/pom.xml`、`src/main/resources/application.yml`、`service/{HealthService.java,AdminSystemHealthService.java,AdminOpsAlertService.java,AdminOpsService.java}`、`api/AdminController.java`、`messaging/OpsCommandPublisher.java`、`config/MongoIndexInitializer.java`
  - `apps/worker-py/src/pulsehub_worker/{cli.py,bus/streams.py,pipeline/ops_handler.py,storage/stores.py}`
  - `apps/web/src/{types/admin.ts,services/admin.ts,components/admin/AdminSystemHealthPanel.vue,components/admin/AdminAuditLogPanel.vue,views/AdminView.vue}`
  - `deploy/{nginx/default.conf,docker-compose.prod.yml,scripts/backup.sh,scripts/restore.sh,README.md}`、`.env.example`
- **决策与理由**：
  - **真探活 + Worker 心跳 + 轻量告警 + 内网 Prometheus**：均已在前期 `/grill-me` 与用户拍板对齐；告警复用已有 Webhook/SMTP 零新增第三方告警栈，Prometheus 通过 Nginx 404 隔离在内部网络。
  - **冷数据清理独立为 `prune-stale` CLI + `delivery_logs`/`quota_usage` 原生 TTL**：日志类表用 Mongo 原生 TTL 自动清理，核心事件与 Qdrant 向量由可控可 `--dry-run` 的 CLI 清理，规避后台静默误删风险。
- **下一步**：启动 Swarm 4 组并行实现 Slice 14 并由 `verifier` 全量验收后归档，再接力 Slice 15。

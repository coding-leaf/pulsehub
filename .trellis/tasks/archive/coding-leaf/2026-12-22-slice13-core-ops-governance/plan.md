# Plan: slice13-core-ops-governance

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
补齐 PulseHub 生产上线必需的**核心运维与合规救火三大能力**，打通 Java 控制面、Python 计算面、Vue 管理台与跨语言契约：
1. **人工应急下架（四端联动不可逆 `blocked` + 前后台双入口）**：
   - 新增 `POST /api/v1/admin/events/{event_id}/block`（RBAC `admin`）：同步将 MongoDB `event_clusters`、`events`、`raw_articles` 置为不可逆 `safety_status="blocked"`，递增频道列表缓存版本立即止血，并通过 `pulse:ops_commands` 发送 `content.block_sync` 指令。
   - Python Worker `ops_handler.py` 消费 `content.block_sync`，复用 `apply_blocked_sink` 幂等同步 Qdrant `articles_vec` Payload `safety_status="blocked"`。
   - 前端提供双入口：`/admin`「内容管控」支持按关键词/ID 检索并下架；`/events/:id` 对管理员展示快捷「应急下架」按钮（均需选择原因 + 不可逆二次确认）。
2. **后台用户管理（查询 / 封禁解禁 + 0 延迟踢下线 / 套餐与角色调整）**：
   - 新增 `GET /api/v1/admin/users`（分页 + 关键词/状态/角色/套餐筛选，脱敏绝不返回 `password_hash`/`rss_token`）、`PATCH /api/v1/admin/users/{user_id}`、`POST /api/v1/admin/users/{user_id}/revoke-sessions`。
   - 强约束守卫：禁止自我禁用、禁止自我降级、禁止禁用或降级系统最后一名 `active admin`；禁用或角色变更时立即递增 `token_version` 并刷新 `AuthSessionService` 缓存，实现 0 延迟踢下线。
3. **管理员操作审计日志（`admin_audit_logs`，180 天 TTL）**：
   - 新增集合 `admin_audit_logs`（`MongoIndexInitializer.java` 与 `stores.py` 双向同步索引与 180 天 TTL），记录 `actor_user_id`/`actor_email`/`actor_ip`/`action`/`target_type`/`target_id`/`reason`/`before`/`after`/`created_at`（脱敏且绝不记录被拦截标题/正文）。
   - 新增 `GET /api/v1/admin/audit-logs` 分页筛选查询，并将全部管理员写操作（应急下架、用户变更、踢下线、信源启停/熔断重置、手动采集、DLQ 重放、AI 预算/急停/熔断重置）统一落盘审计。
4. **跨语言契约同步**：更新 `contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`。

- **留待后续切片**（本片完结即止步交验收，不顺手连做）：
  - **Slice 14**：真实依赖探活 + Worker 心跳/Stream Lag 看板 + 轻量主动运维告警 + 内网 Actuator/Prometheus + DLQ 删除/批量重放 + 后台触发趋势刷新/短正文补全 + 冷数据留存 TTL/清理 CLI 与备份恢复脚本。
  - **Slice 15**：信源与频道后台完整 CRUD。

## 不动区与风险
- **不动区**：不改 `deploy/**`、`.env.example`、不改前台普通用户的广场/雷达/通知体验、严禁提供将 `blocked` 恢复为 `passed`/`pending` 的撤销接口。
- **风险与缓解**：
  - `AdminAuditLogService` 通过 `ObjectProvider` 注入既有 `AdminOpsService`/`AdminAiBillingService`，保持全部既有构造器与 `@WebMvcTest` 单测向后兼容。
  - 人工下架审计日志绝不保存 `representative_title`/`title`/`url`，遵守「不泄露被拦截标题」红线。

## 验证方式
1. `docker compose -f deploy/docker-compose.yml config -q && docker compose -f deploy/docker-compose.prod.yml config -q`
2. `python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'], 'paths=' + str(len(d['paths'])))"`
3. `mvn -f apps/api-java/pom.xml test`（含应急下架不可逆+缓存失效+ops推送、禁止自我禁用/最后管理员保护/0延迟递增 `token_version`、审计日志记录与不泄露拦截标题、非管理员 403 反例）
4. `python -m pytest apps/worker-py/tests`（含 `content.block_sync` 同步 Qdrant `blocked` 与 `admin_audit_logs` 180d TTL 索引验证）
5. `pnpm --dir apps/web type-check && pnpm --dir apps/web build`

## 关键文件与接力
- **并行文件组（零重叠，共享契约先行）**：
  - Group A (`java-sec`): `contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - Group B (`py-ops`): `apps/worker-py/**`
  - Group C (`web-sec`): `apps/web/**`
- **关键文件**：
  - `contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`
  - `apps/api-java/src/main/java/com/pulsehub/api/api/AdminController.java`、`service/AdminGovernanceService.java`、`service/AdminAuditLogService.java`、`messaging/OpsCommandPublisher.java`、`config/MongoIndexInitializer.java`
  - `apps/worker-py/src/pulsehub_worker/pipeline/ops_handler.py`、`storage/stores.py`
  - `apps/web/src/views/AdminView.vue`、`EventDetailView.vue`、`components/admin/AdminModerationPanel.vue`、`AdminUsersPanel.vue`、`AdminAuditLogPanel.vue`、`services/admin.ts`、`types/admin.ts`
- **决策与理由**：
  - **人工下架前后台双入口 + 不可逆 `blocked`**：兼顾日常逛广场即时止血与后台集中检索下架，严格守住 `blocked` 不可逆红线；Java 同步写 MongoDB 立即止血、Redis Stream 异步通知 Python 同步 Qdrant，遵守「Qdrant 写入归口 `worker-py`」架构边界。
  - **后台开放 `user`/`admin` 角色管理 + 强守卫**：满足多管理员协作需求，同时用「禁止自我禁用/自我降级 + 至少保留 1 名 active admin」杜绝锁死后台。
  - **审计日志 180 天 TTL**：覆盖安全合规回溯窗口且防止日志集合无限膨胀。
- **下一步**：已获用户确认并归档 Slice 12，立即通过 Swarm 并行推进 Slice 13。

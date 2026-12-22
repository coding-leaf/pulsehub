# Plan: slice15-source-channel-crud

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
补齐后台**信源（`sources`）与频道（`channels`）完整配置管理能力**，并修复 Worker 重启覆写管理员频道修改的隐患：
1. **信源完整 CRUD 与 SSRF 安全连通性测试**：
   - `AdminSourceItem` 补充 `base_url` 字段；`PATCH /api/v1/admin/sources/{source_id}` 扩展支持部分更新 `enabled` / `name` / `region` / `connector_type` / `base_url` / `use_proxy` / `default_channel_key` / `max_items_per_run`（保留 `{ "enabled": ... }` 兼容）。
   - 新增 `POST /api/v1/admin/sources`（校验 `source_id` 唯一性与格式、合法 `http/https` 且非内网/回环/元数据地址的 `base_url`、已存在 `default_channel_key`、`max_items_per_run` 1–50）。
   - 新增 `DELETE /api/v1/admin/sources/{source_id}`（安全删除信源配置，不影响已入库历史文章）。
   - 新增 `POST /api/v1/admin/sources/{source_id}/test`（限流 + 严格 SSRF 防护 + 禁止重定向 + 8s 超时 + 256KB 流上限，返回 `{ source_id, ok, status_code, latency_ms, content_type, preview_count, proxy_skipped, detail }`；对 `use_proxy=true` 的海外源明确返回 `proxy_skipped=true` 提示通过 Worker 采集测试）。
2. **频道管理 CRUD 与合规红线保护**：
   - 新增 `GET /api/v1/admin/channels`（列出全部启停频道含 `compliance_policy`，按 `sort_order` 升序）。
   - 新增 `POST /api/v1/admin/channels` 与 `PATCH /api/v1/admin/channels/{channel_key}`（编辑名称、描述、排序、启停与合规策略；**硬保护：`business_industry` 不可关闭 `forbid_investment_advice` 与 `forbid_stock_recommendation`**；变动后递增广场缓存版本）。
   - 修复 `apps/worker-py/src/pulsehub_worker/storage/stores.py` 中 `channels` 种子初始化由 `$set` 改为 `$setOnInsert`，防止 `init-db` 重启覆写管理员对频道的修改。
3. **全量审计日志与跨语言契约同步**：
   - 新增审计动作：`source.create`、`source.update`（保留 `source.toggle` 兼容纯启停切换）、`source.delete`、`source.test`、`channel.create`、`channel.update`，并同步 `contracts/openapi-skeleton.yaml`。
4. **前端 `/admin` 管理界面**：
   - 升级「信源矩阵」Tab：展示 `base_url` 域名，新增「新建信源」弹窗、每行「编辑」「测试」「删除」（确认）操作。
   - 新增 `AdminChannelsPanel.vue` 与「频道管理」Tab（`channels`）：新增/编辑频道、排序与启停切换（`business_industry` 投顾/个股禁令锁定不可取消）。
   - `AdminAuditLogPanel.vue` 补充上述 6 类新动作中文标签与筛选选项。

- **留待后续切片**：无（本片完成后即覆盖此前 `/grill-me` 拍板的 Slice 12–15 全部收尾范围，交由用户整体审阅与按需微调）。

## 不动区与风险
- **不动区**：不改 `deploy/**`、`.env.example`、不改前台 `/events` 与雷达核心逻辑、不允许在后台删除已有 `channels`（统一走启停开关避免孤儿事件）。
- **风险与缓解**：
  - `POST /admin/sources` 和 `POST /admin/sources/{id}/test` 涉及管理员输入的 URL，必须独立通过严格 SSRF 校验（禁止 `file://`、userinfo、localhost、RFC1918、CGNAT、link-local、IPv6 ULA、元数据 IP `169.254.169.254` 且禁用 HTTP 重定向）。
  - `business_industry` 频道强锁投顾/个股禁止策略，前后端双层守卫。

## 验证方式
1. `docker compose -f deploy/docker-compose.yml config -q && docker compose -f deploy/docker-compose.prod.yml config -q`
2. `python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'], 'paths=' + str(len(d['paths'])))"`
3. `mvn -f apps/api-java/pom.xml test`（含 SSRF 拦截反例、source CRUD 校验、proxy 源测试跳过提示、channel `business_industry` 合规锁、RBAC 401/403 与审计日志）
4. `python -m pytest apps/worker-py/tests`（含 `channels` 种子 `$setOnInsert` 不覆写管理员修改）
5. `pnpm --dir apps/web type-check && pnpm --dir apps/web build`

## 关键文件与接力
- **并行文件组（零重叠）**：
  - Group A (`java-sec`): `contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - Group B (`py-ops`): `apps/worker-py/**`
  - Group C (`web-sec`): `apps/web/**`
- **决策与理由**：
  - **Java 端同步执行 SSRF 安全测试 + 海外 `use_proxy` 源提示走 Worker 采集**：避免占用 `pulse:ai_requests` 同步 RPC 线程且无需新增 Redis Stream；国内源即点即测，海外源不误报失败。
  - **频道仅提供新建与编辑/启停，不提供硬删除**：防止历史 `event_clusters` 出现悬空 `channel_key`。
  - **修正 `stores.py` 频道 `$set` → `$setOnInsert`**：与 `sources` 保持一致，避免每次重启 `init-db` 覆盖管理员配置。
- **下一步**：启动 Swarm 并行实现 Slice 15，全绿验收归档后重启本地预览服务并向用户总汇报。

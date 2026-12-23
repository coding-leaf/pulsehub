# Plan: slice16a-b2b-plan-redemption

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
构建 **P0-A：B2B 席位兑换码与套餐升级闭环**，落地从“管理员签发席位兑换码 → 用户自助核销升级与延期 → 实时有效套餐生效/到期惰性降级 → 升级与参考营收流水可审计”的完整端到端链路，同时完成 `/account` 向 Tab 壳页的模块化重构，为下一片 OpenAPI 平台留出清晰挂接位。

### 1. 跨语言契约与数据模型（`contracts/` + Java Domain/Index）
- **`contracts/mongodb-schema.md`（升级至 `v0.10`）与 `MongoIndexInitializer.java`**：
  - `users` 新增向后兼容可空字段 `plan_expires_at`（UTC `Date` / ISO-8601，`null` 表示无到期限制或免费版）。
  - 新增集合 **`redemption_codes`**：仅存纯 JDK `SHA-256` 哈希 `code_hash`（唯一索引 `uk_code_hash`）与脱敏展示 `code_masked`（如 `PH-PRO-****-7A9F`），绝不落库明文；含 `code_id`（`rcd_<12hex>`）、`batch_id`（`bat_<12hex>`）、`target_plan_tier`（`pro`）、`duration_days`（`1..3650`）、`seat_note`、`status`（`active|redeemed|revoked|expired`）、`expires_at`、核销/作废审计字段与索引 `uk_code_id` / `uk_code_hash` / `idx_batch_created` / `idx_status_created`。
  - 新增集合 **`plan_orders`**：记录兑换升级与管理员授权流水（`order_id` `ord_<12hex>`、`user_id`、`workspace_id`、`source` `redemption_code|admin_grant`、`code_id`/`batch_id`/`code_masked`、`from_plan_tier`、`to_plan_tier`、`duration_days`、`effective_from`、`effective_until`、`reference_price_cny`、`status`、`created_at`），建索引 `uk_order_id` / `idx_user_created` / `idx_created_at`。
- **`contracts/openapi-skeleton.yaml`**：补齐 C 端 `/api/v1/billing/plans`、`/api/v1/billing/redeem`，管理端 `/api/v1/admin/redemptions/batches`、`/api/v1/admin/redemptions`、`/api/v1/admin/redemptions/{code_id}/revoke`、`/api/v1/admin/plan-orders` 与 `UserProfile.plan_expires_at`。

### 2. 后端核心闭环（`apps/api-java`）
- **实时有效套餐解析（消除 JWT 静态 `plan_tier` 漂移）**：新增 `EffectivePlanService`（Redis 短 TTL 60s 缓存 + 回源 MongoDB，支持 `plan_expires_at < now` 自动惰性原子降级回 `beta_free` 并在兑换/后台改套餐时主动失效缓存）；统一接入 `AuthService`、`RadarService`、`RadarWorkspaceService`、`QaService`、`LibraryService`、`EventController` 配额判断入口。
- **B2B 兑换码与流水服务**：新增 `BillingRedemptionService` + `BillingController` + `AdminRedemptionController`：
  - 核销使用 MongoDB 单文档原子 `findAndModify(code_hash, status == "active", expires_at == null || > now)` 防并发双花，叠加 `RateLimitPolicies.BILLING_REDEEM`（10次/10m）防暴力猜码；
  - 已是未过期 `pro` 则在原 `plan_expires_at` 上顺延 `duration_days`，永久 `pro`（`plan_expires_at == null`）拒绝重复核销并返 `40001` 明确提示；核销成功写 `plan_orders`、失效缓存并返回更新后的套餐信息与刷新 JWT；
  - 管理员批量签发（单批 `1..50` 枚）**仅在签发响应返回明文一次**，并通过 `AdminAuditLogService` 记录脱敏审计日志（同步向 `FORBIDDEN_METADATA_KEYS` 增补 `redemption_code` / `raw_code` / `code_plaintext`）；`AdminGovernanceService` 手动改套餐同步写 `admin_grant` 流水并清缓存。

### 3. 前端交互闭环（`apps/web`）
- **`AccountView.vue` Tab 壳页升级 + `AccountBillingTab.vue`**：采用 `PhTabs` + `?tab=overview|billing` URL 同步，原有资料/配额/改密/RSS 保持在 `overview` 零回归；新增 `billing` Tab 展示当前套餐到期态、后端驱动的 `beta_free` vs `pro` 权益对比矩阵、B2B 兑换码核销表单（成功后自动 `authStore.hydrate()` 刷新全局徽章与配额）及个人兑换流水表。
- **`AdminView.vue` 新增 `redemptions` Tab + `AdminRedemptionsPanel.vue`**：挂在 `accounts` 分组下，内部用 `PhTabs` 切换「兑换码批次管理」与「订阅与兑换流水」；复用 `PhDialog` 实现批量签发与一次性明文展示/一键复制、支持按状态筛选与二次确认作废；同步在 `AdminAuditLogPanel.vue` 增补审计动作中文映射。
- **公共复用**：抽离轻量 `components/common/CopyButton.vue`（复用 `navigator.clipboard` 2 秒反馈，供本片复制兑换码及下一片复制 API Key 复用）；`UserProfile.plan_expires_at` 设为可选字段以零破坏兼容既有前端测试。

### 4. 留待后续切片
- **留待切片 `slice16b-scoped-openapi-platform`（P0-B）**：Scoped OpenAPI Key（SHA-256 哈希/吊销）、独立 `OpenApiAuthInterceptor`、`/api/v1/open/*` 只读过审接口（正式激活 `api_requests` 原子配额与 `X-RateLimit-*`/`X-Quota-*` 响应头）及 `/account?tab=openapi` 交互式在线试跑器。
- **留待切片 `slice17-intel-reports-share`（P1）**：AI 研报中心 `/reports`（4 套模板 + 实测算力成本记入 `intel_report`）与动态 Fail-Closed `/share/:token` 外部分享页。
- **留待切片 `slice18-unit-economics-source-metrics`（P2）**：`AdminAiBillingPanel` 单位经济与满载保底毛利率看板 + `SourcesDirectoryView` 真实抓取成功率/有效入簇率指标。
- 本片完结验收通过即止步交审并 `task archive`，不顺手展开后续切片。

## 不动区与风险
- **不动区**：
  - 不改动 `apps/worker-py` 采集/聚簇/AI 流水线与 `Qdrant` 集合（本片零跨进程消息变更）。
  - 不修改 `plan_tier` 二元枚举集合（仍为 `beta_free | pro`），不新增 `team` 枚举，避免牵动既有 `AdminUsersPanel` 与文档体系。
  - 不改动 `AuthInterceptor` 对 `/api/**` 的既有 JWT 校验契约与既有公开广场/事件/雷达主流程。
- **潜在风险与缓解**：
  - 既有单测构造 `UserDocument`（17 参构造器）若直接改签名会大面积编译失败 → 保留原有重载构造器，`planExpiresAt` 默认 `null`，新字段通过扩展重载与 `withPlan(...)` 方法演进。
  - `EffectivePlanService` 注入到已有 `@WebMvcTest` / Service 单测时可能出现空 Bean 或未 mock → 构造器注入配合 `@WebMvcTest` MockBean 同步补齐，且缓存缺失时优雅回退 DB / JWT fallback。
  - 前端严守 `designSystemGuard.test.ts`（零硬编码 Tailwind 彩色类、零 `text-white` 配实底色、零裸 `focus:outline-none`、弹窗统一 `PhDialog`）。

## 验证方式
1. **后端全量离线单测**（含新增兑换码原子防双花、过期码拒绝、永久 Pro 拒绝、到期惰性降级、明文不入库/不入审计日志、批量签发与作废反例测试）：
   - `mvn -f apps/api-java/pom.xml test`（预期：全绿，新增单测全部通过且既有测试零回归）
2. **前端类型检查、设计规范守卫、单测与生产构建**（含新增 `AccountBillingTab` / `CopyButton` 等 Vitest 单测）：
   - `pnpm --dir apps/web type-check && pnpm --dir apps/web exec vitest run && pnpm --dir apps/web build`（预期：0 类型错、全部单测及 `designSystemGuard` 全绿、构建成功）
3. **编排配置校验**：
   - `docker compose -f deploy/docker-compose.yml config -q`（预期退出码 0）

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`
  - 后端：`apps/api-java/src/main/java/com/pulsehub/api/domain/UserDocument.java`、`.../domain/RedemptionCodeDocument.java`、`.../domain/PlanOrderDocument.java`、`.../config/MongoIndexInitializer.java`、`.../service/EffectivePlanService.java`、`.../service/BillingRedemptionService.java`、`.../api/BillingController.java`、`.../api/AdminRedemptionController.java`、`.../service/AdminAuditLogService.java`、`.../service/AdminGovernanceService.java`、`.../ratelimit/RateLimitPolicies.java`
  - 前端：`apps/web/src/views/AccountView.vue`、`apps/web/src/components/account/AccountBillingTab.vue`、`apps/web/src/views/AdminView.vue`、`apps/web/src/components/admin/AdminRedemptionsPanel.vue`、`apps/web/src/components/admin/AdminAuditLogPanel.vue`、`apps/web/src/components/common/CopyButton.vue`、`apps/web/src/services/billing.ts`、`apps/web/src/services/adminRedemptions.ts`、`apps/web/src/types/auth.ts`、`apps/web/src/types/billing.ts`
- **决策与理由**：
  - **拆分 P0 为 `slice16a`（兑换码升级）+ `slice16b`（OpenAPI 平台）**（弃：单次 20+ 核心文件大切片）：每片形成独立可验证闭环，单测与回归面清晰可控；重评前提：无。
  - **沿用 `beta_free / pro` 二元枚举 + 新增 `plan_expires_at`**（弃：新增 `team` 第三档）：与现有配额体系、后台用户管理及文档完全兼容，最小改动表达 B2B 按席位/周期授权语义；重评前提：后续若需独立团队多成员配额再引入 `team`。
  - **套餐升级与后续 OpenAPI 收纳进 `/account` Tab 壳页**（弃：独立 `/developer` 顶层导航）：不挤占已满 5 项的侧栏与移动端底栏，与个人配额心智统一；重评前提：若未来开放平台扩充出多子页（Webhook 日志/SDK 文档等）再独立路由。
  - **B2B 兑换码仅存 SHA-256 哈希，核销走原子 `findAndModify` + `EffectivePlanService` 实时解析**（弃：明文存库或仅靠 JWT 静态 `plan_tier`）：防止明文泄露、并发双花与 24h 套餐生效/过期漂移。
- **下一步**：执行 `node .trellis/bin/cli.js task start slice16a-b2b-plan-redemption` 后启动 `/swarm`（模型统一使用 `gemini-helium-high`）按互不重叠文件组并行编码，最终由独立只读 `verifier` 完成全量验收。

## Swarm 并行编排与冻结共享契约（供 backend / frontend / verifier 严格对齐）
- **文件所有权划分（零重叠）**：
  - `backend`（`gemini-helium-high`）：独占 `contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `frontend`（`gemini-helium-high`）：独占 `apps/web/**`
  - `verifier`（`gemini-helium-high`）：只读验收全仓差异与验收门禁，不改任何文件
- **冻结 REST 契约（全量 `snake_case`，统一 `ApiResponse<T>` 封套）**：
  1. `UserProfile` 新增可选可空字段：`plan_expires_at: string | null`（ISO-8601 UTC）
  2. `GET /api/v1/billing/plans`（`@RequireAuth`）：
     ```json
     {
       "current_plan": {
         "plan_tier": "beta_free",
         "plan_expires_at": null,
         "is_permanent": false
       },
       "plans": [
         {
           "plan_tier": "beta_free",
           "display_name": "公测免费版",
           "monthly_price_cny": 0,
           "radar_limit": 10,
           "radar_matches_per_day": 100,
           "webhook_pushes_per_day": 50,
           "exports_per_day": 30,
           "api_requests_per_day": 500,
           "ai_qa_per_day": 20,
           "radar_digests_per_day": 10
         },
         {
           "plan_tier": "pro",
           "display_name": "专业版 Pro",
           "monthly_price_cny": 29,
           "radar_limit": 100,
           "radar_matches_per_day": 5000,
           "webhook_pushes_per_day": 1000,
           "exports_per_day": 500,
           "api_requests_per_day": 10000,
           "ai_qa_per_day": 200,
           "radar_digests_per_day": 100
         }
       ],
       "orders": [
         {
           "order_id": "ord_...",
           "user_id": "usr_...",
           "user_email": "...",
           "source": "redemption_code",
           "code_id": "rcd_...",
           "batch_id": "bat_...",
           "code_masked": "PH-PRO-****-7A9F",
           "from_plan_tier": "beta_free",
           "to_plan_tier": "pro",
           "duration_days": 30,
           "effective_from": "...",
           "effective_until": "...",
           "reference_price_cny": 29.0,
           "status": "completed",
           "created_at": "..."
         }
       ]
     }
     ```
  3. `POST /api/v1/billing/redeem`（`@RequireAuth`，限流 10次/10m）：
     - Request：`{ "code": "PH-PRO-XXXX-XXXX-XXXX" }`
     - Response：`{ "plan_tier": "pro", "plan_expires_at": "...", "access_token": "...", "order": { ... } }`
     - 业务错误码：无效/不存在/已作废/已核销/已过期/永久Pro重复核销均返 `400 / 40001`（带清晰中文提示，不泄露其他用户信息）；限流返 `429 / 42901`。
  4. `POST /api/v1/admin/redemptions/batches`（admin）：
     - Request：`{ "count": 5, "target_plan_tier": "pro", "duration_days": 30, "expires_in_days": 90, "seat_note": "XX研究团队" }`（`expires_in_days` 与 `seat_note` 可空）
     - Response：`{ "batch_id": "bat_...", "target_plan_tier": "pro", "duration_days": 30, "count": 5, "expires_at": "...|null", "seat_note": "...|null", "reference_price_cny_each": 29.0, "created_at": "...", "codes": [{ "code_id": "rcd_...", "code": "PH-PRO-...", "code_masked": "PH-PRO-****-XXXX" }] }`（明文 `code` 仅此一次返回）
  5. `GET /api/v1/admin/redemptions?status=&batch_id=&q=&page=1&size=20`（admin）：
     - Response：`{ "items": [{ "code_id", "batch_id", "code_masked", "target_plan_tier", "duration_days", "seat_note", "status", "expires_at", "redeemed_by_user_id", "redeemed_by_email", "redeemed_at", "revoked_by", "revoked_at", "revoke_reason", "created_by", "created_at" }], "page": 1, "size": 20, "total": 0, "summary": { "active": 0, "redeemed": 0, "revoked": 0, "expired": 0 } }`
  6. `POST /api/v1/admin/redemptions/{code_id}/revoke`（admin）：
     - Request：`{ "reason": "客户取消" }`（可选）
     - Response：更新后的单条 `AdminRedemptionCodeItem`
  7. `GET /api/v1/admin/plan-orders?source=&q=&page=1&size=20`（admin）：
     - Response：`{ "items": [ PlanOrderItem ], "page": 1, "size": 20, "total": 0, "summary": { "total_orders": 0, "redemption_orders": 0, "admin_grant_orders": 0, "total_reference_revenue_cny": 0.0, "active_pro_users": 0 } }`
  8. 管理员审计日志动作名：`redemption.batch_create`（target_type: `redemption_batch`）、`redemption.revoke`（target_type: `redemption_code`）。

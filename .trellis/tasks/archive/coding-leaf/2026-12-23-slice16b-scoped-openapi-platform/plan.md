# Plan: slice16b-scoped-openapi-platform

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
构建 **P0-B：Scoped OpenAPI Key 开放平台与交互式试跑器**，正式激活已预留的 `api_requests` 原子日配额，提供与 JWT 控制面完全隔离的 `/api/v1/open/*` 只读过审接口与标准限流/配额响应头，并在 `/account?tab=openapi` 交付安全合规的密钥管理与在线调试沙盒。

### 1. 跨语言契约与数据库模型
- **`contracts/mongodb-schema.md`（升级至 `v0.11`）& `MongoIndexInitializer.java`**：
  - 新增集合 **`api_keys`**：`key_id` (`apk_<12hex>`, unique `uk_key_id`)、`user_id`、`workspace_id`、`name`、`key_prefix`、`key_masked`、`key_hash` (纯 JDK SHA-256 hex, unique `uk_key_hash`，绝不存明文)、`scopes` (`["events:read"|"channels:read"|"radars:read"]`)、`status` (`"active"|"revoked"`)、`expires_at` (可空)、`last_used_at` (可空)、`request_count` (`long`)、`revoked_at` (可空)、`created_at`、`schema_version` (`"1.0"`)；建索引 `uk_key_id`、`uk_key_hash`、`idx_user_status_created`。
- **`contracts/openapi-skeleton.yaml`**：新增 `ApiKeyAuth` (`X-API-Key` header) 安全方案、3 个管理端点（`/api/v1/developer/api-keys*`）和 4 个开放接口（`/api/v1/open/*`）及 `X-RateLimit-*` / `X-Quota-*` 响应头声明。

### 2. 后端核心闭环（`apps/api-java`）
- **限流器增强**：`SlidingWindowRateLimiter` 新增 `RateLimitResult checkAndConsume(RateLimitPolicy, String)`（Lua 返回 `{allowed, count, oldest_score}` 并支持本地降级计算 `limit/remaining/resetEpochSeconds`），原有 `checkAllowed` 保持兼容委托；`RateLimitPolicies` 新增 `OPEN_API`（60次/60s）。
- **Scoped API Key 管理**：新增 `ApiKeyDocument`、`ApiKeyRepository`、`ApiKeyService`、`DeveloperApiKeyController`（`@RequireAuth`）：
  - `GET /api/v1/developer/api-keys`：返回当前用户 Key 列表（仅脱敏前缀）、有效套餐允许上限（`beta_free=2`、`pro=10`）及今日 `api_requests` 已用/上限；
  - `POST /api/v1/developer/api-keys`：校验名称、合法 scope 与活跃 Key 上限，生成 `ph_live_<8hex>_<32hex>` 并以 SHA-256 落库，**仅在本次响应返回明文 `api_key`**；
  - `DELETE /api/v1/developer/api-keys/{key_id}`：按 `user_id + key_id` 归属原子吊销。
- **独立 `OpenApiAuthInterceptor` 与 `/api/v1/open/*`**：
  - `WebConfig`：`AuthInterceptor` 显式 `.excludePathPatterns("/api/v1/open/**")`；`OpenApiAuthInterceptor` 仅拦截 `/api/v1/open/**`；CORS 补充 `exposedHeaders`（`X-RateLimit-*`、`X-Quota-*`、`Retry-After`）。
  - 仅接受 `X-API-Key` 头（拒收 JWT），校验 SHA-256 哈希、活跃/未过期、用户 `active`、`@RequireApiScope` 权限、滑窗限流（写入 `X-RateLimit-Limit/Remaining/Reset` + 超限 `Retry-After`）、通过 `EffectivePlanService` 解析实时套餐并执行 `QuotaService.consume(userId, planTier, QuotaMetric.API_REQUESTS)`（写入 `X-Quota-Limit/Remaining/Reset`），原子递增 `request_count` 并更新 `last_used_at`。
  - 新增 `OpenApiController`（4 个只读过审端点，复用既有 Fail-Closed 服务）：
    - `GET /api/v1/open/channels` (`channels:read`)
    - `GET /api/v1/open/events` (`events:read`，强制 `search_mode="keyword"` 防刷向量算力，`size <= 50`)
    - `GET /api/v1/open/events/{event_id}` (`events:read`)
    - `GET /api/v1/open/radars` (`radars:read`，返回当前 Key 所属用户雷达)

### 3. 前端交互闭环（`apps/web`）
- **`AccountView.vue`**：在 `PhTabs` 新增第 3 个 Tab `openapi`（「OpenAPI 开放平台」），挂接 `components/account/AccountOpenApiTab.vue` + 子组件 `OpenApiPlayground.vue`。
- **密钥管理与一次性明文安全**：复用 `PhDialog`、`CopyButton`、`FeedbackBanner`、`PhStateCard`；创建 Key 弹窗展示唯一一次明文，支持「复制」与「带入在线试跑器」（**仅写组件内存 ref，不写 localStorage/sessionStorage**）；支持勾选 scopes、有效期与吊销确认。
- **独立纯净 `fetch` 试跑器 (`services/openapi.ts`)**：严禁调用 `requestApi`/`sendAuthorizedFetch`（避免 401 踢登出且保留完整响应头），只传 `X-API-Key`，展示 HTTP 状态码、耗时 ms、`X-RateLimit-*` / `X-Quota-*` 实时徽章、格式化 JSON 与可复制 `curl` 示例，请求完成后刷新 Key 计数与配额。

### 4. 留待后续切片
- **留待 `slice17-intel-reports-share`（P1）**：AI 研报工坊 `/reports` 与动态 Fail-Closed `/share/:token`。
- **留待 `slice18-unit-economics-source-metrics`（P2）**：`AdminAiBillingPanel` 单位经济毛利看板与 `/sources` 真实抓取指标。

## 不动区与风险
- 不修改 `apps/worker-py/**` 及既有 `/api/v1/*` JWT 业务路径行为。
- 风险：`OpenApiAuthInterceptor` 与 `@WebMvcTest` 交互需用 `ObjectProvider` 注入以避免破坏既有 Controller 切片测试；`SlidingWindowRateLimiter` 改造后原有 `checkAllowed` 与现有单测须 100% 兼容。

## 验证方式
1. `mvn -f apps/api-java/pom.xml test`（覆盖 SHA-256 校验、Key 上限、scope 拒绝、JWT 拒调 `/api/v1/open/*`、限流/配额响应头、Fail-Closed 404、`api_requests` 扣减及既有测试全绿）
2. `pnpm --dir apps/web type-check && pnpm --dir apps/web exec vitest run && pnpm --dir apps/web build`（含 `designSystemGuard` 与新建 OpenAPI 单测全绿）
3. `docker compose -f deploy/docker-compose.yml config -q`

## 关键文件与接力
- **关键文件**：`contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`apps/api-java/.../ratelimit/SlidingWindowRateLimiter.java`、`.../config/WebConfig.java`、`.../config/MongoIndexInitializer.java`、`.../domain/ApiKeyDocument.java`、`.../service/ApiKeyService.java`、`.../security/OpenApiAuthInterceptor.java`、`.../api/DeveloperApiKeyController.java`、`.../api/OpenApiController.java`、`apps/web/src/views/AccountView.vue`、`apps/web/src/components/account/AccountOpenApiTab.vue`、`apps/web/src/components/account/OpenApiPlayground.vue`、`apps/web/src/services/openapi.ts`、`apps/web/src/types/openapi.ts`
- **决策与理由**：
  - `beta_free` 允许建 2 把测试 Key（500次/天）、`pro` 允许 10 把（10,000次/天），开放搜索强制 `keyword` 模式：兼顾答辩低门槛演示与向量算力成本保护。
  - 在线试跑器使用独立纯净 `fetch` 且明文 Key 仅存前端内存 ref：守住密钥零落盘与 401 不误踢登录态两条安全底线。
- **下一步**：执行 `task start slice16b-scoped-openapi-platform --large` 并以 `gemini-helium-high` Swarm 并行实现与只读验收。

## Swarm 并行编排与冻结共享契约
- **`backend-16b`**（`gemini-helium-high`）：独占 `contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
- **`frontend-16b`**（`gemini-helium-high`）：独占 `apps/web/**`
- **`verifier-16b`**（`gemini-helium-high`）：只读验收
- **冻结 REST 契约（全量 `snake_case`）**：
  1. `GET /api/v1/developer/api-keys`：
     `{ "active_key_count": 1, "max_active_keys": 2, "effective_plan_tier": "beta_free", "daily_quota_used": 12, "daily_quota_limit": 500, "available_scopes": ["events:read", "channels:read", "radars:read"], "items": [{ "key_id", "name", "key_prefix", "key_masked", "scopes", "status", "expires_at", "last_used_at", "request_count", "revoked_at", "created_at" }] }`
  2. `POST /api/v1/developer/api-keys`：
     Req: `{ "name": "BI 看板", "scopes": ["events:read", "channels:read"], "expires_in_days": 90 }`（`expires_in_days` 可 null 或 1..3650）
     Res: `{ "api_key": "ph_live_...", "item": { ...ApiKeyItem } }`
  3. `DELETE /api/v1/developer/api-keys/{key_id}`：
     Res: `{ ...ApiKeyItem (status="revoked") }`
  4. `GET /api/v1/open/channels` (`X-API-Key`, scope `channels:read`) -> `{ "items": [ ChannelResponse ] }`
  5. `GET /api/v1/open/events?channel=&q=&page=1&size=20` (`X-API-Key`, scope `events:read`) -> `EventListResponse`（`size` 上限 50，强制 `search_mode="keyword"`）
  6. `GET /api/v1/open/events/{event_id}` (`X-API-Key`, scope `events:read`) -> `EventDetailResponse`
  7. `GET /api/v1/open/radars` (`X-API-Key`, scope `radars:read`) -> `{ "items": [ RadarResponse ] }`
  8. 响应头：`X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, `X-Quota-Limit`, `X-Quota-Remaining`, `X-Quota-Reset`（429 额外带 `Retry-After`）。

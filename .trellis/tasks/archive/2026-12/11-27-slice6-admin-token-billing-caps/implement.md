# Implementation Plan — Slice 6

## 阶段安排（Native Swarm 并行）

### Stage A — Contracts 冻结（主会话先完成并校验 YAML）
- 更新 `contracts/mongodb-schema.md`（v0.6：新增 `ai_budget_config`，`ai_budget_daily` 增补 `breakdown`）；
- 更新 `contracts/openapi-skeleton.yaml`（v1.2.0：新增 3 个 `/api/v1/admin/ai-budget/*` 路由及全部 DTO，增强 `AdminOverviewPayload` 与 `AdminAiBudgetPayload`）；
- 更新 `contracts/README.md` 版本说明。

### Stage B — 三端并行实施（`gemini-4-hydrogen-high`，`workspace: "inherit"`，目录严格互斥）
1. **`s6-worker-py`**（仅改 `apps/worker-py/**`）：
   - `storage/stores.py` + `tests/fakes.py`：新增 `ai_budget_config` 集合；
   - `ai/budget.py`：`EffectiveBudgetConfig`、`get_effective_budget_config`、动态上限与单价计费、`emergency_stop` 强拦截、`breakdown.<op>` 原子 `$inc`；
   - `ai/safety.py`、`ai/summarizer.py`、`ai/qa_engine.py`、`ai/digest_engine.py`：传入对应 `operation` 标签；
   - `bus/streams.py`：捕获瞬时 Redis `TimeoutError` / `ConnectionError`；
   - 新增/更新单元测试覆盖动态上限、单价计费、手动急停优先级、分业务 `breakdown` 与旧文档兼容、Redis 超时恢复，跑通 `pytest` 与 `cli health`。
2. **`s6-api-java`**（仅改 `apps/api-java/**`）：
   - 新增 DTO（`AdminAiBudgetConfigPayload`, `AdminAiBudgetConfigUpdateRequest`, `AdminAiEmergencyStopRequest`, `AdminAiOperationBreakdownDto`, `AdminAiDailyBillingItemDto`, `AdminAiBillingPeriodSummaryDto`, `AdminAiBillingResponse`），向后兼容扩展 `AdminOverviewResponse` 与 `AdminAiBudgetPayload`；
   - 新增 `AdminAiBillingService.java`，更新 `AdminOverviewService.java`、`AdminOpsService.java`、`AdminController.java`；
   - 补充 JUnit 5 单测（`AdminAiBillingServiceTest` + `AuthAndAdminControllerTest` 权限/路由校验），跑通 `mvn test`。
3. **`s6-web-vue`**（仅改 `apps/web/**`）：
   - 更新 `types/admin.ts`、`types/auth.ts`、`services/admin.ts`；
   - 新增 `components/admin/AiBillingTrendChart.vue` 与 `components/admin/AdminAiBillingPanel.vue`；
   - 升级 `views/AdminView.vue`（5 Tab + 总览卡 Token/急停状态与快捷跳转）；
   - 跑通 `pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build`。

### Stage C — 独立审查、全量门禁与在线联调（零慢速浏览器点测）
1. 派发 **`s6-verifier`**（`gemini-4-hydrogen-high`）核对三端字段一致性、手动急停 vs 自动熔断边界、旧文档向后兼容与质量规范，直接修复发现的问题；
2. 主会话跑完 7 项离线质量门禁；
3. 启动本地 Java API + Python Consumer，用快速 HTTP 脚本实测：
   - 普通用户访问 3 个新管理接口全返回 `40301`；
   - 管理员查询 `GET /api/v1/admin/ai-budget/billing?days=7`（含历史账单与补零）；
   - 管理员修改上限与单价 (`PUT /config`) -> 开启手动急停 (`POST /emergency-stop {enabled: true}`) -> 实测 AI 追问立即返回 `50302` 且不花 Token -> 调 `reset-circuit` 验证无法绕过手动急停 -> 恢复急停 (`enabled: false`) -> 实测 AI 追问成功且 `breakdown.ai_qa` 精确增长！
4. 恢复开发环境默认配置并沉淀 spec，等待用户确认提交与归档。

# Plan: slice17-intel-reports-share

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
构建 **P1：AI 情报研报工坊 (`/reports`) + 实测算力成本落库 (`intel_report`) + 动态 Fail-Closed 外部只读分享页 (`/share/:token`)**，实现跨事件/跨雷达一键生成 4 套业务模板长文研报、每份研报记录真实 Token/人民币算力成本（与后台 `ai_budget_daily.breakdown.intel_report` 账实一致）、在线批注/Markdown/PDF 打印交付，以及实时联查 `safety_status == "passed"` 的动态脱敏外链。

### 1. 跨语言契约与数据库模型
- **`contracts/mongodb-schema.md`（升级至 `v0.12`）& `MongoIndexInitializer.java`**：
  - `ai_budget_daily.breakdown` 新增独立科目 `intel_report`。
  - 新增 **`intel_reports`** 集合：`report_id` (`rpt_<12hex>`, unique `uk_report_id`)、`user_id`、`workspace_id`、`title`、`template_type` (`weekly_brief|competitor_watch|event_retrospective|policy_compliance`)、`source_mode` (`events|radar`)、`source_radar_id`、`source_event_ids`、`focus_note`、`executive_summary`、`sections` (`[{ heading, content, bullet_points: [{ text, cite_id, event_id }] }]`)、`key_takeaways` (`[{ text, cite_id, event_id }]`)、`citations` (`[{ cite_id, article_id, event_id, url, source_name, title, verbatim_quote }]`)、`user_notes`、`model`、`prompt_tokens`、`completion_tokens`、`total_tokens`、`cost_usd`、`cost_cny`、`created_at`、`updated_at`、`schema_version`；索引 `uk_report_id`、`idx_user_updated`。
  - 新增 **`report_shares`** 集合：`share_id` (`shr_<12hex>`, unique `uk_share_id`)、`report_id`、`user_id`、`token_prefix`、`token_hash` (SHA-256, unique `uk_token_hash`)、`passcode_required`、`passcode_hash` (可空 `salt:sha256`)、`status` (`active|revoked`)、`expires_at` (可空)、`view_count`、`last_viewed_at`、`revoked_at`、`created_at`、`schema_version`；索引 `uk_share_id`、`uk_token_hash`、`idx_report_created`。
- **`contracts/redis-streams.md`**：在 `pulse:ai_requests` 新增 RPC 事件类型 `report.generate`。
- **`contracts/openapi-skeleton.yaml`**：补齐 `/api/v1/reports*` 与 `/api/v1/public/shares/{token}*` 全部端点与 `snake_case` schema。

### 2. Python Worker (`apps/worker-py`)
- `budget.py`：`ALLOWED_OPERATIONS` 新增 `"intel_report"`；新增确定性单次费用计算 helper `compute_usage_cost(eff, prompt_tokens, completion_tokens)`，供 `record_ai_usage` 与 `report_engine` 共享，确保单份研报成本与账本完全一致。
- 新增 `ai/report_engine.py`（`IntelReportRequest`, `generate_intel_report`）：
  - 二次校验 `event_ids` 在 MongoDB 均为 `safety_status == "passed"` 且通过 `check_sensitive_text`；校验 `focus_note` 敏感词；
  - 支持 4 套业务模板（`weekly_brief`、`competitor_watch`、`event_retrospective`、`policy_compliance`），严禁投顾与旧禁词；
  - 预算熔断检查 → `complete_json` → `record_ai_usage(..., operation="intel_report")` → 代码级 `citations.py` 审计 + `has_investment_advice_signal` 防线 → 返回结构化正文、溯源 citations 及实测 `model / prompt_tokens / completion_tokens / total_tokens / cost_usd / cost_cny`。
- `bus/rpc.py`：注册 `report.generate` 路由。

### 3. Java 控制面 (`apps/api-java`)
- `AiRpcClient.java`：新增 `EVENT_REPORT_GENERATE = "report.generate"` 与 `requestIntelReport(...)`。
- `AdminAiBillingService.java`：`CANONICAL_OPERATION_LABELS` 增加 `intel_report -> "专题研报"`。
- 新增 `IntelReportDocument`、`ReportShareDocument`、Repositories、`IntelReportService`、`IntelReportController`（`@RequireAuth`）和 `PublicShareController`（无登录，IP 限流 `PUBLIC_SHARE` 60/60s）：
  - **动态 Fail-Closed 实时联查**：每次读取研报详情或公开外链均实时联查 `source_event_ids` 的 `event_clusters`/`events` 状态与动态敏感词规则；被下架/违规事件对应的 `citations` 彻底移除，关联要点即时替换为合规脱敏占位，返回 `redacted_event_count`；若全部关联事件均不可用，公开外链直接返回 `404 / 40401`。
  - 生成走 `RateLimitPolicies.REPORT_GENERATE`（5/60s）+ `EffectivePlanService` + `QuotaMetric.RADAR_DIGESTS`；Markdown 导出走 `QuotaMetric.EXPORTS`。

### 4. 前端交互 (`apps/web`)
- 路由：`App.vue` 桌面端 64px 左侧栏增加「研报」入口（移动端维持 5 Tab 规范并在头像菜单增加「研报中心」入口）；`router/index.ts` 新增 `/reports`（`requiresAuth: true`）与 `/share/:token`（公开无登录）。
- `ReportsView.vue` + `components/reports/{ReportCreateDialog,ReportShareDialog,ReportReaderPane}.vue`：归档列表、4 模板新建弹窗（选情报库事件或雷达）、真实 Token/¥ 成本徽章、在线编辑标题与批注、`CitedText`/`SourceChipStrip` 逐句溯源、Markdown 导出、专业 `@media print` PDF 打印视图、以及带口令/有效期/撤销的外链管理。
- `PublicShareView.vue`：零登录只读交付页（含口令解锁门控、合规脱敏横幅、打印 PDF 按钮、失效/撤销/全部下架的 `PhStateCard` 处理）。
- `AdminAiBillingPanel.vue`：操作拆解列表同步加入 `intel_report`（「专题研报」）。

### 5. 留待后续切片
- **留待 `slice18-unit-economics-source-metrics`（P2）**：`AdminAiBillingPanel` 单位经济与满载保底毛利率看板 + `SourcesDirectoryView` 基于 `pipeline_runs.sources_stats` 的抓取成功率/有效入簇率指标。

## 不动区与风险
- 不修改现有 `stage1_screen`/`stage2_summary`/`ai_qa`/`radar_digest` 流水线与既有事件/雷达核心逻辑。
- 风险：`PublicShareView.vue` 与 `/api/v1/public/shares/*` 绝不能受登录拦截或触发 `unauthorizedHandler`；`window.print()` 样式需遵守 `designSystemGuard.test.ts`。

## 验证方式
1. `python -m pytest apps/worker-py/tests` 与 Worker `health` 探针
2. `mvn -f apps/api-java/pom.xml test`
3. `pnpm --dir apps/web type-check && pnpm --dir apps/web exec vitest run && pnpm --dir apps/web build`
4. `docker compose -f deploy/docker-compose.yml config -q`

## 关键文件与接力
- **关键文件**：`contracts/{mongodb-schema.md,redis-streams.md,openapi-skeleton.yaml}`、`apps/worker-py/src/pulsehub_worker/ai/{budget.py,report_engine.py}`、`apps/worker-py/src/pulsehub_worker/bus/rpc.py`、`apps/api-java/.../{AiRpcClient,AdminAiBillingService,MongoIndexInitializer,IntelReportService,IntelReportController,PublicShareController}.java`、`apps/web/src/{router/index.ts,App.vue,views/ReportsView.vue,views/PublicShareView.vue,components/reports/*,components/admin/AdminAiBillingPanel.vue,services/reports.ts,types/reports.ts}`
- **决策与理由**：
  - 研报成本严格透传真实 `prompt_tokens`/`completion_tokens`/`cost_usd`/`cost_cny` 并归入 `intel_report` 独立科目（弃：估算常量或混入 `other`），确保与后台毛利看板账实一致。
  - 外链 `/share/:token` 每次读取实时联查关联事件 `safety_status == "passed"`（弃：静态盲快照），守住 Fail-Closed 不可逆下沉红线。
  - 移动端维持 5 Tab 规范，研报入口放桌面 64px 左侧栏与移动端头像菜单，并在情报库/雷达追踪台提供直达按钮。
- **下一步**：`task start slice17-intel-reports-share --large` 并以 `gemini-helium-high` 三端 Swarm 并行开发与只读验收。

## Swarm 并行编排与冻结共享契约（全量 `snake_case`）
- **文件所有权（零重叠）**：
  - `worker-17`（`gemini-helium-high`）：独占 `apps/worker-py/**`、`contracts/redis-streams.md`
  - `backend-17`（`gemini-helium-high`）：独占 `contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `frontend-17`（`gemini-helium-high`）：独占 `apps/web/**`
  - `verifier-17`（`gemini-helium-high`）：只读验收
- **冻结 RPC 契约（`pulse:ai_requests`, `event_type = "report.generate"`）**：
  - Payload: `{ "request_id", "reply_key", "user_id", "template_type", "event_ids": [...], "radar_name": null|"...", "focus_note": null|"..." }`
  - Reply `data`: `{ "title", "executive_summary", "sections": [{ "heading", "content", "bullet_points": [{ "text", "cite_id", "event_id" }] }], "key_takeaways": [{ "text", "cite_id", "event_id" }], "citations": [{ "cite_id", "article_id", "event_id", "url", "source_name", "title", "verbatim_quote" }], "source_event_ids": [...], "model", "prompt_tokens", "completion_tokens", "total_tokens", "cost_usd", "cost_cny" }`
- **冻结 REST 契约**：
  1. `GET /api/v1/reports?page=1&size=20`（`@RequireAuth`）：`{ "items": [ ReportSummaryItem ], "page", "size", "total" }`
     - `ReportSummaryItem`: `{ "report_id", "title", "template_type", "source_mode", "source_radar_id", "source_event_count", "executive_summary", "model", "total_tokens", "cost_usd", "cost_cny", "active_share_count", "created_at", "updated_at" }`
  2. `POST /api/v1/reports/generate`（`@RequireAuth`）：
     - Req: `{ "template_type": "weekly_brief|competitor_watch|event_retrospective|policy_compliance", "source_mode": "events|radar", "event_ids": [...], "radar_id": null|"...", "focus_note": null|"..." }`
     - Res: `ReportDetailResponse`
  3. `GET /api/v1/reports/{report_id}`（`@RequireAuth`）：`ReportDetailResponse`:
     `{ "report_id", "title", "template_type", "source_mode", "source_radar_id", "source_event_ids", "focus_note", "executive_summary", "sections", "key_takeaways", "citations", "user_notes", "model", "prompt_tokens", "completion_tokens", "total_tokens", "cost_usd", "cost_cny", "redacted_event_count", "redacted_notice", "created_at", "updated_at" }`
  4. `PATCH /api/v1/reports/{report_id}`（`@RequireAuth`）：Req `{ "title"?: string, "user_notes"?: string }` -> `ReportDetailResponse`
  5. `DELETE /api/v1/reports/{report_id}`（`@RequireAuth`）：删除研报并级联撤销所有活跃外链 -> `{ "deleted": true, "report_id" }`
  6. `GET /api/v1/reports/{report_id}/export?format=markdown`（`@RequireAuth`）：返回 `text/markdown; charset=utf-8` 附件（实时 Fail-Closed 过滤）
  7. `GET /api/v1/reports/{report_id}/shares`（`@RequireAuth`）：`{ "items": [{ "share_id", "report_id", "token_prefix", "passcode_required", "status", "expires_at", "view_count", "last_viewed_at", "revoked_at", "created_at" }] }`
  8. `POST /api/v1/reports/{report_id}/shares`（`@RequireAuth`）：Req `{ "expires_in_days": 7|1|30|null, "passcode": null|"..." }` -> `{ "share_token", "share_path": "/share/<token>", "item": ReportShareItem }`
  9. `DELETE /api/v1/reports/{report_id}/shares/{share_id}`（`@RequireAuth`）：撤销外链 -> `ReportShareItem`
  10. `GET /api/v1/public/shares/{token}`（公开无登录，IP 限流）：
      - 若需口令且未传：返回 `200` `{ "locked": true, "passcode_required": true, "title": null, "expires_at": "...", "report": null }`（绝不泄露标题或正文！）
      - 若无需口令：实时 Fail-Closed 校验后返回 `200` `{ "locked": false, "passcode_required": false, "expires_at": "...", "shared_at": "...", "view_count": 1, "report": PublicSharedReportDto }`（含 `redacted_event_count`, `redacted_notice`）
      - 若不存在/已撤销/已过期/全部关联事件均已下架：返回 `404 / 40401`。
  11. `POST /api/v1/public/shares/{token}/unlock`（公开无登录，IP 限流）：Req `{ "passcode": "..." }` -> 口令正确返回同上已解锁 `{ "locked": false, ..., "report": PublicSharedReportDto }`；口令错误返 `400 / 40001`。

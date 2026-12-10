# Design — Slice 6: Admin AI Token Billing, Dynamic Caps & Emergency Stop

## 1. 数据模型与契约升级（`contracts/` v1.1 -> v1.2，向后兼容）

### 1.1 MongoDB Schema（`mongodb-schema.md` -> `v0.6`，16 Collections）

1. **新增单例集合 `ai_budget_config`**（固定主键 `_id: "global"`，无需额外唯一索引）：
   ```json
   {
     "_id": "global",
     "daily_budget_usd": 5.0,
     "daily_token_limit": 2000000,
     "prompt_usd_per_1m": 0.27,
     "completion_usd_per_1m": 1.10,
     "usd_to_cny_rate": 7.20,
     "emergency_stop": false,
     "emergency_stop_reason": null,
     "updated_by": "admin@pulsehub.local",
     "updated_at": "2026-11-27T12:00:00Z",
     "schema_version": "0.6"
   }
   ```
2. **增强 `ai_budget_daily`**（向后兼容增量字段 `breakdown`）：
   - 保留原有全部字段：`day`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `budget_limit_usd`, `token_limit`, `circuit_open`, `blocked_count`, `call_count`, `updated_at`, `schema_version`。
   - 新增可选嵌套对象 `breakdown`（按业务键聚合）：
     ```json
     "breakdown": {
       "stage1_screen":  { "calls": 10, "prompt_tokens": 12000, "completion_tokens": 3000, "total_tokens": 15000, "cost_usd": 0.00654 },
       "stage2_summary": { "calls": 25, "prompt_tokens": 45000, "completion_tokens": 38000, "total_tokens": 83000, "cost_usd": 0.05395 },
       "ai_qa":          { "calls": 8,  "prompt_tokens": 9000,  "completion_tokens": 4200,  "total_tokens": 13200, "cost_usd": 0.00705 },
       "radar_digest":   { "calls": 4,  "prompt_tokens": 6000,  "completion_tokens": 3000,  "total_tokens": 9000,  "cost_usd": 0.00492 }
     }
     ```
   - 合法 `operation` 枚举白名单：`stage1_screen | stage2_summary | ai_qa | radar_digest | other`（未知值统一归一化为 `other`，防止注入非法点号键名）。

### 1.2 REST OpenAPI 增量（`openapi-skeleton.yaml` -> `v1.2.0`）

所有新增路由均位于 `@RequireAuth(roles = {"admin"})` 下，统一 `ApiResponseEnvelope` + `snake_case`：

1. **`GET /api/v1/admin/ai-budget/billing?days=7`**（`days` 范围 `1..90`，默认 `7`）：
   - 返回 `AdminAiBillingPayload`：
     - `config`: `AdminAiBudgetConfigPayload`（`daily_budget_usd`, `daily_token_limit`, `prompt_usd_per_1m`, `completion_usd_per_1m`, `usd_to_cny_rate`, `emergency_stop`, `emergency_stop_reason`, `updated_by`, `updated_at`）
     - `today`: `AdminAiDailyBillingItem`
     - `period_days`: `integer`
     - `period_summary`: `AdminAiBillingPeriodSummary`（`call_count`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `total_cost_cny`, `blocked_count`, `breakdown: AdminAiOperationBreakdownItem[]`）
     - `daily`: `AdminAiDailyBillingItem[]`（按 UTC 日期从旧到新连续补零，保证折线/柱状图不断档）
   - `AdminAiDailyBillingItem`：
     - `day`, `call_count`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `total_cost_cny`, `budget_limit_usd`, `token_limit`, `circuit_open`, `effective_blocked`, `blocked_count`, `breakdown: AdminAiOperationBreakdownItem[]`
   - `AdminAiOperationBreakdownItem`：
     - `operation`, `label`, `calls`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `cost_usd`, `cost_cny`, `share_pct`
2. **`PUT /api/v1/admin/ai-budget/config`**：
   - 请求 `AdminAiBudgetConfigUpdateRequest`：`{ daily_budget_usd, daily_token_limit, prompt_usd_per_1m, completion_usd_per_1m, usd_to_cny_rate }`
   - 校验：`daily_budget_usd` ∈ `[0.01, 10000.0]`，`daily_token_limit` ∈ `[1000, 1000000000]`，`prompt_usd_per_1m` ∈ `[0.0, 1000.0]`，`completion_usd_per_1m` ∈ `[0.0, 1000.0]`，`usd_to_cny_rate` ∈ `[1.0, 50.0]`。
   - 原子 upsert `ai_budget_config`（`_id="global"`），同时同步更新今日 `ai_budget_daily` 的 `budget_limit_usd` 与 `token_limit` 并重算今日 `circuit_open = (used_usd >= new_budget || used_tokens >= new_tokens)`（若管理员调高了上限，自动熔断立即解除；但不改动 `emergency_stop`）。
   - 返回更新后的 `AdminAiBudgetConfigPayload`。
3. **`POST /api/v1/admin/ai-budget/emergency-stop`**：
   - 请求 `AdminAiEmergencyStopRequest`：`{ enabled: boolean, reason?: string | null }`（`reason` 截断 <= 120 字符）。
   - 更新 `ai_budget_config`（`_id="global"`）的 `emergency_stop`、`emergency_stop_reason`、`updated_by`、`updated_at`。
   - 返回更新后的 `AdminAiBudgetConfigPayload`。
4. **`GET /api/v1/admin/overview`**（向后兼容增量字段）：
   - `AdminOverviewResponse` 新增：`ai_tokens_used_today`（long）、`ai_token_limit_today`（long）、`ai_emergency_stop`（boolean），且 `ai_budget_limit_usd` 优先读取 `ai_budget_config` 动态值（兜底 `ai_budget_daily` / `5.0`）。
5. **`POST /api/v1/admin/ai-budget/reset-circuit`**（保留兼容）：
   - 清除今日 `ai_budget_daily.circuit_open = false`，绝不清除手动 `emergency_stop`；`AdminAiBudgetPayload` 可选增补 `emergency_stop` 字段（保留原 4 参兼容构造器）。

---

## 2. 各层详细设计

### 2.1 Python Worker (`apps/worker-py/`)
1. **`storage/stores.py` & `tests/fakes.py`**：
   - `PulseHubStores` 新增属性 `ai_budget_config` -> `self.mongo_db["ai_budget_config"]`（`FakeStores` 同步补齐 `ai_budget_config` 内存集合）。
2. **`ai/budget.py`**：
   - 新增 `@dataclass(frozen=True) class EffectiveBudgetConfig`：
     `daily_budget_usd`, `daily_token_limit`, `prompt_usd_per_1m`, `completion_usd_per_1m`, `usd_to_cny_rate`, `emergency_stop`, `emergency_stop_reason`。
   - 新增 `get_effective_budget_config(stores, settings=None) -> EffectiveBudgetConfig`：
     - 安全读取 `getattr(stores, "ai_budget_config", None)` 的 `_id == "global"` 文档（集合不存在或查询异常时降级回退到 `WorkerSettings` 默认值，保证现有无 `ai_budget_config` 的单测和旧 FakeStores 零破坏！）。
   - `check_budget_allowed(stores, settings=None, *, now=None) -> bool`：
     - 先读取 `eff = get_effective_budget_config(stores, settings)`；
     - 若 `eff.emergency_stop` 为 `True` 或 `eff.daily_budget_usd <= 0` 或 `eff.daily_token_limit <= 0` -> 立即返回 `False`（Fail-Closed）；
     - 查今日 `ai_budget_daily`：若 `doc.circuit_open is True` 返回 `False`；若 `used_usd >= eff.daily_budget_usd` 或 `used_tokens >= eff.daily_token_limit` -> 置 `circuit_open=True` 并返回 `False`。
   - `record_budget_blocked(stores, settings=None, *, now=None, operation: str | None = None)`：
     - 使用 `eff.daily_budget_usd` / `eff.daily_token_limit`（不覆写管理员配置！）；仅在非手动急停且超限时保持/置 `circuit_open`，同时保留原 `blocked_count` 递增。
   - `record_ai_usage(stores, settings=None, *, prompt_tokens=0, completion_tokens=0, operation="other", now=None)`：
     - 归一化 `op = normalize_operation(operation)`（白名单：`stage1_screen`, `stage2_summary`, `ai_qa`, `radar_digest`, `other`）；
     - 使用 `eff.prompt_usd_per_1m` / `eff.completion_usd_per_1m` 计算 `cost_delta`；
     - 单次 `update_one(..., upsert=True)` 原子 `$inc` 顶层字段 + `breakdown.{op}.{calls, prompt_tokens, completion_tokens, total_tokens, cost_usd}`，并 `$set` `budget_limit_usd = eff.daily_budget_usd`, `token_limit = eff.daily_token_limit`, `updated_at`, `schema_version="0.6"`；
     - 复读文档并与 `eff` 上限对比，超限时置 `circuit_open=True`。
   - `BudgetGuard.record_usage(..., operation: str = "other")` 透传 `operation`。
3. **4 处 LLM 调用点打标**：
   - `ai/safety.py` -> `operation="stage1_screen"`
   - `ai/summarizer.py` -> `operation="stage2_summary"`
   - `ai/qa_engine.py` -> `operation="ai_qa"`
   - `ai/digest_engine.py` -> `operation="radar_digest"`
4. **Redis 断线韧性加固 (`bus/streams.py`)**：
   - `_fetch_stream_batch` 中除 `"NOGROUP"` 外，捕获 `redis.exceptions.TimeoutError` 与 `redis.exceptions.ConnectionError`（仅日志警告并返回 `[]`，让外层循环休眠重试，不再直接崩溃退出进程）。

### 2.2 Java Control Plane (`apps/api-java/`)
- 严守 `.trellis/spec/backend/quality-guidelines.md`（禁止 `@ConditionalOnBean`/`@ConditionalOnMissingBean`、对 `ai_budget_daily` / `ai_budget_config` 继续使用 `MongoTemplate` + `org.bson.Document` 安全读取，避免 primitive record 投影崩溃）。
- 新增独立服务 **`AdminAiBillingService.java`**（单一职责深模块，保持 `AdminOpsService` 精简）：
  - `getConfig()`：读取 `ai_budget_config` `_id="global"`，缺失时返回代码默认值（`5.0`, `2_000_000`, `0.27`, `1.10`, `7.20`, `false`）。
  - `getBilling(int days)`：
    - 校验 `days` 限制 `1..90`；
    - 批量查询 `[todayUtc - (days - 1), todayUtc]` 区间内的 `ai_budget_daily` 文档（单次 MongoDB 查询）；
    - 按 UTC 连续日期补零生成 `daily` 列表，累加 `period_summary` 与 4+1 类 `breakdown`（带中文标签：`Stage-1 合规审校`、`Stage-2 事件综述`、`库内 AI 追问`、`雷达阶段综述`、`其他` 及占比 `share_pct`）；
    - 用当前 `usd_to_cny_rate` 折算展示字段 `total_cost_cny` / `cost_cny`。
  - `updateConfig(AuthenticatedUser admin, AdminAiBudgetConfigUpdateRequest req)`：
    - 参数合法性校验（非法范围抛 `ApiException` `40001`）；
    - Upsert `ai_budget_config`（`_id="global"`）；
    - 同步今日 `ai_budget_daily`（若存在文档则更新 `budget_limit_usd` / `token_limit` 并按当前用量重算 `circuit_open`；若不存在则无需造假用量）。
  - `setEmergencyStop(AuthenticatedUser admin, AdminAiEmergencyStopRequest req)`：
    - Upsert `ai_budget_config`（`_id="global"`）设置 `emergency_stop`、`emergency_stop_reason`、`updated_by`、`updated_at`。
- 更新 `AdminController.java` 注册 3 个新路由；更新 `AdminOverviewService.java` 读取 `ai_budget_config` 补充 `ai_tokens_used_today`、`ai_token_limit_today`、`ai_emergency_stop`；更新 `AdminOpsService.resetAiBudgetCircuit()` 读取 `emergency_stop` 状态返回（且不清除手动急停）。

### 2.3 Vue 3 Web (`apps/web/`)
- 严守 `.trellis/spec/frontend/design-system.md`（浅色系 `#F8F9FA`/`#FFFFFF`/`#1F7A8C`，克制专业仪表盘质感，零霓虹发光，`min-w-0` 防溢出）。
- 新增类型 `types/admin.ts`（`AdminAiBudgetConfigPayload`, `AdminAiOperationBreakdownItem`, `AdminAiDailyBillingItem`, `AdminAiBillingPeriodSummary`, `AdminAiBillingPayload`, `AdminAiBudgetConfigUpdateRequest`, `AdminAiEmergencyStopRequest`）与 API 方法 `services/admin.ts`（`fetchAdminAiBilling`, `updateAdminAiBudgetConfig`, `setAdminAiEmergencyStop`）。
- 新增组件 **`components/admin/AiBillingTrendChart.vue`**：
  - 复用已安装的 `echarts/core`（按需引入 `BarChart`, `LineChart`, `GridComponent`, `TooltipComponent`, `LegendComponent`, `CanvasRenderer`），双轴展示每日 Token 消耗（柱状，青色 `#1F7A8C`）与每日费用 USD（折线，琥珀 `#D97706`），适配浅色/深色主题与窗口 resize。
- 新增组件 **`components/admin/AdminAiBillingPanel.vue`**：
  1. **状态与急停控制卡**：展示今日 Token 进度条、今日费用进度条（`$x.xxxx ≈ ¥x.xx`）、状态徽章（`运行正常` / `自动超限熔断` / `手动急停中`）；提供**一键急停 / 恢复 AI 服务**（含可选原因输入框）与「解除自动熔断」按钮；
  2. **在线限额与计费单价配置表单**：每日 Token 上限、每日费用上限（USD）、输入单价（USD/1M）、输出单价（USD/1M）、参考汇率（CNY/USD），保存后实时回显并带成功/错误提示；
  3. **分业务消耗拆解**：展示选定周期（或今日切换）内 `Stage-1 合规审校`、`Stage-2 事件综述`、`库内 AI 追问`、`雷达阶段综述` 的调用数、输入/输出 Token、估算费用与占比进度条；
  4. **7 天 / 30 天趋势图 + 每日账单明细表**：含周期切换胶囊（`近 7 天` / `近 30 天`）、`AiBillingTrendChart` 与结构化表格（日期、调用次数、输入 Token、输出 Token、总 Token、费用 USD / 折合 CNY、拦截数、状态）+ 顶部/底部合计行。
- 升级 **`views/AdminView.vue`**：
  - 顶部 Tab 栏升级为 5 项：`总览与安全` | `AI 计费与上限` | `信源矩阵` | `流水线审计` | `死信队列`；
  - 「总览与安全」里的 AI 预算卡同步展示今日 Token 消耗进度、手动急停状态，并增加「管理计费与上限 →」快捷跳转按钮。

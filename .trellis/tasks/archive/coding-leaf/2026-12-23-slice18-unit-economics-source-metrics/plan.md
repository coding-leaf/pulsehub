# Plan: slice18-unit-economics-source-metrics

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
构建 **P2：后台单位经济与满载毛利看板 + 信源目录真实抓取/入簇质量指标 + 生产反代超时对齐**，用系统真实账本与流水线统计数据闭环证明 PulseHub 的商业经济可行性与信源采集质量。

### 1. 跨语言契约与反代配置
- **`contracts/openapi-skeleton.yaml`**：
  - 扩展 `AdminAiBillingResponse` 新增 `unit_economics` 对象（`pro_monthly_price_cny`, `active_pro_users`, `total_reference_revenue_cny`, `total_ai_cost_cny`, `net_margin_cny`, `cost_basis`, `operation_unit_costs[]`, `pro_stress_test`）。
  - 扩展 `SourceDirectoryItem` 新增 7 日真实质量指标字段（`run_count_7d`, `fetch_success_rate_7d`, `effective_cluster_rate_7d`, `inserted_articles_7d`）。
- **`deploy/nginx/default.conf`**：将 `/api/` 的 `proxy_read_timeout` 升级至 `120s`（覆盖 `slice17` 研报生成 90s AI RPC 超时，防止生产 504）。

### 2. 后端聚合核算（`apps/api-java`）
- **`AdminAiBillingService.java`**：
  - 在 `getBilling(int days)` 汇总周期 `breakdown` 得出 5 项核心操作（`ai_qa`, `radar_digest`, `intel_report`, `stage1_screen`, `stage2_summary`）的单次均摊 Token 与均摊美元/人民币成本（`calls == 0` 时返回 `0.0`，不伪造样本）。
  - 联查 `users`（统计实时有效 Pro 用户数：`plan_tier == "pro" && (plan_expires_at == null || plan_expires_at > now)`）与 `plan_orders`（周期内 `reference_price_cny` 汇总），计算 `net_margin_cny`。
  - 基于 `PulseHubProperties.quotas().pro()` 真实配额上限计算 `pro_stress_test`：分别输出「典型重度 Pro（月 150 追问 + 30 简报 + 8 研报）」与「100% 极端满载（30 天打满日配额）」月度算力成本及保底毛利率，并显式标注 `cost_basis`（`"observed"` 实测样本 vs `"theoretical_baseline"` 零样本理论基线）。
- **`DiscoveryService.java` & `SourceDirectoryResponse.java`**：
  - 在 `getSourceDirectory` 中通过 `Document` 部分投影聚合近 7 天 `pipeline_runs.sources_stats`（按 `source_id` 算 `run_count_7d`、`fetch_success_rate_7d` 百分比与 `inserted_articles_7d`）和近 7 天 `raw_articles`（`safety_status == "passed" && cluster_id != null` 占比得 `effective_cluster_rate_7d` 百分比）；无样本时返回 `null`（严禁虚构 100%）。
  - 保留 `SourceDirectoryItem` 原有 8 参构造器重载，兼容既有单测。

### 3. 前端可视化（`apps/web`）
- **`components/admin/AdminUnitEconomicsCard.vue`** + 挂入 `AdminAiBillingPanel.vue`：
  - 展示有效 Pro 席位、周期参考营收、AI 算力总成本、净毛利 4 枚 KPI 卡片（`.ph-tabular`）；
  - 展示按业务操作拆解的实测单次成本表；
  - 展示 Pro（¥29/月）典型重度与极端满载保底毛利率对比卡片，明确标示数据口径（实测样本 / 理论基线）。
- **`views/SourcesDirectoryView.vue`** & `types/discovery.ts`：
  - 展示「7日抓取成功率」与「有效入簇率」两项指标（`null` 优雅显示 `—`，`.ph-tabular`），支持按「默认 / 7日事件数 / 抓取成功率 / 有效入簇率」排序。

### 4. 留待后续切片
- 无（本片为 P0-A → P0-B → P1 → P2 路线图最终功能切片，验收归档后直接进入 Docker Compose 本地构建部署与服务健康实测）。

## 不动区与风险
- 不修改 `apps/worker-py/**` 及既有采集/审核逻辑。
- 风险：`AdminAiBillingService` 新增 `PulseHubProperties` 依赖须通过 `ObjectProvider` 或兼容构造器注入，避免破坏既有 `AdminAiBillingServiceTest`；`DiscoveryService` 聚合投影必须映射到 `org.bson.Document`（严禁部分投影进含基本类型的 Java `record`）。

## 验证方式
1. `mvn -f apps/api-java/pom.xml test`（含单位经济均价/毛利率/冷启动基线、以及 `DiscoveryService` 抓取成功率与入簇率单测）
2. `pnpm --dir apps/web type-check && pnpm --dir apps/web exec vitest run && pnpm --dir apps/web build`
3. `docker compose -f deploy/docker-compose.yml config -q`

## 关键文件与接力
- **关键文件**：`contracts/openapi-skeleton.yaml`、`deploy/nginx/default.conf`、`apps/api-java/.../service/AdminAiBillingService.java`、`.../api/dto/AdminAiBillingResponse.java`、`.../api/dto/AdminAiUnitEconomicsDto.java`、`.../service/DiscoveryService.java`、`.../api/dto/SourceDirectoryResponse.java`、`apps/web/src/components/admin/AdminUnitEconomicsCard.vue`、`apps/web/src/components/admin/AdminAiBillingPanel.vue`、`apps/web/src/views/SourcesDirectoryView.vue`、`apps/web/src/types/{admin.ts,discovery.ts}`
- **决策与理由**：
  - 明确区分 `cost_basis: "observed"` 与 `"theoretical_baseline"`，且信源无近 7 日样本时返回 `null` 显示 `—`，杜绝任何伪造数据。
  - 将 Nginx `/api/` 超时从 60s 调至 120s，与 `slice17` 90s 研报 RPC 对齐。
- **下一步**：执行 `task start slice18-unit-economics-source-metrics` 并以 `gemini-helium-high` Swarm 完成实现与只读验收。

## Swarm 并行编排与冻结共享契约（全量 `snake_case`）
- **`backend-18`**（`gemini-helium-high`）：独占 `contracts/openapi-skeleton.yaml`、`deploy/nginx/default.conf`、`apps/api-java/**`
- **`frontend-18`**（`gemini-helium-high`）：独占 `apps/web/**`
- **`verifier-18`**（`gemini-helium-high`）：只读验收
- **冻结 JSON 扩展**：
  1. `AdminAiBillingResponse.unit_economics`:
     ```json
     {
       "period_days": 7,
       "pro_monthly_price_cny": 29.0,
       "active_pro_users": 3,
       "total_reference_revenue_cny": 87.0,
       "total_ai_cost_cny": 1.25,
       "net_margin_cny": 85.75,
       "cost_basis": "observed",
       "operation_unit_costs": [
         { "operation": "ai_qa", "label": "AI 追问", "calls": 10, "avg_tokens_per_call": 1800, "avg_cost_usd_per_call": 0.0008, "avg_cost_cny_per_call": 0.0058 }
       ],
       "pro_stress_test": {
         "pro_monthly_price_cny": 29.0,
         "daily_ai_qa_limit": 200,
         "daily_radar_digest_limit": 100,
         "qa_unit_cost_cny": 0.0058,
         "digest_unit_cost_cny": 0.0092,
         "report_unit_cost_cny": 0.0185,
         "typical_monthly_cost_cny": 1.294,
         "typical_gross_margin_pct": 95.54,
         "full_load_monthly_cost_cny": 62.4,
         "full_load_gross_margin_pct": -115.17
       }
     }
     ```
  2. `SourceDirectoryItem` 新增可选/可空字段：`run_count_7d: number`, `fetch_success_rate_7d: number | null`（0..100）, `effective_cluster_rate_7d: number | null`（0..100）, `inserted_articles_7d: number`。

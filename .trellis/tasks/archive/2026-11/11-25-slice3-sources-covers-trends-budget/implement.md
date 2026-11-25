# Slice 3 Implementation & Swarm Execution Plan

## 1. 推荐执行编排：先契约 `v0.4` → 3-Worker 并行 Swarm（`gemini-4-hydrogen-high`）→ 独立 `s3-verifier` → 实抓联调 & 浏览器验收

### Stage A：契约冻结（主协调器）
- 更新 `contracts/README.md`、`contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`contracts/fixtures/event_detail_sample.json` 至 `v0.4`。

### Stage B：三端互斥目录并行 Swarm（`workspace: "inherit"`，模型 `gemini-4-hydrogen-high`）
| Worker | 目录边界 | 核心交付 |
| :--- | :--- | :--- |
| **`s3-worker-py`** | `apps/worker-py/**` | 26+ 实测白名单信源 + 按源熔断器 + 代理直连回退 + 单源限额；`pipeline/cover_image.py`（RSS/JSON/Stage-2 `og:image` + SSRF 防护）；`heat_timeseries` 原生 Time-Series 与 `pipeline/trends.py`（零 LLM 突发热词与 7d 序列写 Redis）；`ai/budget.py`（`ai_budget_daily` 原子熔断器接入 Stage-1/2）；完整离线 `pytest`。 |
| **`s3-api-java`** | `apps/api-java/**` | `cover_image_url` 全链路透传；`TrendController` & `TrendQueryService`（`/api/v1/trends/overview` Redis 优先 + MongoDB 安全回退、`/api/v1/events/{id}/trend` Fail-Closed 404）；`AdminOverviewService` 补充 AI 预算与信源熔断指标；严格遵守无 `@ConditionalOnBean` 规范；完整 `mvn test`。 |
| **`s3-web-ui`** | `apps/web/**` | `SafeCoverImage.vue`（`no-referrer` + 零裂图降级）；`TrendSparklineChart.vue`（ECharts 浅/深色自适应）；`PlazaView.vue` 图文新闻卡片 + 宽屏右侧「热点脉搏」/分屏热词条联动筛选；`EventDetailView.vue` 可选题图与热度演变曲线；`AdminView.vue` AI 预算与信源概览；`type-check` & `build` 全绿。 |

### Stage C：独立交叉审查 (`s3-verifier`，模型 `gemini-4-hydrogen-high`)
- 审查全量跨端契约、`cover_image_url` SSRF 防护、趋势/预算 Fail-Closed、Java Spring 自动装配规范、前端零裂图与浅色设计系统合规。

### Stage D：全栈门禁 + 真实 26+ 信源抓取联调 + 浏览器双视口视觉验收
- 6 项离线门禁全绿；
- `worker-py init-db`（补种 26 家源 + `heat_timeseries`）→ `worker-py run-once` 真实抓取一轮（验证 5 个频道全量进数、封面图覆盖、`heat_timeseries` 与 `ai_budget_daily` 真实落库）；
- 重启 `api-java` 与 `worker-py consume`，验证 `GET /api/v1/trends/overview` 与带封面图的 `GET /api/v1/events`；
- 浏览器子代理实测 `960x900` 与 `1440x900` 广场图文卡、热词点击筛选、ECharts 浅/深色渲染与零裂图。

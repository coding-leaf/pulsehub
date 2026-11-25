# Implementation Plan — Slice 5

## 执行顺序与并行切分（推荐：Native Swarm）

### Stage A — Contracts 冻结（先串行完成，确保跨层字段 100% 对齐）
- 更新 `contracts/mongodb-schema.md`（v0.5）、`contracts/redis-streams.md`（v1.1）、`contracts/openapi-skeleton.yaml`（v1.1.0）、`contracts/README.md`；
- 新增 `contracts/fixtures/stream_ai_request.json` 与 `contracts/fixtures/qa_answer_sample.json`。

### Stage B — 三端并行开发（3 个独立 share/inherit Worker 并发）
1. **Worker 1 (`s5-worker-py`, `workspace: "share"`) — Python Worker**：
   - `connectors/fetcher.py` + `storage/stores.py`：`qstheory_html` 适配器与 `STARTER_SOURCES` 新增 `qstheory`（`policy_macro`）；
   - `storage/stores.py`：`QdrantStore.search_passed_articles(...)` 与 MongoDB `radar_digests` / `qa_logs` 读写辅助；
   - `ai/citations.py`（或从 `summarizer.py` 抽取共享 helper）+ `ai/qa_engine.py` + `ai/digest_engine.py`；
   - `bus/streams.py` + `cli.py`：`pulse:ai_requests`（`cg-worker-ai`）独立守护消费线程与 Redis RPC 回复；
   - 补充 `apps/worker-py/tests/` 单元测试（覆盖 `qstheory_html` 解析、Qdrant+Mongo 双重 Fail-Closed 追问、语料不足短路、雷达阶段综述与 AI RPC 线程分发）。
2. **Worker 2 (`s5-api-java`, `workspace: "share"`) — Java Control Plane**：
   - `domain/RadarRuleDocument.java`、`RadarDigestDocument.java`、`QaLogDocument.java` 与 `MongoIndexInitializer.java`；
   - `quota/QuotaMetric.java`、`config/PulseHubProperties.java`、`ratelimit/RateLimitPolicies.java`；
   - `messaging/StreamTopics.java` + `messaging/AiRpcClient.java`；
   - `service/RadarWorkspaceService.java` + `api/RadarController.java`（`/from-event/{eventId}`、`/{radarId}/workspace`、`/{radarId}/mark-viewed`、`/{radarId}/digest`、列表未读/综述摘要增强）；
   - `service/QaService.java` + `api/QaController.java`（`POST /api/v1/qa/ask`）；
   - 补充 `apps/api-java/src/test/` 单元测试（覆盖一键追踪幂等、未读增量与 Fail-Closed 过滤、综述缓存不扣配额、AI Q&A 权限/配额/RPC 映射）。
3. **Worker 3 (`s5-web-vue`, `workspace: "share"`) — Vue 3 Web**：
   - `services/radars.ts`、`services/qa.ts`、`types/api.ts`（与 OpenAPI v1.1 对齐）；
   - `components/QaAskPanel.vue`；
   - `views/RadarWorkspaceView.vue` + `router/index.ts` + `App.vue`（`matchPrefix: '/radars'`）；
   - 升级 `views/RadarsView.vue`、`views/EventDetailView.vue`、`views/PlazaView.vue`（一键追踪、未读徽标、阶段综述卡、三处库内追问入口）；
   - 验证 `pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build` 全绿。

### Stage C — 合并、独立审查与快速端到端实测
1. 将三个 `share` 分支合并回主工作区；
2. 派发 Verifier (`s5-verifier`) 检查跨层契约一致性、Fail-Closed 门禁、合规词红线与单测覆盖；
3. 主会话跑完 7 项离线质量门禁；
4. 重启本地 Java API 与 Python Consumer 守护进程，**用快速脚本/HTTP 实测（不走慢速人工浏览器点击）**验证：
   - 单源抓取 `qstheory` 入库真实文章；
   - 一键追踪事件 -> 雷达工作台进展流与未读数 -> 标记已阅 -> 生成真实 AI 阶段综述；
   - 事件级 / 雷达级 / 全局级 `POST /api/v1/qa/ask` 真实带引文回答 + 语料不足拒答；
5. 更新 `.trellis/spec/` 沉淀经验，等待用户确认提交与归档。

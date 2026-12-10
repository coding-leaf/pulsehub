# Research: PulseHub Product Closed-Loop Automation Audit

- **Query**: Read-only audit of 4 product closed-loop extension points (`scheduler`, `qa_logs` history, scheduled radar digests + user-side failed notification retry, Plaza onboarding + `README.md`) and `contracts/` baseline.
- **Scope**: `apps/worker-py`, `apps/api-java`, `apps/web`, `deploy/`, `contracts/`, `README.md`
- **Date**: 2026-12-10

---

## 1. 后台自动采集与调度（`scheduler`）

### 现状核实
- **实现位置**：无独立 `scheduler.py` 模块，调度逻辑直接位于 `apps/worker-py/src/pulsehub_worker/cli.py`：
  - CLI 子命令 `run-scheduler`（`cli.py:63-78, 215-221`），支持 `--interval <float>` 与 `--max-runs <int>`。
  - 循环实现 `_run_scheduler_loop(stores, settings, *, interval_seconds=None, max_runs=None) -> int`（`cli.py:226-303`）：
    1. 启动时调用一次 `stores.ensure_indexes_and_seeds()`（`cli.py:238`）。
    2. 注册 `SIGINT`/`SIGTERM` 信号处理到 `stop_event`（`cli.py:249-256`）。
    3. 循环调用 `run_pipeline_once(stores, settings, trigger="scheduled", embedder=embedder, llm=llm)`（`cli.py:266-272`），异常捕获计入 `failures` 并继续，通过 `stop_event.wait(timeout=eff_interval)` 休眠（`cli.py:286-287`）。
- **轮询间隔配置**：
  - `WorkerSettings.worker_poll_interval_seconds`（`apps/worker-py/src/pulsehub_worker/config.py:34-37`），环境变量 `WORKER_POLL_INTERVAL_SECONDS`，默认值 `300`（秒）；CLI `--interval` 优先覆盖。
- **进程拓扑与 Docker Compose 现状**：
  - `consume`（`cli.py:139-213`）消费 Redis Streams（主线程 `consume_worker_streams`，守护线程 `consume_ai_requests_forever`），**不执行**定时采集。
  - `deploy/docker-compose.yml:1-60` 仅编排基础设施（`mongo`、`redis`、`qdrant`），**未包含** `worker-consumer` 或 `worker-scheduler`。
  - `deploy/docker-compose.prod.yml:121-165` 将 `worker-consumer`（`init-db && consume`）与 `worker-scheduler`（`run-scheduler`）拆分为两个独立容器；两者可并存运行（`worker-scheduler` 独立进程/容器，通过 Mongo/Redis/Qdrant 协同）。
- **现有测试模式**：
  - `apps/worker-py/tests/test_ops_commands.py:450, 461` 通过 `main(["run-scheduler", "--max-runs", "1", "--interval", "0"])` 进行完全离线单测。

---

## 2. AI 问答历史记录（`qa_logs`）

### 现状核实
- **Python 写入字段**：`apps/worker-py/src/pulsehub_worker/ai/qa_engine.py:291-323` (`_persist_and_build_reply`) 调用 `stores.mongo_store.insert_qa_log({...})`（`apps/worker-py/src/pulsehub_worker/storage/stores.py:810`），写入集合 `qa_logs` 的精确字段：
  - `qa_id` (`str`, `"qa_" + uuid4().hex[:12]`)
  - `user_id` (`str`)
  - `scope_type` (`"global" | "channel" | "event" | "radar"`)
  - `scope_id` (`str | None`)
  - `question` (`str`)
  - `answer` (`str`)
  - `key_points` (`list[{"text": str, "cite_id": str | None}]`)
  - `citations` (`list[dict]` — `cite_id`, `article_id`, `url`, `source_name`, `title`, `verbatim_quote`, `event_id?`)
  - `insufficient_evidence` (`bool`)
  - `safety_status` (`"passed" | "refused"`)
  - `model` (`str | None`)
  - `latency_ms` (`int`)
  - `created_at` (`datetime`, UTC)
  - `schema_version` (`"0.5"`)
- **索引现状**：`stores.py:778-788` 与 `MongoIndexInitializer.java:152-161` 均已创建：
  - `uk_qa_id` (`qa_id: 1`, unique)
  - `idx_user_created` (`user_id: 1, created_at: -1`)
  - `ttl_created_at` (`created_at: 1`, 30 天过期)
- **Java 现状与缺口**：
  - `QaLogDocument`（`apps/api-java/src/main/java/com/pulsehub/api/domain/QaLogDocument.java:13-37`）已完整映射上述 14 个 BSON 字段 + `@Id String id`。
  - **缺口**：`QaLogRepository` **不存在**；`QaController`（`apps/api-java/.../api/QaController.java:20-39`）仅有 `POST /api/v1/qa/ask`；`QaService`（`apps/api-java/.../service/QaService.java:28-171`）仅有 `ask(AuthenticatedUser, QaAskRequest)`，无历史查询接口。
  - **测试模式**：`QaServiceTest.java:33-137` 使用 Mockito mock 仓库与 `AiRpcClient` 进行离线单测。
- **前端现状与缺口**：
  - `apps/web/src/components/QaAskPanel.vue:46, 147, 192-200` 仅维护单个 `result: Ref<QaAskPayload | null>`，每次提交覆盖当前结果，且在 `[props.scopeType, props.scopeId]` 变更时直接重置 `result.value = null`。
  - `apps/web/src/services/qa.ts:4-13` 仅导出 `askInCorpusQa(payload: QaAskRequest): Promise<QaAskPayload>`，无历史列表加载方法。
  - `apps/web/src/types/qa.ts:18-29` 已定义 `QaAskPayload`，可直接复用于历史项展示与切换。

---

## 3. 定时主题简报 & 用户侧失败通知重试

### 3.1 定时主题简报（Scheduled Radar Digest）
- **数据模型与 DTO 现状**：
  - `RadarRuleDocument`（`apps/api-java/.../domain/RadarRuleDocument.java:15-35`）含 `latestDigest`（`RadarDigestSnapshot`），**尚无**定时简报开关与时间字段（如 `digest_schedule_enabled`、`digest_schedule_time`）。
  - `RadarUpsertRequest.java:10-18`、`RadarPatchRequest.java:9-17`、`RadarResponse.java:10-51` 均无定时简报配置字段。
- **简报生成与调度现状**：
  - 手动触发：`RadarController.generateDigest`（`POST /api/v1/radars/{radarId}/digest`，`RadarController.java:82-91`）调用 `RadarWorkspaceService.generateDigest(AuthenticatedUser, String, boolean)`（`RadarWorkspaceService.java:377-406`），通过 `aiRpcClient.requestRadarDigest(...)` 生成并更新 `radar_digests` 与 `radar_rules.latest_digest`。
  - 前端：`RadarWorkspaceView.vue:476-480` 仅提供手动“更新主题简报”按钮。
  - **缺口**：Java 端目前仅 `RadarMatchesStreamPoller` 与 `SummaryCompletedStreamPoller` 使用 `@Scheduled`，**无**定时主题简报调度器。
- **可复用推送能力**：
  - `NotificationChannelRepository`（`NotificationChannelRepository.java:11-20`）提供 `findByUserIdAndEnabledTrueOrderByCreatedAtAsc(String userId)`。
  - `RadarMatchDeliveryService`（`RadarMatchDeliveryService.java:55-56, 229-247`）与 `NotificationChannelService` 已注入 `MailSender`（`SmtpMailSender` / `DevLogMailSender`）与 `WebhookClient`（支持 `feishu` / `dingtalk` / `wecom` / `webhook`），可直接复用或抽公共投递逻辑用于简报推送（需注意去重幂等键如 `digest:{radarId}:{yyyy-MM-dd}:{channelType}:{channelConfigId}` 及 `Asia/Shanghai` 08:00 默认调度窗口）。

### 3.2 用户侧失败通知重试（Failed Delivery Retry）
- **`DeliveryLogDocument` 与状态现状**：
  - `DeliveryLogDocument`（`apps/api-java/.../domain/DeliveryLogDocument.java:14-35`）字段：`deliveryId`, `idempotencyKey`, `userId`, `radarId`, `radarName`, `eventId`, `eventTitle`, `eventSummaryLead`, `channelKey`, `channelType`, `matchScore`, `matchedTerms`, `status`, `readAt`, `attemptCount`, `errorMessage`, `sentAt`, `createdAt`, `schemaVersion`。
  - **注意**：`DeliveryLogDocument` **未存储** `channel_config_id`（仅在 `idempotencyKey` 末尾拼接 `":" + channel.channelType() + ":" + channel.channelConfigId()`，`RadarMatchDeliveryService.java:158-160`）。
  - 当前 `status` 实际写入值：`"queued"`、`"sent"`、`"failed"`、`"skipped"`（`RadarMatchDeliveryService.java:188, 213, 221, 251, 281`）；`"retrying"` 尚未在代码或 schema 中使用。
- **查询与展示缺口**：
  - `NotificationInboxService.listNotifications`（`NotificationInboxService.java:82-93`）硬编码 `Criteria.where("channel_type").is("in_app")`，导致外部渠道（`email` / `feishu` / `dingtalk` / `wecom` / `webhook`）的 `failed` 记录**无法**被 `GET /api/v1/notifications` 查出。
  - `NotificationItemResponse`（`NotificationItemResponse.java:10-24`）缺少 `channel_type`、`attempt_count`、`error_message`。
  - `NotificationController`（`NotificationController.java:24-61`）无重试端点；`NotificationsView.vue:560-635` 仅渲染站内收件箱卡片（无失败状态徽章、错误信息或重试按钮）。
- **安全重试设计要点**：
  - Ownership：`deliveryLogRepository.findByDeliveryIdAndUserId(deliveryId, user.userId())`；
  - 状态守卫：仅允许 `status == "failed"`（且 `channel_type != "in_app"`），原子 CAS 更新（`status: "failed" -> "retrying"` 或单次并发锁）防并发连点；
  - 限流 & 配额：`RateLimitPolicies` 限流 + 最大重试次数上限（如 `attempt_count < 3`）+ 重新投递前重查 `EventRepository` `safety_status == "passed"`（Fail-Closed）与目标 `NotificationChannelDocument` 启用状态及解密。
  - 测试参考：`NotificationAndDeliveryTest.java:46-380` 使用 Mockito + `HttpClient` mock 进行离线单测。

---

## 4. 新手引导 & `README.md`

- **`PlazaView.vue` 顶部结构**：
  - `apps/web/src/views/PlazaView.vue:367-420` 根容器为 `div.mx-auto.min-w-0.max-w-[1140px].space-y-8`，紧接居中 Hero 区块（`section.mx-auto.max-w-[740px].space-y-5.pt-2.text-center.sm:pt-4`），包含标题与 `检索事件 / AI 问答` mode tablist。
  - 适合在 Hero 上方或 Hero 与频道筛选条之间插入可关闭的轻量导览卡片（如 `localStorage` 持久化关闭状态）。
- **`README.md` 现状与差距**：
  - `README.md:1-82` 仍停留在 **Phase 0 骨架基线**描述（第 43 行“Phase 0 骨架基线”、第 82 行“当前仓库处于 Phase 0”，契约写 `v0.1-draft`），未涵盖 Slice 1–9 已落地的：28+ 信源、AI 摘要/追问/阶段综述、个人雷达追踪台、多渠道通知与个人 RSS、邮箱 OTP 与账号安全、`/admin` 运维与 AI Token 动态计费、`worker-consumer` / `worker-scheduler` 运行命令与生产 Compose 部署指引。

---

## 5. Contracts 基线

- **`contracts/openapi-skeleton.yaml`**：当前版本 `1.3.1`（`openapi-skeleton.yaml:4`），覆盖 Slice 1–8（`Health`, `Channels`, `Events`, `Trends`, `Auth`, `Radars`, `QA`, `Notifications`, `Admin`）。需为以下新增/扩展端点同步更新契约：`GET /api/v1/qa/history`、雷达定时简报字段（`RadarCreateRequest`/`PatchRequest`/`Response`）、通知失败列表/字段与 `POST /api/v1/notifications/{deliveryId}/retry`。
- **`contracts/mongodb-schema.md`**：当前版本 `v0.7`（`mongodb-schema.md:1-5`），记录 16 个集合。需同步增补：`radar_rules` 定时简报字段（`digest_schedule_enabled`, `digest_schedule_time`, `last_scheduled_digest_at` 等）及调度查询索引、`delivery_logs` 可选 `channel_config_id` 与 `retrying` 状态（若引入）。

---

## Files Found

| Path | Role |
| :--- | :--- |
| `apps/worker-py/src/pulsehub_worker/cli.py` | Worker CLI & `_run_scheduler_loop` (`run-scheduler`) |
| `apps/worker-py/src/pulsehub_worker/config.py` | `WorkerSettings.worker_poll_interval_seconds` (default 300s) |
| `deploy/docker-compose.yml` | Local infra-only compose (Mongo/Redis/Qdrant) |
| `deploy/docker-compose.prod.yml` | Prod compose with separate `worker-consumer` & `worker-scheduler` |
| `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py` | Writes `qa_logs` via `insert_qa_log` |
| `apps/api-java/src/main/java/com/pulsehub/api/domain/QaLogDocument.java` | `qa_logs` Java record mapping |
| `apps/api-java/src/main/java/com/pulsehub/api/api/QaController.java` | `/api/v1/qa/ask` endpoint (no history yet) |
| `apps/api-java/src/main/java/com/pulsehub/api/service/QaService.java` | `QaService.ask` (no history query yet) |
| `apps/web/src/components/QaAskPanel.vue` | Single-result Q&A UI, resets on scope change |
| `apps/web/src/services/qa.ts` | `askInCorpusQa` API client |
| `apps/api-java/src/main/java/com/pulsehub/api/domain/RadarRuleDocument.java` | `radar_rules` record (no schedule fields yet) |
| `apps/api-java/src/main/java/com/pulsehub/api/api/RadarController.java` | Radar CRUD & manual `POST /{radarId}/digest` |
| `apps/api-java/src/main/java/com/pulsehub/api/service/RadarWorkspaceService.java` | `generateDigest` & `resolvePassedRadarEventIds` |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/RadarMatchDeliveryService.java` | Multi-channel delivery (`in_app`/`email`/webhook) & `delivery_logs` |
| `apps/api-java/src/main/java/com/pulsehub/api/domain/DeliveryLogDocument.java` | `delivery_logs` record (`status`: `queued`/`sent`/`failed`/`skipped`) |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/NotificationInboxService.java` | Filters `channel_type=in_app` only |
| `apps/api-java/src/main/java/com/pulsehub/api/api/NotificationController.java` | `/api/v1/notifications` endpoints |
| `apps/web/src/views/NotificationsView.vue` | In-app inbox & channels UI |
| `apps/web/src/views/RadarWorkspaceView.vue` | Radar workspace & manual digest trigger |
| `apps/web/src/views/PlazaView.vue` | Public plaza top hero structure |
| `README.md` | Outdated Phase 0 documentation |
| `contracts/openapi-skeleton.yaml` | OpenAPI `1.3.1` baseline |
| `contracts/mongodb-schema.md` | MongoDB `v0.7` schema baseline |

---

## Relevant `.trellis/spec/` Files (Candidate List)

- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/frontend/quality-guidelines.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`
- `.trellis/spec/guides/code-reuse-thinking-guide.md`

---

## Caveats / Open Questions

1. **Scheduled Digest Timezone & Deduplication**: Default 08:00 Beijing Time (`Asia/Shanghai`) requires explicit timezone handling in Java `@Scheduled` (e.g. fixed-delay/cron polling every minute or 5 minutes checking due radars with `last_scheduled_digest_at` / daily idempotency key) to avoid duplicate runs or missed windows if the server restarts.
2. **Delivery Retry Channel Binding**: `DeliveryLogDocument` lacks `channel_config_id` (only embedded in `idempotency_key`). Retrying a failed external delivery should either add `channel_config_id` on new logs (with fallback parsing/matching by `user_id + channel_type` for legacy logs) and re-check `NotificationChannelDocument.enabled`.
3. **In-App vs External Delivery Visibility**: `NotificationInboxService` currently scopes `GET /api/v1/notifications` to `channel_type = "in_app"`. Decide whether to add a `channel_scope=all|in_app|external` or `status=failed` query param (or dedicated failed-deliveries endpoint) so external channel failures surface cleanly without polluting unread inbox counts.

# Redis 7 Keyspace & Streams Contract (`v1.1`)

> **版本**：`v1.2`（Slice 1–17 全量 8 条跨语言 Redis Streams 冻结，新增 `pulse:ai_requests` 独立守护线程同步 RPC 通道与 `pulse:report_requests` 异步研报流）  
> **角色**：高速缓冲 / 分布式锁 / 限流 / 跨语言异步事件总线与交互式 AI RPC（Java 控制面 <-> Python 计算面）  
> **命名风格**：所有消息封套与载荷 JSON 字段统一使用 **`snake_case`**。

---

## 1. 统一消息封套（Stream Entry Envelope）

Redis Streams 每条消息以统一字段结构写入（`payload` 存 `snake_case` JSON 字符串）：

```json
{
  "event_id": "evt_msg_0123456789abcdef",
  "event_type": "summary.requested",
  "schema_version": "1.0",
  "occurred_at": "2026-11-25T10:30:00Z",
  "trace_id": "tr_0123456789abcdef",
  "producer": "api-java",
  "payload": "{ \"cluster_id\": \"evt_abc123\", \"channel_key\": \"ai_tech\", \"priority\": \"high\", \"trigger\": \"manual_retry\" }"
}
```

| 封套字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :--- | :--- |
| `event_id` | string | 是 | 全局唯一消息 ID（统一格式 `evt_msg_` + 16 位小写十六进制，用于消费端幂等去重） |
| `event_type` | string | 是 | 事件类型枚举（见第 2 节） |
| `schema_version` | string | 是 | 契约版本，生产者默认 `"1.0"`，消费端向后兼容 `"0.2"` / `"0.3"` / `"0.5"` / `"1.0"` |
| `occurred_at` | string | 是 | UTC ISO-8601 时间戳 |
| `trace_id` | string | 是 | 全链路追踪 ID（统一格式 `tr_` + 16 位小写十六进制，透传自 REST 请求或 Worker 任务） |
| `producer` | string | 是 | 生产者标识：`api-java` 或 `worker-py` |
| `payload` | JSON string | 是 | 业务载荷 JSON（内部键全部 `snake_case`） |

---

## 2. 核心 Streams 主题规划（8 条主题）

| Stream Key | 方向 | `event_type` | Consumer Group | Payload 核心字段（`snake_case`） | 启用阶段 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`pulse:summary_requests`** | Java -> Python | `summary.requested` | `cg-worker-synthesis` | `{ "cluster_id": "...", "channel_key": "...", "priority": "normal\|high", "trigger": "manual_request\|manual_retry" }` | **Slice 1** |
| **`pulse:summary_completed`** | Python -> Java | `summary.completed` \| `summary.failed` \| `summary.blocked` | `cg-api-events` | `{ "cluster_id": "...", "event_id": "...", "channel_key": "...", "status": "ready\|failed\|blocked", "safety_status": "passed\|blocked", "reason": "" }` | **Slice 1** |
| **`pulse:dlq`** | 双向 | `dlq.dead_letter` | `cg-admin-ops` | `{ "origin_stream": "...", "origin_entry_id": "...", "error": "...", "attempts": 3, "raw_envelope": { ... } }` | **Slice 1** |
| **`pulse:radar_sync`** | Java -> Python | `radar.upserted` \| `radar.deleted` | `cg-worker-radars` | `{ "radar_id": "...", "user_id": "...", "name": "...", "semantic_query": "...", "keywords": ["..."], "entities": ["..."], "exclude_keywords": ["..."], "include_sources": ["..."], "exclude_sources": ["..."], "channel_keys": ["..."], "min_match_score": 0.62, "enabled": true }`（`exclude_keywords` / `include_sources` / `exclude_sources` 均为可选字段，缺省时向后兼容视为 `[]`） | **Slice 2** |
| **`pulse:radar_matches`** | Python -> Java | `radar.matched` | `cg-api-notifications` | `{ "radar_id": "...", "user_id": "...", "event_id": "...", "channel_key": "...", "match_score": 0.87, "matched_terms": ["..."], "alert_type": "new_match\|evolution_update\|heat_spike", "alert_reason": "..."\|null, "is_backfill": false, "idempotency_key": "rm:{user_id}:{radar_id}:{event_id}" \| "...:evo:{ver}" \| "...:spike:{YYYYMMDD}" }`（`is_backfill` 为可选布尔值，默认 `false`；72h 同步回溯时置为 `true`，以便外部渠道跳过防洪而站内 `in_app` 仍正常入箱） | **Slice 2 & Slice 4** |
| **`pulse:ops_commands`** | Java -> Python | `crawl.trigger` \| `source.reset_circuit` \| `trends.refresh` \| `content.block_sync` \| `content.hydrate_short_articles` | `cg-worker-ops` | `crawl.trigger` / `source.reset_circuit` / `trends.refresh`: `{ "command_id": "cmd_...", "source_id": "ithome" \| null, "days": 7, "operator_id": "usr_..." }`<br>`content.block_sync`: `{ "command_id": "cmd_...", "cluster_id": "evt_...", "reason": "manual_block", "operator_id": "usr_..." }`<br>`content.hydrate_short_articles`: `{ "command_id": "cmd_...", "limit": 50, "source_id": "ithome" \| null, "operator_id": "usr_..." }` | **Slice 4, 13 & 14** |
| **`pulse:ai_requests`** | Java -> Python (RPC) | `qa.ask` \| `radar.digest` \| `search.semantic` \| `events.compare` \| `report.generate` | `cg-worker-ai` | `qa.ask`: `{ "request_id": "air_...", "reply_key": "pulse:rpc:reply:air_...", "user_id": "...", "scope_type": "global\|channel\|event\|radar\|library", "scope_id": "..."\|null, "channel_key": "..."\|null, "question": "...", "radar_event_ids": ["..."], "history": [{ "question": "...", "answer": "..." }] }`（当 `scope_type` 为 `"library"` 时，复用 `radar_event_ids` 传递用户当前范围已审校收藏事件列表，`scope_id` 为 `"all"` 或具体文件夹名，默认 `"all"`；合规拦截返回 `ok: true` 且 `data.safety_status: "refused"`）<br>`radar.digest`: `{ "request_id": "air_...", "reply_key": "pulse:rpc:reply:air_...", "user_id": "...", "radar_id": "...", "radar_name": "...", "semantic_query": "...", "event_ids": ["..."], "force": false }`（合规拦截返回 `ok: false` 且 `error_code: "SAFETY_REFUSED"`）<br>`search.semantic`: `{ "request_id": "air_...", "reply_key": "pulse:rpc:reply:air_...", "query": "...", "channel_key": "..."\|null, "limit": 20 }`（返回 `ok: true`, `data: { "status": "ok\|blocked", "mode": "hybrid_vector\|lexical_fallback\|blocked", "hits": [{ "cluster_id": "...", "event_id": "...", "semantic_score": 0.8421 }] }`）<br>`events.compare`: `{ "request_id": "air_...", "reply_key": "pulse:rpc:reply:air_...", "user_id": "...", "event_ids": ["..."], "focus": "..."\|null }`（返回 `ok: true`, `data: { "status": "ok\|refused", "safety_status": "passed\|refused", "title": "...", "executive_summary": "...", "common_threads": [...], "key_differences": [...], "event_matrix": [...], "citations": [...], "model": "..." }`）<br>`report.generate`（旧同步 RPC 保留向后兼容）: `{ "request_id": "air_...", "reply_key": "pulse:rpc:reply:air_...", "user_id": "...", "template_type": "weekly_brief\|competitor_watch\|event_retrospective\|policy_compliance", "event_ids": ["..."], "radar_name": "..."\|null, "focus_note": "..."\|null }`（返回 `ok: true`, `data: { "title", "executive_summary", "sections": [{ "heading", "content", "bullet_points": [{ "text", "cite_id", "event_id" }] }], "key_takeaways": [{ "text", "cite_id", "event_id" }], "citations": [{ "cite_id", "article_id", "event_id", "url", "source_name", "title", "verbatim_quote" }], "source_event_ids": [...], "model", "prompt_tokens", "completion_tokens", "total_tokens", "cost_usd", "cost_cny" }`；拦截或失败返回 `ok: false` 及 `error_code`: `SENSITIVE_CONTENT_BLOCKED\|INSUFFICIENT_EVIDENCE\|AI_BUDGET_EXCEEDED\|SAFETY_BLOCKED\|PARSE_TRUNCATED\|VALIDATION_ERROR\|AI_UNAVAILABLE`） | **Slice 5, 3–4 & 17** |
| **`pulse:report_requests`** | Java -> Python | `report.generate` | `cg-worker-reports` | `{ "report_id": "rpt_...", "generation_id": "gen_..."\|null, "user_id": "...", "template_type": "weekly_brief\|competitor_watch\|event_retrospective\|policy_compliance\|custom", "event_ids": ["..."], "radar_name": "..."\|null, "focus_note": "..."\|null, "writing_style": "executive\|analyst\|newsletter\|plain"\|null, "length_tier": "concise\|standard\|deep"\|null, "custom_style_note": "..."\|null, "quota_day": "YYYY-MM-DD", "custom_template_id": "..."\|null, "template_name": "..."\|null, "custom_sections": ["..."], "custom_tone": "..."\|null }`（`generation_id` 为可选生成批次 ID，兼容历史空值；`focus_note` 上限 `400` 字，`custom_style_note` 上限 `200` 字；`writing_style` / `length_tier` / `custom_style_note` 均为向后兼容可选字段，风格优先级为 `custom_style_note > writing_style > custom_tone > executive`；`length_tier` 默认 `"standard"`（`4096 / 16384 / 32768`）；`custom_template_id` / `template_name` / `custom_sections`（2–6 个章节标题） / `custom_tone` 为可选自定义模板字段；异步运行于 Worker 独立守护线程 `pulse-report-requests-consumer`，防长耗时研报阻塞其他流与主心跳） | **异步研报修复、自定义模板 & 个性化研报** |

---

## 3. 消费语义与幂等约定

1. **Consumer Group + `XACK`**：所有消费者必须使用 `XREADGROUP` 消费并仅在本地处理（含持久化写入）成功后执行 `XACK`。
2. **XPENDING 恢复与 DLQ**：超时未 ACK 的消息通过 `XAUTOCLAIM` 回收重试；超过最大重试次数（默认 `3` 次）后转入 `pulse:dlq` 并执行原队列 `XACK`，防止毒丸消息阻塞总线。
3. **消费端幂等与分布式锁**：
   - `pulse:summary_requests` 执行前由 Python Worker 抢占分布式锁 `pulse:lock:summary:{cluster_id}`（`SET NX PX 120000`）并复核 `event_clusters.safety_status == "passed"` 与 `summary_status`，避免并发重复调用 LLM。
   - `pulse:summary_completed` 被 Java 端 `cg-api-events` 消费后，定向失效对应 `channel_key` 的广场列表缓存（严禁使用阻塞命令 `KEYS *`）。
   - `pulse:radar_matches` 投递前由 Java 端二次核验 `events.safety_status == "passed"`，并以 `"{payload.idempotency_key}:{channel_type}:{channel_config_id}"` 写入 `delivery_logs.idempotency_key`（唯一索引 `uk_idempotency_key` 严格防重）。
   - `pulse:report_requests` 由独立守护线程 `pulse-report-requests-consumer` 消费（`XAUTOCLAIM` `min_idle_ms = 240000`，与 `lease_expires_at` 租约对齐，避免阻塞主循环与 90s TTL `consumer` 心跳）。消费端对 `intel_reports` 执行带 `generation_id` 校验的原子 CAS 认领（`status == "queued"` 或 `status == "generating" && lease_expires_at <= now`，认领时写入 `lease_expires_at = now + 240s`；兼容缺失/空 `generation_id` 的历史消息）。成功与失败终态回写同样强制校验 `status == "generating"` 与 `generation_id`，以实际完成时刻刷新 `updated_at` 并清空 `lease_expires_at`；仅当终态 `modified_count == 1` 时才写入 `delivery_logs` 站内通知（`alert_type`: `report_ready` \| `report_failed`）或按 `generation_id` + `quota_refunded != true` + `quota_day` 非空原子退回当日 `radar_digests` 配额（带 `used > 0` 守卫）。
4. **流长度裁剪**：所有业务 Stream 写入时使用 `MAXLEN ~ 10000` 近似裁剪，防止内存无限增长。

---

## 4. 非 Stream Redis 键空间规划（Key Prefix）

| 前缀模式 | 数据结构 | TTL | 用途 |
| :--- | :--- | :--- | :--- |
| `pulse:dedup:fp:{YYYYMMDD}` | `SET` | 14 天 | 按天分桶的采集文章指纹（MongoDB Upsert 成功后写入） |
| `pulse:lock:summary:{cluster_id}` | `STRING` | `120s` | Stage-2 单事件聚簇综述并发分布式锁 |
| `pulse:ratelimit:{scope}:{subject}` | `ZSET` | 窗口期 | API 控制面、登录/注册与测试推送原子 Lua 滑动窗口限流（Slice 2） |
| `pulse:cache:events:ver:{channel_key}` | `STRING` (版本号) | 24h | 广场列表缓存版本戳（替代 `KEYS *` 精准失效） |
| `pulse:cache:hot:{channel_key}` | `STRING` (JSON) | `300s` | 零 LLM 热词榜/突发词预计算缓存（Slice 3） |
| `pulse:heat:zset:{channel_key}` | `ZSET` | 7 天 | 频道实时热度排行辅助索引 |
| `pulse:rpc:reply:{request_id}` | `LIST` | `60s` | `pulse:ai_requests` 同步 RPC 回复键（Python `RPUSH` + `EXPIRE 60`，Java `BLPOP` 最长 `40s`；消费端须校验 `pulse:rpc:reply:` 前缀） |
| `pulse:retry:{stream}` | `HASH` | `24h` | Stream 消费重试计数（field=`entry_id`，value=重试次数，写入时刷新 `EXPIRE 86400`；超限转入 `pulse:dlq` 并清理 field） |
| `pulse:auth:login_fail:{email}` | `STRING` (计数器) | `15m` | 账号维度连续登录失败计数（15 分钟窗口，达 5 次触发账号锁定；登录成功或重置密码时清零） |
| `pulse:auth:login_lock:{email}` | `STRING` | `15m` | 账号维度防撞库临时锁定标记（连续失败 5 次写入，锁定期间登录返回 429 / 42901；登录成功或重置密码时清除） |
| `pulse:heartbeat:worker:{role}` | `STRING` (JSON) | `90s` | Worker 心跳键（`consumer` / `scheduler` / `reports` 写入 `{ role, consumer, status, pid, version, updated_at }`，供 `/api/v1/admin/system-health` 探活） |
| `pulse:ops:alert_cd:{alert_key}` | `STRING` | `1800s` | 运维主动告警冷却去重键（默认 30 分钟，防止告警风暴） |

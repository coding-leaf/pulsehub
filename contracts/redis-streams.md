# Redis 7 Keyspace & Streams Contract (`v0.1-draft`)

> **版本**：`v0.1-draft`（Phase 0 契约基线，具体字段与重试退避策略将在 M3/M4/M6 细化）  
> **角色**：高速缓冲 / 分布式锁 / 限流 / 跨语言异步事件总线（Java 控制面 <-> Python 计算面）  
> **命名风格**：所有消息封套与载荷 JSON 字段统一使用 **`snake_case`**。

---

## 1. 统一消息封套（Stream Entry Envelope）

Redis Streams 每条消息以统一字段结构写入（扁平字段 `payload` 存 JSON 字符串，或约定标准化键）：

```json
{
  "event_id": "evt_msg_01J...",
  "event_type": "summary.requested",
  "schema_version": "0.1",
  "occurred_at": "2026-11-25T10:30:00Z",
  "trace_id": "tr_9c7d...",
  "producer": "api-java",
  "payload": "{ ... }"
}
```

| 封套字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :--- | :--- |
| `event_id` | string | 是 | 全局唯一消息 ID（用于消费端幂等去重） |
| `event_type` | string | 是 | 事件类型枚举（见第 2 节） |
| `schema_version` | string | 是 | 契约版本，当前固定 `"0.1"` |
| `occurred_at` | string | 是 | UTC ISO-8601 时间戳 |
| `trace_id` | string | 是 | 全链路追踪 ID（透传自 REST 请求或 Worker 任务） |
| `producer` | string | 是 | 生产者标识：`api-java` 或 `worker-py` |
| `payload` | JSON string | 是 | 业务载荷 JSON（内部键全部 `snake_case`） |

---

## 2. 核心 Streams 主题规划

| Stream Key | 方向 | `event_type` | Consumer Group | Payload 核心字段草案 |
| :--- | :--- | :--- | :--- | :--- |
| **`pulse:summary_requests`** | Java -> Python | `summary.requested` | `cg-worker-synthesis` | `{ "cluster_id": "...", "channel_key": "...", "priority": "normal|high", "trigger": "cluster_threshold|manual_retry" }` |
| **`pulse:summary_completed`** | Python -> Java | `summary.completed` \| `summary.failed` \| `summary.blocked` | `cg-api-events` | `{ "cluster_id": "...", "event_id": "...", "status": "ready|failed|blocked", "safety_status": "passed|blocked", "reason": "..." }` |
| **`pulse:radar_matches`** | Python -> Java | `radar.matched` | `cg-api-notifications` | `{ "radar_id": "...", "user_id": "...", "event_id": "...", "match_score": 0.87, "matched_terms": ["..."], "idempotency_key": "..." }` |
| **`pulse:dlq`** | 双向 | `dlq.dead_letter` | `cg-admin-ops` | `{ "origin_stream": "...", "origin_entry_id": "...", "error": "...", "attempts": 3, "raw_envelope": { ... } }` |

---

## 3. 消费语义与幂等约定

1. **Consumer Group + `XACK`**：所有消费者必须使用 `XREADGROUP` 消费并仅在本地处理（含持久化写入）成功后执行 `XACK`。
2. **XPENDING 恢复与 DLQ**：超时未 ACK 的消息通过 `XAUTOCLAIM` 回收重试；超过最大重试次数（默认 `3` 次）后转入 `pulse:dlq` 并执行原队列 `XACK`，防止毒丸消息阻塞总线。
3. **消费端幂等**：
   - `pulse:radar_matches` 投递前必须结合 MongoDB `delivery_logs.idempotency_key` 唯一索引去重，确保同一用户对同一事件的同一渠道不重复推送。
   - `pulse:summary_requests` 执行前由 Python Worker 抢占分布式锁并检查 `event_clusters.summary_status`，避免并发重复调用 LLM。
4. **流长度裁剪**：所有业务 Stream 写入时使用 `MAXLEN ~ 10000` 近似裁剪，防止内存无限增长。

---

## 4. 非 Stream Redis 键空间规划（Key Prefix）

| 前缀模式 | 数据结构 | 用途 |
| :--- | :--- | :--- |
| `pulse:dedup:fp:{bucket}` | `SET` | 采集文章指纹（URL/标题标准化哈希）毫秒级去重 |
| `pulse:lock:summary:{cluster_id}` | `STRING` (PX TTL) | Stage-2 单事件聚簇综述并发分布式锁 |
| `pulse:ratelimit:{user_id}:{window}` | `STRING` / `ZSET` | API 控制面与推送触发滑动窗口限流 |
| `pulse:cache:hot:{channel_key}` | `STRING` (JSON) | 广场热点事件与零 LLM 热词榜短时缓存 |
| `pulse:heat:zset:{channel_key}` | `ZSET` | 频道实时热度排行索引 |

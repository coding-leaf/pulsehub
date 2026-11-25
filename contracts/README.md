# PulseHub Cross-Language Contracts (`v0.1-draft`)

> **状态**：`v0.1-draft`（Phase 0 骨架基线）  
> **适用范围**：`apps/api-java`（Java 控制面）、`apps/worker-py`（Python 计算面）、`apps/web`（Vue 3 前端）

本目录是 PulseHub 多语言架构的**单一契约真相源（Single Source of Truth）**，用于防止跨边界字段漂移、格式假设不一致与状态机语义分歧。

---

## 核心契约规范

1. **命名规范（`snake_case` 强制一致）**：
   - 所有 MongoDB BSON 文档字段名、Redis Streams 消息封套/载荷字段名、REST JSON 载荷字段名**统一采用 `snake_case`**。
   - Java 控制面在实体类与 DTO 上通过 `@Field("...")`（Spring Data MongoDB）与 `@JsonProperty("...")` / `PropertyNamingStrategies.SNAKE_CASE` 显式对齐，严禁依赖隐式驼峰转换。
2. **时间与标识规范**：
   - 所有跨语言时间戳统一使用 UTC ISO-8601 字符串（如 `2026-11-25T10:30:00Z`）或在 MongoDB BSON 中使用原生 UTC `Date`（REST 输出序列化为 ISO-8601 UTC 字符串）。
   - 主键优先使用可读业务 ID（如 `evt_...`、`rad_...`）或 MongoDB `ObjectId` 字符串化表示，具体格式在 M2–M7 逐模块定稿。
3. **版本演化**：
   - 所有持久化核心集合与 Streams 消息均携带 `schema_version`（当前草案统一为 `"0.1"` 或 `1`）。
   - 本阶段仅冻结**边界与最小必需字段**；各集合及接口的细粒度扩展字段将在后续 **M2–M7** 模块任务中逐项评审定稿（`v0.1-draft -> v1.0`）。

---

## 契约清单

| 文件 | 覆盖边界 | 现状 |
| :--- | :--- | :--- |
| [`mongodb-schema.md`](./mongodb-schema.md) | 12 个核心 MongoDB 集合、Time-Series 配置、唯一索引、原子配额与安全门控字段 | `v0.1-draft` |
| [`redis-streams.md`](./redis-streams.md) | 跨语言 Redis Streams 主题、统一消息封套、Consumer Group、ACK/DLQ 与 Redis 键空间 | `v0.1-draft` |
| [`openapi-skeleton.yaml`](./openapi-skeleton.yaml) | `/api/v1` REST 路由域、统一响应信封 `ApiResponse`、错误码分段 | `v0.1-draft` |

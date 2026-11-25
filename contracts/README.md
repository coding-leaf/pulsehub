# PulseHub Cross-Language Contracts (`v0.3`)

> **状态**：`v0.3`（Slice 1 核心脉络闭环 + Slice 2 账号/RBAC/配额、个人主题雷达与多渠道投递契约冻结；M7/Slice 3-4 继续向 `v1.0` 演进）  
> **适用范围**：`apps/api-java`（Java 控制面）、`apps/worker-py`（Python 计算面）、`apps/web`（Vue 3 前端）

本目录是 PulseHub 多语言架构的**单一契约真相源（Single Source of Truth）**，用于防止跨边界字段漂移、格式假设不一致与状态机语义分歧。

---

## 核心契约规范

1. **命名规范（`snake_case` 强制一致）**：
   - 所有 MongoDB BSON 文档字段名、Redis Streams 消息封套/载荷字段名、REST JSON 载荷字段名**统一采用 `snake_case`**。
   - Java 控制面在实体类与 DTO 上通过 `@Field("...")`（Spring Data MongoDB）与 `@JsonProperty("...")` / `PropertyNamingStrategies.SNAKE_CASE` 显式对齐，严禁依赖隐式驼峰转换。
2. **时间与标识规范**：
   - 所有跨语言时间戳统一使用 UTC ISO-8601 字符串（如 `2026-11-25T10:30:00Z`）或在 MongoDB BSON 中使用原生 UTC `Date`（REST 输出序列化为 ISO-8601 UTC 字符串）。
   - 核心业务 ID 使用稳定可读前缀：`evt_...`（聚簇/事件稳定 ID）、`art_...`（原始文章）、`run_...`（流水线运行记录）、`rad_...`（主题雷达）。
3. **跨边界不变量（Fail-Closed & 归口约束）**：
   - `safety_status` 遵循有限状态机 `pending -> passed | blocked`（允许 Stage-2 将 `passed -> blocked`），其中 **`blocked` 为不可逆终态**（自动重聚类严禁重置），且必须同步下沉更新关联 `raw_articles` 与 Qdrant `articles_vec` Payload。
   - 所有外部 Embedding / LLM 调用与 Qdrant 写入统一归口 `apps/worker-py`，Java 控制面通过 Redis Streams 与其异步解耦。
4. **共享契约测试（Contract Fixtures）**：
   - [`fixtures/`](./fixtures/) 存放跨语言校验 JSON 样本，Java、Python 与 Web 单测共同消费同一批样本验证序列化一致性。

---

## 契约清单

| 文件 | 覆盖边界 | 版本 |
| :--- | :--- | :--- |
| [`mongodb-schema.md`](./mongodb-schema.md) | 13 个核心 MongoDB 集合（含 Slice 2 账号/雷达/通知/配额与 `radars_vec`）、唯一索引、不可逆 `blocked` 下沉规则 | `v0.3` |
| [`redis-streams.md`](./redis-streams.md) | 6 条跨语言 Redis Streams 主题（冻结 `pulse:radar_sync` 与 `pulse:radar_matches`）、统一封套、ACK/DLQ 与滑窗限流 | `v0.3` |
| [`openapi-skeleton.yaml`](./openapi-skeleton.yaml) | `/api/v1` REST 路由域（冻结 Slice 1 + Slice 2 全部接口与 DTO）、统一响应信封 `ApiResponse` 与错误码分段 | `v0.3` |
| [`fixtures/`](./fixtures/) | 跨语言共享 JSON Fixture 样本（事件详情、综述请求/完成、雷达同步/命中封套） | `v0.3` |

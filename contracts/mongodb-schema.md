# MongoDB 7.0 Schema Contract (`v0.1-draft`)

> **版本**：`v0.1-draft`（Phase 0 契约基线，字段级细节将在 M2–M7 逐模块细化）  
> **数据库**：`pulsehub`（MongoDB 7.0）  
> **字段命名**：全部 BSON 字段名强制使用 **`snake_case`**，Java 端须通过 `@Field("...")` 显式映射。

---

## 1. 一致性与工程约束（纯 NoSQL）

1. **自然主键与幂等键唯一索引**：所有去重维度与幂等操作必须在集合层建立 `unique: true` 索引，杜绝重复入库与重复推送。
2. **原子条件更新（防超发）**：`quota_usage` 与 `ai_budget_daily` 扣减必须使用单文档原子 `findOneAndUpdate` / `updateOne` 携带 `$lt` 上限守卫。
3. **Fail-Closed 安全门控**：`raw_articles`、`event_clusters` 与 `events` 均以安全状态门控为准，默认拦截或待审状态（`pending` / `blocked`）**不可对外曝光**；严禁任何证券投顾与个股推荐内容进入公共广场与雷达推送。
4. **公测与商业化预留**：`users` 预留 `workspace_id` 与 `plan_tier`（公测期默认 `beta_free`，限时全免费但仍受配额引擎保护）。

---

## 2. 集合清单与核心规划（12 Collections）

### 2.1 内容与配置域（6 个集合）

| 集合名 | 用途 | 核心字段草案（`snake_case`） | 关键索引（唯一 / 查询） |
| :--- | :--- | :--- | :--- |
| **`channels`** | 可配置合规频道（首批内置 5 个：`ai_tech` AI 与科技、`business_industry` 商业与产业、`policy_macro` 政策与宏观、`global_pulse` 全球动态、`general_hot` 综合热点） | `channel_key`, `display_name`, `description`, `sort_order`, `enabled`, `compliance_policy`, `schema_version`, `updated_at` | `uk_channel_key`: `{ channel_key: 1 }` (unique) |
| **`sources`** | 国内垂直/综合源与海外非敏感一手源配置（支持按源独立代理隔离与熔断状态） | `source_id`, `name`, `region` (`domestic`\|`overseas`), `connector_type`, `base_url`, `use_proxy`, `default_channel_key`, `enabled`, `circuit_state`, `failure_count`, `schema_version` | `uk_source_id`: `{ source_id: 1 }` (unique)<br>`idx_enabled_region`: `{ enabled: 1, region: 1 }` |
| **`raw_articles`** | 采集并清洗后的原始文章（含安全门控状态，Fail-Closed） | `article_id`, `source_id`, `url`, `fingerprint`, `title`, `content_clean`, `language`, `published_at`, `fetched_at`, `safety_status` (`pending`\|`passed`\|`blocked`), `safety_reason`, `channel_key`, `cluster_id`, `qdrant_point_id`, `schema_version` | `uk_fingerprint`: `{ fingerprint: 1 }` (unique)<br>`uk_article_id`: `{ article_id: 1 }` (unique)<br>`idx_cluster_safety`: `{ cluster_id: 1, safety_status: 1 }` |
| **`event_clusters`** | 72h 滑动窗口跨源增量聚簇结果 | `cluster_id`, `channel_key`, `representative_title`, `article_count`, `source_ids`, `safety_status` (`pending`\|`passed`\|`blocked`), `summary_status` (`pending`\|`generating`\|`ready`\|`failed`\|`blocked`), `first_seen_at`, `last_active_at`, `schema_version` | `uk_cluster_id`: `{ cluster_id: 1 }` (unique)<br>`idx_channel_active`: `{ channel_key: 1, safety_status: 1, last_active_at: -1 }` |
| **`events`** | Stage-2 生成的结构化多源综述读模型（面向广场与详情页） | `event_id`, `cluster_id`, `channel_key`, `title`, `summary_lead`, `key_metrics` (`[{ label, value, cite_id }]`), `source_mosaic` (`[{ source_id, angle, cite_id }]`), `timeline` (`[{ ts, fact, cite_id }]`), `citations` (`[{ cite_id, article_id, url, source_name }]`), `safety_status`, `no_investment_advice_checked`, `heat_score`, `published_at`, `updated_at`, `schema_version` | `uk_event_id`: `{ event_id: 1 }` (unique)<br>`uk_cluster_id`: `{ cluster_id: 1 }` (unique)<br>`idx_channel_heat`: `{ channel_key: 1, safety_status: 1, heat_score: -1 }` |
| **`heat_timeseries`** | **MongoDB 原生 Time-Series 集合**（趋势图与 Burst 计算，零 LLM 成本） | `ts` (`timeField`), `meta` (`metaField`: `{ cluster_id, channel_key }`), `article_velocity`, `source_diversity`, `heat_score`, `keywords_snapshot` | 原生 Time-Series (`timeField: "ts"`, `metaField: "meta"`, `granularity: "hours"`) |

> **合规说明**：`channels` 不写死业务代码分支，新增/停用频道与调整 `compliance_policy` 均通过配置驱动；`商业与产业` 频道在 `compliance_policy` 中显式标记 `forbid_investment_advice: true` 与 `forbid_stock_recommendation: true`。

---

### 2.2 SaaS 控制面与配额域（6 个集合）

| 集合名 | 用途 | 核心字段草案（`snake_case`） | 关键索引（唯一 / 查询） |
| :--- | :--- | :--- | :--- |
| **`users`** | 个人账号、邮箱登录、默认频道偏好与公测套餐层（预留 `workspace_id`） | `user_id`, `workspace_id`, `email`, `password_hash`, `role` (`user`\|`admin`), `plan_tier` (`beta_free`\|`pro`), `preferred_channels`, `rss_token`, `status`, `created_at`, `updated_at`, `schema_version` | `uk_user_id`: `{ user_id: 1 }` (unique)<br>`uk_email`: `{ email: 1 }` (unique)<br>`uk_rss_token`: `{ rss_token: 1 }` (unique, sparse) |
| **`radar_rules`** | 个人主题雷达规则（关键词/实体 + 语义向量检索条件） | `radar_id`, `user_id`, `workspace_id`, `name`, `keywords`, `entities`, `semantic_query`, `channel_keys`, `qdrant_point_id`, `min_match_score`, `enabled`, `created_at`, `updated_at`, `schema_version` | `uk_radar_id`: `{ radar_id: 1 }` (unique)<br>`idx_user_enabled`: `{ user_id: 1, enabled: 1 }` |
| **`notification_channels`** | 用户通知渠道配置（站内 / 飞书 / 钉钉 / 企微 Webhook / 可选邮件 / 个人 RSS） | `channel_config_id`, `user_id`, `workspace_id`, `channel_type` (`in_app`\|`feishu`\|`dingtalk`\|`wecom`\|`email`\|`rss`), `target_masked`, `target_encrypted`, `enabled`, `verified`, `created_at`, `schema_version` | `uk_channel_config_id`: `{ channel_config_id: 1 }` (unique)<br>`idx_user_type`: `{ user_id: 1, channel_type: 1 }` |
| **`delivery_logs`** | 通知与雷达投递幂等日志（防重复告警与排障审计） | `delivery_id`, `idempotency_key`, `user_id`, `radar_id`, `event_id`, `channel_type`, `status` (`queued`\|`sent`\|`failed`\|`skipped`), `attempt_count`, `error_message`, `sent_at`, `created_at`, `schema_version` | `uk_idempotency_key`: `{ idempotency_key: 1 }` (unique)<br>`idx_user_created`: `{ user_id: 1, created_at: -1 }` |
| **`quota_usage`** | 用户级按日配额使用统计（支持免费公测期真实限流与后续套餐切换） | `user_id`, `day` (`YYYY-MM-DD`), `metric` (`radar_matches`\|`webhook_pushes`\|`exports`\|`api_requests`), `used`, `limit`, `updated_at`, `schema_version` | `uk_user_day_metric`: `{ user_id: 1, day: 1, metric: 1 }` (unique) |
| **`ai_budget_daily`** | 全局每日 AI Token 与预算熔断账本（Stage-1/Stage-2 共享上限保护） | `day` (`YYYY-MM-DD`), `prompt_tokens`, `completion_tokens`, `total_cost_usd`, `budget_limit_usd`, `circuit_open`, `blocked_count`, `updated_at`, `schema_version` | `uk_day`: `{ day: 1 }` (unique) |

---

## 3. Qdrant 向量集合补充（与 MongoDB 联动）

- **`articles_vec`**：1024 维 Cosine 向量（`BAAI/bge-m3`），Payload 包含 `article_id`、`source_id`、`cluster_id`、`channel_key`、`published_at_ts`、`safety_status`。
- **`radars_vec`**（M6 启用）：1024 维 Cosine 向量，Payload 包含 `radar_id`、`user_id`、`channel_keys`、`enabled`。

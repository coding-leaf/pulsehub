# MongoDB 7.0 Schema Contract (`v0.9`)

> **版本**：`v0.9`（Slice 1–13 全量数据：求是网直连源、雷达追踪台与定时主题简报、库内 AI 追问、管理员动态 AI Token 计费/上限/急停、账号安全加固/邮箱 OTP/会话吊销、外部渠道失败投递自愈重试、人工应急下架与后台用户治理/管理员操作审计日志契约冻结）  
> **数据库**：`pulsehub`（MongoDB 7.0）  
> **字段命名**：全部 BSON 字段名强制使用 **`snake_case`**，Java 端须通过 `@Field("...")` 显式映射。

---

## 1. 一致性与工程约束（纯 NoSQL）

1. **自然主键与幂等键唯一索引**：所有去重维度与幂等操作必须在集合层建立 `unique: true` 索引，杜绝重复入库与重复推送；文章入库严格执行 **MongoDB Upsert 成功后才写入 Redis 去重集合**。
2. **原子条件更新（防超发）**：`quota_usage` 与 `ai_budget_daily` 扣减必须使用单文档原子 `findOneAndUpdate` / `updateOne` 携带 `$lt` 上限守卫。
3. **Fail-Closed 安全门控与 `blocked` 不可逆下沉**：
   - `raw_articles`、`event_clusters` 与 `events` 统一使用 `safety_status`: `pending | passed | blocked`。
   - 公开接口与前台读查询一律硬过滤 `safety_status == "passed"`；`pending` / `blocked` 对外返回 `404`，绝不暴露被拦截标题或链接。
   - **`blocked` 为不可逆终态**：Stage-1 或 Stage-2 拦截事件簇时，必须同步将簇内所有关联 `raw_articles.safety_status` 与 Qdrant `articles_vec` Payload `safety_status` 更新为 `"blocked"`；后续增量重聚类严禁将 `blocked` 重置为 `pending` 或 `passed`。
   - 严禁任何证券投顾与个股推荐内容进入公共广场与雷达推送。
4. **公测与商业化预留**：`users` 预留 `workspace_id` 与 `plan_tier`（公测期默认 `beta_free`）。

---

## 2. 集合清单与核心规划（19 Collections）

### 2.1 内容、配置与运维审计域（9 个集合）

| 集合名 | 用途 | 核心字段（`snake_case`） | 关键索引（唯一 / 查询） |
| :--- | :--- | :--- | :--- |
| **`channels`** | 可配置合规频道（首批 5 个：`ai_tech` AI 与科技、`business_industry` 商业与产业、`policy_macro` 政策与宏观、`global_pulse` 全球动态、`general_hot` 综合热点） | `channel_key`, `display_name`, `description`, `sort_order`, `enabled`, `compliance_policy` (`{ forbid_investment_advice, forbid_stock_recommendation }`), `schema_version`, `updated_at` | `uk_channel_key`: `{ channel_key: 1 }` (unique)<br>`idx_enabled_sort`: `{ enabled: 1, sort_order: 1 }` |
| **`sources`** | 28+ 国内垂直/权威源（含求是网 `qstheory_html`）与海外白名单一手源配置（支持按源代理隔离、单源限额与自动熔断恢复） | `source_id`, `name`, `region` (`domestic`\|`overseas`), `connector_type` (`rss`\|`eastmoney_json`\|`qstheory_html`), `base_url`, `use_proxy`, `default_channel_key`, `max_items_per_run`, `enabled`, `circuit_state` (`closed`\|`open`), `failure_count`, `circuit_open_until`, `last_fetched_at`, `last_error`, `schema_version` | `uk_source_id`: `{ source_id: 1 }` (unique)<br>`idx_enabled_region`: `{ enabled: 1, region: 1 }` |
| **`raw_articles`** | 采集并清洗后的原始文章（含安全门控状态与合规封面图 URL，Fail-Closed） | `article_id`, `source_id`, `source_name`, `url`, `canonical_url`, `fingerprint`, `title`, `summary`, `content_clean`, `content_len`, `cover_image_url`, `language`, `published_at`, `fetched_at`, `safety_status` (`pending`\|`passed`\|`blocked`), `safety_reason`, `channel_key`, `cluster_id`, `qdrant_point_id`, `qdrant_indexed`, `schema_version` | `uk_fingerprint`: `{ fingerprint: 1 }` (unique)<br>`uk_article_id`: `{ article_id: 1 }` (unique)<br>`idx_cluster_safety`: `{ cluster_id: 1, safety_status: 1 }`<br>`idx_qdrant_pub`: `{ qdrant_indexed: 1, published_at: -1 }` |
| **`event_clusters`** | 72h 滑动窗口跨源增量聚簇结果（不可变 `cluster_id`，含最佳封面图 URL 与演进版本/热度异动标记） | `cluster_id`, `channel_key`, `representative_title`, `cover_image_url`, `article_count`, `distinct_sources`, `source_ids`, `source_names`, `article_ids`, `centroid_vector`, `heat_score`, `prev_heat_score`, `heat_spike_delta`, `evolution_version` (默认 `1`), `last_summarized_article_count`, `last_summarized_source_count`, `safety_status` (`pending`\|`passed`\|`blocked`), `safety_reason`, `summary_status` (`pending`\|`generating`\|`ready`\|`failed`\|`blocked`), `first_seen_at`, `last_active_at`, `updated_at`, `schema_version` | `uk_cluster_id`: `{ cluster_id: 1 }` (unique)<br>`idx_channel_active`: `{ safety_status: 1, channel_key: 1, last_active_at: -1 }`<br>`idx_safety_heat`: `{ safety_status: 1, heat_score: -1 }` |
| **`events`** | Stage-2 生成的结构化多源客观综述读模型（面向广场图文卡片与脉络详情页） | `event_id` (与 `cluster_id` 一致), `cluster_id`, `channel_key`, `title`, `summary_lead`, `cover_image_url`, `key_metrics` (`[{ label, value, context, cite_id }]`), `source_mosaic` (`[{ source_id, source_name, angle, cite_id }]`), `timeline` (`[{ ts, node_type, fact, cite_id }]`), `citations` (`[{ cite_id, article_id, url, source_name, title, verbatim_quote }]`), `source_names`, `article_count`, `distinct_sources`, `evolution_version` (默认 `1`), `last_summarized_article_count`, `last_summarized_source_count`, `safety_status`, `no_investment_advice_checked`, `heat_score`, `published_at`, `updated_at`, `schema_version` | `uk_event_id`: `{ event_id: 1 }` (unique)<br>`uk_cluster_id`: `{ cluster_id: 1 }` (unique)<br>`idx_channel_heat`: `{ safety_status: 1, channel_key: 1, heat_score: -1 }` |
| **`heat_timeseries`** | **MongoDB 原生 Time-Series 集合**（Slice 3 启用：7d/30d 趋势图与零 LLM 突发热词 Burst，仅写入 `safety_status=passed` 事件） | `ts` (`timeField`), `meta` (`metaField`: `{ cluster_id, channel_key }`), `article_velocity`, `source_diversity`, `heat_score`, `keywords_snapshot` | 原生 Time-Series (`timeField: "ts"`, `metaField: "meta"`, `granularity: "hours"`, `expireAfterSeconds: 2592000`) |
| **`pipeline_runs`** | **流水线运行审计日志**（记录每轮采集/聚簇/AI 门控耗时、新增数与单源异常，支撑 `/admin` 排障） | `run_id`, `trigger` (`scheduled`\|`manual`\|`cli`), `trace_id`, `started_at`, `finished_at`, `status` (`running`\|`succeeded`\|`partial`\|`failed`), `sources_stats` (`[{ source_id, fetched, inserted, status, error, duration_ms }]`), `articles_fetched`, `articles_new`, `clusters_updated`, `stage1_passed`, `stage1_blocked`, `stage2_ready`, `error_summary`, `schema_version` | `uk_run_id`: `{ run_id: 1 }` (unique)<br>`ttl_started_at`: `{ started_at: 1 }` (`expireAfterSeconds: 7776000`, 90 天) |
| **`admin_audit_logs`** | **管理员操作不可变审计日志**（Slice 13，180 天 TTL；严禁记录被拦截事件标题/URL、密码或密钥） | `audit_id`, `actor_user_id`, `actor_email`, `actor_ip`, `action`, `target_type`, `target_id`, `reason`, `before`, `after`, `created_at`, `schema_version` (`"0.9"`) | `uk_audit_id`: `{ audit_id: 1 }` (unique)<br>`idx_created_at`: `{ created_at: -1 }`<br>`idx_action_created`: `{ action: 1, created_at: -1 }`<br>`idx_actor_created`: `{ actor_user_id: 1, created_at: -1 }`<br>`ttl_created_at`: `{ created_at: 1 }` (`expireAfterSeconds: 15552000`, 180 天) |
| **`sensitive_word_rules`** | **动态合规词库扩展规则**（Python Worker 与 Java API 共享 30s TTL 缓存；内置 Tier-1 红线不可被动态 `allow_context` 削弱） | `rule_id` (`swr_<12hex>`), `term`, `rule_type` (`block`\|`allow_context`\|`finance_advice`), `category`, `enabled` (`boolean`), `note`, `created_by`, `created_at`, `updated_at` | `uk_rule_id`: `{ rule_id: 1 }` (unique)<br>`uk_term_type`: `{ term: 1, rule_type: 1 }` (unique)<br>`idx_enabled_type`: `{ enabled: 1, rule_type: 1 }` |

> **合规说明**：`channels` 完全配置驱动；`business_industry`（商业与产业）在 `compliance_policy` 中显式标记 `forbid_investment_advice: true` 与 `forbid_stock_recommendation: true`。`timeline[].node_type` 仅限中性枚举 `首发 | 权威发布 | 跟进 | 补充细节`。

---

### 2.2 SaaS 控制面、追踪台与 AI 追问/计费域（11 个集合，含 `ai_budget_config`、`ops_alert_config` 与个人情报库 `saved_events`）

| 集合名 | 用途 | 核心字段（`snake_case`） | 关键索引（唯一 / 查询） |
| :--- | :--- | :--- | :--- |
| **`users`** | 个人账号、邮箱+密码登录、邮箱验证与会话版本吊销、RBAC 角色与公测套餐层（预留 `workspace_id`） | `user_id`, `workspace_id`, `email`, `email_verified` (`boolean`, 老文档缺省默认 `true`), `display_name`, `password_hash`, `password_updated_at` (可空 ISO-8601 / UTC `Date`), `token_version` (`int64`, 老文档缺省/<=0 默认 `1`), `role` (`user`\|`admin`), `plan_tier` (`beta_free`\|`pro`), `preferred_channels`, `rss_token`, `status` (`active`\|`disabled`), `created_at`, `updated_at`, `schema_version` | `uk_user_id`: `{ user_id: 1 }` (unique)<br>`uk_email`: `{ email: 1 }` (unique)<br>`uk_rss_token`: `{ rss_token: 1 }` (unique, sparse) |
| **`radar_rules`** | 个人主题雷达规则与追踪台状态（一键追踪源事件、未读水位线、绑定推送渠道、同步状态、定时每日简报配置与最新阶段综述快照） | `radar_id`, `user_id`, `workspace_id`, `name`, `keywords`, `entities`, `semantic_query`, `channel_keys`, `notification_channel_ids` (`string[]`, 默认 `[]` 表示全部已启用外部渠道), `qdrant_point_id`, `last_sync_status` (`"synced"\|"lexical_only"\|"pending"`), `last_synced_at` (可空 UTC `Date`), `min_match_score`, `enabled`, `origin_cluster_id`, `digest_schedule_enabled` (`boolean`, 默认 `false`), `digest_schedule_time` (`HH:mm`, `Asia/Shanghai`, 默认 `"08:00"`), `last_scheduled_digest_day` (`YYYY-MM-DD`, 可空), `last_viewed_at`, `last_matched_at`, `latest_digest` (`{ digest_id, summary, key_changes, citations, covered_event_count, source_event_ids, generated_at }`), `created_at`, `updated_at`, `schema_version` | `uk_radar_id`: `{ radar_id: 1 }` (unique)<br>`idx_user_enabled`: `{ user_id: 1, enabled: 1 }`<br>`idx_user_origin`: `{ user_id: 1, origin_cluster_id: 1 }`<br>`idx_schedule_enabled`: `{ enabled: 1, digest_schedule_enabled: 1 }` |
| **`notification_channels`** | 用户通知渠道配置（站内 / 飞书 / 钉钉 / 企微 Webhook / 可选邮件 / 个人 RSS） | `channel_config_id`, `user_id`, `workspace_id`, `channel_type` (`in_app`\|`feishu`\|`dingtalk`\|`wecom`\|`email`\|`rss`), `label`, `target_masked`, `target_encrypted`, `enabled`, `verified`, `created_at`, `updated_at`, `schema_version` | `uk_channel_config_id`: `{ channel_config_id: 1 }` (unique)<br>`idx_user_type`: `{ user_id: 1, channel_type: 1 }` |
| **`delivery_logs`** | 站内雷达命中消息、追踪台进展流与多渠道投递幂等审计日志（防重复告警、进展更新/热度异动标记、已读状态管理与失败重试） | `delivery_id`, `idempotency_key`, `user_id`, `radar_id`, `radar_name`, `event_id`, `event_title`, `event_summary_lead`, `channel_key`, `channel_type`, `channel_config_id` (可选), `match_score`, `matched_terms`, `alert_type` (`"new_match"\|"evolution_update"\|"heat_spike"`, 默认 `"new_match"`), `alert_reason` (可空), `status` (`queued`\|`retrying`\|`sent`\|`failed`\|`skipped`), `read_at`, `attempt_count`, `error_message`, `sent_at`, `created_at`, `schema_version` | `uk_idempotency_key`: `{ idempotency_key: 1 }` (unique)<br>`idx_user_created`: `{ user_id: 1, created_at: -1 }`<br>`idx_user_inapp_read`: `{ user_id: 1, channel_type: 1, read_at: 1, created_at: -1 }`<br>`idx_user_radar_inapp`: `{ user_id: 1, radar_id: 1, channel_type: 1, created_at: -1 }`<br>`ttl_created_at`: `{ created_at: 1 }` (`expireAfterSeconds: 7776000`, 90 天) |
| **`quota_usage`** | 用户级按日配额使用统计（支持免费公测期原子防超发限流与后续套餐切换） | `user_id`, `day` (`YYYY-MM-DD`), `metric` (`radar_matches`\|`webhook_pushes`\|`exports`\|`api_requests`\|`ai_qa`\|`radar_digests`), `used`, `limit`, `updated_at`, `schema_version` | `uk_user_day_metric`: `{ user_id: 1, day: 1, metric: 1 }` (unique)<br>`ttl_updated_at`: `{ updated_at: 1 }` (`expireAfterSeconds: 15552000`, 180 天) |
| **`ai_budget_daily`** | 全局每日 AI Token 计费账本、分业务拆解与熔断状态（Stage-1/Stage-2/AI 追问/阶段综述共享上限与 Fail-Closed 保护） | `day` (`YYYY-MM-DD`), `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `budget_limit_usd`, `token_limit`, `circuit_open`, `blocked_count`, `call_count`, `breakdown` (`{ stage1_screen\|stage2_summary\|ai_qa\|radar_digest\|other: { calls, prompt_tokens, completion_tokens, total_tokens, cost_usd } }`), `updated_at`, `schema_version` | `uk_day`: `{ day: 1 }` (unique) |
| **`ai_budget_config`** | 全局运行时 AI 预算上限、模型输入/输出单价与手动一键急停配置（Slice 6，固定单例 `_id: "global"`，免重启实时生效） | `_id` (`"global"`), `daily_budget_usd`, `daily_token_limit`, `prompt_usd_per_1m`, `completion_usd_per_1m`, `usd_to_cny_rate`, `emergency_stop`, `emergency_stop_reason`, `updated_by`, `updated_at`, `schema_version` | 主键 `_id: "global"`（单例） |
| **`ops_alert_config`** | 运维故障主动告警运行时配置（固定单例 `_id: "default"`，免重启实时生效；缺省字段回退环境变量 `PULSEHUB_OPS_ALERT_*`） | `_id` (`"default"`), `webhook_url_encrypted` (AES-256-GCM 密文，可空), `webhook_url_masked` (脱敏展示，可空), `alert_email` (可空), `cooldown_seconds` (`60..86400`), `dlq_alert_threshold` (`1..10000`), `updated_at`, `updated_by`, `schema_version` | 主键 `_id: "default"`（单例） |
| **`radar_digests`** | 雷达 AI 阶段脉络综述历史（Slice 5，90 天自动 TTL 清理，最新一条镜像至 `radar_rules.latest_digest`） | `digest_id`, `radar_id`, `user_id`, `summary`, `key_changes` (`[{ fact, event_id, cite_id }]`), `citations` (`[{ cite_id, article_id, url, source_name, title, verbatim_quote }]`), `covered_event_count`, `source_event_ids`, `model`, `created_at`, `schema_version` | `uk_digest_id`: `{ digest_id: 1 }` (unique)<br>`idx_radar_created`: `{ radar_id: 1, created_at: -1 }`<br>`ttl_created_at`: `{ created_at: 1 }` (`expireAfterSeconds: 7776000`, 90 天) |
| **`qa_logs`** | 库内有据 AI 追问审计日志（Slice 5，严格只基于 `safety_status=passed` 语料，30 天 TTL 清理） | `qa_id`, `user_id`, `scope_type` (`global`\|`channel`\|`event`\|`radar`), `scope_id`, `question`, `answer`, `key_points` (`[{ text, cite_id }]`), `citations`, `insufficient_evidence`, `safety_status` (`passed`\|`refused`), `model`, `latency_ms`, `created_at`, `schema_version` | `uk_qa_id`: `{ qa_id: 1 }` (unique)<br>`idx_user_created`: `{ user_id: 1, created_at: -1 }`<br>`ttl_created_at`: `{ created_at: 1 }` (`expireAfterSeconds: 2592000`, 30 天) |
| **`saved_events`** | **个人情报库收藏与批注**（支持自定义分组、标签、置顶与专题简报导出；读查询实时关联 `events` 严格过滤 `safety_status == "passed"`） | `saved_id` (`sav_<12hex>`), `user_id`, `event_id`, `cluster_id`, `folder` (默认 `"默认收藏"`), `tags` (`string[]`), `note`, `pinned` (`boolean`), `created_at`, `updated_at` | `uk_saved_id`: `{ saved_id: 1 }` (unique)<br>`uk_user_event`: `{ user_id: 1, event_id: 1 }` (unique)<br>`idx_user_folder_updated`: `{ user_id: 1, folder: 1, updated_at: -1 }` |

> **Slice 7 `users` 字段演进与向后兼容规则**：
> - `email_verified` (`boolean`)：新注册经 6 位邮箱 OTP 校验通过后写入 `true`；引导管理员（Bootstrap Admin）默认为 `true`；历史遗留文档缺失或为 `null` 时按 `true` 处理，不破坏存量账号登录。
> - `token_version` (`int64`)：新建账号默认 `1`；历史遗留文档缺失、`null` 或 `<= 0` 时按 `1` 处理；改密（`/password/change`）、重置密码（`/password/reset`）与全设备登出（`/logout` 且 `all_devices=true`）时原子递增 `+1`，旧 JWT（含缺失 `tv` 声明的历史 Token，按 `1` 解析）立即失效。
> - `password_updated_at`（可空 ISO-8601 UTC 字符串 / BSON UTC `Date`）：记录最近一次改密或重置密码时间；存量文档可为 `null`。

---

## 3. Redis Auth 安全键前缀规范（Slice 7，`StringRedisTemplate` + 本地 TTL 降级）

| Key 模式 | Value 格式 | TTL | 用途 |
| :--- | :--- | :--- | :--- |
| **`pulse:auth:otp:{purpose}:{email}`** | JSON `{ "code_hash": "...", "attempts": 0 }` | `600s`（可配置 `PULSEHUB_AUTH_OTP_TTL_SECONDS`） | 保存加盐 SHA-256 6 位验证码哈希与失败尝试计数（连续 5 次失败或单次消费后立即失效） |
| **`pulse:auth:otp_cd:{purpose}:{email}`** | `"1"` | `60s`（可配置 `PULSEHUB_AUTH_OTP_COOLDOWN_SECONDS`） | 按 `(purpose, email)` 维度强制发送冷却窗口（冷却期内返回 `42901`） |
| **`pulse:auth:revoked_jti:{jti}`** | `"1"` | 剩余 JWT TTL（最小 `60s`） | 单设备登出（`all_devices=false`）JWT `jti` 吊销黑名单 |
| **`pulse:auth:tv:{user_id}`** | `"{token_version}"` | `300s` | `token_version` 高频校验缓存（缓存未命中或 Redis 异常时回源 MongoDB `users` 校验） |

---

## 4. Qdrant 向量集合补充（写入统一归口 `worker-py`）

- **`articles_vec`**：1024 维 Cosine 向量（`BAAI/bge-m3`），确定性 Point ID 为 `int(md5(fingerprint)[:15], 16)`；Payload 包含 `article_id`、`source_id`、`cluster_id`、`channel_key`、`published_at_ts`、`safety_status`；启动时为 `safety_status`、`channel_key`、`published_at_ts` 建立 Payload Index 以支持过滤下推。
- **`radars_vec`**（Slice 2 经 `pulse:radar_sync` 正式启用）：1024 维 Cosine 向量（`BAAI/bge-m3`），确定性 Point ID 为 `int(md5("radar:" + radar_id)[:15], 16)`；Payload 包含 `radar_id`、`user_id`、`channel_keys`、`enabled`、`min_match_score`；启动时为 `enabled`、`user_id` 建立 Payload Index。

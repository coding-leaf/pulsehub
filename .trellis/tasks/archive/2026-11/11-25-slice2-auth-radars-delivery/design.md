# Slice 2 Technical Design (`contracts v0.3`)

> **原则**：KISS、非必要不抽象（Rule of Three）、深模块（窄入口隐藏内部复杂度）、低参数（≤ 3 参数或显式不可变配置/请求对象）、全链路 `snake_case`。

---

## 1. 跨端契约升级（`contracts/` `v0.2` → `v0.3`）

### 1.1 MongoDB 集合细化（`contracts/mongodb-schema.md`）
沿用既有 13 集合规划，对 Slice 2 正式启用的 5 个控制面集合冻结字段与索引：

1. **`users`**
   - 字段：`user_id`, `workspace_id`（默认与 `user_id` 相同，预留多租户）, `email`（小写 trim）, `display_name`, `password_hash`（`pbkdf2_sha256$<iter>$<salt_b64>$<hash_b64>`）, `role` (`user` | `admin`), `plan_tier` (`beta_free` | `pro`), `preferred_channels` (`string[]`), `rss_token`（32B hex/urlsafe 随机高熵字符串）, `status` (`active` | `disabled`), `created_at`, `updated_at`, `schema_version` (`"0.3"`)
   - 索引：`uk_user_id` (unique), `uk_email` (unique), `uk_rss_token` (unique, sparse)
2. **`radar_rules`**
   - 字段：`radar_id`, `user_id`, `workspace_id`, `name`, `keywords` (`string[]`), `entities` (`string[]`), `semantic_query` (`string`), `channel_keys` (`string[]`, 空数组表示全频道), `qdrant_point_id` (`long | null`), `min_match_score` (`double`, 默认 `0.62`, 范围 `0.40–0.95`), `enabled` (`boolean`), `last_matched_at` (`Instant | null`), `created_at`, `updated_at`, `schema_version`
   - 索引：`uk_radar_id` (unique), `idx_user_enabled` (`{ user_id: 1, enabled: 1 }`)
3. **`notification_channels`**
   - 字段：`channel_config_id`, `user_id`, `workspace_id`, `channel_type` (`in_app` | `feishu` | `dingtalk` | `wecom` | `email` | `rss`), `label` (`string`, 如“研发群飞书机器人”), `target_masked` (`string`), `target_encrypted` (`string | null`, AES-256-GCM 密文), `enabled` (`boolean`), `verified` (`boolean`), `created_at`, `updated_at`, `schema_version`
   - 索引：`uk_channel_config_id` (unique), `idx_user_type` (`{ user_id: 1, channel_type: 1 }`)
4. **`delivery_logs`**（兼作站内消息与全渠道幂等审计）
   - 字段：`delivery_id`, `idempotency_key`, `user_id`, `radar_id`, `radar_name`, `event_id`, `event_title`, `event_summary_lead`, `channel_key`, `channel_type`, `match_score`, `matched_terms` (`string[]`), `status` (`queued` | `sent` | `failed` | `skipped`), `read_at` (`Instant | null`, 站内信已读时间), `attempt_count`, `error_message`, `sent_at`, `created_at`, `schema_version`
   - 索引：`uk_idempotency_key` (unique), `idx_user_created` (`{ user_id: 1, created_at: -1 }`), `idx_user_inapp_read` (`{ user_id: 1, channel_type: 1, read_at: 1, created_at: -1 }`)
5. **`quota_usage`**
   - 字段：`user_id`, `day` (`YYYY-MM-DD`, UTC), `metric` (`radar_matches` | `webhook_pushes` | `exports` | `api_requests`), `used` (`int`), `limit` (`int`), `updated_at`, `schema_version`
   - 索引：`uk_user_day_metric` (unique)

### 1.2 Redis Streams 契约冻结（`contracts/redis-streams.md` `v0.3`）
- **`pulse:radar_sync`**（Java → Python，Consumer Group `cg-worker-radars`）：
  - `event_type`: `radar.upserted` | `radar.deleted`
  - `payload`:
    ```json
    {
      "radar_id": "rdr_01abc...",
      "user_id": "usr_01xyz...",
      "name": "国产大飞机与核电进展",
      "semantic_query": "关注国产核电项目开工与商业客机航线交付进展",
      "keywords": ["核电", "C919"],
      "entities": ["中广核", "中国商飞"],
      "channel_keys": ["business_industry", "ai_tech"],
      "min_match_score": 0.62,
      "enabled": true
    }
    ```
- **`pulse:radar_matches`**（Python → Java，Consumer Group `cg-api-notifications`）：
  - `event_type`: `radar.matched`
  - `payload`:
    ```json
    {
      "radar_id": "rdr_01abc...",
      "user_id": "usr_01xyz...",
      "event_id": "evt_1a2b3c...",
      "channel_key": "business_industry",
      "match_score": 0.84,
      "matched_terms": ["核电", "中广核"],
      "idempotency_key": "rm:usr_01xyz...:rdr_01abc...:evt_1a2b3c..."
    }
    ```
  - **幂等键分层**：Worker 生成事件-雷达级 `match_key = "rm:{user_id}:{radar_id}:{event_id}"`；Java 在扇出到每个渠道时拼接渠道维度：`delivery_idempotency_key = "{match_key}:{channel_type}:{channel_config_id}"`（站内信固定 `in_app`），写入 `delivery_logs` 靠 `uk_idempotency_key` 唯一索引严格防重。

### 1.3 REST API 契约（`contracts/openapi-skeleton.yaml` `v0.3`）
全部响应沿用统一信封 `{ code, message, data, trace_id }`（`snake_case`），除 `GET /api/v1/rss/{rss_token}.xml` 返回 `application/rss+xml; charset=utf-8`：

| 分组 | 方法与路径 | 鉴权 | 说明 |
| :--- | :--- | :--- | :--- |
| Auth | `POST /api/v1/auth/register` | Public + 限流 | 邮箱+密码注册（自动生成 `rss_token` 与默认 `in_app` 通知渠道），返回 `{ access_token, expires_in, user }` |
| Auth | `POST /api/v1/auth/login` | Public + 限流 | 邮箱+密码登录，返回 `{ access_token, expires_in, user }` |
| Auth | `GET /api/v1/auth/me` | Bearer | 返回当前用户资料、当日 `quotas` 列表与 `rss_url` |
| Auth | `POST /api/v1/auth/rss-token/rotate` | Bearer + 限流 | 重置高熵 `rss_token` 并返回新订阅链接 |
| Radars | `GET /api/v1/radars` | Bearer | 当前用户的主题雷达列表 |
| Radars | `POST /api/v1/radars` | Bearer + 限流 | 创建雷达（`beta_free` 最多 10 条），写库并发布 `radar.upserted` |
| Radars | `PATCH /api/v1/radars/{radar_id}` | Bearer | 更新雷达规则/启停，写库并发布 `radar.upserted` |
| Radars | `DELETE /api/v1/radars/{radar_id}` | Bearer | 删除雷达，写库并发布 `radar.deleted` |
| Channels | `GET /api/v1/notification-channels` | Bearer | 列出当前用户通知渠道（仅 `target_masked`） |
| Channels | `POST /api/v1/notification-channels` | Bearer + 限流 | 新增通知渠道（SSRF 校验 + AES-256-GCM 加密） |
| Channels | `PATCH /api/v1/notification-channels/{id}` | Bearer | 启停或更新标签/目标 |
| Channels | `DELETE /api/v1/notification-channels/{id}` | Bearer | 删除渠道（内置 `in_app` 允许启停，不允许删除） |
| Channels | `POST /api/v1/notification-channels/{id}/test` | Bearer + 限流 | 向该渠道发送一条安全测试消息（受 `webhook_pushes` 配额与滑窗限流约束） |
| Inbox | `GET /api/v1/notifications` | Bearer | 分页查询站内雷达命中消息（支持 `unread_only=true`、`radar_id` 过滤），含 `unread_count` |
| Inbox | `POST /api/v1/notifications/{delivery_id}/read` | Bearer | 单条标为已读 |
| Inbox | `POST /api/v1/notifications/read-all` | Bearer | 全部标为已读 |
| RSS | `GET /api/v1/rss/{rss_token}.xml` | Token | 个人安全 RSS 2.0 XML（仅返回命中该用户雷达的 `safety_status == "passed"` 事件，最多 30 条） |
| Admin Guard | `GET /api/v1/admin/overview` | Bearer + `ADMIN` | Slice 2 轻量 RBAC 验收探针（返回用户/雷达/投递计数概览；普通用户返回 `40301`） |

---

## 2. Java 控制面深模块设计 (`apps/api-java`)

不引入 Spring Security 全家桶（避免测试与 CORS 配置膨胀），也无需外部 JJWT 依赖——使用 JDK 21 标准加密库构建 4 个边界清晰的深模块：

1. **`security/` 包（认证、密码、加解密、RBAC）**：
   - `PasswordHasher`：JDK 原生 `PBKDF2WithHmacSHA256`（16B 随机盐、120,000 次迭代、常量时间比对 `MessageDigest.isEqual`）。
   - `JwtTokenProvider`：标准 HS256 JWT（Header.Payload.Signature Base64URL + `HmacSHA256`），载荷含 `sub` (`user_id`), `email`, `role`, `plan_tier`, `iat`, `exp`（默认 24h）。
   - `SecretBox`：AES-256-GCM 加密/解密 `notification_channels.target_encrypted`（12B 随机 IV + 128-bit AuthTag，密钥经 SHA-256 派生自 `pulsehub.security.encryption-secret`，未单独配置时回退 `jwt-secret`）及统一 `maskTarget(channelType, rawTarget)`。
   - `AuthInterceptor` + `@RequireAuth(roles = ...)` 注解 + `AuthContext`（`HttpServletRequest` attribute / `AuthenticatedUser` record）：注册于 `WebConfig`，简洁明了，MockMvc 与集成测试零摩擦。
   - `BootstrapAdminInitializer`：仅当显式配置 `pulsehub.security.bootstrap-admin-email` 与 `bootstrap-admin-password` 时，启动幂等创建管理员账号（不硬编码默认密码）。

2. **`ratelimit/` & `quota/` 包（配额防超发 + Redis 滑动窗口）**：
   - `QuotaService`：使用 `MongoTemplate.findAndModify` 实现单文档原子防超发扣减：
     - 先 upsert 初始文档（`used: 0, limit: defaultLimit`）或采用原子条件：`Query(user_id, day, metric, used < limit)` + `Update.inc("used", 1)`；失败则抛出 `PulseHubException(ErrorCode.QUOTA_EXCEEDED)`。
     - `beta_free` 默认日上限（可配置）：`radar_matches: 100`, `webhook_pushes: 50`, `exports: 30`, `api_requests: 500`。
     - `GET /api/v1/events/{id}/export?format=markdown`：若请求带登录态则计入 `exports` 配额；匿名请求按 IP 走滑动窗口限流。
   - `SlidingWindowRateLimiter`：基于 Redis `ZSET` 的原子 Lua 脚本（`ZREMRANGEBYSCORE` → `ZCARD` → `ZADD` → `PEXPIRE`），Key 前缀 `pulse:ratelimit:{scope}:{subject}`；Redis 不可用时记录告警并采取保护策略（写接口与鉴权接口 Fail-Closed 或降级本地计数，测试可 mock）。

3. **`notification/` 包（多渠道投递、SSRF 防护、MailSender 抽象）**：
   - `WebhookUrlValidator`：仅允许 `https://` + 官方域名白名单（飞书 `open.feishu.cn` / `open.larksuite.com`、钉钉 `oapi.dingtalk.com`、企微 `qyapi.weixin.qq.com`）；拦截内网/回环地址（`127.0.0.0/8`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `localhost`）。
   - `MailSender` 接口（业务抽象）：
     - `DevLogMailSender`（默认激活：未配置 `SMTP_HOST` 时将脱敏收件人、主题、摘要写入结构化日志并返回成功）；
     - `SmtpMailSender`（条件激活：当 `SMTP_HOST` 非空且可用时通过 Jakarta Mail / SMTP 发送；为保持离线 Maven 构建稳定，仅在本地 Maven 缓存支持时引入或采用标准无阻塞封装，先实测 Maven 可用性或用纯 JDK/已有依赖方案确认）。
   - `NotificationDispatcher`：统一路由 `in_app` / `feishu` / `dingtalk` / `wecom` / `email`：
     - 使用 JDK 21 内置 `java.net.http.HttpClient`（connectTimeout=3s, readTimeout=5s）发送飞书/钉钉/企微 JSON 卡片/Markdown；
     - 投递前插入 `delivery_logs`（带 `uk_idempotency_key`），捕抓 `DuplicateKeyException` 直接静默幂等返回。
   - `RadarMatchesStreamPoller`：复用与 `SummaryCompletedStreamPoller` 一致的 Consumer Group（`cg-api-notifications`）+ `XAUTOCLAIM` + 3 次重试进 `pulse:dlq` 模式；收到 `radar.matched` 后：
     1. 查询 MongoDB `events` 核验 `safety_status == "passed"`（不通过直接 ACK 丢弃并记录日志）；
     2. 核验 `radar_rules` 存在且归属 `user_id` 且 `enabled == true`；
     3. 原子扣减 `radar_matches` 配额（超额记 `status="skipped"`）；
     4. 对用户所有已启用渠道逐一幂等投递（Webhook/Email 额外扣减 `webhook_pushes` 配额）。
   - `PersonalRssService`：根据 `rss_token` 查用户 → 查该用户最近 30 条已命中且不重复的 `event_id`（来自 `delivery_logs`）→ 批量查 `events` 并硬过滤 `safety_status == "passed"` → 生成严格 XML 转义的 RSS 2.0 文档。

---

## 3. Python 计算面深模块设计 (`apps/worker-py`)

1. **`bus/streams.py` 泛化**：
   - 将 `_read_pending_and_new` 与 `consume_summary_requests` 底层公共循环抽为 `consume_stream(redis_client, stream, group, consumer_name, handler, ...)`，保留原 `consume_summary_requests` 签名向后兼容；
   - 新增 `CONSUMER_GROUP_RADARS = "cg-worker-radars"` 与 `consume_radar_sync(...)`；
   - `cli.py consume` 单进程内轮询两个流（短阻塞 `block_ms=1000` 交替拉取 `pulse:summary_requests` 与 `pulse:radar_sync`），单 daemon 即可支撑全部异步任务，运维与本地联调零负担。

2. **`storage/stores.py` 扩展**：
   - `QdrantStore.ensure_radars_collection()`：创建/确保 `radars_vec`（1024 维 Cosine）及 `user_id`、`enabled`、`channel_keys` Payload 索引；
   - 新增 `upsert_radar_vector(point_id, vector, payload)`、`delete_radar_vector(point_id)`、`search_matching_radars(vector, channel_key, limit=50)`（带 `enabled=true` filter）；
   - `MongoStore` 新增 `ensure_slice2_indexes()` 与雷达查询辅助方法（`get_radar`、`set_radar_point_id`、`list_recent_ready_safe_events(hours=72, limit=40)`、`get_cluster_centroid(cluster_id)`）。

3. **`pipeline/radar_matcher.py`（核心深模块）**：
   - 确定性 Point ID：`radar_point_id(radar_id) = int(hashlib.md5(f"radar:{radar_id}".encode()).hexdigest()[:15], 16)`；
   - **文本构建**：将 `name`、`semantic_query`、`keywords`、`entities` 拼接为干净短文本，调用已有 `SiliconFlowEmbedder`（`BAAI/bge-m3`）生成 1024 维向量（若无 API Key 或调用异常，降级为纯关键词/实体匹配并告警，不阻塞主链路）；
   - **混合匹配评分**（`compute_hybrid_score`）：
     - 频道硬过滤：若 `radar.channel_keys` 非空且不包含 `event.channel_key`，直接排除；
     - 安全硬过滤：`event.safety_status != "passed"` 直接排除；
     - 词汇命中：`matched_terms` = `keywords + entities` 中在 `event.title + event.summary_lead`（不区分大小写）出现的去重词表；
     - `lexical_score = min(1.0, 0.55 + 0.15 * len(matched_terms))`（命中 ≥ 1 词起跳 0.70，命中 ≥ 3 词满 1.0；未命中为 0.0）；
     - 最终分：`score = max(semantic_score, lexical_score)` 当有词命中时加微幅融合加成 `min(1.0, 0.65 * semantic_score + 0.35 * lexical_score + 0.12)`，保证“跨语言纯语义命中”和“精准中文专有名词命中”都能稳定过阈值（默认 `min_match_score = 0.62`）；
   - **双触发入口**：
     - `sync_radar_rule(envelope)`：处理 `radar.upserted` / `radar.deleted`；若 `enabled=true`，同步向量后对近 72h 已有安全综述事件回溯匹配 Top 5 并发布 `pulse:radar_matches`；
     - `match_event_against_radars(cluster_id)`：由 `pipeline/runner.py` 在 Stage-2 综述成功且 `safety_status == "passed"` 后自动调用，发布所有命中的 `pulse:radar_matches`。

---

## 4. Vue 3 前端设计 (`apps/web`)

严格遵守 `.trellis/spec/frontend/design-system.md`（浅色优先 `#F8F9FA` / `#FFFFFF` / `#1F7A8C`，深色石墨 `#1F2124`，零波光/零渐变，64px 左侧 Icon Rail `sm:` 始终可见，自然中文文案）：

1. **基础层**：
   - `apps/web/index.html`：标题改为 `PulseHub 脉络智汇 — 事件追踪与主题雷达`。
   - `src/types/auth.ts`、`src/types/radars.ts`、`src/types/notifications.ts`（全部严格 `snake_case` 与 OpenAPI v0.3 对齐）。
   - `src/services/api.ts`：自动附加 `Authorization: Bearer <token>`；遇到 `40101` 时触发登出并跳转登录页；导出标准化错误对象（`code`, `message`）以便页面精准展示配额/限流/密码错误提示。
   - `src/stores/auth.ts`：管理 `token`、`user`、`quotas`、`rssUrl`、`unreadCount`、`isAuthenticated`、`isAdmin`；应用启动时若存在 token 则拉取 `/api/v1/auth/me` 与未读数。
2. **导航与权限 (`App.vue` + `router/index.ts`)**：
   - 左侧 64px Icon Rail：
     - 公共入口：「广场」(`/`)、「雷达」(`/radars`)、「消息」(`/notifications`，登录后带未读小红点)；
     - 管理员入口：「管理」(`/admin`) **仅 `v-if="authStore.isAdmin"` 渲染**；
     - 底部区：主题切换 + 账号入口（未登录显示「登录」图标，已登录显示用户名首字母头像按钮，点击展开轻量退出/账号浮层）。
   - 路由守卫：`/radars`、`/notifications` 需登录；`/admin` 需 `isAdmin`（非管理员自动跳转 `/`）。
3. **三大核心页面**：
   - **`LoginView.vue`**：居中极简白底卡片（max-w-md），支持「登录 / 注册」Tab 切换，注册可选填昵称，表单校验清晰，错误反馈直白，登录成功跳回 `route.query.redirect || '/'`。
   - **`RadarsView.vue`**：
     - 顶部简洁标题 +「新建雷达」主按钮 + 轻量当日用量条（自然文案如“已启用 2 / 10 条雷达 · 今日匹配 4 / 100”）；
     - 雷达卡片列表（名称、自然语言关注描述、关键词/实体胶囊、订阅频道、阈值、启停开关、编辑/删除）；
     - 侧边抽屉或清洁表单面板用于创建/编辑雷达（支持逗号/回车快速添加关键词与实体标签、多选频道、匹配灵敏度滑块）。
   - **`NotificationsView.vue`**：
     - 顶部双 Tab：「命中消息」（带未读角标）与「推送与订阅」；
     - 「命中消息」Tab：雷达筛选、仅看未读开关、「全部标为已读」按钮、简洁消息列表（命中事件标题、客观导语、来源雷达标签、匹配词胶囊、匹配度、相对时间，点击直达 `/events/:event_id` 并自动标为已读）；
     - 「推送与订阅」Tab：
       - 个人 RSS 卡片（一键复制订阅链接 + 重置链接按钮 + 简洁说明）；
       - 推送渠道卡片列表（站内信、飞书、钉钉、企业微信、邮件），支持新增 Webhook/邮件渠道、启停开关、「发送测试」按钮（实时 toast 反馈结果）与删除。

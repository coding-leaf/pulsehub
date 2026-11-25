# Slice 2 PRD: 账号与 RBAC 控制面、配额限流、个人主题雷达与多渠道推送

> **任务标识**：`11-25-slice2-auth-radars-delivery`  
> **所属里程碑**：PulseHub V1（脉络智汇）4-Slice 垂直闭环 · **Slice 2**  
> **前置基线**：Slice 1 核心脉络闭环 + Perplexity 风格浅色极简 UI 设计系统已归档（`fa6aec4`）

---

## 1. 目标与价值

在 Slice 1 公开「探索广场 + 事件脉络详情」基础上，补齐 SaaS 控制面与个人订阅闭环，使 PulseHub 从只读公开浏览升级为可注册、可配雷达、可多渠道触达的个人主题追踪产品：

1. **轻量合规的个人账号与 RBAC**：支持邮箱 + 密码注册/登录、无状态 JWT 鉴权、`user` / `admin` 角色隔离（普通用户完全不可见 `/admin` 入口且接口受 RBAC 拦截）。
2. **真实防超发的公测配额与限流**：免费公测期（`plan_tier: "beta_free"`）接入 MongoDB 原子条件更新配额（`quota_usage`）与 Redis 滑动窗口限流，兼顾成本保护与未来商业化平滑切换。
3. **跨语言个人主题雷达**：用户用自然语言 + 关键词 + 实体 + 频道创建个人雷达；Java 通过 `pulse:radar_sync` 同步至 Python Worker 写入 Qdrant `radars_vec`；事件综述完成或雷达新建/更新时，Worker 执行「语义向量 + 关键词/实体」混合匹配并发布 `pulse:radar_matches`。
4. **多渠道幂等投递与个人 RSS**：Java 消费 `pulse:radar_matches`，二次核验 `safety_status == "passed"` 后按 `idempotency_key` 幂等投递至站内消息中心、飞书/钉钉/企微 Webhook、可选邮件（支持无 SMTP 时的 `DevLogMailSender` 降级）与个人高熵 Token RSS 2.0 订阅源。
5. **消费级前端体验**：将 `/login`、`/radars`、`/notifications` 从占位页升级为真实可用的消费级页面，严格遵守浅色优先、无深黑/无波光、64px 左侧 Icon Rail 与自然中文文案规范；顺带清理 `index.html` 标题中残留的“多源事件脉络”字样。

---

## 2. 范围界定（In / Out of Scope）

### In Scope
- **Contracts v0.3**：升级 `contracts/openapi-skeleton.yaml`、`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/README.md`，新增 Slice 2 契约夹具（`contracts/fixtures/stream_radar_sync.json`、`stream_radar_match.json`）。
- **Control Plane (`apps/api-java`)**：
  - 账号注册 / 登录 / 当前用户信息（含当日配额摘要与 RSS Token 概览）/ 个人 RSS Token 重置；
  - 可选环境变量引导初始管理员（`PULSEHUB_BOOTSTRAP_ADMIN_EMAIL` / `PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD`）；
  - JWT 无状态鉴权过滤与 `user` / `admin` RBAC 注解或拦截器；
  - 原子 `quota_usage` 扣减服务（`findAndModify` + `used < limit` 守卫）与 Redis ZSET 滑动窗口限流器；
  - `radar_rules` CRUD（上限校验、发布 `pulse:radar_sync`）；
  - `notification_channels` CRUD + AES-256-GCM 敏感目标加密存储与脱敏回显 + Webhook SSRF 防护 + 实时发送测试消息；
  - `pulse:radar_matches` Consumer Group（`cg-api-notifications`）消费、Fail-Closed 安全复核、基于 `delivery_logs.idempotency_key` 的幂等投递引擎（站内 / 飞书 / 钉钉 / 企微 / MailSender）；
  - 站内消息列表、未读数查询、单条/全部标为已读；
  - 个人安全 RSS 2.0 XML 导出：`GET /api/v1/rss/{rss_token}.xml`。
- **Data & AI Plane (`apps/worker-py`)**：
  - `init-db` 自动初始化 Qdrant `radars_vec`（1024 维 Cosine + payload 索引）与 Slice 2 相关 MongoDB 索引；
  - `cli.py consume` 并行/轮询消费 `pulse:summary_requests`（`cg-worker-synthesis`）与 `pulse:radar_sync`（`cg-worker-radars`），共享统一 Consumer Group + `XAUTOCLAIM` + DLQ 引擎；
  - 雷达向量同步（`BAAI/bge-m3` 编码 → Upsert/Delete Qdrant `radars_vec` → 回写 `radar_rules.qdrant_point_id`）；
  - 混合雷达匹配引擎（语义相似度 + 关键词/实体命中加权 + 频道过滤 + `min_match_score` 门槛），在两个时机触发：
    1. Stage-2 事件综述成功且 `safety_status == "passed"` 时匹配所有已启用雷达；
    2. `radar.upserted` 且 `enabled == true` 时对近 72h 已综述安全事件执行一次即时回溯匹配（Top 5），让新雷达立即可见命中；
  - 发布 `pulse:radar_matches`（含确定性 `idempotency_key`）。
- **Web SPA (`apps/web`)**：
  - Pinia `auth` Store（JWT 持久化、启动拉取 `/api/v1/auth/me`、登出清理）与 `api.ts` 自动注入 `Authorization: Bearer` 及 401 处理；
  - 左侧 64px Icon Rail：登录态头像/登出入口、消息中心未读红点、`isAdmin` 条件渲染 `/admin` 入口；
  - 路由守卫：`/radars`、`/notifications` 未登录跳转 `/login?redirect=...`；`/admin` 非管理员重定向 `/`；
  - 真实 `/login`（登录/注册切换）、`/radars`（雷达列表、创建/编辑抽屉、开关、删除、公测配额提示）、`/notifications`（命中消息流 + 已读管理 + 推送渠道配置 + 测试推送 + 个人 RSS 复制/重置）；
  - 清理 `apps/web/index.html` `<title>` 残留词。

### Out of Scope（延后至后续切片）
- 库内 AI 追问问答（Slice 2.5）；
- 扩展至 25+ 信源、封面图抓取、`heat_timeseries` 趋势看板与 `ai_budget_daily` 熔断（Slice 3）；
- `/admin` 完整运维控制台界面与 `pulse:ops_commands`（Slice 4，本切片仅确保 RBAC 拦截与非管理员隐藏入口）；
- 第三方 OAuth 登录 / 手机短信验证码 / 在线支付。

---

## 3. 安全与合规红线（不可违背）

1. **Fail-Closed 安全双保险**：
   - Python 匹配引擎严禁扫描或命中 `safety_status != "passed"` 的事件簇/文章；
   - Java 投递消费端收到 `pulse:radar_matches` 后，必须重新查询 MongoDB `events` 核验 `safety_status == "passed"`，未通过直接跳过并记录审计日志；
   - 个人 RSS 2.0 XML 严禁输出任何非 `passed` 事件。
2. **绝不泄露敏感凭据**：
   - `password_hash`、`target_encrypted`、`rss_token`（除用户本人 `me` / RSS 管理接口）绝不出现在日志或非本人响应中；
   - `notification_channels` 响应只返回 `target_masked`（如 `https://open.feishu.cn/.../****9a2f`）。
3. **Webhook SSRF 防护**：
   - 飞书/钉钉/企微 Webhook 仅允许 `https://` 且校验标准官方域名后缀（`open.feishu.cn`、`open.larksuite.com`、`oapi.dingtalk.com`、`qyapi.weixin.qq.com`）；若需本地测试自定义地址，仅当显式配置 `pulsehub.webhook.allow-custom-hosts=true` 时放行，且始终拒绝回环/内网 IP（除非显式测试 mock）。
4. **RBAC 与最小暴露**：
   - `/api/v1/admin/**`（含占位健康检查或未来接口）强校验 `role == "admin"`，普通用户返回 `40301`；
   - 所有雷达/通知渠道/站内消息 CRUD 均按 `user_id` 强归属隔离，跨用户访问一律返回 `40401`。

---

## 4. 验收标准（Definition of Done）

1. **离线质量门禁全绿**：
   - `docker compose -f deploy/docker-compose.yml config -q`
   - `mvn -f apps/api-java/pom.xml test`
   - `python -m pytest apps/worker-py/tests`
   - `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`
   - `pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build`
2. **真实端到端联调闭环通过**：
   - 注册普通账号 → 登录获取 JWT → 确认普通用户无法访问 `/admin` 且左侧 Rail 不显示管理图标；
   - 创建一条覆盖现有库内话题的个人雷达（如“核电 / AI / 华为 / 芯片”）→ Java 写入 `radar_rules` 并发布 `pulse:radar_sync` → Python Worker 消费并写入 Qdrant `radars_vec`，回溯匹配近 72h 安全事件并发布 `pulse:radar_matches` → Java 消费并幂等写入 `delivery_logs`；
   - 打开 `/notifications` 可见真实命中消息卡片并能标为已读、点击跳转详情；
   - 访问 `GET /api/v1/rss/{rss_token}.xml` 返回合法 RSS 2.0 XML，仅含该用户命中且 `safety_status == "passed"` 的事件；
   - 配置邮件渠道（无 SMTP）触发测试推送走 `DevLogMailSender` 成功记录；触发重复投递验证 `uk_idempotency_key` 不产生重复记录；
   - 视觉验收：通过 `browser` 子代理在 `960x900` 分屏与 `1440x900` 宽屏下实测 `/login`、`/radars`、`/notifications` 与左侧 Rail（浅色与深色模式），确认无溢出、无硬编码生硬术语、无未授权管理入口。

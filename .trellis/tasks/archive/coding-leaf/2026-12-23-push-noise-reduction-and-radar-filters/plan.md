# Plan: push-noise-reduction-and-radar-filters

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

彻底解决「**邮箱被逐条实时雷达推送占满**」痛点，落地 **零额外 Token 渠道级定时合并汇总（每日 / 工作日 / 每周一）**、**实时渠道 4 道防洪闸门** 与 **雷达排除词 / 信源黑白名单** 精准降噪：

```mermaid
flowchart LR
    M["radar_matcher.py<br/>排除词 / 信源黑白名单过滤<br/>72h 回溯打标 is_backfill=true"] -->|pulse:radar_matches| D["RadarMatchDeliveryService"]
    D --> InApp["站内收件箱 (in_app)<br/>全量保留、零丢失"]
    D --> Gate{"实时外部推送闸门<br/>1) is_backfill 跳过<br/>2) push_mode=digest_only 跳过<br/>3) 免打扰时段跳过<br/>4) 超渠道每日上限跳过"}
    Gate -->|放行| Ext["实时外部推送 (飞书/钉钉/企微/可选邮箱)"]
    ChSched["ChannelDigestSchedulerService<br/>每天 / 仅工作日 / 每周一到点触发"] --> ZeroTok["零 Token 汇编（复用 Stage-2 共享摘要）<br/>按雷达分组 + Fail-Closed 复核 + 0 新增不发空信"]
    ZeroTok --> DigestOut["每渠道仅发 1 封《情报汇总》"]
```

1. **契约先行（`contracts/`）**：
   - `mongodb-schema.md`：
     - `notification_channels` 新增向后兼容字段：
       - `push_mode`：`"realtime" | "digest_only"`（新建与存量 `email` 默认 `"digest_only"`，IM 机器人默认 `"realtime"`）。
       - `digest_frequency`：`"daily" | "weekdays" | "weekly_monday"`（默认 `"daily"`）。
       - `digest_time`：`"HH:mm"`（默认 `"08:30"`，按 `Asia/Shanghai` 执行）。
       - `last_digest_sent_day`：可空 `"YYYY-MM-DD"`（原子幂等防重发）。
       - `daily_push_limit`：可空整数 `1..200`（`realtime` 渠道每日上限，null 不限）。
       - `quiet_hours_enabled`（boolean，默认 `false`）、`quiet_start`（`"HH:mm"`，如 `"22:00"`）、`quiet_end`（`"HH:mm"`，如 `"08:00"`，支持跨午夜）。
     - `radar_rules` 新增向后兼容字段：`exclude_keywords`（最多 20 项）、`include_sources`（信源白名单，最多 30 项）、`exclude_sources`（信源黑名单，最多 30 项）。
     - `delivery_logs.alert_type` 新增 `channel_digest`。
   - `redis-streams.md`：`pulse:radar_matches` 新增可选布尔字段 `is_backfill`（默认 `false`；72h 历史回溯置 `true`）。
   - `openapi-skeleton.yaml`：同步 `NotificationChannel*` DTO、新增 `POST /api/v1/notification-channels/{channel_config_id}/digest-now`（手动试发一次汇总）以及 `Radar*` DTO 新增 `snake_case` 字段。
2. **Java API — 渠道级零 Token 定时汇总 + 实时防洪闸门 + 雷达过滤（`apps/api-java`）**：
   - `NotificationChannelDocument.java`、`NotificationChannelCreateRequest.java`、`NotificationChannelPatchRequest.java`、`NotificationChannelResponse.java`、`NotificationChannelService.java`、`NotificationChannelController.java`：
     - 保留向后兼容构造器；`effectivePushMode()`（空值 `email → "digest_only"`，其余 `→ "realtime"`）、`effectiveDigestFrequency()`（默认 `"daily"`）、`effectiveDigestTime()`（默认 `"08:30"`）。
     - 完整校验 `push_mode`、`digest_frequency`、`digest_time`、`daily_push_limit`（支持显式清空）、`quiet_start`/`quiet_end`（起止不能相同）。
   - 新增独立子模块 `ChannelDigestSchedulerService.java`（避免膨胀 `RadarMatchDeliveryService`）：
     - 每 60s 轮询启用的 `digest_only` 外部渠道，按 `Asia/Shanghai` 匹配 `digest_frequency`（`daily` 每天 / `weekdays` 周一至周五 / `weekly_monday` 每周一）与 `nowTime >= digest_time`，原子 `findAndModify` 抢占 `last_digest_sent_day != today`。
     - 汇总时间窗口内该用户的站内命中（`daily` 24h / `weekdays` 周一 72h 其余 24h / `weekly_monday` 7d），按事件去重并对所有事件做 **Fail-Closed 复核**（`events.safety_status == "passed"` + `BuiltInSensitiveWordGuard`），按雷达分组拼装「1 封」结构化汇总（复用 Stage-2 已生成的 `summary_lead` + 链接，**0 额外 LLM Token**，最多 20 条）；0 条新命中时静默跳过不发空邮件。
     - 复用 `ExternalNotificationDispatcher` 投递并写 `delivery_logs`（`alert_type = "channel_digest"`，幂等键 `ch_digest:{channelConfigId}:{today}`），消耗 1 次 `webhook_pushes` 配额。
     - 提供 `sendDigestNow(user, channelConfigId)` 供 `POST /api/v1/notification-channels/{channel_config_id}/digest-now`（限流保护）即时测试/补发汇总。
   - `RadarMatchPayload.java` & `RadarMatchDeliveryService.java`：
     - 站内收件箱（`in_app`）**始终全量入箱**。
     - 外部渠道在扣 `webhook_pushes` 配额前按序执行 4 道防洪闸门：① `is_backfill == true` 跳过；② `effectivePushMode() == "digest_only"` 跳过；③ 命中免打扰时段记 `skipped (quiet_hours)`；④ 当日该渠道 `sent` 条数 ≥ `daily_push_limit` 记 `skipped (channel_daily_limit)`。
   - `RadarRuleDocument.java`、`RadarUpsertRequest.java`、`RadarPatchRequest.java`、`RadarPreviewRequest.java`、`RadarResponse.java`、`RadarService.java`、`RadarPreviewService.java`：
     - 新增 `exclude_keywords`、`include_sources`、`exclude_sources` 校验（含敏感词校验）、持久化、变更触发 `matchingCriteriaChanged` 重同步；`RadarPreviewService` 复用 `RadarTermAnalyzer.containsTerm` 在预览接口实时生效。
3. **Python Worker — 雷达排除词/信源过滤 + 72h 回溯打标（`apps/worker-py`）**：
   - `pipeline/radar_matcher.py`：
     - 在 `compute_hybrid_score` 前置执行排除词过滤（复用 `_keyword_matches_text` ASCII 词边界 + 大小写不敏感）与信源黑白名单过滤（同时匹配 `source_names` 与 `source_mosaic[].source_id`；多源事件仅在剔除黑名单后无剩余来源时才过滤，防误杀重大事件）。
     - `_is_radar_rule_blocked` 覆盖 `exclude_keywords` 合规拦截；`sync_radar_rule` 72h 回溯发往 `pulse:radar_matches` 一律打标 `is_backfill = True`。
4. **前端 Web — 渠道定时汇总与防洪配置 + 雷达降噪子组件（`apps/web`）**：
   - `types/notifications.ts`、`services/notifications.ts`、`NotificationChannelsTab.vue`（抽离独立子组件 `NotificationChannelPolicyForm.vue` 避免主组件过长）：
     - 新增/编辑外部渠道支持配置：**推送模式**（`定时合并汇总（推荐邮箱）` / `实时逐条推送`）、**汇总频率**（`每天` / `仅工作日` / `每周一`）与**汇总时刻**（默认 `08:30` 北京时间）、**实时每日上限**、**免打扰时段**；新建邮箱自动预选「定时合并汇总」。
     - 渠道卡片直观展示策略徽标，并为启用外部渠道提供「发一次今日汇总」快捷按钮。
   - `types/radars.ts`、`services/radars.ts`、独立子组件 `RadarNoiseFilterSection.vue` 挂接入 `RadarRuleDrawer.vue`：
     - 支持排除关键词标签输入与信源白/黑名单多选（复用 `fetchSourcesDirectory`），并实时联动右侧「匹配预览」。

- **留待后续切片**：
  - **Slice 3（个人情报库升级）**：情报库勾选事件一键直达新建研报 + 基于个人情报库的跨事件 AI 问答。
  - **Slice 4（研报进阶）**：定时自动生成 AI 专题研报（按配额与预算门禁控制成本，直推渠道）+ 自定义研报框架/模板。

## 不动区与风险
- **不动区**：不改动 `in_app` 站内通知收件箱逻辑、不改动 `intel_reports` 异步链路、不改动管理员运维告警（`AdminOpsAlertService`）、不改动单雷达现有 `RadarDigestSchedulerService`、不改动线上 `ssh aliyun` 部署（待本片验收后与 Slice 1 一并确认部署）。
- **风险与对策**：
  - **存量邮件渠道默认切为 `digest_only`（每日 `08:30` 零 Token 合并早报）**：上线即刻止住邮箱轰炸，同时保证次日早 8:30 仍能收到 1 封全雷达汇总早报（不会“沉默丢消息”）；如需逐条接收可随时在页面切回 `realtime`。
  - **跨 4 层一体闭环**：触达约 22 个核心文件，确认后以 `task start --large` 启动。

## 验证方式
1. Java 离线单测：`mvn -f apps/api-java/pom.xml test`（覆盖 `ChannelDigestSchedulerService` 每日/工作日/每周一频率判断、原子防重、0 新增不发空信、Fail-Closed 拦截与零 Token 汇编；`RadarMatchDeliveryService` 4 道防洪闸门；`RadarService` / `RadarPreviewService` 排除词与信源黑白名单）。
2. Python 离线单测与健康检查：`python -m pytest apps/worker-py/tests` 与 Worker `health` CLI（排除词、信源黑白名单、多源防误杀、72h 回溯 `is_backfill=True`）。
3. 前端检查与单测：`pnpm --dir apps/web type-check && pnpm --dir apps/web build && pnpm --dir apps/web exec vitest run`（新增 `NotificationChannelsTab` 与 `RadarRuleDrawer` 降噪/策略测试）。
4. 编排校验与门禁：`docker compose -f deploy/docker-compose.yml config -q`、`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`
  - Python：`apps/worker-py/src/pulsehub_worker/pipeline/radar_matcher.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/domain/NotificationChannelDocument.java`、`apps/api-java/src/main/java/com/pulsehub/api/notification/{NotificationChannelService,ChannelDigestSchedulerService,RadarMatchDeliveryService}.java`、`apps/api-java/src/main/java/com/pulsehub/api/api/NotificationChannelController.java`、`apps/api-java/src/main/java/com/pulsehub/api/messaging/RadarMatchPayload.java`、`apps/api-java/src/main/java/com/pulsehub/api/domain/RadarRuleDocument.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/{RadarService,RadarPreviewService}.java`、`apps/api-java/src/main/java/com/pulsehub/api/api/dto/{NotificationChannel*,Radar*}.java`
  - 前端：`apps/web/src/types/{notifications,radars}.ts`、`apps/web/src/services/notifications.ts`、`apps/web/src/components/notifications/{NotificationChannelsTab,NotificationChannelPolicyForm}.vue`、`apps/web/src/components/radars/{RadarNoiseFilterSection,RadarRuleDrawer}.vue`
- **决策与理由**：
  - **渠道级定期汇总采用「零 Token 共享摘要汇编」（弃用每次推送都调 LLM）**：PulseHub 所有热点事件在 Stage-2 入库时已生成全站共享的 `summary_lead`，按用户雷达分组汇编直接复用的成本为 **¥0 / 0 Token**，用户规模扩大也不会打爆 AI 预算；深度 AI 综合研报留到 Slice 4 走按量/套餐配额控制。
  - **支持 `daily / weekdays / weekly_monday` 三档频率 + 自定义时刻（默认每日 `08:30`）**：满足日报党、打工人工作日党、低频周报党三种节奏，且无新命中时静默跳过不发空邮件。
  - **存量及新建 `email` 默认 `digest_only`，IM 机器人默认 `realtime`**：最小化迁移打扰并立刻解决邮箱爆满。
- **Swarm 并行编排参数**：使用 `/swarm` + `gemini-helium-high`（Gemini Helium High）执行，互不重叠文件组：
  - `py-worker`：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`apps/worker-py/**`
  - `java-api`：`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `web-ui`：`apps/web/**`
  - `verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：用户确认本 `plan.md` 后，执行 `node .trellis/bin/cli.js task start push-noise-reduction-and-radar-filters --large` 进入 `building` 态，启动 Swarm 并行落地并验收。

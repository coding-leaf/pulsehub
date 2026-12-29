# Plan: report-custom-templates-and-schedules

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

为研报工坊与主题雷达补齐「**自定义研报框架模板**」与「**重点雷达定时自动出 AI 专题研报（配额/预算受控 + 可选外推摘要）**」闭环：

```mermaid
flowchart LR
    Tpl["自定义研报模板<br/>report_templates CRUD<br/>(2–6 章节骨架 + 口径)"] --> Manual["手动新建研报<br/>template_type=custom"]
    Tpl --> Sched["IntelReportScheduleService<br/>(每周一 / 每天到点 CAS 抢占)"]
    Sched --> ZeroEvt{"窗口内有新增<br/>已审校事件?"}
    ZeroEvt -->|0 起| Skip["静默跳过 · 0 配额 0 Token"]
    ZeroEvt -->|1–12 起| Queue["扣配额 + 落 queued<br/>XADD pulse:report_requests"]
    Manual --> Queue
    Queue --> Worker["worker-py report_engine<br/>动态章节提示词 + 6144 tokens"]
    Worker --> Done["completed + 站内 report_ready"]
    Done -->|notify_external=true| ExtPush["CAS external_notified_at<br/>ExternalNotificationDispatcher 推摘要+链接"]
```

1. **契约先行（`contracts/`）**：
   - `mongodb-schema.md`：新增 `report_templates` 集合（`template_id` 唯一索引 + `(user_id, updated_at)` 索引）；`intel_reports` 新增向后兼容字段 `custom_template_id`、`template_name`、`custom_sections`、`custom_tone`、`trigger_type`（`manual | scheduled`）、`notify_external_on_complete`、`external_notified_at`；`radar_rules` 新增向后兼容字段 `report_schedule_enabled`、`report_schedule_frequency`（`weekly_monday | daily`）、`report_schedule_time`（默认 `"09:00"`）、`report_schedule_template_type`、`report_schedule_custom_template_id`、`report_schedule_notify_external`、`last_scheduled_report_day`。
   - `redis-streams.md`：`pulse:report_requests` 载荷新增可选自定义模板字段 `template_name`、`custom_sections`、`custom_tone`。
   - `openapi-skeleton.yaml`：新增 `/api/v1/reports/templates` CRUD 接口；扩展 `GenerateReportRequest`、`ReportSummaryItem`、`ReportDetailPayload`、`PublicSharedReport` 及 `Radar*` DTO。
2. **Python Worker（`apps/worker-py`）**：
   - `ai/report_engine.py`：`VALID_TEMPLATE_TYPES` 新增 `"custom"`；`IntelReportRequest` 新增可选 `custom_template_id`、`template_name`、`custom_sections`、`custom_tone`；全部自定义字段经 `has_user_input_blocked_signal`、`has_investment_advice_signal`、`sanitize_leader_names` 守卫；`_build_system_prompt` 动态拼接自定义章节骨架与分析口径。
   - `storage/mongo_store.py`：同步 `report_templates` 集合索引定义。
3. **Java API（`apps/api-java`）**：
   - 新增独立子模块：`ReportTemplateDocument`、`ReportTemplateRepository`、`ReportTemplateDtos`、`ReportTemplateService`（单用户最多 20 套，敏感词 + 投顾词校验）、`ReportTemplateController`（`/api/v1/reports/templates`）。
   - `IntelReportDocument` / `IntelReportDtos` / `IntelReportService` / `MarkdownBriefRenderer`：支持 `template_type="custom"` + `custom_template_id`，将模板骨架快照落库（确保模板后续删改不影响历史研报读取与失败重试），展示与 Markdown 导出优先使用 `template_name`。
   - 新增独立子模块 `IntelReportScheduleService`：
     - `@Scheduled` 每 60s 按北京时间检查 `report_schedule_enabled=true` 雷达（默认 `weekly_monday` 省配额），原子 CAS `last_scheduled_report_day != today`，窗口内（周报 7 天 / 日报 24h）0 新增已审校事件静默跳过（不耗配额、不调 AI）；有新增时扣 `RADAR_DIGESTS` 配额入异步 `pulse:report_requests` 队列。
     - `@Scheduled` 每 30s 扫描 `status=completed && notify_external_on_complete=true && external_notified_at=null` 研报，CAS 标记 `external_notified_at`，Fail-Closed 复核后通过 `ExternalNotificationDispatcher` 向雷达关联外部渠道发送简洁摘要 + 直达链接（写 `delivery_logs` 幂等键 `report_ext:{reportId}:{channelConfigId}`）。
   - `RadarRuleDocument` / `RadarService` / `Radar*Request` / `RadarResponse`：新增定时出报 6 个可配字段与校验（不触发 Qdrant 重同步）；同步 `MongoIndexInitializer`（及 `MongoIndexInitializerTest`）。
4. **前端 Web（`apps/web`）**：
   - 新增独立子组件 `ReportTemplateManagerDialog.vue`：在 `/reports` 页头「管理模板」入口提供自定义模板增删改（名称、说明、2–6 个章节标题、分析口径、默认关注重点）。
   - `ReportCreateDialog.vue`、`ReportsView.vue`、`ReportReaderPane.vue`、`PublicShareView.vue`：新建研报可选内置 4 模板或自定义模板；列表/阅读区/分享页优先展示 `template_name` 并对定时研报展示 `定时生成` 轻标签。
   - 新增独立子组件 `RadarReportScheduleSection.vue` 挂接入 `RadarRuleDrawer.vue`（避免抽屉继续膨胀）：配置定时出报开关、频率（默认「每周一」）、北京时间、模板选择（含自定义模板）与「完成后推送摘要到外部渠道」选项；`RadarsView.vue` 展示定时出报轻标签。

- **留待后续切片**：无（Slice 1–4 闭环完结后一并准备部署至 `ssh aliyun`）。

## 不动区与风险
- **不动区**：不改动 `ChannelDigestSchedulerService` 与 `RadarDigestSchedulerService` 现有定时逻辑、不改动 `qa.ask` 问答链路、不改动线上 `ssh aliyun` 部署（待全部验收提交后执行）。
- **风险与对策**：
  - 自定义模板被删除后历史研报与定时雷达任务仍可能引用它 → 研报落库时保存 `template_name`/`custom_sections`/`custom_tone` 快照；定时出报若发现 `custom_template_id` 已被删，安全回退至 `weekly_brief` 不报错。
  - `MongoIndexInitializerTest` 严格断言 `radar_rules` 索引名集合 → 不新增冗余 `radar_rules` 索引（复用既有 `idx_user_enabled` / 定时轮询小表扫描），仅新增 `report_templates` 集合索引并同步测试。
  - 跨 4 层触达约 22 个核心文件，以 `task start --large` 启动。

## 验证方式
1. Java：`mvn -f apps/api-java/pom.xml test`（新增 `ReportTemplateServiceTest`、`IntelReportScheduleServiceTest`，更新 `IntelReportServiceTest`、`IntelReportControllerTest`、`MarkdownBriefRendererTest`、`MongoIndexInitializerTest`、`RadarServiceTest`）。
2. Python：`python -m pytest apps/worker-py/tests` 与 Worker `health` CLI（扩展 `test_report_engine.py` 覆盖 `template_type="custom"` 动态章节 prompt、敏感词/投顾拦截与异步落库）。
3. 前端：`pnpm --dir apps/web type-check && pnpm --dir apps/web build && pnpm --dir apps/web exec vitest run`（新增模板管理测试，更新 `ReportsView.test.ts`、`RadarRuleDrawer.test.ts`、`PublicShareView.test.ts`）。
4. 编排与门禁：`docker compose -f deploy/docker-compose.yml config -q`、`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`
  - Python：`apps/worker-py/src/pulsehub_worker/ai/report_engine.py`、`apps/worker-py/src/pulsehub_worker/storage/mongo_store.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/{domain,repository,service,api,config}/{ReportTemplate*,IntelReport*,Radar*,MarkdownBriefRenderer,MongoIndexInitializer}.java`
  - 前端：`apps/web/src/{types,services}/{reports,radars}.ts`、`apps/web/src/components/reports/{ReportTemplateManagerDialog,ReportCreateDialog,ReportReaderPane}.vue`、`apps/web/src/views/{ReportsView,PublicShareView,RadarsView}.vue`、`apps/web/src/components/radars/{RadarReportScheduleSection,RadarRuleDrawer}.vue`
- **决策与理由**：
  - **定时出报完成后由 Java Mongo CAS 轮询外推摘要（弃用新增 `pulse:report_completed` Redis 流）**：所有外部推送密钥与客户端（`SecretBox`/`MailSender`/`WebhookClient`）均在 Java 侧，Mongo CAS（`external_notified_at`）复用与 `RadarDigestSchedulerService` 相同的零额外中间件架构且离线单测更可靠。
  - **定时出报默认频率 `weekly_monday` 且 0 新增静默跳过**：严格保护用户每日配额与全局 DeepSeek 预算，杜绝空转烧 Token。
- **Swarm 并行编排参数**：使用 `/swarm` + `gemini-helium-high`（Gemini Helium High）：
  - `s4-py`：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`apps/worker-py/**`
  - `s4-java`：`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `s4-web`：`apps/web/**`
  - `s4-verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：执行 `node .trellis/bin/cli.js task start report-custom-templates-and-schedules --large` 进入 `building` 态，启动 Swarm 并行落地并验收。

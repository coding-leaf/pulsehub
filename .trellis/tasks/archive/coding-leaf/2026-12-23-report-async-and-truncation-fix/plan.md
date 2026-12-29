# Plan: report-async-and-truncation-fix

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

解决线上「新建 AI 专题研报」**2200 token 硬截断报错**与**同步阻塞 90s 死等**两大问题，落成完整的异步研报闭环（提交即返 → 后台生成 → 自动退配额/一键重试 → 站内通知 → 手机端入口补齐）：

```mermaid
sequenceDiagram
    participant Web as Web (/reports)
    participant API as api-java
    participant Mongo as MongoDB (intel_reports / quota_usage / delivery_logs)
    participant Redis as Redis Stream (pulse:report_requests)
    participant Worker as worker-py (cg-worker-reports)

    Web->>API: POST /api/v1/reports/generate
    API->>Mongo: 校验事件/敏感词 + 扣 1 次配额 + 写 status=queued
    API->>Redis: XADD pulse:report_requests (event_type=report.generate)
    API-->>Web: 202 Accepted (立即关弹窗，进入受限轮询)
    Worker->>Redis: XREADGROUP cg-worker-reports
    Worker->>Mongo: CAS queued -> generating
    Worker->>Worker: DeepSeek (max_tokens=6144 + 截断/解析失败紧凑重试 1 次)
    alt 生成成功
        Worker->>Mongo: 写 completed + 正文/溯源/账单 + 插 in_app 通知 (report_ready)
    else 生成失败/合规拦截
        Worker->>Mongo: 写 failed + error_code/message + 原子退回配额 + 插 in_app 通知 (report_failed)
    end
    Web->>API: 轮询刷新 / 失败点「重新生成」(POST /{report_id}/retry)
```

1. **契约先行（`contracts/`）**：
   - `mongodb-schema.md`：`intel_reports` 新增向后兼容字段 `status`（`queued | generating | completed | failed`，历史文档缺省视为 `completed`）、`error_code`、`error_message`、`radar_name`、`quota_day`、`quota_refunded`；`delivery_logs.alert_type` 新增 `report_ready`、`report_failed`。
   - `redis-streams.md`：新增异步流 `pulse:report_requests`（消费组 `cg-worker-reports`），与实时交互 RPC 流 `pulse:ai_requests`（`qa.ask`/`search.semantic`）解耦，避免 30–60s 研报队头阻塞语义检索。
   - `openapi-skeleton.yaml`：`POST /api/v1/reports/generate` 响应改为 `202 Accepted`，新增 `POST /api/v1/reports/{report_id}/retry`（`202 Accepted`），`ReportSummaryItem`/`ReportDetailResponse` 补充 `status`/`error_code`/`error_message`。
2. **Python Worker（修复截断 + 异步执行 + 自动退配额 + 站内通知）**：
   - `config.py`：新增 `REPORT_MAX_TOKENS`（默认 `6144`，告别硬编码 `2200`）。
   - `llm_client.py`：记录 `last_finish_reason` 并设置显式 `timeout=90.0`，避免 OpenAI SDK 默认 600s 挂死。
   - `report_engine.py`：使用 `settings.report_max_tokens`；遇到 `finish_reason == "length"` 或 JSON 解析失败时记录日志并自动执行 **1 次紧凑重试**；新增 `process_async_intel_report()`：CAS 抢占 `queued -> generating` → 调用 `generate_intel_report()` → 成功写回 `completed` 并写 `report_ready` 站内通知；失败写回 `failed`、基于 `quota_refunded` 幂等标记原子退回当日 `radar_digests` 配额并写 `report_failed` 站内通知。
   - `bus/keys.py`、`bus/streams.py`：新增 `STREAM_REPORT_REQUESTS` / `CONSUMER_GROUP_REPORTS` 并在 `consume_worker_streams` 接入轮询与 DLQ；保留 `bus/rpc.py` 旧 `report.generate` 处理兼容既有单测。
3. **Java API（立即入队 `202` + 重试接口 + 站内通知放行）**：
   - `IntelReportDocument.java` / `IntelReportDtos.java`：新增状态与退配额字段，保留兼容构造器（旧数据 `effectiveStatus()` 兜底为 `completed`）。
   - `QuotaService.java`：新增原子 `refund(userId, day, metric)`（带 `used > 0` 条件更新，防扣成负数）。
   - `IntelReportService.java` / `IntelReportController.java` / `StreamTopics.java`：
     - `POST /api/v1/reports/generate` 改为：前置合规/事件 Fail-Closed 校验 → 限流 → 扣配额 → 落库 `queued` → 发 `pulse:report_requests`（发布失败则立即标 `failed` 并退配额抛 `503`）→ 返回 `202`。
     - 新增 `POST /api/v1/reports/{report_id}/retry`：允许对 `failed`（或超过 5 分钟滞留的 `queued`/`generating`）研报重新入队（重新做 Fail-Closed 事件/敏感词校验 + 扣配额 + CAS 置回 `queued`）。
     - 非 `completed` 研报禁止导出 Markdown、新建分享或改标题/备注（返回清晰 `40001` 中文提示）。
   - `NotificationInboxService.java`：识别 `alert_type` 为 `report_ready` / `report_failed` 的站内通知，走独立 Fail-Closed 校验（校验归属 `intel_reports` 存在 + 敏感词过滤），不再因 `report_id` 不在 `events` 集合而被静默丢弃。
4. **前端 Web（零阻塞提交 + 进度轮询 + 失败重试 + 通知跳转 + 移动端入口）**：
   - `types/reports.ts`、`services/reports.ts`：对齐状态字段与 `retryReport(reportId)`。
   - `ReportCreateDialog.vue`：点击生成收到 `202` 后立即关闭弹窗，不再锁死界面。
   - `ReportsView.vue` & `ReportReaderPane.vue`：列表展示 `排队中 / 生成中 / 生成失败` 徽标；存在进行中任务时启动受限轮询（每 3s、上限 60 次、`onUnmounted` 清理）；阅读区对生成中展示提示骨架，对失败展示原因 +「已自动退回额度」说明 +「重新生成」按钮。
   - `NotificationInboxTab.vue`：识别 `report_ready` / `report_failed`，展示 `研报就绪` / `研报失败` 标签并点击跳转 `/reports?reportId=<id>`。
   - `App.vue`：在手机端底部导航 `primaryNav` 补齐「研报」入口。

- **留待后续切片**：
  - **Slice 2（推送降噪与邮箱减负）**：解决「邮箱被推送占满」——按渠道配置推送模式（实时逐条 vs 定时汇总摘要）、每日单渠道推送上限、免打扰静默时段，以及雷达信源黑白名单与排除词降噪。
  - **Slice 3（个人情报库升级）**：情报库勾选事件一键直达新建研报 + 基于个人情报库的跨事件 AI 问答。
  - **Slice 4（研报进阶）**：定时自动出报（日报/周报自动生成并直推推送渠道）+ 自定义研报框架/模板。
  - 雷达简报（`radar.digest`）与多事件对比（`events.compare`）异步化留待后续切片按需处理。

## 不动区与风险
- **不动区**：不改动现有事件抓取/聚类/审核流水线、不改动 `radar.digest`/`qa.ask`/`events.compare` 现有同步 RPC、不改动管理员后台 12 个 Tab、不修改线上 `ssh aliyun` 部署（待本片本地验收通过并经用户确认后再另行安排部署）。
- **风险与对策**：
  - 历史 `intel_reports` 文档无 `status` 字段 → 通过 Java `effectiveStatus()` 与前端默认值统一兜底为 `"completed"`，保证旧研报展示/导出/分享零回归。
  - 异步任务极端情况下因 Worker 重启卡在 `generating` → Redis `XAUTOCLAIM`（`min_idle_ms`）自动重新认领，且 Java `retry` 接口允许对超过 5 分钟滞留的 `queued`/`generating` 任务手动重试。
  - 跨 4 层（契约 + Python + Java + Vue）触达约 20 个核心文件，属单一不可拆分的端到端异步契约闭环；确认计划后 `task start` 需加 `--large`。

## 验证方式
1. Java 离线单测：`mvn -f apps/api-java/pom.xml test`（覆盖 `IntelReportServiceTest`、`IntelReportControllerTest`、`NotificationAndDeliveryTest` 与新增的 `202` 入队/失败退配额/重试/通知放行用例）。
2. Python 离线单测与健康检查：`python -m pytest apps/worker-py/tests` 与 `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`（新增截断自动紧凑重试、异步成功/失败落库、幂等退配额、站内通知写入单测）。
3. 前端类型检查、构建与单测：`pnpm --dir apps/web type-check && pnpm --dir apps/web build && pnpm --dir apps/web test -- --run`。
4. 编排校验：`docker compose -f deploy/docker-compose.yml config -q`。

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`
  - Python：`apps/worker-py/src/pulsehub_worker/config.py`、`apps/worker-py/src/pulsehub_worker/ai/llm_client.py`、`apps/worker-py/src/pulsehub_worker/ai/report_engine.py`、`apps/worker-py/src/pulsehub_worker/bus/keys.py`、`apps/worker-py/src/pulsehub_worker/bus/streams.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/domain/IntelReportDocument.java`、`apps/api-java/src/main/java/com/pulsehub/api/api/dto/IntelReportDtos.java`、`apps/api-java/src/main/java/com/pulsehub/api/quota/QuotaService.java`、`apps/api-java/src/main/java/com/pulsehub/api/messaging/StreamTopics.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/IntelReportService.java`、`apps/api-java/src/main/java/com/pulsehub/api/api/IntelReportController.java`、`apps/api-java/src/main/java/com/pulsehub/api/notification/NotificationInboxService.java`
  - 前端：`apps/web/src/types/reports.ts`、`apps/web/src/services/reports.ts`、`apps/web/src/components/reports/ReportCreateDialog.vue`、`apps/web/src/views/ReportsView.vue`、`apps/web/src/components/reports/ReportReaderPane.vue`、`apps/web/src/components/notifications/NotificationInboxTab.vue`、`apps/web/src/App.vue`
- **决策与理由**：
  - **独立异步流 `pulse:report_requests`（弃用 `pulse:ai_requests` RPC）**：`pulse:ai_requests` 是单线程消费，承载 `search.semantic`（4s 超时）与 `qa.ask`；长耗时研报拆到 `pulse:report_requests`（挂在 `consume_worker_streams`）既消除队头阻塞，又天然具备 `XAUTOCLAIM` 与 DLQ。重评前提：若未来引入独立多并发研报 worker 进程，可直接按同一消费组水平扩容。
  - **先扣配额、失败按 `quota_day + quota_refunded` 幂等退回（弃用完成后再扣）**：保持提交入口的原子防并发超发（防用户连点绕过每日额度），同时确保任何生成失败（截断/合规拦截/AI 不可用）不消耗用户真实配额。重评前提：若未来改为积分/按量计费再另行改造。
  - **站内通知复用 `delivery_logs` + `alert_type = report_ready | report_failed`（弃用新建独立通知集合）**：复用现有未读红点、收件箱列表与已读机制，零额外表结构负担；在 `NotificationInboxService` 针对研报类型做独立 Fail-Closed 归属与敏感词校验。
- **Swarm 并行编排参数**：用户指定 `/swarm` 编排且执行代理使用 `gemini-helium-high`（Gemini Helium High）。互不重叠的文件分组如下：
  - `py-worker`：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`apps/worker-py/**`
  - `java-api`：`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `web-ui`：`apps/web/**`
  - `verifier`：只读验收（遵循 `tlx-verify`，全栈跑测与契约一致性审查）
- **下一步**：执行 `node .trellis/bin/cli.js task start report-async-and-truncation-fix --large` 进入 `building` 态，启动 Swarm 并行落地，最后由 `verifier` 完成独立只读验收。

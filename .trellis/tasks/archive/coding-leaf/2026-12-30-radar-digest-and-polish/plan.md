# Plan: radar-digest-and-polish

## 本片目标与改动（一个可独立验收的结果）

收口 P1 体验打磨切片（Slice 4），补齐雷达简报/定时研报的匹配度排序与分线提示、事件详情页一键带相关事件写研报、广场/雷达动态引导问题，以及研报雷达命中数 `30+` 显示精度。验收通过条件：

1. **雷达简报 & 定时研报按匹配度优先选取（`apps/api-java`）**：
   - `RadarDigestService.resolvePassedRadarEventIds` 与 `IntelReportScheduleService.resolvePassedWindowEvents`：查询 `delivery_logs` 时一并投影 `match_score`（严格使用 `org.bson.Document.class` 映射部分投影），先按 `match_score` 降序（缺失分视为 `0.0` 靠后）、再按原时间顺序（`created_at` 降序）排序去重；`originClusterId` 仍保底纳入且不破坏既有 Fail-Closed（`safety_status == "passed"` + `hasAnyHardBlockSignal`）过滤。
   - 补离线单测验证高 `match_score` 事件优先入选，且 `blocked`/`pending` 仍严格剔除。
2. **雷达阶段简报 Prompt 防硬串联（`apps/worker-py`）**：
   - `apps/worker-py/src/pulsehub_worker/ai/digest_engine.py`：在 `_DIGEST_SYSTEM_PROMPT` 补充分线退路——若命中事件涵盖多个无直接因果的独立子议题，`summary` 与 `key_changes` 应分点如实呈现各自核心进展，禁止强行串联成单一因果故事。
   - 补离线单测锁定 prompt 规则且无禁用旧文案。
3. **事件详情页联动 + 动态引导问题 + 雷达预览计数（`apps/web`）**：
   - `apps/web/src/components/RelatedEventsCard.vue`：新增可选 prop `showReportAction?: boolean`（及 emit `create-report-with-related`），有相关事件且启用时在标题旁渲染轻量按钮 `连同相关事件写研报`。
   - `apps/web/src/views/EventDetailView.vue`：启用 `showReportAction`，点击后仅在尚未收藏时将当前事件 + 最多 4 条已加载高相关事件（总计 ≤ 5 条）加入情报库，并跳转 `/reports?create=1&eventIds=...`（复用已有 `libraryStore.save` / `toggleSave` 逻辑；未登录先跳 `/login`；单个相关事件保存失败不阻断已成功事件并提示）。
   - `apps/web/src/views/PlazaView.vue`：当 `selectedChannel` 激活时，`QaAskPanel` 的 `starter-questions` 动态围绕当前频道名生成（不再固定硬编码「政策或宏观 / AI 与科技」）；全部频道时保持中性热点提问。
   - `apps/web/src/views/RadarWorkspaceView.vue`：当 `workspace.items.length === 0` 时传空 `starter-questions` 数组（不展示「这个专题最近有哪些新变化？」等误导提问）。
   - `apps/web/src/components/reports/ReportCreateDialog.vue`：修复 Slice 3 Nit——当 `fetchRadarWorkspace(radarId, 30)` 返回满 30 条时显示 `30+ 起事件`（避免误导用户以为总数只有 30）。
   - 补聚焦 Vitest 单测覆盖以上 4 项行为。

- **留待后续切片**：无（本片完成后即归档、分批本地提交并执行 AI 视觉检测）。

## 不动区与风险
- 不修改 `contracts/`、MongoDB 集合结构或 Redis RPC schema。
- 不触碰无关的未跟踪 `docs/` 文件；后续提交严格按模块分批本地 `git commit`（不执行 `git push`）。
- 并行编排参数（Swarm，全员 `gemini-helium-high`）：
  - `java-api`：`apps/api-java/**`
  - `py-qa`：`apps/worker-py/**`
  - `web-library`：`apps/web/**`
  - `verifier`：独立只读验收（`tlx-verify`）

## 验证方式
- Java API：`mvn -f apps/api-java/pom.xml test`（预期全绿）。
- Python Worker：`python -m pytest apps/worker-py/tests` 与 Worker `health` CLI 校验（预期全绿）。
- 前端 Web：`pnpm --dir apps/web type-check`、`pnpm --dir apps/web build` 与 `pnpm --dir apps/web test -- --run`（预期全绿）。
- 视觉检测：全部归档并分批提交后，重建 `pulsehub-prod` 容器并在 `http://127.0.0.1:8088` 进行 AI 视觉检查（登录态页面需用户在内置浏览器登录后继续）。

## 关键文件与接力
- **关键文件**：
  - `apps/api-java/src/main/java/com/pulsehub/api/service/RadarDigestService.java`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/IntelReportScheduleService.java`
  - `apps/api-java/src/test/java/com/pulsehub/api/service/IntelReportScheduleServiceTest.java`（及既有雷达简报测试）
  - `apps/worker-py/src/pulsehub_worker/ai/digest_engine.py`
  - `apps/worker-py/tests/`（既有 digest 单测）
  - `apps/web/src/components/RelatedEventsCard.vue`
  - `apps/web/src/views/EventDetailView.vue`
  - `apps/web/src/views/PlazaView.vue`
  - `apps/web/src/views/RadarWorkspaceView.vue`
  - `apps/web/src/components/reports/ReportCreateDialog.vue`
- **治理变更**：无
- **决策与理由**：
  - 选 **仅收紧 `delivery_logs` 选材按 `match_score` 排序 + `digest_engine` 分线退路**，弃「改动 `delivery_logs` 结构或重做定时报告分组协议」：零契约变更、零迁移成本，直接提升高相关事件进入简报/定时研报的命中质量。
  - 选 **`EventDetailView` 联动上限 5 条（当前 1 + 最多 4 条相关）且只补收藏未保存项**，弃「全量批量收藏 20 条」：控制噪声与研报 Token 成本，避免污染用户收藏库。
- **下一步**：确认后执行 `node .trellis/bin/cli.js task start radar-digest-and-polish` 并启动 Swarm 三线并行收尾。

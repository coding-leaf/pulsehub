# Plan: report-compare-cohesion

## 本片目标与改动（一个可独立验收的结果）

彻底解决老师质疑的**问题 1（新建 AI 专题研报没有共性却靠用户盲选，AI 强行拼接无关事件）**以及同类**AI 横向对比强编「共性脉络」**的问题。验收通过条件：

1. **AI 提示词防硬编（`apps/worker-py`）**：
   - `apps/worker-py/src/pulsehub_worker/ai/compare_engine.py`：
     - 在 `_COMPARE_SYSTEM_PROMPT` 明确加入「低相关性退路」：若所选事件分属不同议题/领域且缺乏实质共性，`common_threads` **必须输出 `[]`**，并在 `executive_summary` 如实说明为跨议题独立事件，严禁编造「共同脉络」或强行建立因果关系；同时去掉强迫输出 `"共性要点1/2"` 的示例暗示。
     - 补离线单测验证 prompt 包含低相关退路，且 LLM 返回 `common_threads: []` 时能原样合规透传（不报错、不补造）。
   - `apps/worker-py/src/pulsehub_worker/ai/report_engine.py`：
     - 在 `_COMMON_SYSTEM_RULES`、`LENGTH_TIER_GUIDES["deep"]` 及 JSON schema 注释中明确加入「低相关性退路」：若多起所选事件缺乏真实共性或演进关联，**禁止虚构跨事件因果链或强凑统一主线**，改为按独立议题分节/分段并列呈现，如实反映各事件证据边界。
     - 补离线单测锁定 prompt 约束，确保既有 report 测试全绿。
2. **新建 AI 专题研报弹窗分层选材与内聚度体检（`apps/web`）**：
   - 拆出独立子组件 `apps/web/src/components/reports/ReportEventSourcePicker.vue`（避免 591 行的 `ReportCreateDialog.vue` 继续膨胀），接收 `fetchLibraryGroups` 聚组数据与已选 ID 集合：
     - **上方「关联专题组」**：展示 `suggested_label`、`shared_keywords`、相似度 `%` 及「一键选整组 / 取消本组」按钮。
     - **下方「独立事件（暂无明显关联）」**：明确标识无明显共性，每条补全 `folder`、`tags`、`channel`、`source_count`（不再只显示「政策与宏观」）。
     - **降级兼容**：若 `fetchLibraryGroups` 失败则优雅回退展示 `savedEvents` 平铺列表（不阻塞提交）。
   - 更新 `apps/web/src/components/reports/ReportCreateDialog.vue`：
     - **修复预选 ID 超过 50 条静默丢弃**：当 `initialEventIds` 中有 ID 未出现在当前已加载的 50 条列表里时，保留其勾选状态并显示「已保留 N 条未在前 50 条显示的预选事件」提示条（仍受 12 条上限约束），不再静默过滤丢失。
     - **实时内聚度体检**：勾选 ≥2 条时（防抖 + 请求序号保护 + 静默降级）调用 `checkEventsCohesion(ids)`；`cohesion_level` 为 `low` 或 `partial` 时在素材区下方展示非阻断提示条（渲染后端 `warning`，提醒用户可拆分生成或知晓将按独立议题汇总）。
     - **单事件智能默认模板**：当 `selectedEventIds.size === 1` 且用户未手动切换模板时，自动切换到 `event_retrospective`（热点事件复盘），不再默认「行业周报（跨事件关联脉络）」。
     - **主题雷达命中预览与 0 命中提示**：在「从主题雷达生成」tab 下，针对当前选中雷达按需调用 `fetchRadarWorkspace(radarId)` 展示近期命中事件数；若为 `0` 命中则明确提示「当前雷达暂无已放行命中事件」，并禁用盲目提交（若请求失败则不误禁用，静默降级）。
3. **AI 横向对比弹窗内聚度体检与空共性诚实展示（`apps/web/src/components/library/EventCompareModal.vue`）**：
   - 打开弹窗且 `eventIds.length` 在 2–5 之间时，异步调用 `checkEventsCohesion(eventIds)`（请求序号保护 + 静默降级）。
   - 若 `cohesion_level === 'low'` 或 `'partial'`，在 `开始对比` 上方显示非阻断警告条（展示 `warning`）。
   - 对比结果返回后，若 `result.common_threads.length === 0`，显式展示中性说明：`所选事件分属不同议题，未提炼出强共性脉络`（不留空白，也不硬造共性）。
4. **测试覆盖**：
   - `apps/web/src/components/reports/ReportCreateDialog.test.ts`（或既有研报测试文件）：覆盖专题组一键整组勾选、独立事件标识、`low`/`partial` 内聚度提醒、超 50 条预选 ID 不静默丢失、单事件默认切 `event_retrospective`、雷达 0 命中提示与禁用。
   - `apps/web/src/components/library/EventCompareModal.test.ts`（新增）：覆盖低相关提醒条、`common_threads: []` 诚实展示文案。
   - `apps/worker-py/tests/`：覆盖 `compare_engine` 低相关退路（`common_threads: []` 原样透传）与 `report_engine` 防硬编 prompt 断言。

- **留待后续切片**：
  - **Slice 4（`radar-digest-and-polish`，P1）**：雷达阶段简报/定时研报按 `match_score` 与子话题组织、事件详情页一键带相关事件生成研报、广场/雷达动态引导问题。

## 不动区与风险
- 不修改 `contracts/`、MongoDB 集合结构或 Redis RPC schema（零破坏性变更）。
- 不修改 `apps/api-java/**`（Slice 1 已提供 `GET /api/v1/library/groups` 与 `POST /api/v1/events/cohesion-check`）。
- 风险：`checkEventsCohesion` 与 `fetchRadarWorkspace` 均为增强体检，瞬时故障/超时必须**静默降级**，不得阻塞正常提交（雷达仅在明确拿到 `total === 0` 或 `items.length === 0` 时提示并禁用）。
- 并行编排参数（Swarm，全员 `gemini-helium-high`）：
  - `py-prompts`：`apps/worker-py/**`
  - `web-reports`：`apps/web/**`
  - `verifier`：独立只读验收（`tlx-verify`）

## 验证方式
- Python Worker：`python -m pytest apps/worker-py/tests` 与 Worker `health` CLI 校验（预期全绿）。
- 前端 Web：`pnpm --dir apps/web type-check`、`pnpm --dir apps/web build` 与 `pnpm --dir apps/web test -- --run`（预期全绿）。
- 说明：无运行态浏览器服务时，真实浏览器截图列为已知未测项并由后续联调补拍。

## 关键文件与接力
- **关键文件**：
  - `apps/worker-py/src/pulsehub_worker/ai/compare_engine.py`
  - `apps/worker-py/src/pulsehub_worker/ai/report_engine.py`
  - `apps/worker-py/tests/test_slice5_ai_rpc.py`（及既有 report 单测文件）
  - `apps/web/src/components/reports/ReportEventSourcePicker.vue`（新增）
  - `apps/web/src/components/reports/ReportCreateDialog.vue`
  - `apps/web/src/components/library/EventCompareModal.vue`
  - `apps/web/src/components/library/EventCompareModal.test.ts`（新增）
  - `apps/web/src/views/ReportsView.test.ts`（或新增 `ReportCreateDialog.test.ts`）
- **治理变更**：无
- **决策与理由**：
  - 选 **先用提示词退路 + 前端内聚度体检 + 分层选材闭环（不改 Redis RPC payload）**，弃「改动 Java→Python RPC 协议传分组矩阵」：避免不必要地扩张跨端契约和回归面；前端在提交前已经把风险说清，Worker 提示词也明确禁止硬编因果；若后续真实线上效果显示模型仍偶尔强行关联，再在 P1 把 `cohesion_level`/`groups` 透传进 RPC。
  - 选 **拆出 `ReportEventSourcePicker.vue`**，弃「继续往 591 行的 `ReportCreateDialog.vue` 内堆逻辑」：保持单组件职责清晰易测。
- **下一步**：用户确认并运行 `node .trellis/bin/cli.js task start report-compare-cohesion` 后，派发 Swarm 并行落地。

# Plan: library-report-bridge-and-qa

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

升级个人情报库（`/library`），打通「收藏 → 研报」直达通道并补齐「基于个人收藏库的跨事件 AI 问答」，复用既有异步研报与 `qa.ask` 基础设施：

1. **契约先行（`contracts/`）**：
   - `contracts/openapi-skeleton.yaml` & `contracts/redis-streams.md`：`qa.ask` 及 `GET /api/v1/qa/history` 的 `scope_type` 枚举新增 `"library"`（`scope_id` 为 `"all"` 或具体文件夹名，默认 `"all"`）。
2. **Java API — `library` 域跨事件问答与历史（`apps/api-java`）**：
   - `QaService.java`：
     - 注入 `ObjectProvider<SavedEventRepository>`（保持所有既有构造器向后兼容，不破坏单测）。
     - `VALID_SCOPES` 新增 `"library"`；`scope_id` 为空或 `"all"` 归并成 `"all"`（覆盖用户全部已收藏事件），非空文件夹名则只取该文件夹下的收藏事件（经 `SavedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc` 过滤）。
     - 对收藏事件批量执行 Fail-Closed 校验（`events.safety_status == "passed"` + `BuiltInSensitiveWordGuard`，最多取 30 起）并通过既有 `radarEventIds` 传递给 `aiRpcClient.requestQaAsk(...)`。
     - 若当前范围无已审校收藏事件，**在限流和扣配额之前**直接短路返回 `insufficient_evidence: true` 与友好中文提示（不消耗 `ai_qa` 配额）。
     - `getHistory` 同步支持 `scope_type = "library"`（`scope_id` 缺省归并为 `"all"`）。
3. **Python Worker — `library` 域双端 Fail-Closed 检索（`apps/worker-py`）**：
   - `ai/qa_engine.py`：
     - `QaRequest.scope_type` 扩展为 `Literal["global", "channel", "event", "radar", "library"]`。
     - `scope_type == "library"` 走与 `"radar"` 一致的受限范围检索链路（严格限定在传入的 `radar_event_ids` 内，双重校验 MongoDB `event_clusters` 与 `raw_articles` 的 `safety_status == "passed"`，无可用事件即零 LLM 调用直接短路返回 `insufficient_evidence = True`）。
4. **前端 Web — 勾选直达研报 + 情报库 AI 问答（`apps/web`）**：
   - `types/qa.ts`：`QaScopeType` 新增 `'library'`。
   - `views/LibraryView.vue`：
     - 批量操作栏新增「生成专题研报」按钮（选中 1–12 起可用，超 12 起禁用并清晰提示上限），点击跳转 `/reports?create=1&eventIds=...`。
     - 新增克制可展开的「情报库 AI 问答」区，直接复用既有 `QaAskPanel.vue`（`:scope-type="'library'"`、`:scope-id="selectedFolder || 'all'"`），随当前选中文件夹自动切换问答范围与历史记录。
   - `views/ReportsView.vue` & `components/reports/ReportCreateDialog.vue`：
     - 支持 `initialEventIds` prop；当 `/reports` 带 `create=1&eventIds=...` 进入时，自动打开新建研报弹窗、切到「从情报库选事件」并预勾选传入事件（上限 12 起），同时清理 URL query 防止刷新重复弹窗。

- **留待后续切片**：
  - **Slice 4（研报进阶）**：自定义研报模板/章节框架 + 重点雷达定时自动出 AI 专题研报（配额与预算受控）。

## 不动区与风险
- **不动区**：不改动公共广场/事件详情/雷达页的问答交互、不改动研报异步队列结构、不改动线上部署。
- **风险与对策**：
  - 文件夹名可能包含中文或特殊字符 → `scope_id` 仅做 trim + 长度/敏感词校验，前端通过 `encodeURIComponent` 传参查询历史，避免 URL 编码问题。
  - 预勾选事件可能已取消收藏或已下线 → `ReportCreateDialog` 加载情报库列表后仅勾选存在于当前 `savedEvents` 中的 ID，且后端提交时照常做 Fail-Closed 校验。

## 验证方式
1. Java：`mvn -f apps/api-java/pom.xml test`（覆盖 `QaServiceTest`、`QaAndWorkspaceControllerTest` 新增 `library` 全部/文件夹范围问答、0 收藏短路不扣配额、Fail-Closed 过滤、历史查询）。
2. Python：`python -m pytest apps/worker-py/tests` 与 Worker `health` CLI（覆盖 `qa_engine` `scope_type="library"` 范围隔离、空事件短路与双端 Fail-Closed 校验）。
3. 前端：`pnpm --dir apps/web type-check && pnpm --dir apps/web build && pnpm --dir apps/web exec vitest run`（覆盖 `LibraryView.test.ts` 与 `ReportsView.test.ts`：勾选跳转 `/reports?create=1&eventIds=...`、预勾选自动打开弹窗、`library` 问答面板随文件夹切换 `scope-id`）。
4. 编排与门禁：`docker compose -f deploy/docker-compose.yml config -q`、`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/openapi-skeleton.yaml`、`contracts/redis-streams.md`
  - Python：`apps/worker-py/src/pulsehub_worker/ai/qa_engine.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/service/QaService.java`
  - 前端：`apps/web/src/types/qa.ts`、`apps/web/src/views/LibraryView.vue`、`apps/web/src/views/ReportsView.vue`、`apps/web/src/components/reports/ReportCreateDialog.vue`
- **决策与理由**：
  - **复用 `qa.ask` + `radar_event_ids` 传递情报库事件集合（弃用新建独立 RPC 事件类型）**：`qa_engine` 已完整支持按 `radar_event_ids` 限定检索并做双重 Fail-Closed 校验，零新增流与零重复检索代码；`scope_type="library"` 独立落库 `qa_logs` 便于按文件夹隔离历史。
- **Swarm 并行编排参数**：使用 `/swarm` + `gemini-helium-high`（Gemini Helium High）：
  - `s3-py`：`contracts/redis-streams.md`、`apps/worker-py/**`
  - `s3-java`：`contracts/openapi-skeleton.yaml`、`apps/api-java/**`
  - `s3-web`：`apps/web/**`
  - `s3-verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：执行 `node .trellis/bin/cli.js task start library-report-bridge-and-qa` 进入 `building` 态，启动 Swarm 并行落地并验收。

# Plan: library-smart-grouping

## 本片目标与改动（一个可独立验收的结果）

正面解决老师质疑的**问题 2（情报库散乱无关联、默认全堆进「默认收藏」、问「共性进展」与导出「专题简报」显得牵强）**，并同步补齐 Slice 1 三个新接口的 `@WebMvcTest` 线格式验证及修复 `qa_engine.py` 情报库检索回填无关文章的 bug。验收通过条件：

1. **情报库前端「按关联聚组」视图（`apps/web/src/components/library/LibraryGroupsPanel.vue` + `LibraryView.vue`）**：
   - 在 `src/types/library.ts` 与 `src/services/library.ts` 对齐 Slice 1 契约新增 `fetchLibraryGroups(folder?)`、`fetchLibrarySuggestions(eventId)`、`checkEventsCohesion(eventIds)`（严格 `snake_case`）。
   - `LibraryView.vue` 新增轻量视图切换「列表视图 / 关联聚组」（默认保持列表或当存在筛选时直观切换，点击「关联聚组」按 `GET /api/v1/library/groups` 渲染）：
     - **关联专题组**（≥2 条真正相关）：展示 `suggested_label`、共同关键词、`avg_similarity`（百分比）、组内条数及成员卡片；提供「一键生成专题研报」（跳 `/reports?create=1&eventIds=...`）、「组内 AI 对比」（打开 `EventCompareModal`）、「一键导出本组」。
     - **独立事件（暂无明显关联）**：不强行硬凑假专题，明确告知「当前与库内其他收藏无明显共性」；每条提供「查找相关事件」展开按钮，复用既有 `fetchRelatedEvents(event_id, 5)` 展示全站已放行高相关事件（点击可跳转或一键收藏），帮用户把孤立事件补成可研究的专题。
   - **修正情报库 Q&A 默认引导文案**：当 `qaScopeId === 'all'` 时，不再问「这些收藏事件有哪些共性进展？」，改为客观中立的问题（如「帮我梳理收藏夹里有哪些主要主题？」、「目前披露了哪些关键数据或时间节点？」、「哪些事件需要重点关注后续进展？」）；切到具体自定义分组时再保留聚焦该分组的提问。
   - **批次操作低相关软提示**：在 `LibraryView.vue` 勾选 ≥2 条点击「生成专题研报 / AI 横向对比 / 导出」时，若尚未切换聚组，提示文案保持诚实（不把混合选中盲目叫成「专题情报简报」）。
2. **收藏弹窗智能推荐 + 雷达收藏保留上下文**：
   - `LibraryEditModal.vue` 打开时异步调用 `GET /api/v1/library/suggestions?event_id=...`（静默降级不阻断保存），展示可一键点选的 `suggested_tags` chips 和 `suggested_folder` 建议条（例如「建议分组：XXX · 点击应用」）。
   - `RadarWorkspaceView.vue` 的 `handleToggleSaveEvent` 收藏时自动带上 `folder: workspace.value?.radar.name` 与 `tags: item.matched_terms.slice(0, 5)`，不再把已有主题归属的数据裸倒进「默认收藏」。
3. **情报库混合导出按主题/分组归类（`LibraryService.java`）+ Slice 1 接口 `@WebMvcTest`**：
   - `LibraryService.exportMarkdown`：当导出内容跨多个 `folder` 且未指定 `folder` 与 `title` 时，标题改为「PulseHub 个人情报库汇编」，并按 `folder` 分节输出，不再把互不相关的收藏顺序糊成一份「专题情报简报」。
   - 新增 `CohesionControllerContractTest.java`（`@WebMvcTest`）：覆盖 `POST /api/v1/events/cohesion-check`、`GET /api/v1/library/groups`、`GET /api/v1/library/suggestions` 的 `snake_case` JSON 字段、未登录 `401`、`event_ids` 非法 `400` 与 `404`。
4. **修复 `qa_engine.py` 情报库问答无条件回填无关文章的 bug**：
   - 在 `_load_radar_scope_articles` 中，当 `request.scope_type == "library"` 时：
     - Qdrant 命中后**仅返回语义命中文章**（不再把其余不相关 `passed_articles` 无条件塞满到 8 篇）；
     - Qdrant 不可用、异常或 0 命中时，改用 `_extract_search_terms(request.question)` 对 `passed_articles` 做关键词过滤；仍无匹配则返回 `[]`（走既有 `insufficient_evidence=True` 分支，绝不拿最新无关文章糊弄用户）。
   - 补离线反例单测到 `apps/worker-py/tests/`。

- **留待后续切片**：
  - **Slice 3（`report-compare-cohesion`）**：`ReportCreateDialog` 分层选材 + 选中高亮相关 + 低相关提醒 + 预选 ID 超 50 条静默丢弃修复 + 雷达命中数预览 + 单事件默认复盘模板；`EventCompareModal` 低相关提醒与元信息；`report_engine.py` / `compare_engine.py` 防硬编提示词。
  - **Slice 4（`radar-digest-and-polish`，P1）**：雷达阶段简报/定时研报按 `match_score` 和子话题组织、事件详情页一键带相关事件生成研报、广场/雷达动态引导问题。

## 不动区与风险
- 不修改 `contracts/` 与 MongoDB 集合结构（全部复用 Slice 1 已定型契约）。
- 不修改 `ReportCreateDialog.vue`、`EventCompareModal.vue`、`report_engine.py`、`compare_engine.py`（留待 Slice 3）。
- 风险：`qa_engine.py` 改为 `library` 严格不回填后，若用户提问过于宽泛且无命中词，会更诚实地返回「当前收藏证据不足」，符合 Fail-Closed 与防幻觉原则（需在单测中锁定正反例）。
- 并行编排参数（Swarm，全员 `gemini-helium-high`）：
  - `java-api`：`apps/api-java/**`
  - `py-qa`：`apps/worker-py/**`
  - `web-library`：`apps/web/**`
  - `verifier`：独立只读验收（`tlx-verify`）

## 验证方式
- Java API：`mvn -f apps/api-java/pom.xml test`（预期全绿，含新增 `CohesionControllerContractTest` 与 `exportMarkdown` 分节断言）。
- Python Worker：`python -m pytest apps/worker-py/tests` 与 `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`（预期全绿，含 `library` Q&A 不回填无关文章反例）。
- 前端 Web：`pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build` 及 `pnpm --dir apps/web test -- --run`（预期全绿，含 `LibraryView.test.ts` 聚组视图/独立事件查找相关/Q&A 引导问题/雷达收藏带上下文断言）。
- 说明：本片涉及 UI 交互新增，前端单测须覆盖状态切换与真实接线；无运行态浏览器服务时，真实浏览器截图列为已知未测项并由后续联调补拍。

## 关键文件与接力
- **关键文件**：
  - `apps/api-java/src/main/java/com/pulsehub/api/service/LibraryService.java`
  - `apps/api-java/src/test/java/com/pulsehub/api/library/Slice3SearchAndLibraryTest.java`
  - `apps/api-java/src/test/java/com/pulsehub/api/api/CohesionControllerContractTest.java`（新增）
  - `apps/worker-py/src/pulsehub_worker/ai/qa_engine.py`
  - `apps/worker-py/tests/test_qa_engine.py`（或既有 QA 单测文件）
  - `apps/web/src/types/library.ts`
  - `apps/web/src/services/library.ts`
  - `apps/web/src/components/library/LibraryGroupsPanel.vue`（新增）
  - `apps/web/src/views/LibraryView.vue`
  - `apps/web/src/components/library/LibraryEditModal.vue`
  - `apps/web/src/views/RadarWorkspaceView.vue`
  - `apps/web/src/views/LibraryView.test.ts`
- **治理变更**：无
- **决策与理由**：
  - 选 **拆出独立子组件 `LibraryGroupsPanel.vue`**，弃「全部塞进 697 行的 `LibraryView.vue`」：目标文件已接近 700 行且承载筛选/批次/导出/问答多子域，拆分后职责清晰易测。
  - 选 **`qa_engine.py` 仅对 `scope_type == "library"` 收紧不回填（雷达保持既有语义，留待 Slice 4 评估）**，弃「一次改所有作用域」：控制本片回归面，聚焦解决「个人收藏库杂乱时问共性导致串文」。
  - 选 **`RadarWorkspaceView` 收藏直接带 `radar.name` + `matched_terms`**，弃「仍默认 `默认收藏`」：前端已持有真实主题上下文，零后端改动即可避免继续往默认分组堆杂物。
- **下一步**：用户确认本 `plan.md` 后，执行 `node .trellis/bin/cli.js task start library-smart-grouping` 并派发 Swarm 并行编码。

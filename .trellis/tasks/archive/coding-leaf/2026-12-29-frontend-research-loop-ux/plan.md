# Plan: frontend-research-loop-ux

## 本片目标与改动（一个可独立验收的结果）
将 PulseHub 后端已完整落地的**「发现线索 → 持续盯盘 → 沉淀入库 → 输出研报」四步调研闭环**在前端界面显性化并打通所有跨页断链，不改任何后端接口或契约，严格遵循 `design-system.md`（纯色语义 token、WCAG AA、无硬编码彩阶、无裸 `outline-none`）与 `tlx-ui` 克制原则：

1. **主导航重排为调研流水线**（`apps/web/src/App.vue`）：
   - 桌面 64px 侧栏分组排布：主链 `广场 (/) → 雷达 (/radars) → 情报库 (/library) → 研报 (/reports)`，细分隔线下方放辅助入口 `信源 (/sources)`、`消息 (/notifications)`。
   - 移动端底部导航对齐 `design-system.md` 5 Tab 规范（`grid-cols-5`：`广场 · 雷达 · 情报库 · 研报 · 消息`），并将「信源目录 (`/sources`)」补入移动端头像菜单。
2. **首页调研闭环条 + 搜索词一键建雷达**（`apps/web/src/components/plaza/ResearchLoopBar.vue`、`apps/web/src/views/PlazaView.vue`、`apps/web/src/components/radars/RadarRuleDrawer.vue`）：
   - 新增轻量独立组件 `ResearchLoopBar.vue` 挂接于 `PlazaView.vue` Hero 区下方，用 4 步可点击节点呈现「发现线索 → 持续盯盘 → 沉淀入库 → 生成研报」，已登录态直接展示真实雷达总数与未读进展计数并直达对应页面（免新接口；不拿局部 `savedEventIds.size` 伪装情报库总数）。
   - 当 `PlazaView.vue` 存在非拦截搜索词（`activeQuery && !searchMeta?.query_blocked`）时，在次级筛选条展示标准按钮 `+ 追踪「{activeQuery}」`；未登录跳转 `/login`，已登录就地打开 `RadarRuleDrawer` 并自动预填 `initialTopic = activeQuery` 与 `initialChannelKeys`（当前选中频道）。
   - `RadarRuleDrawer.vue` 扩展可选 Prop `initialChannelKeys?: string[]`，创建成功后通过 `FeedbackBanner` 提供「打开追踪台 →」直链。
3. **打通「雷达追踪台 → 情报库 / 研报」最后一公里**（`apps/web/src/views/RadarWorkspaceView.vue`、`apps/web/src/components/radars/RadarFeedList.vue`、`apps/web/src/views/ReportsView.vue`、`apps/web/src/components/reports/ReportCreateDialog.vue`）：
   - `RadarWorkspaceView.vue` 顶部操作栏新增「生成专题研报」入口，跳转 `/reports?create=1&radarId=<radar_id>`；同时接入 `libraryStore.syncStatus(...)` 支持列表内一键收藏/取消收藏。
   - `RadarFeedList.vue` 卡片底部新增一键「收藏 / 已入库」按钮，免进详情页即可沉淀素材。
   - `ReportsView.vue` 解析 `query.radarId` 透传 `initialRadarId` 至 `ReportCreateDialog.vue`；`ReportCreateDialog.vue` 新增可选 Prop `initialRadarId?: string | null`，加载完成后自动切换至 `sourceMode = 'radar'` 并预选该雷达（彻底避开旧 `savedIdSet` 过滤未收藏事件的暗坑）。
4. **事件详情页补齐「生成研报」入口**（`apps/web/src/views/EventDetailView.vue`）：
   - 顶部操作栏补上「生成研报」按钮；未登录跳 `/login`，已登录时若事件尚未入库则先自动调用 `libraryStore.toggleSave` 收入情报库，再跳转 `/reports?create=1&eventIds=<event_id>` 自动预选该事件。
5. **交互行为测试与设计系统守卫**：
   - 新增/补充 Vitest 行为级测试：覆盖 `ResearchLoopBar` 4 步渲染与已登录计数、搜索词一键拉起 `RadarRuleDrawer` 预填 `initialTopic` + `initialChannelKeys`、`RadarWorkspaceView` / `RadarFeedList` 一键入库与跳转 `/reports?create=1&radarId=...`、`ReportCreateDialog` `initialRadarId` 自动切换雷达模式并预选、`EventDetailView` 生成研报自动入库并带 `eventIds` 跳转；全量通过 `designSystemGuard.test.ts`。

- **通过条件**：`vue-tsc`、`vitest run`（含新增行为测试与 `designSystemGuard.test.ts`）及 `vite build` 全部通过，无硬编码色值/裸 `outline-none`/禁用旧文案。
- **留待后续切片**：无（若后续需刷新答辩 PPT 讲稿文档可另行处理）。

## 不动区与风险
- **不动区**：不改任何后端 Java/Python 代码与 `contracts/` 契约；不改 `style.css` 语义色板；不改 `.trellis/spec/` 与 `AGENTS.md`。
- **潜在风险**：
  - `PlazaView.vue` 挂接 `RadarRuleDrawer` 需复用现有 `PhDialog` 原语与配额/错误处理，严禁手写模态遮罩；
  - `EventDetailView.vue` 自动入库后再跳转 `/reports` 时若入库请求失败需在 `actionError` 清晰提示且中止跳转，不落入空预选态；
  - 视觉验证：按用户追加验收标准，实现并跑通离线测试后启动本地 Vite 服务，派发独立视觉代理（`browser`）访问真实渲染页面并截图核查（覆盖桌面与移动端、明暗双主题、左侧调研流水线导航、首页调研闭环条与搜索词一键追踪按钮排版）。

## 验证方式
- 前端类型检查、全量单测（含新增行为测试与设计系统守卫）与生产构建：
  `pnpm --dir apps/web type-check`、
  `pnpm --dir apps/web exec vitest run`、
  `pnpm --dir apps/web build`
- 真实浏览器视觉验收：启动 `pnpm --dir apps/web dev`（或 `preview`）后派发 `browser` 代理打开页面截图核查，确认排版对齐、无文字溢出/遮挡、明暗主题对比度正常、调研四步闭环视觉清晰。

## 关键文件与接力
- **关键文件**：
  - `apps/web/src/App.vue`
  - `apps/web/src/components/plaza/ResearchLoopBar.vue`（新建）
  - `apps/web/src/views/PlazaView.vue`
  - `apps/web/src/components/radars/RadarRuleDrawer.vue`
  - `apps/web/src/views/RadarWorkspaceView.vue`、`apps/web/src/components/radars/RadarFeedList.vue`
  - `apps/web/src/views/EventDetailView.vue`
  - `apps/web/src/views/ReportsView.vue`、`apps/web/src/components/reports/ReportCreateDialog.vue`
  - 相关 Vitest 单测文件（含新建闭环行为测试及 `ReportsView.test.ts`、`RadarRuleDrawer.test.ts`）
- **治理变更**：无
- **决策与理由**：
  - **雷达转研报走 `/reports?create=1&radarId=<id>` 而非塞一堆 `eventIds`**：`ReportCreateDialog.vue` 的 `events` 模式按情报库 `savedIdSet` 过滤，直接走后端原生支持的 `radar` 模式更可靠且免去强制批量收藏。
  - **事件详情页点「生成研报」自动先入库再带 `eventIds` 跳转**：既满足 `ReportCreateDialog` 基于情报库选材的契约，又自然强化“沉淀入库 → 成稿”的闭环体验。
  - **Swarm 并行编排（沿用用户指定的 `/swarm` + `gemini-helium-high`）**：`ui-loop-worker` 独占 `App.vue` + `ResearchLoopBar.vue` + `PlazaView.vue` + `RadarRuleDrawer.vue` 及对应测试；`ui-bridge-worker` 独占 `RadarWorkspaceView.vue` + `RadarFeedList.vue` + `EventDetailView.vue` + `ReportsView.vue` + `ReportCreateDialog.vue` 及对应测试；`verifier` 只读执行 `tlx-verify` 与全量前端门禁。
- **下一步**：用户确认本 `plan.md` 后，执行 `node .trellis/bin/cli.js task start frontend-research-loop-ux` 并由 `Gemini Helium (High)` Swarm 两路并行实现与独立验收。

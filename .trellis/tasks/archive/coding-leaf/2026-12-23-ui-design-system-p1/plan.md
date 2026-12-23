# Plan: ui-design-system-p1

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

在 P0 语义 Token / 移动端壳层 / `PhDialog` 底座之上，完成 P1 组件收敛、信息架构降噪、运行时图表 Token 化与静态防回潮守卫：

1. **样式补全与共享行为原语**：
   - `apps/web/src/style.css` 新增 `--ph-on-success`（Light `#ffffff` / Dark `#0b1c12`）、`.ph-btn-success` 及 `html.dark .ph-hero-box` 柔和深度阴影。
   - `.trellis/spec/frontend/design-system.md` 同步补充 `--ph-on-success`、`PhStateCard`、`PhTabs` 契约说明并 `spec ack`。
   - 新建 `PhStateCard.vue`（统一 `empty` / `error` / `blocked` 状态卡，错误态自动 `role="alert"`）、`PhTabs.vue`（完整 WAI-ARIA Tabs Pattern + 键盘循环）及 `designSystemGuard.test.ts`（6 条静态红线自动化防回潮守卫）。
2. **公开阅读与发现流重构**：
   - 删除已无引用的死代码 `PlazaOnboardingCard.vue`。
   - `PlazaView.vue` 精简 Hero 框（次级筛选下沉至列表顶部）、模式切换迁至 `PhTabs`、补回 `<xl` 热门话题 `/topics/:topic` 入口、状态卡迁至 `PhStateCard`、占位符改中文 `…`。
   - `PlazaTrendsSidebar.vue` 与 `EventFeedCard.vue` 扩大热区并提升交互字号至 `>= 12px`。
   - `EventDetailView.vue` 对齐骨架屏 `xl:grid-cols-12` 消除 CLS、粘性栏 `xl:top-6`、迁移状态卡至 `PhStateCard`。
   - `TopicHubView.vue`、`SourcesDirectoryView.vue` 迁移状态卡并清除硬编码色值（趋势图横轴升至 `11px`）；`format.ts` 硬编码彩色类全部替换为 `--ph-*`。
3. **管理后台信息架构重构与 ECharts 运行时 Token 化**：
   - `AdminView.vue` 将 11 个折行 Tab 重构为 3 组清晰分组导航（`运行监控` / `内容与治理` / `配额与账户`）并同步 URL `?tab=`，6 张 KPI 卡收回 `overview` Tab 内，删除冗余副标题与复读说明，“立即全量抓取”增加 `PhDialog` 二次确认。
   - `apps/web/src/components/admin/**` 清零所有硬编码 Tailwind 彩色类（含急停/恢复按钮改用 `--ph-danger`/`--ph-on-danger` 与 `--ph-success`/`--ph-on-success`），`AdminAiBillingPanel.vue` 内 `tablist` 迁至 `PhTabs`。
   - `useEChart.ts` 改为运行时读取 CSS Custom Properties `--ph-*`（保留 fallback 兼容 jsdom/SSR）。
4. **其余用户工作台收敛与术语/色值清零**：
   - `NotificationsView.vue` / `NotificationInboxTab.vue` / `LoginView.vue` 的 `role="tablist"` 迁至 `PhTabs`，统一术语为 `消息` 与中文 `…`。
   - `AccountView.vue` 删除冗余副标题，配额区去“盒套盒”。
   - `RadarsView.vue` / `LibraryView.vue` / `RadarWorkspaceView.vue` 及对应子组件迁移状态卡至 `PhStateCard`、清理冗余文案并清零硬编码 Tailwind 彩色类。
   - `App.vue` 统一账号菜单术语为 `消息`，桌面侧栏标签提升至 `text-[11px]`。

### 4 个并行无重叠文件组

- **组 1（`@tokens-spec`）**：`.trellis/tasks/**`、`apps/web/src/style.css`、`.trellis/spec/frontend/design-system.md`、`apps/web/src/components/common/PhStateCard.vue`（及测试）、`apps/web/src/components/common/PhTabs.vue`（及测试）、`apps/web/src/styles/designSystemGuard.test.ts`
- **组 2（`@shell-flows`）**：`apps/web/src/components/plaza/PlazaOnboardingCard.vue`（删除）、`PlazaView.vue`、`PlazaTrendsSidebar.vue`、`EventFeedCard.vue`、`EventDetailView.vue`、`TopicHubView.vue`、`SourcesDirectoryView.vue`、`utils/format.ts`（及必要 `DiscoveryViews.test.ts`）
- **组 3（`@dialogs-a11y`）**：`apps/web/src/views/AdminView.vue`、`apps/web/src/components/admin/**`、`apps/web/src/composables/useEChart.ts`
- **组 4（`@contrast-inputs`）**：`apps/web/src/views/NotificationsView.vue`、`components/notifications/**`、`LoginView.vue`、`AccountView.vue`、`RadarsView.vue`、`LibraryView.vue`、`RadarWorkspaceView.vue`、`components/radars/**`、`components/library/**`、`App.vue`（及对应单测）

- **留待后续切片**：P2（视觉回归截图基线与移动端/后台 Playwright E2E 自动化巡检）留待后续切片处理。

## 不动区与风险

- 不触碰后端（`apps/api-java`、`apps/worker-py`）、`contracts/` 与 `deploy/`；不改变任何 API 契约或业务鉴权逻辑。
- 主要风险在于 `AdminView.vue` 重构分组导航后遗漏 tab key 或破坏切换状态、`PhTabs` 键盘焦点与 `tabpanel` 关联、以及硬编码色值清零时暗色模式对比度波动；通过 `designSystemGuard.test.ts`、全量 `vitest`、`type-check`、`build` 与独立只读验收（`@verifier`）兜底。

## 验证方式

- `pnpm --dir apps/web type-check`（0 错误）
- `pnpm --dir apps/web exec vitest run`（全量通过，含新增 `PhStateCard.test.ts`、`PhTabs.test.ts` 与 `designSystemGuard.test.ts` 6 条静态红线清零）
- `pnpm --dir apps/web build`（构建成功）

## 关键文件与接力

- **关键文件**：`apps/web/src/style.css`、`.trellis/spec/frontend/design-system.md`、`apps/web/src/components/common/PhStateCard.vue`、`apps/web/src/components/common/PhTabs.vue`、`apps/web/src/styles/designSystemGuard.test.ts`、`apps/web/src/views/AdminView.vue`、`apps/web/src/views/PlazaView.vue`、`apps/web/src/composables/useEChart.ts`
- **决策与理由**：将重复出现的空/错/受限态与选项卡收敛为 `PhStateCard` / `PhTabs` 两个轻量无障碍原语，并用 `designSystemGuard.test.ts` 将 6 条红线固化为自动化测试，防止后续迭代回潮。
- **下一步**：执行 `node .trellis/bin/cli.js task start ui-design-system-p1 --large`，待 4 组全部完工后交由 `@verifier` 独立只读验收。

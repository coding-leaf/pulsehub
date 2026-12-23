# Plan: ui-design-system-p0

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

一次性完成 PulseHub 前端设计规范权威化与 P0 级对比度/壳层/无障碍/闭环治理：

1. **规范权威化**：将 `.trellis/spec/frontend/design-system.md` 扩充为完整且精炼的前端设计规范（含 `--ph-on-*`、WCAG 2.1 AA 对比度表、3 档版心、字阶下限、`z-index`、双层原语架构、Forced Colors 焦点约定、Mobile-Capable / Desktop-First 分层契约、统一术语表）。
2. **语义 Token 与 CSS `@layer components` 原语**：在 `apps/web/src/style.css` 校准 `--ph-accent`（`#1a6b7b`）、`--ph-accent-hover`（`#145663`）、`--ph-text-muted`（Light `#5b6472` / Dark `#9aa1aa`），补齐 `--ph-on-accent` / `--ph-on-danger` / `--ph-on-warning`；将 `.ph-card`、`.ph-card-interactive`、`.ph-hero-box` 移入 `@layer components`，并新增 `.ph-btn`、`.ph-btn-primary`、`.ph-btn-secondary`、`.ph-btn-danger`、`.ph-btn-warning`、`.ph-input`、`.ph-focus-safe`。
3. **移动端 `<640px` 壳层重构**：`App.vue` 改为精简顶栏 + 固定底部 5 Tab 栏（含安全区留白），`/topics` 归属广场激活，桌面内容区与页脚容器放宽至 `max-w-[1200px]`（`workspace` 档位），未读红点改用 `--ph-on-danger`。
4. **广场与主题→雷达闭环修复**：`PlazaView.vue` 移除首屏 `PlazaOnboardingCard` 教学大卡；`TopicHubView.vue -> RadarsView.vue?topic=... -> RadarRuleDrawer.vue` 打通端到端预填新建雷达闭环（含上限提示、URL 清理与单测）。
5. **`PhDialog` 无障碍行为原语统一**：新建 `PhDialog.vue`（Teleport、嵌套滚动锁、Focus Trap、焦点归还、Escape 关闭、禁用误关拦截），迁移全站 8 个弹窗/抽屉并删除手写 `keydown` 监听。
6. **全站对比度与焦点硬伤清零**：清除 `apps/web/src` 内全部硬编码 `dark:text-[#...]`、实底彩钮 `text-white` 以及裸 `focus:outline-none`。

### 4 个并行无重叠文件组

- **组 1（`@tokens-spec`）**：`.trellis/tasks/**`、`.trellis/spec/frontend/design-system.md`、`apps/web/src/style.css`
- **组 2（`@shell-flows`）**：`apps/web/src/App.vue`、`apps/web/src/views/PlazaView.vue`、`apps/web/src/views/TopicHubView.vue`、`apps/web/src/views/RadarsView.vue`、`apps/web/src/views/RadarsView.test.ts`
- **组 3（`@dialogs-a11y`）**：`apps/web/src/components/common/PhDialog.vue`（新建）、`PhDialog.test.ts`（新建）、`RadarRuleDrawer.vue` 及测试、`EventCompareModal.vue` 及测试、`LibraryEditModal.vue`、`AdminEventBlockModal.vue`、`AdminChannelsPanel.vue`、`AdminSourcesPanel.vue`、`AdminUsersPanel.vue`
- **组 4（`@contrast-inputs`）**：`EventDetailView.vue`、`LibraryView.vue`、`LoginView.vue`、`AccountView.vue`、`RadarWorkspaceView.vue`、`AdminView.vue`、`QaAskPanel.vue`、`PasswordInput.vue`、`NotificationChannelsTab.vue`、`NotificationInboxTab.vue`、`PersonalRssCard.vue`、`RadarDigestCard.vue`、`AdminAiBillingPanel.vue`、`AdminOpsAlertConfigPanel.vue`、`AdminComplianceTab.vue`、`AdminDlqPanel.vue`、`AdminModerationPanel.vue`、`AdminAuditLogPanel.vue`

- **留待后续切片**：P1（各业务视图排版节奏与卡片层级精细收敛、重复按钮/表单类进一步向 `.ph-btn*`/`.ph-input` 收口）与 P2（视觉回归截图基线与移动端 E2E 自动化巡检）留待后续切片处理。

## 不动区与风险

- 不触碰后端（`apps/api-java`、`apps/worker-py`）、`contracts/` 与 `deploy/`；不改变任何 API JSON 契约或业务鉴权逻辑。
- 主要风险在于 Tailwind v4 `@layer components` 与既有页面工具类叠加时的样式优先级变化，以及 `PhDialog` 的 Focus Trap / 滚动锁在嵌套或提交禁用场景下的边界行为；通过全量单测、类型检查、生产构建与独立只读验收（`@verifier`）兜底。

## 验证方式

- 静态红线扫描（`apps/web/src`）：
  - `dark:text-[#` / `dark:hover:text-[#` 为 0 处
  - `bg-[var(--ph-(accent|danger|warning))]` 搭配 `text-white` 为 0 处
  - 裸 `focus:outline-none` 为 0 处
  - `aria-modal="true"` 仅存在于 `PhDialog.vue`
  - 禁用旧对抗文案为 0 处
- 前端验收命令：
  - `pnpm --dir apps/web type-check`（通过，0 错误）
  - `pnpm --dir apps/web exec vitest run`（全部通过，含新增 `PhDialog.test.ts`、`RadarRuleDrawer.test.ts` 与 `RadarsView.test.ts` 用例）
  - `pnpm --dir apps/web build`（构建成功）

## 关键文件与接力

- **关键文件**：`.trellis/spec/frontend/design-system.md`、`apps/web/src/style.css`、`apps/web/src/App.vue`、`apps/web/src/components/common/PhDialog.vue`、`apps/web/src/views/RadarsView.vue`、`apps/web/src/components/radars/RadarRuleDrawer.vue`
- **决策与理由**：选择 CSS `@layer components` 承载样式原语 + `PhDialog.vue` 承载交互无障碍原语的双层架构，避免为纯样式建无意义 Vue 包装层，同时避免 Tailwind v4 顶层自定义类覆盖 utilities；`--ph-accent` 与 `--ph-text-muted` 微调至 WCAG 2.1 AA >= 4.5:1 且保留原有沉稳青绿与柔和石墨气质。
- **下一步**：执行 `node .trellis/bin/cli.js task start ui-design-system-p0 --large`，待 4 组并行实现全部完成后交由 `@verifier` 独立只读验收。

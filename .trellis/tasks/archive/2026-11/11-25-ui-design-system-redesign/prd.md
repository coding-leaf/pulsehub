# UI Design System & Frontend Redesign（Perplexity 风格静默编辑研究工作台）

## Goal

建立 PulseHub 正式的视觉设计系统规范（[`.trellis/spec/frontend/design-system.md`](../../spec/frontend/design-system.md)），并以 **Perplexity 风格「内容优先研究画布 / 静默编辑 UI」** 全面重设计 `apps/web`（应用外壳、公共探索广场 `/` 与事件脉络详情页 `/events/:id`），在**零改动后端 API 与契约**的前提下，将阅读舒适度、溯源交互体验与作品集视觉辨识度提升至准商业化水准。

---

## Confirmed Decisions & Constraints

- **视觉流派与锚点**：Content-First Research Canvas / Quiet Editorial UI（对标 Perplexity Discover & Pages + Readwise Reader 右侧固定溯源 + Linear 1px 细线克制质感）。
- **设计系统规范已定稿**：详见 `.trellis/spec/frontend/design-system.md`（浅色暖纸 `#FCFCF9` / 深色深炭 `#191A1A` + 单一青蓝强调色 `#20808D` / `#2DD4BF` + 60-30-10 配色 + 1px 描边去重阴影 + `tabular-nums`）。
- **零后端改动**：严格复用 Slice 1 已冻结的 5 个 `/api/v1/*` 接口与 `src/types/events.ts`、`src/services/events.ts`。
- **工程美学与红线**：保持 KISS、深组件、零无功能假按钮（不放未接通后端的假 AI 聊天框）、公共页不放任何运维/安全拦截 KPI、严禁旧版对抗性文案、严格遵守 WCAG 1.4.1 可访问导航与 `prefers-reduced-motion`。

---

## Requirements

- **R1. 语义化设计 Token 与双主题样式底座（`src/style.css` & `index.html`）**
  - 按 `design-system.md` 定义浅色/深色 CSS 变量（`--ph-bg`, `--ph-surface`, `--ph-surface-subtle`, `--ph-border`, `--ph-text`, `--ph-accent` 等）与平滑聚焦环、滚动条和 `prefers-reduced-motion` 支持。
- **R2. Perplexity 风格左侧窄导航壳层（`src/App.vue`）**
  - 桌面端改为固定左侧极简窄栏（`240px`）：顶部 PulseHub 标识、中部 `<nav aria-label="Primary">`（4 个主入口，左侧 3px 强调竖条 + 底色 + 加粗满足 WCAG 1.4.1）、底部主题切换与登录入口；移动端自动退化为紧凑顶栏 + 横向导航条。
- **R3. Discover 风格公共探索广场（`src/views/PlazaView.vue`）**
  - 居中编辑画布（`max-w-[960px]`）+ 顶部极简搜索栏（支持关键词 `q`、清除按钮与 `/` 快捷键聚焦）+ 横向频道胶囊 Tabs + 右侧 `热度优先 / 最新发布` 分段切换；
  - 首页第 1 条已综述热点采用精致头条卡片排版，其余为清晰编辑信息流卡片（含频道眉标、状态点、`tabular-nums` 时间、两行客观导语与底部多源覆盖条）；
  - 完善骨架屏、空态、错误重试与分页视觉细节。
- **R4. 桌面双栏 Sticky 原句溯源详情页（`src/views/EventDetailView.vue` & `src/components/event/*`）**
  - 桌面端升级为 **左 8 列主脉络阅读栏 + 右 4 列 Sticky 固定「原句溯源面板」**（移动端自动降级为单栏滚动）；
  - 左栏顶部新增 Perplexity 风格**横向信源覆盖条**，优化客观导语、关键数据指标卡（大号 `tabular-nums`）、多源互补拼图、垂直细线时间线与精致等宽 `[cite_id]` 胶囊；
  - 点击左侧任意 `[cite_id]` 胶囊时，右侧 Sticky 面板内平滑定位并高亮对应原句摘录卡片，不打断左侧阅读位置；保留导出 Markdown 与按需综述触发/有界轮询全部功能不退化。
- **R5. 其余 4 个占位视图视觉统一（`ViewPlaceholder.vue`）**
  - `/radars`、`/notifications`、`/admin`、`/login` 自动继承新设计系统的暖纸/深炭表面与精致 1px 边框风格。

---

## Out of Scope

- 不修改任何 `apps/api-java`、`apps/worker-py` 或 `contracts/` 文件；
- 不在本任务新增“站内 AI 速问 RAG”后端接口或假输入框（留作独立垂直切片）；
- 不新增第三方重型 UI 组件库（坚持原生 Vue 3 + Tailwind CSS v4 轻量零膨胀）。

---

## Acceptance Criteria

- [ ] **AC1（规范落盘）**：`.trellis/spec/frontend/design-system.md` 已建立并在 `.trellis/spec/frontend/index.md` 索引。
- [ ] **AC2（门禁全绿）**：`pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build` 均 0 报错通过。
- [ ] **AC3（核心功能零退化）**：在本地 `http://127.0.0.1:5173/` 真库联调中，5 频道筛选、关键词搜索、排序分页、明暗双主题切换、详情页双栏 Sticky `[cite_id]` 点击高亮、Markdown 简报下载、按需综述触发与 404 页面全部正常工作。
- [ ] **AC4（视觉与合规检查）**：无紫蓝发光渐变、无重阴影、无公共页运维 KPI、无旧版禁用词、无未接通假按钮、导航符合 WCAG 1.4.1。

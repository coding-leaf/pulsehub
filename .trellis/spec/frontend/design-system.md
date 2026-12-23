---
covers:
  - apps/web/src/**
watch:
  - apps/web/src/style.css
---

# PulseHub Visual Design System (`design-system.md`)

> **Aesthetic Direction**: **Perplexity-Style 64px Slim Icon Rail + Centered Editorial Research Canvas** — 纯色浅色优先、零光晕零装饰渐变、高信噪比克制界面。
> **Single Source of Truth**: 所有视觉变量与基础样式原语以 [`apps/web/src/style.css`](../../../apps/web/src/style.css) 为唯一真源；交互无障碍原语由 `apps/web/src/components/common/PhDialog.vue`、`PhStateCard.vue`、`PhTabs.vue` 等 Vue 组件承载。

---

## 1. 视觉原则

1. **Perplexity 64px 常驻左侧栏 + 居中编辑画布**：`sm`（`>= 640px`）及以上视口左侧固定 `w-16`（`64px`）垂直图标 + 短标签栏，避免堆叠多层顶部导航栏，最大化正文阅读高度。
2. **纯色表面 · 零光晕 · 零渐变**：
   - 默认 **Light Mode**：清爽画布 `#f8f9fa` / 卡片 `#ffffff` / 主墨 `#111827` / 沉稳青绿 `#1a6b7b`。
   - 可选 **Dark Mode**：柔和中性石墨 `#1f2124` / 卡片 `#26292d` / 冷静青绿 `#4db6ac`——禁止纯黑死板底色、径向环境光晕或霓虹顶条渐变。
3. **高信噪比消费级克制界面**：
   - 公开广场默认仅展示已完成合规摘要的多源聚合事件（`summary_status === "ready"`），未完成集群仅留作本地调试折叠项。
   - 详情页采用开放式编辑排版，避免盒套盒嵌套；`xl`（`>= 1280px`）采用 `8/4` 分栏与无边框粘性引用栏，`< 1280px` 单栏流畅阅读。

---

## 2. 语义色板 Token 与 WCAG 2.1 AA 对比度

所有正文与交互控件前景色/背景色必须满足 **WCAG 2.1 AA `>= 4.5:1`**。严禁在业务组件内硬编码 `dark:text-[#...]` 或在实底彩钮（`--ph-accent` / `--ph-danger` / `--ph-warning`）上直接搭配 `text-white`——统一使用 `--ph-on-*` 语义前景色或 `.ph-btn-*` 原语。

| Semantic Token | Light (`:root`) | Dark (`html.dark`) | 用途 |
| :--- | :--- | :--- | :--- |
| `--ph-bg` | `#f8f9fa` | `#1f2124` | 页面画布底色 |
| `--ph-surface` | `#ffffff` | `#26292d` | 侧栏、卡片、Hero 搜索框、弹窗面板 |
| `--ph-surface-subtle` | `#f1f3f5` | `#2e3237` | 胶囊标签、悬浮底色、骨架屏 |
| `--ph-surface-recessed` | `#eceff2` | `#1a1c1f` | 分段控件轨道 |
| `--ph-surface-elevated` | `#ffffff` | `#343940` | 激活分段按钮、浮层 |
| `--ph-border` | `#e5e7eb` | `#363b42` | 1px 细分割线与卡片描边 |
| `--ph-border-strong` | `#d1d5db` | `#4a515a` | 悬浮描边、输入框与次级按钮边框 |
| `--ph-text` | `#111827` | `#f1f3f4` | 主标题、正文与主交互文本 |
| `--ph-text-secondary` | `#4b5563` | `#b4bac2` | 导语与次要正文 |
| `--ph-text-muted` | `#5b6472` | `#9aa1aa` | 时间戳、页脚与只读元数据（已校准） |
| `--ph-accent` | `#1a6b7b` | `#4db6ac` | 主品牌色、激活态、主 CTA、`[cite_id]` |
| `--ph-accent-hover` | `#145663` | `#69c5bc` | 主按钮悬浮态 |
| `--ph-accent-soft` | `#e8f4f6` | `#223838` | 激活胶囊与引用高亮底色 |
| `--ph-accent-ring` | `rgba(26, 107, 123, 0.22)` | `rgba(77, 182, 172, 0.26)` | 焦点外环光圈 |
| `--ph-on-accent` | `#ffffff` | `#0f1414` | `--ph-accent` 实底上的前景文字/图标 |
| `--ph-success` | `#15803d` | `#4ade80` | 成功/在线状态色与成功按钮底色 |
| `--ph-success-soft` | `#ecfdf3` | `#1b3126` | 成功提示浅底 |
| `--ph-on-success` | `#ffffff` | `#0b1c12` | `--ph-success` 实底上的前景文字/图标 |
| `--ph-warning` | `#b45309` | `#fbbf24` | 警示状态色与警示按钮底色 |
| `--ph-warning-soft` | `#fef7e6` | `#332a18` | 警示提示浅底 |
| `--ph-on-warning` | `#ffffff` | `#1a1508` | `--ph-warning` 实底上的前景文字/图标 |
| `--ph-danger` | `#b91c1c` | `#f87171` | 危险/错误/未读角标底色 |
| `--ph-danger-soft` | `#fef2f2` | `#351f21` | 错误提示浅底 |
| `--ph-on-danger` | `#ffffff` | `#1f0a0c` | `--ph-danger` 实底上的前景文字/图标 |

### WCAG 2.1 AA 实测对比度速查（均 >= 4.5:1）

| 配对 | Light 对比度 | Dark 对比度 |
| :--- | :--- | :--- |
| `--ph-text` / `--ph-bg` | `16.83:1` | `14.50:1` |
| `--ph-text-secondary` / `--ph-surface` | `7.56:1` | `7.47:1` |
| `--ph-text-muted` / `--ph-bg` | `5.67:1` | `6.19:1` |
| `--ph-text-muted` / `--ph-surface` | `5.98:1` | `5.60:1` |
| `--ph-text-muted` / `--ph-surface-subtle` | `5.38:1` | `4.95:1` |
| `--ph-accent` / `--ph-surface` | `6.12:1` | `5.98:1` |
| `--ph-accent` / `--ph-accent-soft` | `5.45:1` | `5.09:1` |
| `--ph-on-accent` / `--ph-accent` | `6.12:1` | `7.61:1` |
| `--ph-on-success` / `--ph-success` | `5.02:1` | `10.14:1` |
| `--ph-on-danger` / `--ph-danger` | `6.47:1` | `6.86:1` |
| `--ph-on-warning` / `--ph-warning` | `5.02:1` | `10.89:1` |
| `--ph-success` / `--ph-success-soft` | `4.76:1` | `7.96:1` |
| `--ph-danger` / `--ph-danger-soft` | `5.91:1` | `5.54:1` |
| `--ph-warning` / `--ph-warning-soft` | `4.70:1` | `8.47:1` |

---

## 3. 版心容器档位（3 档具名规范）

| 档位 | 最大宽度 | 适用页面与场景 |
| :--- | :--- | :--- |
| `narrow` | `440px`（表单）/ `740px`（居中 Hero） | 登录/注册认证表单（`440px`）、广场首屏搜索框与聚焦短阅读（`740px`） |
| `reading` | `960px` | 单栏阅读页、主题说明页、账号与通知设置表单 |
| `workspace` | `1200px` | 全局 `<main>` 与 `<footer>` 外壳、广场信息流、事件详情 `8/4` 分栏、雷达、情报库、`/admin` 控制台 |

---

## 4. 字阶与交互下限

- 字体栈：`'Inter', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', system-ui, -apple-system, sans-serif`。
- **交互硬下限**：正文、按钮、链接、输入框、导航标签等所有交互控件字号一律 **`>= 12px`**（`text-xs` 及以上）。
- **只读元数据**：时间戳、引用来源计数等纯只读文本最低允许 **`11px`**，且对比度必须 **`>= 4.5:1`**。
- **角标豁免**：仅未读红点或极小计数角标允许 **`9–10px`**。
- **数字对齐**：统计指标、费用、时间戳与计数列统一叠加 `.ph-tabular`（`font-variant-numeric: tabular-nums`）。

---

## 5. 圆角、间距、`z-index` 与动效

- **间距基准**：遵循 **4px / 8px** 网格（`gap-1`/`2`/`3`/`4`/`6`/`8`，移动端底部安全区留白 `env(safe-area-inset-bottom)`）。
- **圆角层级**：小控件/按钮/输入框 `rounded-lg`（`8px`）；标准卡片 `rounded-xl`（`12px`）；Hero 搜索框与模态弹窗 `rounded-2xl`（`16px`）；胶囊与角标 `rounded-full`。
- **`z-index` 分层**：
  - `z-30`：固定导航栏（桌面左侧栏、移动端顶栏/底部 5 Tab 栏）、页内粘性工具栏/表头。
  - `z-40`：下拉菜单、气泡提示、Popover。
  - `z-50`：全局遮罩层、模态弹窗、侧边抽屉（统一由 `PhDialog` 管理）。
- **动效规范**：
  - 颜色/边框/阴影过渡统一 `150ms ease`；按钮 `:active` 轻按压反馈 `transform: scale(0.985)`（`120ms ease`）。
  - 主题切换期间挂载 `html.ph-theme-switching` 关闭过渡，避免半明半暗闪烁。
  - 全局尊重 `@media (prefers-reduced-motion: reduce)`，将动画与过渡时长压降至 `0.01ms`。

---

## 6. 双层原语架构与 Forced Colors 焦点约定

1. **样式原语（CSS `@layer components`，`apps/web/src/style.css`）**：
   - 所有自定义可复用类必须置于 `@layer components { ... }` 内，避免 Tailwind v4 顶层规则覆盖 `@layer utilities`（如 `px-*`、`rounded-*`、`text-*`）。
   - 核心原语：`.ph-card`、`.ph-card-interactive`、`.ph-hero-box`（暗色模式带柔和深度阴影 `0 4px 16px -4px rgba(0, 0, 0, 0.35)`）、`.ph-btn` + `.ph-btn-primary` / `.ph-btn-secondary` / `.ph-btn-danger` / `.ph-btn-warning` / `.ph-btn-success`、`.ph-input`、`.ph-focus-safe`。
2. **交互无障碍原语（Vue 组件）**：
   - **`PhDialog.vue`**：全站所有弹窗与抽屉统一复用（`mode: 'modal' | 'drawer'`）：`<Teleport to="body">`、`z-50` 统一遮罩、`role="dialog" aria-modal="true"`、嵌套引用计数 `body` 滚动锁、Focus Trap（`Tab`/`Shift+Tab` 循环）+ 关闭后焦点归还触发元素、`Escape` 关闭（复用 `useEscapeKey` 并尊重 `disabledClose`）。业务组件禁止自行手写 `aria-modal="true"` 或 `window.addEventListener('keydown', ...)` 处理弹窗关闭。
   - **`PhStateCard.vue`**：统一空态、错误态与受限/下架态卡片（`variant: 'empty' | 'error' | 'blocked'`、`code?`、`title`、`description?`、`compact?`、`#default` / `#actions` 插槽）。`error` 自动带 `role="alert"` 与 `--ph-danger-soft` 底色；`blocked` 使用 `--ph-danger` 细描边与 `--ph-surface` 底色；`empty` 使用 `.ph-card`。
   - **`PhTabs.vue`**：统一 WAI-ARIA Tabs Pattern 切换控件（导出 `PhTabItem { key, label, badge?, badgeTone? }`；Props：`modelValue`、`tabs`、`ariaLabel`、`idPrefix`、`variant?: 'segmented' | 'underline'`、`size?: 'sm' | 'md'`）。内置 `role="tablist"`/`role="tab"`、`id="${idPrefix}-tab-${key}"`、`aria-controls="${idPrefix}-panel-${key}"`、roving `tabindex`、`ArrowLeft`/`ArrowRight` 循环及 `Home`/`End` 快捷键切换并选中。
   - 严禁在 `apps/web/src` 使用硬编码 Tailwind 彩色类（`rose`/`amber`/`emerald`/`slate`/`gray`/`zinc`/`red`/`green`/`blue`），由 `apps/web/src/styles/designSystemGuard.test.ts` 自动守卫防回潮。
3. **Forced Colors 与焦点安全**：
   - 全局 `:focus-visible` 提供 `outline: 2px solid var(--ph-accent); outline-offset: 2px;`。
   - **严禁裸 `focus:outline-none`**（高对比度 Forced Colors 模式下会彻底丢失焦点指示）。自定义边框/复合输入容器（如 `.ph-hero-box:focus-within`、`.ph-input:focus-visible`）或纯文字按钮必须使用 `outline: 2px solid transparent; outline-offset: 2px;`（或 `.ph-focus-safe`）配合 border/ring/underline。
   - 导航激活态不得仅靠颜色区分，必须同时具备 `aria-current="page"` 与结构指示（边框/高亮底色/字重）；Forced Colors 下 `[aria-current='page']` 强制 `outline: 2px solid Highlight`。

---

## 7. 响应式分层契约

- **公开消费端（Mobile-Capable）**：
  - `< 640px`（`sm:hidden`）：顶部为精简 `<header>`（Brand Logo + 图标化主题切换按钮 `>= 36px` + 账号头像/登录入口），底部固定 **5 Tab 主导航栏**（每项触控高度 `>= 48px`，含 `aria-current="page"` 与结构激活指示，管理员入口收敛在移动端头像菜单内）；主内容与页脚必须预留 `pb-[calc(4.5rem+env(safe-area-inset-bottom))] sm:pb-0`。
  - `>= 640px`（`sm+`）：切换回常驻 `64px` 左侧图标栏；`/events` 与 `/topics` 路由归属「广场」激活。
- **管理后台 `/admin`（Desktop-First）**：
  - 优先保障桌面宽屏多列配置、审计表格与运营表单效率，移动端仅要求基础可读与不崩盘，不做底部 Tab 强适配。

---

## 8. 全站 UI 统一术语表

| 场景 | 统一用语 | 说明 / 禁用替换 |
| :--- | :--- | :--- |
| 站内通知入口与标题 | `消息` | 统一导航与标题名称 |
| 创建雷达追踪动作 | `+ 持续追踪` | 与追踪台入口语义对齐 |
| 雷达工作台入口 | `追踪台` | 统一雷达管理/查看心智 |
| 截断与进行中省略号 | `…`（中文/排版单字符省略号） | 统一替代零散 `...` |
| 事件时间线中性标签 | `首发`、`权威发布`、`跟进`、`补充细节` | 严禁对抗性表述 |
| **红线禁用旧文案** | 禁止出现：`真相脉冲`、`辟谣`（产品宣称）、`打假`、`反转`、`口径分歧`、`盲区预警` | 全站标题、按钮、空态、指引文案一律零出现 |

> 变更设计 Token 或样式原语后，按 `AGENTS.md` 执行 `pnpm --dir apps/web type-check`、`pnpm --dir apps/web exec vitest run`、`pnpm --dir apps/web build` 验收。

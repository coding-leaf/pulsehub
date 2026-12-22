# Plan: user-push-channel-ux

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
- **解决痛点**：用户侧推送渠道（飞书 / 钉钉 / 企业微信 / 邮件）隐藏在 `/notifications` 第二个 Tab 且缺乏配置指引；`/radars`、`/radars/:id`、`/account` 均无入口与绑定状态展示；后台「频道与合规策略管理」及「我的雷达」空态说明不够直白。
- **本片改动（纯前端闭环，共 7 个文件，零后端/契约变更）**：
  1. **共享元信息与状态组件**：
     - 新增 `apps/web/src/utils/notificationChannels.ts`：统一维护渠道元信息与飞书 / 钉钉 / 企业微信 / 邮件的 2–3 步零门槛配置指引（含钉钉安全关键词提示）。
     - 新增 `apps/web/src/components/notifications/PushChannelsSummaryBanner.vue`：展示当前已启用的外部推送渠道状态（未绑定时高亮提示），并提供一键直达 `/notifications?tab=channels` 按钮；可选展示雷达双触发机制说明（每 5 分钟新事件自动匹配推送 + 每日定时简报）。
  2. **通知页直达与指引（`NotificationsView.vue`）**：
     - 支持 URL 参数 `/notifications?tab=channels` 直跳第二 Tab（初始化读取 + 监听变化 + 切 Tab 同步 `router.replace`），直达时首屏自动拉取渠道列表。
     - 在「添加外部推送渠道」表单内随所选平台实时展示 2–3 步获取 Webhook / 邮箱指引，并说明启用后的外部渠道会自动接收雷达实时命中与每日定时简报。
  3. **三处显性化入口与空态引导**：
     - `RadarsView.vue`：顶部增加 `PushChannelsSummaryBanner`；空态明确写出「每 5 分钟自动匹配推送 + 每日定时简报」双触发方式，并附带「先去绑定飞书 / 企微 / 邮件」快捷按钮。
     - `RadarWorkspaceView.vue`：在「每日定时简报」区域展示 `PushChannelsSummaryBanner`（含双触发机制说明、当前将推往哪些已启用外部渠道、0 渠道时一键跳转配置）。
     - `AccountView.vue`：在「配额与使用情况」卡片内展示已绑定推送渠道状态与一键配置入口。
  4. **后台频道文案易懂化（`AdminChannelsPanel.vue`）**：
     - 补充直白用途提示，说明此处管理的是公开广场顶部分类标签（资讯频道）及 AI 审核/摘要时的财经禁投顾、禁荐股等合规规则（区别于用户推送渠道）。
- **留待后续切片**：
  - 切片 2：管理员运维告警在线配置（`ops_alert_config` 单例、加密/SSRF/脱敏/审计日志 + `/admin` 表单）。
  - 切片 3：先外网调研整理中文违禁词/合规词表，再落地强制内置分级敏感词防护（高危词全链路 `blocked` + 领导人姓名不上热搜/避免直呼）。
  - 单条雷达独立勾选指定外部推送渠道（已拍板本片不做，后续如有需要再扩展 `radar_rules` 契约）。

## 不动区与风险
- 不改动 `contracts/`、`apps/api-java/`、`apps/worker-py/` 及任何后端数据结构或推送投递逻辑。
- 不改动 `AdminChannelsPanel.vue` 中 `business_industry` 强制合规锁定逻辑与既有 CRUD 行为。
- 严格遵循 `AGENTS.md` 与 `.trellis/spec/frontend/quality-guidelines.md`：禁用旧违规文案，不引入 `v-html`，加载推送渠道失败时仅局部降级提示、不阻塞宿主页面主内容。

## 验证方式
- 静态与构建验收：`pnpm --dir apps/web type-check && pnpm --dir apps/web build` 均退出码 0，无 TS 错误或打包警告异常。
- 人工/本地页面交互核查：核验 `/radars`（有数据与空态）、`/radars/:id`（定时简报区）、`/account`（配额区）点击按钮直跳 `/notifications?tab=channels` 正常落到第二 Tab 且无二次切换；在渠道添加区切换 4 个平台指引同步更新；`/admin` 频道面板说明文案清晰准确且暗黑模式配色符合 design tokens。

## 关键文件与接力
- **关键文件**：
  - `apps/web/src/utils/notificationChannels.ts`（新增）
  - `apps/web/src/components/notifications/PushChannelsSummaryBanner.vue`（新增）
  - `apps/web/src/views/NotificationsView.vue`
  - `apps/web/src/views/RadarsView.vue`
  - `apps/web/src/views/RadarWorkspaceView.vue`
  - `apps/web/src/views/AccountView.vue`
  - `apps/web/src/components/admin/AdminChannelsPanel.vue`
- **决策与理由**：本片采用纯前端显性化方案、不扩展单条雷达渠道路由（避免跨契约/MongoDB/Java 多层改造拖慢首个可用闭环；如后续出现多渠道隔离诉求再新增独立切片扩展 `radar_rules`）。
- **下一步**：用户确认本计划后，执行 `node .trellis/bin/cli.js task start user-push-channel-ux` 进入编码实现。

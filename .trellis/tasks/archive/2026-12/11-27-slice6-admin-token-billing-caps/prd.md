# PRD — Slice 6: 管理员 AI Token 计费、动态上限配置与一键急停

## 1. 背景与目标

PulseHub 即将面向公网轻量 VPS 部署，当前 `/admin` 仅能在总览卡看到当日估算美元金额与「解除当日熔断」按钮，且每日 Token 上限、费用上限和模型单价全部写死在环境变量/代码常量中，缺少细粒度计费账单与线上可控开关：
- 一旦需要下调预算或临时收紧成本，只能改 `.env` 并重启服务；
- 看不到输入/输出 Token 拆解，也不知道钱主要花在 Stage-1 审校、Stage-2 综述、AI 追问还是雷达综述上；
- 缺少可跨 UTC 午夜持久生效的「一键急停 AI 服务」开关。

Slice 6 为管理员控制台补齐生产级 **AI Token 计费与上限治理能力**，所有改动严格向后兼容既有契约与单测：

1. **运行时动态上限与单价配置（免重启实时生效）**：
   - 管理员可在 `/admin` 在线修改：**每日 Token 上限**、**每日费用上限（USD）**、**输入 Token 单价（USD/1M）**、**输出 Token 单价（USD/1M）**、**参考汇率（CNY/USD）**；
   - 持久化至 MongoDB `ai_budget_config`（单例 `_id="global"`），Python Worker 每次调用实时读取，不再用静态 `.env` 覆写管理员配置；
   - 调高上限后自动重算当日熔断状态（若已低于新上限且未开启手动急停，立即恢复正常）；修改单价仅作用于后续新账单，不篡改历史账目。
2. **手动一键急停与恢复（跨日持久 Fail-Closed）**：
   - 管理员可随时点击「一键急停 AI」并填写可选原因，立即阻断所有 Stage-1 / Stage-2 / AI 追问 / 雷达阶段综述调用；
   - 急停状态存放在 `ai_budget_config.emergency_stop`，跨越 UTC 00:00 自动保持生效，且不会被「解除当日自动熔断」误清，必须由管理员显式恢复。
3. **Token 计费账单与分业务拆解（7 天 / 30 天）**：
   - 为全部 4 类 LLM 调用补齐业务维度打标：`stage1_screen`（Stage-1 合规审校）、`stage2_summary`（Stage-2 事件综述）、`ai_qa`（库内 AI 追问）、`radar_digest`（雷达阶段综述）；
   - 新增 `/admin`「**AI 计费与上限**」专属 Tab，展示今日 Token/费用双进度条、分业务消耗拆解占比、近 7 / 30 天 ECharts 趋势图（缺失日自动补 0）以及每日计费明细表（含 USD 与折合 CNY）。
4. **顺手加固 Worker 主消费循环 Redis 韧性**：
   - 在 `bus/streams.py` 捕获瞬时 Redis `TimeoutError` / `ConnectionError` 并温和重试，防止机器休眠唤醒或短时网络抖动导致消费者直接退出。

---

## 2. 用户故事与验收标准

- **US-1 在线调上限与单价**：管理员打开 `/admin` → 切至「AI 计费与上限」Tab → 修改每日 Token 上限 / 费用上限 / 模型单价 / 汇率并保存 → 刷新页面值持久保留；Python Worker 下次调用立即按新上限与新单价计费。
- **US-2 一键急停与恢复**：管理员开启「一键急停 AI」→ 此时发起库内 AI 追问或雷达综述立即收到 `50302`（预算/急停阻断）且不消耗任何 DeepSeek Token；即使调用 `reset-circuit` 也不会绕过手动急停；管理员点击「恢复 AI 服务」后立刻恢复正常。
- **US-3 计费明细与分项可视化**：管理员切换 `7 天` / `30 天` 查看每日调用次数、输入/输出/总 Token、USD/CNY 费用趋势图和明细表，以及 4 类业务的 Token 与费用占比；历史旧文档缺失 `breakdown` 字段时安全回退 `0`，不报错。
- **US-4 RBAC 严守**：普通用户访问新增的 `/api/v1/admin/ai-budget/billing`、`PUT /api/v1/admin/ai-budget/config`、`POST /api/v1/admin/ai-budget/emergency-stop` 一律返回 `40301`。

---

## 3. 非目标（Out of Scope）
- 本迭代不做单用户级配额后台编辑 UI（已有 `quota_usage` 套餐默认限额保护）。
- 不接入第三方支付/充值网关。
- 不对历史已入账的 `ai_budget_daily.total_cost_usd` 按新单价回溯重算。

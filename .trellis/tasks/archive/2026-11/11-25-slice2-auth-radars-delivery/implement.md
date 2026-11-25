# Slice 2 Implementation & Swarm Execution Plan

## 1. 推荐执行编排：4-Worker 原生 Swarm（模型：`gemini-4-hydrogen-high`）

由于 Slice 2 横跨 `contracts/`、`apps/worker-py/`、`apps/api-java/`、`apps/web/` 四个独立子目录且存在明确的契约先行依赖，采用 **契约先冻结（主协调器）→ 三端并行 Swarm（`share` 隔离工作区）→ 独立 Verifier 验收与合并 → 真实服务联调 + 浏览器视觉检查** 的最稳路径：

### Stage A：契约冻结（主协调器直接完成）
- 更新 `contracts/README.md`、`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml` 至 `v0.3`；
- 新增 `contracts/fixtures/stream_radar_sync.json` 与 `contracts/fixtures/stream_radar_match.json`；
- 补充 `.env.example` 中 Slice 2 可选配置项（`PULSEHUB_ENCRYPTION_SECRET`、`PULSEHUB_BOOTSTRAP_ADMIN_EMAIL`、`PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD`、`PULSEHUB_PUBLIC_BASE_URL`）。
- 提交前先不 commit，确保所有 `share` Swarm 成员从最新契约起步（或先提交契约基线 commit？注意：用户要求 `git commit` 前需确认，而 Swarm `share` 基于 git HEAD 或同步工作区变更。为避免 `share` 看不到未提交契约，先向用户说明或用 `workspace: "inherit"` 给三端划分完全互斥目录！）。

> **重要工程细节（互斥目录 vs `share`）**：
> `apps/worker-py/`、`apps/api-java/`、`apps/web/` 三个子目录与测试命令完全物理隔离、零文件重叠！使用 `workspace: "inherit"` 可直接共享最新未提交的 `contracts/` v0.3 文件，且免去分支合并冲突、节省等待时间；唯一注意每个 Worker 严禁碰触其他两个目录和 `.trellis/**`。

### Stage B：三端并行开发（Swarm Workers，模型统一 `gemini-4-hydrogen-high`）

| Worker 名称 | 模型 | 专属目录边界 | 核心交付物与自测 |
| :--- | :--- | :--- | :--- |
| **`worker-py`** | `gemini-4-hydrogen-high` | `apps/worker-py/**` | 泛化 `bus/streams.py` (`consume_stream`, `cg-worker-radars`)；`QdrantStore` `radars_vec` CRUD + 检索；`pipeline/radar_matcher.py`（向量同步 + 混合匹配 + 近 72h 回溯 + Stage-2 后置触发）；`cli.py init-db/consume` 接入；完整 `pytest` 单元测试（含 Fail-Closed、跨语言/关键词混合得分、幂等键、DLQ）。 |
| **`api-java`** | `gemini-4-hydrogen-high` | `apps/api-java/**` | `security/`（PBKDF2、HS256 JWT、AES-256-GCM SecretBox、`@RequireAuth` RBAC、Bootstrap Admin）；`quota/`（Mongo 原子 `used < limit`）& `ratelimit/`（Redis ZSET Lua 滑窗）；`auth/`、`radar/`、`notification/`（Webhook SSRF 防护、飞书/钉钉/企微、`MailSender` + `DevLogMailSender`、站内消息、`RadarMatchesStreamPoller` 幂等投递 + Fail-Closed 二次核验）、`rss/`（个人 RSS 2.0 XML）、`admin/` RBAC 探针；完整 JUnit/MockMvc 测试（`mvn test` 全绿）。 |
| **`web-ui`** | `gemini-4-hydrogen-high` | `apps/web/**` | 修复 `index.html` 标题；`types/` + `services/` + `stores/auth.ts`；`App.vue` Rail 登录态/未读红点/`isAdmin` 隐藏 `/admin` + 路由守卫；重写 `LoginView.vue`、`RadarsView.vue`、`NotificationsView.vue`（严格遵循 `.trellis/spec/frontend/design-system.md`）；`pnpm type-check` 与 `pnpm build` 全绿。 |

### Stage C：独立交叉审查（Swarm `verifier`，模型 `gemini-4-hydrogen-high`）
- 审阅全量 `git diff`，重点核对：
  1. 跨端 `snake_case` 字段、Redis Streams Envelope 与 `contracts/fixtures/*.json` 100% 一致；
  2. Fail-Closed 安全双保险（Worker 匹配与 Java 投递 + RSS 均强校验 `safety_status == "passed"`）；
  3. 密码哈希、AES-256-GCM 密文、脱敏回显、SSRF 防护、跨用户隔离、`uk_idempotency_key` 幂等、原子配额条件更新；
  4. 前端是否遵守 `design-system.md`（浅色默认、零深黑/波光、自然中文、普通用户不可见 `/admin`）。

### Stage D：主协调器全栈质量门禁 + 真实服务联调 + 浏览器视觉验收
1. 运行 5 项离线质量门禁全绿；
2. 执行 `worker-py init-db` 初始化 `radars_vec` 与 Slice 2 MongoDB 索引；
3. 重启本地 daemon（`api-java`、`worker-py consume`、`web`）；
4. 真实 E2E 冒烟：注册用户 → 登录 → 建雷达 → 验证 `pulse:radar_sync` → `radars_vec` → `pulse:radar_matches` → 站内信与个人 RSS XML → 测试 MailSender/Webhook 校验 → 验证普通用户访问 `/api/v1/admin/overview` 返回 `40301`；
5. 调用 `browser` 子代理在 `960x900` 与 `1440x900` 下实测 `/login`、`/radars`、`/notifications` 与浅/深色切换；
6. 更新 `.trellis/spec/` 新经验，向用户汇报并确认后提交与归档。

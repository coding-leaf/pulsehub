# PulseHub V1 High-Level Blueprint & Monorepo Foundation

## Goal

建立 **PulseHub（脉络智汇）** 全新仓库的顶层产品蓝图、软件工程架构基线、跨语言共享契约骨架、三模 NoSQL 基础设施编排与三端最小可构建 Monorepo 骨架，为后续各功能模块的详细对齐与分阶段迭代打下稳固地基。

---

## Confirmed Facts & Strategic Baseline

经 `/grill-me` 15 轮对齐，以下产品与工程顶层基线已确认：

1. **双重目标**：面向公网发布的准商业化 SaaS 产品 MVP（重视多用户、留存、AI 成本治理与合规风控），同时扎实满足课设对 **NoSQL** 的硬性要求。
2. **目标受众（通用泛化）**：面向所有讨厌标题党与信息碎片、希望高效看清事件全貌并持续追踪关注话题的高效信息获取者（职场人、研究者、创作者、深度读者通用）。
3. **核心产品定位**：通用型「多源事件脉络与主题雷达平台」——只做客观多源汇总、关键数据提炼与逐句溯源脉络，不做辟谣/真伪裁定，严禁任何证券投顾与个股推荐。
4. **信源与频道边界**：
   - 以大陆中文用户为主场，融合「国内公开垂直与综合源 + 精选海外非敏感一手科技/AI/商业源（按源配置可选代理隔离）」。
   - 领域模型完全配置化（不写死行业），首批规划内置 5 个合规频道：`AI 与科技`、`商业与产业`（严禁投顾与市场小作文）、`政策与宏观`、`全球动态`、`综合热点`；用户按兴趣选择默认展示频道。
   - 全量内容经过前置 AI 安全与频道打标门控（Fail-Closed）；安全统计、采集健康度与 Token 成本统一收入 `/admin` 可观测后台。
5. **核心业务闭环与商业化策略**：
   - 双轮驱动：「公共垂直事件广场（多源拼图 + 关键数据卡 + `cite_id` 溯源时间线 + 趋势图 + MD 简报）」+「个人主题雷达（关键词/实体 + `bge-m3` 跨语言语义混合匹配，支持站内消息 / 飞书钉钉企微 Webhook / 可选邮件 / 个人专属 RSS）」。
   - 个人账号制（邮箱登录，底层预留 `workspace_id`）+ 真实配额与限流引擎；公测阶段对外「限时全免费」，预留套餐切换与支付回调接口。
6. **技术栈与存储底座**：
   - 后端控制面：`Java 21 + Spring Boot 3`（Maven，本机已确认 `JDK 21.0.8` / `Maven 3.9.12`）。
   - 数据与 AI 计算面：`Python 3.11+` 独立 Worker（本机已确认 `Python 3.11.9`）。
   - 前端工作台：`Vue 3 + TypeScript + Vite + Tailwind CSS + ECharts`（本机已确认 `Node v22.23.3` / `pnpm 12.4.1`）。
   - 纯三模 NoSQL：`MongoDB 7.0`（含原生 Time-Series）+ `Redis 7`（去重/缓存/限流/Streams 异步总线）+ `Qdrant`（1024 维跨语言向量）；容器编排工具本机已确认 `Docker 29.8.0`。
7. **旧原型处理原则**：位于 `D:\code\Workspace\bigdata\truth-pulse-demo` 的历史原型不直接搬壳；架构、数据模型、API 与前端全部在新仓库从零规范重写，后续模块开发时仅按需参考迁移验证过的采集源解析与清洗规则。

---

## Requirements (Task 1 Scope: High-Level Foundation Only)

本任务定位为 **Phase 0 大体构建（骨架与契约基线）**，故意保持业务逻辑留白，为后续逐模块细化对齐留出清晰边界：

- **R1. 仓库顶层规范与工程卫生**
  - 建立根级 `README.md`（说明项目定位、Monorepo 结构、本地依赖与三端启动/校验命令）、`.gitignore`（覆盖 Java/Maven、Python、Node/pnpm、IDE、`.env`）与 `.env.example`。
- **R2. 跨语言共享契约骨架（`contracts/`）**
  - 产出 `v0.1-draft` 级共享契约文档，约定 Java 控制面与 Python Worker 之间的协作边界（字段级细节标记为后续模块对齐项）：
    - `contracts/mongodb-schema.md`：核心集合清单（`users`、`channels`、`sources`、`raw_articles`、`event_clusters`、`events`、`heat_timeseries`、`radar_rules`、`notification_channels`、`delivery_logs`、`quota_usage`、`ai_budget_daily`）及其唯一索引/幂等键规划。
    - `contracts/redis-streams.md`：跨语言异步事件总线主题（如 `pulse:summary_requests`、`pulse:summary_completed`、`pulse:radar_matches`）、消息封套格式与 Consumer Group 约定。
    - `contracts/openapi-skeleton.yaml`：REST API 版本前缀（`/api/v1`）、统一响应与错误码结构、核心路由域划分（Auth / Channels / Events / Radars / Notifications / Admin / Health）。
- **R3. 三模 NoSQL 本地基础设施编排（`deploy/`）**
  - 提供 `deploy/docker-compose.yml`，一键拉起 `MongoDB 7.0`、`Redis 7`、`Qdrant`（独立端口映射、持久化数据卷、健康检查），不与应用代码强耦合。
- **R4. Java 控制面最小可构建骨架（`apps/api-java/`）**
  - 使用 Spring Boot 3 + Maven + Java 21 初始化分层工程目录（`config / api / domain / service / repository / messaging / common`）；
  - 配置 Spring Data MongoDB + Spring Data Redis（支持无外部库依赖的单元测试隔离）；
  - 实现 `GET /api/v1/health` 健康检查接口（返回服务版本与基础状态）及至少 1 个可执行单元测试。
- **R5. Python 数据与 AI 计算面最小可构建骨架（`apps/worker-py/`）**
  - 使用 `pyproject.toml` 初始化标准 `src/pulsehub_worker/` 包结构（`config / connectors / pipeline / ai / storage / bus`）；
  - 提供配置加载器、Worker 入口自检命令（`python -m pulsehub_worker.cli health`）及 `pytest` 冒烟测试。
- **R6. Vue 3 前端工作台最小可构建骨架（`apps/web/`）**
  - 使用 `pnpm` 初始化 `Vue 3 + TypeScript + Vite + Tailwind CSS + Vue Router + Pinia + ECharts` 基础工程；
  - 搭建应用外壳与 6 个占位路由视图（广场 `/`、事件详情 `/events/:id`、我的雷达 `/radars`、消息中心 `/notifications`、风控后台 `/admin`、登录 `/login`），包含基础导航栏与后端 `/api/v1/health` 状态探测占位；
  - 配置 Vite 开发代理指向 Java 控制面，确保类型检查与生产构建通过。
- **R7. 项目门禁与工作区对齐**
  - 将根 `AGENTS.md` 中的 Phase 3 质量门禁占位符替换为本 Monorepo 真实可执行的 Java / Python / Web 三端离线检查命令。

---

## Out of Scope (Deferred to Follow-Up Detailed Tasks)

以下详细业务实现**明确不在本任务内**，将在后续子任务/迭代中逐项细化对齐后再编码：

- 真实用户注册、邮箱验证码发送、JWT 鉴权、配额扣减业务逻辑（后续 M2）；
- 具体国内/海外信源采集器、代理路由实现、站点清洗正则与 72h 增量聚簇算法（后续 M3）；
- Stage-1 安全网关与财经红线 Prompt 细则、Stage-2 多源综述/数据卡/溯源时间线实现与全局预算熔断（后续 M4）；
- 广场列表、事件脉络详情页完整交互、零 LLM 热点雷达（词云/Burst/30天趋势）与 Markdown 导出（后续 M5）；
- 混合个人雷达匹配算法与站内/Webhook/邮件/RSS 推送引擎（后续 M6）；
- `/admin` 监控看板完整数据统计与生产环境全栈容器化部署（后续 M7）；
- V2 远期能力：真实在线支付、团队多成员 RBAC、用户自定义爬虫源（BYOS）、多模态检索、微信服务号/小程序推送、AI 聊天机器人。

---

## Acceptance Criteria

- [ ] **AC1（顶层与契约）**：根目录存在 `README.md`、`.gitignore`、`.env.example`；`contracts/` 下存在 `mongodb-schema.md`、`redis-streams.md`、`openapi-skeleton.yaml`，涵盖三模 NoSQL 与跨语言事件总线草案。
- [ ] **AC2（基础设施）**：`deploy/docker-compose.yml` 通过 `docker compose -f deploy/docker-compose.yml config` 静态校验，包含 MongoDB 7.0、Redis 7、Qdrant 三服务及健康检查定义。
- [ ] **AC3（Java 控制面）**：`apps/api-java` 分层目录清晰，执行 `mvn test`（离线/单测不依赖外部在线服务启动）全部通过，包含 `GET /api/v1/health` 控制器测试。
- [ ] **AC4（Python Worker）**：`apps/worker-py` 包结构规范，执行 `python -m pytest` 全部通过，`cli health` 命令可正常退出并返回状态。
- [ ] **AC5（Vue 3 前端）**：`apps/web` 完成依赖安装，执行 `pnpm type-check` 与 `pnpm build` 零报错通过，包含 6 个核心占位路由。
- [ ] **AC6（文档同步）**：根 `AGENTS.md` 末尾的质量门禁命令占位符已替换为真实的 Java / Python / Web 检查命令。

# PulseHub（脉络智汇）

**PulseHub** 是一个通用型「多源事件脉络与主题雷达平台」：面向需要高效看清事件全貌并持续追踪关注话题的职场人、研究者、创作者与深度读者，提供客观的多源信息汇总、逐句可溯源引用（`cite_id`）、库内有据 AI 追问、个人主题雷达与定时每日简报、多渠道推送及运维治理能力。

> **合规与安全红线**：PulseHub 只做客观多源汇总与结构化脉络梳理，**不做辟谣/真伪裁定**，**严禁任何证券投顾与个股推荐**。所有公开广场事件、趋势统计、雷达追踪台、AI 追问与个人 RSS 均严格执行 **Fail-Closed** 门控（仅使用 `safety_status == "passed"` 语料；`blocked` 为不可逆终态，绝不向前台暴露被拦截标题或链接）。

---

## 核心能力（Slice 1–10）

- **多源事件采集与脉络广场（`/`、`/events/:id`）**：
  - 覆盖 28+ 国内权威/垂直源（含求是网 `qstheory_html`、财新/东方财富/主流财经与科技源）及海外白名单一手源，支持按源代理隔离、单源限额与自动熔断恢复。
  - 5 个配置驱动合规频道：`AI 与科技`（`ai_tech`）、`商业与产业`（`business_industry`，显式禁止投顾/个股推荐）、`政策与宏观`（`policy_macro`）、`全球动态`（`global_pulse`）、`综合热点`（`general_hot`）。
  - 72 小时滑动窗口跨源增量聚簇、`heat_timeseries` 零 LLM 热度趋势与突发热词 Burst、Markdown 脉络导出与首次访问 3 步使用指引卡片。
- **Perplexity 风格可溯源引用与库内 AI 追问**：
  - 所有事件综述、雷达阶段综述与 AI 追问均携带 `cite_id` 原文核验引文（支持同文章合并展示与站内 `/events/:id` 直链）。
  - 支持 `global`、`channel`、`event`、`radar` 四种作用域的库内有据 AI 追问（`POST /api/v1/qa/ask`），并自动持久化至 `qa_logs`（`GET /api/v1/qa/history`），切页或刷新后可一键回溯最近提问。
- **个人主题雷达与定时每日简报（`/radars`、`/radars/:id`）**：
  - 支持广场事件一键追踪、关键词+实体+语义向量混合匹配、专属追踪台未读水位线与 7 日活跃度图表。
  - 支持为每个雷达开启**每日定时简报**（默认 `08:00` `Asia/Shanghai`），由服务端调度器幂等生成并投递至已启用的外部渠道，同时提供一键「推送简报到通知渠道」（`POST /api/v1/radars/{radar_id}/digest/deliver`）即时触发。
- **多渠道推送、失败可见性与自助重试（`/notifications`）**：
  - 支持站内收件箱（`in_app`）、飞书（`feishu`）、钉钉（`dingtalk`）、企业微信（`wecom`）、邮件（`email`）与个人专属 RSS。
  - 通知中心提供「站内收件箱」与「外部推送异常」双视图；外部投递失败时展示渠道类型、失败原因与重试次数，支持安全限流、原子 CAS 锁与 Fail-Closed 复核后的自助「重新发送」（`POST /api/v1/notifications/{delivery_id}/retry`，单条最多 3 次）。
- **邮箱 OTP 认证与账号安全中心（`/login`、`/account`）**：
  - 支持 6 位邮箱 OTP 注册/密码找回、密码修改、单设备与全设备会话吊销（基于 `token_version` 与 Redis `jti` 黑名单）、公测配额查询与 RSS Token 重置。
- **运维治理与 AI 成本保护（`/admin`）**：
  - 实时查看流水线运行记录（`pipeline_runs`）、信源熔断状态与手动触发采集、Redis DLQ 死信与投递健康度。
  - 支持免重启动态调整每日 AI 预算上限（USD / Token）、输入输出单价与一键**AI 急停（Emergency Stop）**。

---

## Monorepo 架构

系统采用「**双后端异构分层 + Vue 3 SPA + 纯三模 NoSQL**」架构：

| 目录 | 技术栈 | 职责边界 |
| :--- | :--- | :--- |
| `contracts/` | Markdown / OpenAPI 3.0 YAML | 跨语言单一契约真相源：REST API `v1.4.0`、MongoDB `v0.8`、Redis Streams `v1.1` 与共享 Fixtures |
| `deploy/` | Docker Compose | 本地基础设施编排（`docker-compose.yml`）与全栈生产编排（`docker-compose.prod.yml`） |
| `apps/api-java/` | Java 21 + Spring Boot 3.4 + Maven | 控制面：鉴权与 OTP、频道与事件读 API、雷达与定时简报调度、通知与重试、AI RPC、`/admin` 治理 |
| `apps/worker-py/` | Python 3.11+ + Pydantic | 计算面：多源采集、正文清洗、`bge-m3` 向量化、72h 增量聚簇、两级 AI 网关与追问/简报引擎、定时调度循环 |
| `apps/web/` | Vue 3 + TypeScript + Vite + Tailwind + ECharts | Quiet Editorial 风格 SPA（`/`、`/events/:id`、`/radars`、`/radars/:id`、`/notifications`、`/account`、`/admin`、`/login`） |

---

## 本地前置依赖

- **JDK**: 21+ & **Maven**: 3.9+
- **Python**: 3.11+（`pydantic`、`pydantic-settings`、`pymongo`、`redis`、`qdrant-client`、`pytest` 等）
- **Node.js**: 22+ & **pnpm**: 10+
- **Docker**: Docker Engine / Docker Desktop（含 `docker compose`）

---

## 本地开发快速开始

### 1. 配置环境变量并启动三模 NoSQL

```powershell
Copy-Item .env.example .env
docker compose -f deploy/docker-compose.yml config -q
docker compose -f deploy/docker-compose.yml up -d
```

默认本地端口映射（均可通过 `.env` 覆盖）：
- MongoDB 7.0: `127.0.0.1:27019`
- Redis 7: `127.0.0.1:6381`
- Qdrant: `127.0.0.1:6335` (HTTP) / `6336` (gRPC)

### 2. 启动后端、Worker 与前端

建议按需开启 4 个终端进程（确保自动采集、AI RPC 响应与定时任务全链路闭环）：

1. **Java 控制面**（默认监听 `:8080`）：
   ```powershell
   mvn -f apps/api-java/pom.xml spring-boot:run
   ```
2. **Python 计算面（流消费与 AI RPC）**：
   ```powershell
   python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['init-db']))"
   python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['consume']))"
   ```
3. **Python 定时采集调度器（独立守护进程，按 `WORKER_POLL_INTERVAL_SECONDS` 默认 300s 轮询）**：
   ```powershell
   python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['run-scheduler']))"
   ```
4. **Vue 3 前端开发服务器**（默认监听 `:5173`，代理 `/api` 至 `http://127.0.0.1:8080`）：
   ```powershell
   pnpm --dir apps/web dev
   ```

---

## 生产环境 Docker Compose 部署

`deploy/docker-compose.prod.yml` 编排了完整生产栈，包括 `mongo`、`redis`、`qdrant`、`api-java`、`worker-consumer`（`init-db && consume`）、`worker-scheduler`（`run-scheduler`）与 `web`：

```powershell
docker compose -f deploy/docker-compose.prod.yml config -q
docker compose -f deploy/docker-compose.prod.yml up -d --build
```

---

## 离线质量门禁（7 项自检）

每次提交前请运行以下全部 7 项离线校验（无需外网或外部数据库）：

```powershell
# 1. Compose 配置校验
docker compose -f deploy/docker-compose.yml config -q

# 2. OpenAPI 契约 YAML 语法校验
python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'], 'paths=' + str(len(d['paths'])), 'schemas=' + str(len(d['components']['schemas'])))"

# 3. Java 控制面单元测试
mvn -f apps/api-java/pom.xml test

# 4. Python Worker 单元测试
python -m pytest apps/worker-py/tests

# 5. Python Worker CLI 健康检查
python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"

# 6. Vue 3 TypeScript 类型检查
pnpm --dir apps/web type-check

# 7. Vue 3 生产构建检查
pnpm --dir apps/web build
```

# PulseHub（脉络智汇）

**PulseHub** 是一个通用型「多源事件脉络与主题雷达平台」：面向需要高效看清事件全貌并持续追踪关注话题的职场人、研究者、创作者与深度读者，提供客观的多源信息汇总、关键数据提炼、逐句可溯源时间线（`cite_id`）及跨语言个人主题雷达。

> **合规红线**：PulseHub 只做客观多源汇总与结构化脉络梳理，**不做辟谣/真伪裁定**，**严禁任何证券投顾与个股推荐**。全量内容入库前均须通过 Stage-1 安全与频道门控（Fail-Closed）。

---

## 核心定位与首批频道

领域模型完全配置化，首批内置 5 个合规频道（支持用户自选默认展示）：
1. `AI 与科技`
2. `商业与产业`（严禁投顾与市场小作文）
3. `政策与宏观`
4. `全球动态`（融合精选海外非敏感一手科技/AI/商业源，按源支持可选代理隔离）
5. `综合热点`

---

## Monorepo 架构

系统采用「**双后端异构分层 + Vue 3 SPA + 纯三模 NoSQL**」架构：

| 目录 | 技术栈 | 职责边界 |
| :--- | :--- | :--- |
| `contracts/` | Markdown / OpenAPI 3.0 YAML | 跨语言共享契约（MongoDB 集合规范、Redis Streams 消息总线、REST API 骨架，`v0.1-draft`） |
| `deploy/` | Docker Compose | 纯三模 NoSQL 基础设施编排（MongoDB 7.0 + Redis 7 + Qdrant） |
| `apps/api-java/` | Java 21 + Spring Boot 3.4 + Maven | 控制面：鉴权与配额、频道与事件读 API、主题雷达 CRUD、多渠道推送调度、RSS、`/admin` 监控 |
| `apps/worker-py/` | Python 3.11+ + Pydantic | 计算面：多源采集、正文清洗、`bge-m3` 向量化、72h 增量聚簇、两级 AI 网关与综述、零 LLM 热点统计 |
| `apps/web/` | Vue 3 + TypeScript + Vite + Tailwind + ECharts | 工作台与管理后台 SPA（`/`、`/events/:id`、`/radars`、`/notifications`、`/admin`、`/login`） |

---

## 本地前置依赖

- **JDK**: 21+ & **Maven**: 3.9+
- **Python**: 3.11+ (`pydantic`, `pydantic-settings`, `pytest`)
- **Node.js**: 22+ & **pnpm**: 10+ (本项目验证环境为 `pnpm 12.4.1`)
- **Docker**: Docker Engine / Docker Desktop（含 `docker compose`）

---

## 快速开始（Phase 0 骨架基线）

### 1. 配置环境变量并启动三模 NoSQL

```powershell
Copy-Item .env.example .env
docker compose -f deploy/docker-compose.yml config -q
docker compose -f deploy/docker-compose.yml up -d
```

默认端口映射（均可通过 `.env` 覆盖）：
- MongoDB 7.0: `127.0.0.1:27019`
- Redis 7: `127.0.0.1:6381`
- Qdrant: `127.0.0.1:6335` (HTTP) / `6336` (gRPC)

### 2. 三端本地离线构建与自检

```powershell
# Java 控制面单测（无外部 DB 依赖）
mvn -f apps/api-java/pom.xml test

# Python Worker 单测与 CLI 健康检查
python -m pytest apps/worker-py/tests
python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"

# Vue 3 前端类型检查与生产构建
pnpm --dir apps/web type-check
pnpm --dir apps/web build
```

### 3. 本地开发运行（后续模块接入后）

- **Java API**: `mvn -f apps/api-java/pom.xml spring-boot:run`（默认监听 `:8080`，提供 `GET /api/v1/health`）
- **Vue 3 Web**: `pnpm --dir apps/web dev`（默认监听 `:5173`，自动代理 `/api` 至 `http://127.0.0.1:8080`）

---

## 当前阶段说明

当前仓库处于 **Phase 0（顶层骨架与契约基线）**：已完成 Monorepo 分层目录、三模 NoSQL 编排、共享契约 `v0.1-draft` 与三端可构建/可测试骨架。具体业务能力（用户鉴权配额、采集聚簇、两级 AI 综述、广场/雷达/推送、`/admin` 看板）将在后续 M2–M7 模块任务中逐一对齐并迭代实现。

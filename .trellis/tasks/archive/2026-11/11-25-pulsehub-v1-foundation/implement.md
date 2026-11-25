# Implementation Plan: PulseHub V1 High-Level Blueprint & Monorepo Foundation

## Ordered Execution Checklist

1. **Step 1 — 顶层仓库文件与共享契约骨架**
   - 创建根 `.gitignore`、`.env.example`、`README.md`。
   - 创建 `contracts/README.md`、`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`（标注 `v0.1-draft` 与待后续细化项）。
   - 创建 `deploy/docker-compose.yml`（MongoDB 7.0 + Redis 7 + Qdrant，端口全部可由 `.env` 配置且默认避开旧 Demo 端口）。

2. **Step 2 — Java Spring Boot 3 控制面骨架（`apps/api-java/`）**
   - 初始化 `pom.xml`（Java 21、Spring Boot 3.4.x、Web、Validation、Data MongoDB、Data Redis、Test）。
   - 搭建分层包结构：`api / common / config / domain / messaging / repository / service`。
   - 实现统一响应体 `ApiResponse<T>`、全局异常处理骨架、`GET /api/v1/health` 控制器与 `application.yml`。
   - 编写 `@WebMvcTest` 单元测试验证 `/api/v1/health`（不依赖外部运行中的 MongoDB/Redis）。

3. **Step 3 — Python Worker 骨架（`apps/worker-py/`）**
   - 初始化 `pyproject.toml`（Python >= 3.11、`pydantic`、`pydantic-settings`、`pytest` 等基础依赖）及 `src/pulsehub_worker/` 子包结构（`config / connectors / pipeline / ai / storage / bus`）。
   - 实现 `config.py`（含 `OUTBOUND_PROXY_URL`、AI 预算上限与三模 NoSQL 连接配置）和 `cli.py`（`health` 命令输出 JSON 状态）。
   - 编写 `tests/test_health.py` 验证配置解析与 CLI 自检。

4. **Step 4 — Vue 3 前端工作台骨架（`apps/web/`）**
   - 使用 `pnpm` 初始化 `Vue 3 + TypeScript + Vite + Tailwind CSS v4 (或 v3 稳定版) + Pinia + Vue Router + ECharts`。
   - 配置 `vite.config.ts`（`/api` 代理到 `http://127.0.0.1:8080`）。
   - 构建基础应用布局外壳（顶部导航栏 + 后端健康状态指示器）与 6 个占位视图：广场 `/`、事件详情 `/events/:id`、我的雷达 `/radars`、消息中心 `/notifications`、系统风控后台 `/admin`、登录 `/login`。

5. **Step 5 — 项目门禁更新与全链路质量验证**
   - 更新根 `AGENTS.md` 中的 Phase 3 质量门禁命令占位符为真实的三端校验命令。
   - 运行全部质量门禁并修复任何编译/类型/单测/配置问题。

---

## Validation Commands (Quality Gates)

```powershell
# 1. Docker Compose 静态校验
docker compose -f deploy/docker-compose.yml config -q

# 2. Java 控制面编译与单测
mvn -f apps/api-java/pom.xml test

# 3. Python Worker 安装与冒烟测试
python -m pytest apps/worker-py/tests
python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"

# 4. Vue 3 前端类型检查与生产构建
pnpm --dir apps/web type-check
pnpm --dir apps/web build
```

---

## Risks & Rollback Notes

- **Maven / pnpm 首次拉取依赖**：若外部镜像较慢，优先确认本机 Maven `settings.xml` 与 pnpm 镜像配置，避免超时。
- **Python 虚拟环境隔离**：优先在 `apps/worker-py/.venv` 或检查系统 Python 环境，避免污染全局包（如无必须外部包，骨架核心单测尽量轻量可控）。
- **回滚点**：所有改动均停留在未提交工作区，Phase 3 验收通过并经用户确认后再执行首次初始提交（Initial Commit）。

---

## Follow-Up Roadmap (Post-Foundation Tasks)

完成本任务后，后续按模块逐一对齐详细设计并拆分独立任务：
- **M2**：用户账号、邮箱登录/JWT、频道偏好与配额限流引擎
- **M3**：国内 + 海外非敏感信源采集框架、代理路由与 72h 增量聚簇流水线
- **M4**：Stage-1 安全/频道网关（含财经禁投顾红线）+ Stage-2 多源客观综述 + 预算熔断
- **M5**：公共广场、事件脉络详页（数据卡/多源拼图/溯源时间线/趋势图）与 Markdown 简报导出
- **M6**：混合主题雷达匹配与多渠道主动推送（站内/Webhook/邮件/个人 RSS）
- **M7**：`/admin` 系统风控与可观测后台 + 生产级容器编排

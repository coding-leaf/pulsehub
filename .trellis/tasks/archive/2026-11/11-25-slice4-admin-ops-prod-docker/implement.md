# Slice 4 Implementation & Swarm Execution Plan

## 1. 推荐执行编排：契约 `v1.0` 冻结 → 4-Worker 并行 Swarm（`gemini-4-hydrogen-high`）→ 独立 `s4-verifier` → 管理员真实联调与双视口视觉验收

### Stage A：契约冻结（主协调器）
- 更新 `contracts/README.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml` 至 `v1.0`；
- 新增 `contracts/fixtures/stream_ops_command.json`。

### Stage B：四端互斥目录并行 Swarm（`workspace: "inherit"`，模型 `gemini-4-hydrogen-high`）
| Worker | 专属目录边界 | 核心交付 |
| :--- | :--- | :--- |
| **`s4-worker-py`** | `apps/worker-py/**` | `bus/streams.py` (`cg-worker-ops`, 3-stream `consume_worker_streams`)；`pipeline/ops_handler.py` (`crawl.trigger` 单源/全量、`source.reset_circuit`、`trends.refresh`)；`runner.py` 支持 `only_source_id`；`cli.py` 新增 `run-scheduler`；完整 `pytest`（含 `stream_ops_command.json` 夹具测试）。 |
| **`s4-api-java`** | `apps/api-java/**` | `OpsCommandPublisher` + `AdminOpsService` + 完整 `AdminController`（10 个 `@RequireAuth(roles = {"admin"})` 接口、严格脱敏 `safety-stats`、DLQ 白名单重放、30s 手动抓取限流）；完整 `mvn test`（含 RBAC 403/401、脱敏零标题泄露断言、DLQ 白名单拦截、`stream_ops_command.json` 夹具测试）。 |
| **`s4-web-ui`** | `apps/web/**` | `src/types/admin.ts`、`src/services/admin.ts`、完整浅色克制 4-Tab `AdminView.vue`（总览与脱敏安全、27 信源矩阵操作、流水线审计展开、死信队列重放）；`type-check` & `build` 全绿。 |
| **`s4-deploy`** | `deploy/**`, `.dockerignore`, `apps/*/Dockerfile` | `.dockerignore`、3 份多阶段非 root 生产 `Dockerfile`、`deploy/nginx/default.conf`、`deploy/docker-compose.prod.yml`、`deploy/README.md`；验证 `docker compose -f deploy/docker-compose.yml config -q` 与 `docker compose -f deploy/docker-compose.prod.yml config -q` 均通过。 |

### Stage C：独立交叉审查 (`s4-verifier`，模型 `gemini-4-hydrogen-high`)
- 审查跨端契约、`pulse:ops_commands` 闭环、脱敏红线（零被拦截标题泄露）、DLQ 重放白名单、RBAC 隔离、Dockerfile 非 root 与无密钥泄漏、7/7 离线质量门禁。

### Stage D：管理员真实联调与浏览器视觉验收
- 配置临时管理员环境变量重启 `api-java` 与三流 `worker-py consume`；
- 验证普通用户访问全部 `/api/v1/admin/**` 返回 `40301`；
- 管理员登录实测全部运维接口 + 真实触发单源 `POST /api/v1/admin/ops/crawl` 验证 `pulse:ops_commands` → Python 消费 → 新 `pipeline_runs` 落库；
- 浏览器双视口实测管理员 `/admin` 4 个 Tab（浅/深色）与普通用户隐藏管理入口。

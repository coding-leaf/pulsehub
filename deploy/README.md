# PulseHub V1 生产 Docker 部署指南

> 开发环境仅启动基础设施（MongoDB / Redis / Qdrant）请继续使用 `deploy/docker-compose.yml`；全栈生产编排请使用 `deploy/docker-compose.prod.yml`。

---

## 1. 架构拓扑（7 个服务 · 单一内部网络 `pulsehub-net`）

```text
Browser ──▶ [web:8080 (nginx-unprivileged)] ── /api/ ──▶ [api-java:8080 (Spring Boot)]
   ▲                     │                                        │          │
   │            ${WEB_PROD_PORT:-8088}                            ▼          ▼
   │                                                          [mongo]    [redis] ◀──▶ [worker-consumer]
   │                                                             ▲                     (init-db + consume)
   │                                                             │                          ▲
   └────────────────────────────────────────────────────── [qdrant] ◀─────────── [worker-scheduler]
                                                                                     (run-scheduler)
```

### 安全设计要点
- **全镜像非 root 运行**：`api-java`（`pulsehub`）、`worker-py`（`pulsehub`）、`web`（`nginxinc/nginx-unprivileged` 内置 `nginx` 用户）。
- **数据库端口不暴露公网**：`mongo`、`redis`、`qdrant` 仅监听 `pulsehub-net` 内部网络，宿主机仅映射前端入口 `${WEB_PROD_PORT:-8088}:8080`。
- **`.dockerignore` 隔离密钥与缓存**：排除 `.env`、`.env.*`、`.git`、`node_modules`、`target`、`.venv`、`.trellis`，避免敏感凭据进入镜像层。
- **Nginx 安全响应头**：`X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`Referrer-Policy: no-referrer`，开启 gzip 与 `/healthz` 探针。

---

## 2. 生产必填安全环境变量

从根目录复制模板并配置真实凭据（切勿提交 `.env` 到 Git）：

```bash
cp .env.example .env
```

上线前**必须修改**的核心变量：

| 变量名 | 说明 | 生产要求 |
| :--- | :--- | :--- |
| `JWT_SECRET` | 用户登录 JWT 签名密钥 | 至少 32 字节高强度随机串（切勿沿用默认值） |
| `PULSEHUB_ENCRYPTION_SECRET` | Webhook 等敏感配置加密密钥 | 建议 32 字节随机串 |
| `SILICONFLOW_API_KEY` | Embedding（`BAAI/bge-m3`）密钥 | 必填，用于向量聚类与检索 |
| `DEEPSEEK_API_KEY` | Stage 1/2 安全与摘要模型密钥 | 必填，用于安全门控与综述生成 |
| `PULSEHUB_PUBLIC_BASE_URL` | 对外可访问基地址（如 `https://pulse.example.com`） | 与实际域名一致，影响 RSS/Webhook 链接 |
| `PULSEHUB_WEB_BASE_URL` | 前端访问基地址（如 `https://pulse.example.com`） | 与 CORS 策略一致 |
| `WEB_PROD_PORT` | 宿主机暴露端口 | 默认 `8088`（或置于 TLS 反向代理之后） |
| `OUTBOUND_PROXY_URL` | 仅海外信源可选出站代理 | 国内源自动直连，按需填写 |

### 管理员引导账号（Bootstrap Admin）
首次部署如需自动创建管理员账号，请在 `.env` 中设置：

```dotenv
PULSEHUB_BOOTSTRAP_ADMIN_EMAIL=admin@example.com
PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD=请替换为高强度密码
```

> 安全建议：首次登录并确认管理员权限生效后，可清空 `PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD` 并重启 `api-java`。

---

## 3. 常用运维命令

在仓库根目录执行：

```bash
# 1. 校验 Compose 配置
docker compose -f deploy/docker-compose.prod.yml config -q

# 2. 构建并后台拉起全部 7 个服务
docker compose --env-file .env -f deploy/docker-compose.prod.yml up -d --build

# 3. 查看各服务健康状态
docker compose -f deploy/docker-compose.prod.yml ps

# 4. 查看指定服务实时日志
docker compose -f deploy/docker-compose.prod.yml logs -f api-java worker-consumer worker-scheduler

# 5. 手动执行一次全量抓取（可选）
docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli run-once

# 6. 停止并保留数据卷
docker compose -f deploy/docker-compose.prod.yml down
```

### 生产注意事项
- 如需接入 HTTPS，建议在宿主机前端放置 Caddy / Nginx / 云负载均衡终止 TLS 并反代至 `127.0.0.1:${WEB_PROD_PORT:-8088}`。
- 数据库持久化卷为 `pulsehub_prod_mongo_data`、`pulsehub_prod_redis_data`、`pulsehub_prod_qdrant_data`，切勿在未备份时使用 `down -v`。
- 默认每日 AI 预算熔断阈值：`AI_DAILY_BUDGET_USD=5.0`、`AI_DAILY_TOKEN_LIMIT=2000000`，可在 `/admin` 控制台实时监控或复位熔断。

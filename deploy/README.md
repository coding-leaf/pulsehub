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
- **存储层默认启用鉴权**：生产编排为 `mongo`（`MONGO_INITDB_ROOT_USERNAME`/`PASSWORD` + `authSource=admin`）、`redis`（`--requirepass` + `REDISCLI_AUTH` 探活）与 `qdrant`（`QDRANT__SERVICE__API_KEY`）默认开启鉴权，收紧内网横向移动风险。
- **`.dockerignore` 隔离密钥与缓存**：排除 `.env`、`.env.*`、`.git`、`node_modules`、`target`、`.venv`、`.trellis`，避免敏感凭据进入镜像层。
- **Nginx 安全响应头与边缘限流**：
  - 全站与 `/assets/` 统一输出 `X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`Referrer-Policy: no-referrer`、`Permissions-Policy: camera=(), microphone=(), geolocation=()` 与 `Content-Security-Policy`（兼容 Vite、Tailwind 内联样式、ECharts 与 Cloudflare Turnstile）。
  - 反代头强制覆盖 `X-Forwarded-For: $remote_addr` 与 `X-Real-IP: $remote_addr`，防止客户端伪造 `XFF` 链绕过限流。
  - 按 IP 启用两档 `limit_req`（触发返回 HTTP `429`）：`/api/v1/auth/` 限流 `20r/m`（`burst=10 nodelay`），通用 `/api/` 限流 `120r/m`（`burst=40 nodelay`）；开启 gzip 与 `/healthz` 探针。
  - 显式拦截外网访问 Spring Boot Actuator：`location ^~ /actuator { return 404; }`，确保 Prometheus 指标仅限 `pulsehub-net` 内网采集。

---

## 2. 生产必填安全环境变量

从根目录复制模板并配置真实凭据（切勿提交 `.env` 到 Git）：

```bash
cp .env.example .env
```

上线前**必须修改**的核心变量：

| 变量名 | 说明 | 生产要求 |
| :--- | :--- | :--- |
| `JWT_SECRET` | 用户登录 JWT 签名密钥 | **必填**，≥ 32 字节高强度随机串，不得沿用默认值，且**必须与 `PULSEHUB_ENCRYPTION_SECRET` 不同**（`prod` 启动 Fail-Fast 强校验） |
| `PULSEHUB_ENCRYPTION_SECRET` | Webhook 等敏感配置 AES-256-GCM 加密密钥 | **必填**，≥ 32 字节高强度随机串，且**必须与 `JWT_SECRET` 不同**（`prod` 启动 Fail-Fast 强校验） |
| `MONGO_ROOT_USER` | MongoDB 生产 Root 用户名 | 默认 `pulsehub_admin`，建议按环境替换 |
| `MONGO_ROOT_PASSWORD` | MongoDB 生产 Root 密码 | **必填**，替换为高强度随机密码（建议仅使用 URL 安全字符，或同步提供 URL 编码后的 `PROD_MONGODB_URI`） |
| `REDIS_PASSWORD` | Redis 生产鉴权密码 | **必填**，替换为高强度随机密码（建议仅使用 URL 安全字符，或同步提供 URL 编码后的 `PROD_REDIS_URL`） |
| `QDRANT_API_KEY` | Qdrant 向量库 API Key | **必填**，替换为高强度随机串，自动同步至 `qdrant` 与 `worker-*` |
| `SILICONFLOW_API_KEY` | Embedding（`BAAI/bge-m3`）密钥 | 必填，用于向量聚类与检索 |
| `DEEPSEEK_API_KEY` | Stage 1/2 安全与摘要模型密钥 | 必填，用于安全门控与综述生成 |
| `PULSEHUB_PUBLIC_BASE_URL` | 对外可访问基地址（如 `https://pulse.example.com`） | 与实际域名一致，影响 RSS/Webhook 链接 |
| `PULSEHUB_WEB_BASE_URL` | 前端访问基地址（如 `https://pulse.example.com`） | 与 CORS 策略一致 |
| `WEB_PROD_PORT` | 宿主机暴露端口 | 默认 `8088`（或置于 TLS 反向代理之后） |
| `OUTBOUND_PROXY_URL` | 仅海外信源可选出站代理 | 国内源自动直连，按需填写 |
| `PULSEHUB_OPS_ALERT_WEBHOOK_URL` | 主动运维告警 Webhook（飞书/钉钉/企微） | 可选，与邮件至少配置其一即可开启后台主动告警 |
| `PULSEHUB_OPS_ALERT_EMAIL` | 主动运维告警收件邮箱 | 可选，复用 `SMTP_*` 通道投递 |
| `PULSEHUB_OPS_ALERT_COOLDOWN_SECONDS` | 同类运维告警冷却窗口（秒） | 默认 `1800`（30 分钟防告警风暴） |
| `PULSEHUB_OPS_ALERT_DLQ_THRESHOLD` | DLQ 积压触发告警阈值 | 默认 `10` |

> 可用 `openssl rand -base64 36 | tr '+/' '-_'` 生成两把互不相同的 ≥ 32 字节高强度随机密钥分别填入 `JWT_SECRET` 与 `PULSEHUB_ENCRYPTION_SECRET`，同样方式生成 `MONGO_ROOT_PASSWORD`、`REDIS_PASSWORD` 与 `QDRANT_API_KEY`。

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
- 如需接入 HTTPS，建议在宿主机前端放置 Caddy / Nginx / 云负载均衡终止 TLS 并反代至 `127.0.0.1:${WEB_PROD_PORT:-8088}`；若前置了额外一层 TLS 反代，请确认边缘反代正确传递客户端真实 IP 并与 `api-java` 的可信代理网段一致。
- 数据库持久化卷为 `pulsehub_prod_mongo_data`、`pulsehub_prod_redis_data`、`pulsehub_prod_qdrant_data`，切勿在未备份时使用 `down -v`。
- **MongoDB 首次初始化与存量卷说明**：全新空卷首次启动时，MongoDB 会依据 `MONGO_ROOT_USER` / `MONGO_ROOT_PASSWORD` 自动创建 `admin` 库的 root 账号并开启鉴权；若从历史无鉴权数据卷迁移，由于 `MONGO_INITDB_ROOT_*` 仅对空 `/data/db` 生效，需先在旧库中通过 `db.getSiblingDB('admin').createUser({user, pwd, roles: ['root']})` 创建对应账号后再切换至鉴权启动，或备份后以空卷重建。
- 默认每日 AI 预算熔断阈值：`AI_DAILY_BUDGET_USD=5.0`、`AI_DAILY_TOKEN_LIMIT=2000000`，可在 `/admin` 控制台实时监控或复位熔断。

---

## 4. 可观测性、数据留存与备份恢复

### 4.1 内网 Prometheus 指标与主动告警
- **Prometheus 抓取端点（仅限内网）**：`http://api-java:8080/actuator/prometheus`。外网 Nginx 已通过 `location ^~ /actuator { return 404; }` 明确禁止公网访问。
- 可在 `pulsehub-net` 内网验证指标输出：
  ```bash
  docker compose -f deploy/docker-compose.prod.yml exec api-java wget -qO- http://127.0.0.1:8080/actuator/prometheus | head -n 20
  ```
- **主动运维告警**：在 `.env` 配置 `PULSEHUB_OPS_ALERT_WEBHOOK_URL` 和/或 `PULSEHUB_OPS_ALERT_EMAIL` 后，`api-java` 会按冷却窗口（`PULSEHUB_OPS_ALERT_COOLDOWN_SECONDS`，默认 `1800`s）巡检 AI 熔断/急停、24h 流水线失败、DLQ 积压（`PULSEHUB_OPS_ALERT_DLQ_THRESHOLD`，默认 `10`）及 Worker 心跳离线，并可在 `/admin` 控制台一键发送测试告警验证通道连通性。

### 4.2 Worker 深度健康探针（`--deep`）
- 无参数 `health` 保持离线轻量模式（适用于无外部依赖的基础存活检查）；加 `--deep` 时实时探测 MongoDB、Redis、Qdrant，任一不可用返回非 `0` 退出码：
  ```bash
  # 离线探针
  docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli health

  # 深度探针（真实校验 MongoDB / Redis / Qdrant）
  docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli health --deep
  ```

### 4.3 数据留存（TTL 与冷数据清理 CLI）
- `delivery_logs`（90 天）与 `quota_usage`（180 天）已启用 MongoDB 原生 TTL 索引自动清理。
- 历史冷事件簇、原始文章与 Qdrant 孤儿向量通过 `prune-stale` CLI 可控清理（强制要求 `--days >= 7`，自动保护活跃雷达 `origin_cluster_id` 关联的事件），建议先 `--dry-run` 预检再执行：
  ```bash
  # 预检（只统计不删除）
  docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli prune-stale --days 90 --dry-run

  # 确认无误后执行清理
  docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli prune-stale --days 90
  ```

### 4.4 生产备份与恢复脚本
仓库提供 `deploy/scripts/backup.sh` 与 `deploy/scripts/restore.sh`（默认操作 `pulsehub-prod-mongo` 与 `pulsehub-prod-qdrant`，自动加载根目录 `.env`）：

```bash
# 1. 备份 MongoDB（mongodump --archive --gzip）并触发 Qdrant 集合快照（articles_vec / radars_vec）
bash deploy/scripts/backup.sh
# 可选指定备份根目录（默认 ./backups）
bash deploy/scripts/backup.sh /var/backups/pulsehub

# 如 Qdrant 通过内网或端口转发暴露，可指定 QDRANT_BACKUP_URL 触发并拉取快照（不可达时仅告警，不中断 Mongo 备份）
QDRANT_BACKUP_URL=http://127.0.0.1:6333 bash deploy/scripts/backup.sh

# 2. 恢复预检（未带 --yes 仅校验归档并提示风险，不会覆盖数据）
bash deploy/scripts/restore.sh backups/pulsehub-20261222T120000Z

# 3. 确认覆盖恢复 MongoDB（mongorestore --archive --gzip --drop）并输出 Qdrant 快照恢复指引
bash deploy/scripts/restore.sh backups/pulsehub-20261222T120000Z --yes
```

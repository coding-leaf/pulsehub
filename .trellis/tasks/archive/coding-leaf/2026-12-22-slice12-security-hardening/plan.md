# Plan: slice12-security-hardening

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
完成 PulseHub 生产上线前的**安全收尾基线加固**，堵住当前已核实的 P0/P1 安全缺口：
1. **AI 触发接口收敛与公开频控**：
   - `POST /api/v1/events/{clusterId}/summarize` 改为 `@RequireAuth` + 按用户限流（`EVENT_SUMMARIZE`：5 次 / 10 分钟），防止匿名刷爆 Stage-2 LLM 预算；前端 `EventDetailView.vue` 未登录点击时引导跳转 `/login?redirect=...`。
   - 个人 RSS（`GET /api/v1/rss/{rssToken}.xml`）与广场关键词正则搜索（`GET /api/v1/events?q=...`）接入 IP 滑动窗口限流（各 60 次 / 分钟）。
2. **生产密钥强校验与加密解耦**：
   - 新增生产安全启动校验器：当 `pulsehub.env == "prod"` 时，启动阶段 Fail-Fast 校验 `JWT_SECRET` 与 `PULSEHUB_ENCRYPTION_SECRET` 均非空、长度 ≥ 32 字节、非默认占位值，且**两者不可相同**（解耦 JWT 签名密钥与 `SecretBox` 落库加密密钥）。
3. **可信代理 IP 解析（防 `X-Forwarded-For` 伪造绕过限流）**：
   - `AuthContext.clientIp(...)` 改为仅当直连 `remoteAddr` 属于 loopback 或私网/可信反代网段（RFC1918 / `127.0.0.0/8` / `::1`，可配置）时才读取 `X-Real-IP` / `X-Forwarded-For`；直连公网请求忽略伪造头，直接使用 `remoteAddr`。
4. **登录防撞库锁定与密码复杂度**：
   - 新增账号维度连续失败锁定（基于 Redis `pulse:auth:login_fail:{email}` / `pulse:auth:login_lock:{email}` + 本地 TTL 降级）：15 分钟内连续输错密码 5 次锁定 15 分钟，登录成功或重置密码时清零。
   - 注册、改密、重置密码在 8–72 位长度基础上要求至少包含 1 个英文字母和 1 个数字；前端 `LoginView.vue` / `AccountView.vue` 同步提示与锁定错误文案。
5. **Nginx 安全头/限流与生产存储鉴权**：
   - `deploy/nginx/default.conf` 补充 `Content-Security-Policy`、`Permissions-Policy`，将代理头 `X-Forwarded-For` 收敛为 `$remote_addr`，并增加 Nginx 层 `limit_req`（认证接口严控、通用 API 兜底）。
   - `deploy/docker-compose.prod.yml` 为 `mongo`、`redis`、`qdrant` 启用密码 / API Key 鉴权配置（保持 `config -q` 离线校验通过），同步更新 `.env.example` 与 `deploy/README.md`（含老 Mongo 数据卷开启鉴权迁移指引）。
6. **跨语言契约同步**：更新 `contracts/openapi-skeleton.yaml` 与 `contracts/redis-streams.md`。

- **留待后续切片**（本片完结即止步交验收，不顺手连做）：
  - **Slice 13**：人工应急下架（四端联动不可逆 `blocked` + 前后台双入口）、用户管理（查询/封禁解禁+即时踢下线/套餐与角色调整）、管理员操作审计日志（`admin_audit_logs`）。
  - **Slice 14**：真实依赖探活 + Worker 心跳/Stream Lag 看板 + 轻量主动运维告警 + 内网 Actuator/Prometheus + DLQ 删除/批量重放 + 后台触发趋势刷新/短正文补全 + 冷数据留存 TTL/清理 CLI 与备份恢复脚本。
  - **Slice 15**：信源与频道后台完整 CRUD（新增/编辑/删除信源、测试抓取、频道配置）。

## 不动区与风险
- **不动区**：不改 `apps/worker-py` 业务逻辑与采集流水线、不改 MongoDB 既有集合结构与历史用户密码哈希、不改公开广场/事件读模型的 Fail-Closed 语义、不改动 `dev` 模式下本地 `deploy/docker-compose.yml` 的免密开发体验。
- **风险与缓解**：
  - 项目尚未上线，无需为历史弱密码或旧生产数据卷保留兼容折中：生产编排直接启用 MongoDB/Redis/Qdrant 鉴权，新注册/改密/重置强制字母+数字密码复杂度。
  - CSP 需兼容 Vite 打包脚本、Tailwind 内联样式与 ECharts canvas/style，避免误拦前端正常渲染或 Turnstile 脚本。

## 验证方式
1. **离线契约与编排校验**：
   - `docker compose -f deploy/docker-compose.yml config -q`
   - `docker compose -f deploy/docker-compose.prod.yml config -q`
   - `python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'])"`
2. **后端全量单测**（含本片新增安全反例单测：`summarize` 匿名 401 & 限流 429、`prod` 弱密钥/重复密钥启动拦截、伪造 `X-Forwarded-For` 被忽略、连续 5 次输错密码锁定 15 分钟、纯数字/纯字母弱密码被拒、RSS/搜索限流）：
   - `mvn -f apps/api-java/pom.xml test`
3. **前端类型与生产构建**：
   - `pnpm --dir apps/web type-check && pnpm --dir apps/web build`
4. **Python Worker 回归**：
   - `python -m pytest apps/worker-py/tests`

## 关键文件与接力
- **并行文件组（无重叠，共享契约先行）**：
  - Group A (`java-sec`): `contracts/openapi-skeleton.yaml`、`contracts/redis-streams.md`、`apps/api-java/**`
  - Group B (`web-sec`): `apps/web/**`
  - Group C (`deploy-sec`): `deploy/nginx/default.conf`、`deploy/docker-compose.prod.yml`、`deploy/README.md`、`.env.example`
- **关键文件**：
  - `contracts/openapi-skeleton.yaml`、`contracts/redis-streams.md`
  - `apps/api-java/src/main/java/com/pulsehub/api/security/ProductionSecurityValidator.java`（新增）、`AuthContext.java`、`LoginLockoutService.java`（新增）
  - `apps/api-java/src/main/java/com/pulsehub/api/api/EventController.java`、`RssController.java`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/AuthService.java`、`apps/api-java/src/main/java/com/pulsehub/api/ratelimit/RateLimitPolicies.java`
  - `apps/web/src/views/EventDetailView.vue`、`LoginView.vue`、`AccountView.vue`
  - `deploy/nginx/default.conf`、`deploy/docker-compose.prod.yml`、`.env.example`、`deploy/README.md`
- **决策与理由**：
  - **`summarize` 改 `@RequireAuth` + 5次/10分钟**：与 `qa/ask`、`radar/digest` 保持一致的 LLM 成本保护口径；若未来开放匿名试读触发，再放宽为匿名低配额 + Turnstile。
  - **独立密钥 + 生产存储鉴权**：防止单把密钥泄露同时破坏 JWT 伪造与落库 Webhook 密文解密，同时收紧内网横向移动风险；老卷升级通过文档脚本平滑迁移。
  - **保留邮箱存在性提示 + 加单账号 5次/15分钟锁定与字母数字复杂度**：在已有 Turnstile + 频控的前提下优先保证注册/找回密码可用性，避免用户输错邮箱无提示；若公测期观察到撞库枚举扫描再收紧为模糊提示。
- **下一步**：用户确认本计划后，运行 `node .trellis/bin/cli.js task start slice12-security-hardening` 解锁编码。

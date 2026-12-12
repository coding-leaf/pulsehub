# Research: PulseHub（脉络智汇）全仓库一手技术调研报告

- **Query**: 对 `d:\code\Workspace\pulsehub` 进行全仓库一手源码级技术调研，为撰写严谨、无虚构的软件需求规格说明书与软件设计说明书（Word 文档）提供精确事实基准。
- **Scope**: `README.md`、`contracts/`、`deploy/`、`.env.example`、`docs/archive/`、`.trellis/spec/`、`apps/api-java/`、`apps/worker-py/`、`apps/web/`。
- **Date**: 2026-12-12
- **Epistemic Standard**: 所有架构、模块、页面、接口、集合、字段、索引、算法、状态机与非功能机制均直接核验自项目主源码与共享契约；任何仅存在于历史归档原型文档或契约预留中、尚未在当前 V1 代码路径启用的条目均在第 7 节单独显式标注。

---

## 1. 项目定位、官方中文术语与现有文档盘点

### 1.1 官方命名与产品定位
- **官方中英文名称**：**PulseHub（脉络智汇）**（`README.md:1`、`apps/web/src/App.vue:138`、`apps/api-java/.../service/AuthService.java:131`）。
- **核心产品定位**（`README.md:3`）：面向需要高效看清事件全貌并持续追踪关注话题的职场人、研究者、创作者与深度读者，定位为通用型 **「多源事件脉络与主题雷达平台」**，提供客观的多源信息汇总、逐句可溯源引用（`cite_id`）、库内有据 AI 追问、个人主题雷达与定时每日简报、多渠道推送及运维治理能力。
- **架构演进阶段**：当前仓库已完整交付 **V1 Monorepo（Slice 1–10 能力闭环）**，共享契约冻结至 REST OpenAPI `v1.4.0`、MongoDB Schema `v0.8`、Redis Streams `v1.1`（`contracts/README.md:1-33`）。

### 1.2 核心合规与安全红线（架构级硬约束）
核验自 `README.md:5`、`contracts/README.md:18-20`、`contracts/mongodb-schema.md:13-17`、`apps/worker-py/.../ai/safety.py:23-259`、`apps/api-java/.../service/EventQueryService.java:125-126`：
1. **客观中立边界**：只做客观多源汇总与结构化脉络梳理，**不做辟谣 / 真伪裁定**，时间线节点类型（`timeline[].node_type`）严格限定为中性枚举 `首发 | 权威发布 | 跟进 | 补充细节`（`contracts/mongodb-schema.md:36`）。
2. **禁止投顾红线**：**严禁任何证券投顾与个股推荐**进入公共广场、AI 追问、阶段简报与雷达推送；`business_industry`（商业与产业）频道在 `channels.compliance_policy` 中显式标记 `forbid_investment_advice: true`、`forbid_stock_recommendation: true`（`apps/worker-py/.../storage/stores.py:36-46`），Stage-1/Stage-2/QA/Digest 均做本地正则 + LLM 联合拦截（`safety.py:136-140`、`summarizer.py:225-248`、`qa_engine.py:428-446`、`digest_engine.py:236-244`）。
3. **全链路 Fail-Closed 门控与 `blocked` 不可逆下沉**：
   - 所有公开接口、事件查询、趋势统计、雷达匹配、AI 追问、阶段简报、通知重试与个人 RSS 一律硬过滤 `safety_status == "passed"`；`pending` / `blocked` 对外统一返回 `404`（`EVENT_NOT_FOUND = 40401`），绝不向前台暴露被拦截事件的标题或链接。
   - `safety_status` 状态机为 `pending -> passed | blocked`（允许 Stage-2 深度复核将 `passed -> blocked`），其中 **`blocked` 为不可逆终态**，通过 `apply_blocked_sink` 同步下沉更新 `event_clusters`、簇内全部 `raw_articles`、`events` 及 Qdrant `articles_vec` 的 Payload，后续增量聚簇严禁重置（`safety.py:159-212`）。
4. **公私分治与前后台隔离**：内容安全拦截统计、信源采集健康度、死信队列（DLQ）与 AI Token 成本账本全部隔离在 `/admin` 运维治理台，公共广场保持低噪音消费阅读体验（`.trellis/spec/frontend/index.md:16`）。

### 1.3 官方领域术语表（标准化用词）
| 标准术语 | 英文/代码标识 | 业务释义 | 禁用旧词（历史原型废弃） |
| :--- | :--- | :--- | :--- |
| **PulseHub（脉络智汇）** | `PulseHub` | 平台官方名称 | 真相脉冲（`truth-pulse-demo`） |
| **脉络广场** | `PlazaView` (`/`) | 公共多源已综述事件浏览与检索主视图 | 事件真相页 |
| **合规频道** | `channels` (`channel_key`) | 配置驱动的 5 大内容频道（`ai_tech`/`business_industry`/`policy_macro`/`global_pulse`/`general_hot`） | 固定硬编码赛道 |
| **事件簇 / 事件脉络** | `event_clusters` / `events` (`evt_...`) | 72h 窗口跨源聚簇单元及其 Stage-2 结构化客观综述读模型 | 事实对账单 |
| **多源互补视角 / 来源拼图** | `source_mosaic` | 不同来源媒体对同一事件的差异化报道切入角度 | 口径分歧 / 辟谣 |
| **逐句可溯源引用** | `citations` (`cite_id`, 如 `[1]`) | 经代码级校验、锚定至原文逐字摘录（`verbatim_quote`）与原站外链的引用标记 | 未核验摘要 |
| **个人主题雷达 / 追踪台** | `radar_rules` (`rad_...`) / `RadarWorkspaceView` | 用户自定义的长期主题追踪规则及专属追踪进展台 | 追更列表 |
| **阶段脉络综述 / 每日定时简报** | `radar_digests` / `latest_digest` | 针对雷达命中事件生成的带引文阶段变化总结与每日定时投递简报 | — |
| **库内有据 AI 追问** | `qa_logs` (`POST /api/v1/qa/ask`) | 严格限定在库内 `passed` 语料上的多作用域有据问答（无据时诚实拒答 `insufficient_evidence=true`） | 开放域自由聊天 |
| **AI 急停 / 预算熔断** | `emergency_stop` / `circuit_open` | 管理员一键全局停用 LLM 调用或每日 USD/Token 触顶自动熔断机制 | — |

### 1.4 现有文档与契约文件盘点
| 目录/文件 | 角色与有效性 | 核心内容摘要 |
| :--- | :--- | :--- |
| `README.md` | **现行权威总览** | V1（Slice 1–10）功能总览、Monorepo 架构、本地/生产启动、7 项离线质量门禁 |
| `contracts/README.md` | **现行跨语言契约索引** | 约束 `snake_case`、UTC ISO-8601、前缀 ID 规范、Fail-Closed 不变量 |
| `contracts/mongodb-schema.md` (`v0.8`) | **现行存储契约** | 16 个 MongoDB 集合、4 类 Redis Auth 键、2 个 Qdrant 集合规范 |
| `contracts/redis-streams.md` (`v1.1`) | **现行消息总线契约** | 7 条 Redis Streams 主题、统一封套、ACK/XAUTOCLAIM/DLQ、7 类非 Stream Redis 键 |
| `contracts/openapi-skeleton.yaml` (`v1.4.0`) | **现行 REST 接口契约** | 48 条 Path、52 个 Operation、114 个 Schema，与 Java 11 个 Controller 完全对齐 |
| `contracts/fixtures/*.json` (8 个) | **跨语言共享单测样本** | Java/Python 契约序列化一致性验证固件 |
| `deploy/README.md`, `docker-compose*.yml`, `nginx/default.conf` | **现行部署编排** | 本地三模 NoSQL 编排、7 容器生产全栈编排与 Nginx 反向代理配置 |
| `docs/archive/legacy-prototype/01~04-*.md` | **已废弃历史原型交接文档** | 早期单进程 Python 原型（`truth-pulse-demo`）设计文档，**不可直接作为 V1 架构真相**，仅保留合规红线与去噪经验参考（详见 `docs/archive/README.md`） |
| `.trellis/spec/{backend,frontend,guides}/*.md` | **现行工程开发规范** | 双后端职责边界、纯 NoSQL 规范、错误处理、Quiet Editorial 设计系统、跨层思考指南 |

---

## 2. 精确技术栈与部署拓扑架构

### 2.1 三大应用层精确技术栈（源码依赖核验）

| 子系统 | 源码路径 | 语言与核心框架 | 核心依赖库（实测 manifest） | 默认监听/构建镜像 |
| :--- | :--- | :--- | :--- | :--- |
| **Java 控制面** (`pulsehub-api`) | `apps/api-java/` | **Java 21** + **Spring Boot 3.4.5** + Maven 3.9 | `spring-boot-starter-web`、`spring-boot-starter-validation`、`spring-boot-starter-data-mongodb`、`spring-boot-starter-data-redis`、`spring-boot-starter-test`。<br>**亮点**：JWT（HS256）、密码哈希（PBKDF2）、加密（AES-256-GCM）、SMTP 客户端（465 TLS / 587 STARTTLS）、Webhook/Turnstile HTTP 客户端全部采用 **纯 JDK 21 原生实现**，零额外第三方安全/邮件依赖（`pom.xml:1-56`）。 | 监听 `:8080`；构建 `maven:3.9.9-eclipse-temurin-21-alpine`，运行 `eclipse-temurin:21-jre-alpine`（非 root 用户 `pulsehub`，`-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0`） |
| **Python 数据与 AI 计算面** (`pulsehub-worker`) | `apps/worker-py/` | **Python 3.11+** + setuptools CLI | `pydantic>=2.7`、`pydantic-settings>=2.3`、`pymongo>=4.8`、`redis>=5.0`、`qdrant-client>=1.11`、`httpx>=0.27`、`tenacity>=8.3`、`feedparser>=6.0`、`trafilatura>=1.12`、`beautifulsoup4>=4.12`、`lxml>=5.2`、`openai>=1.40`；测试 `pytest>=8.0`、`respx>=0.21`（`pyproject.toml:1-39`）。 | 无对外 HTTP 端口；运行 `python:3.11-slim`（非 root 用户 `pulsehub`），拆分为 `worker-consumer` 与 `worker-scheduler` 两个常驻容器进程 |
| **Vue 3 前端 SPA** (`@pulsehub/web`) | `apps/web/` | **Vue 3.5.13** + **TypeScript ~5.7.3** + **Vite 6.2.0** | `pinia ^2.3.1`、`vue-router ^4.5.0`、`echarts ^5.6.0`、`tailwindcss ^4.0.14` + `@tailwindcss/vite ^4.0.14`、`vue-tsc ^2.2.8`（`package.json:1-26`）。<br>**视觉体系**：Quiet Editorial + Perplexity 风格 `64px` 左侧极简图标栏，浅色默认 / 柔石墨深色双主题（`.trellis/spec/frontend/design-system.md`）。 | 开发 `:5173`（Vite 代理 `/api -> http://127.0.0.1:8080`）；生产 `node:22-alpine` 构建 + `nginxinc/nginx-unprivileged:1.27-alpine` 监听 `:8080`（宿主机映射 `WEB_PROD_PORT=8088`） |

### 2.2 纯三模 NoSQL 存储与中间件层（无任何关系型 SQL 数据库）
核验自 `deploy/docker-compose.yml:1-60`、`deploy/docker-compose.prod.yml:29-80`：
1. **MongoDB 7.0**（镜像 `mongo:7.0`，数据库 `pulsehub`）：
   - 职责：全量主文档持久化（16 个集合，含原生 Time-Series 集合 `heat_timeseries`、多张 TTL 自动过期审计集合、唯一幂等索引与原子条件扣减）。
   - 端口：容器内 `27017`；本地开发宿主机映射 `MONGO_PORT=27019`（规避默认 `27017/27018` 冲突）。
   - 健康检查：`mongosh --quiet --eval "db.adminCommand('ping').ok"`（15s 间隔）。
2. **Redis 7**（镜像 `redis:7-alpine`，开启 `--appendonly yes` AOF 持久化）：
   - 职责：跨语言异步消息总线（7 条 Redis Streams + Consumer Group + DLQ）、同步 AI RPC 回调队列（`LIST` + `BLPOP`/`RPUSH`）、分布式并发锁、16 条 Lua ZSET 滑动窗口限流、邮箱 OTP 与 JWT 吊销/`token_version` 安全缓存、文章指纹去重集与零 LLM 热词趋势缓存。
   - 端口：容器内 `6379`；本地开发宿主机映射 `REDIS_PORT=6381`。
   - 健康检查：`redis-cli ping`（10s 间隔）。
3. **Qdrant v1.12.5**（镜像 `qdrant/qdrant:v1.12.5`）：
   - 职责：1024 维 Cosine 向量检索引擎（2 个集合：`articles_vec` 与 `radars_vec`），支持基于 Payload Index 的安全状态/频道/时间/启用状态过滤下推。写入统一归口 `apps/worker-py`。
   - 端口：容器内 `6333` (HTTP) / `6334` (gRPC)；本地开发宿主机映射 `QDRANT_PORT=6335` / `QDRANT_GRPC_PORT=6336`。
   - 健康检查：HTTP `GET /healthz`（15s 间隔）。

### 2.3 外部服务与集成清单
1. **向量模型提供方（SiliconFlow）**：`SILICONFLOW_BASE_URL`（默认 `https://api.siliconflow.cn/v1`），默认模型 `BAAI/bge-m3`（1024 维，OpenAI 兼容接口，`clustering.py:21-52`）。
2. **大语言模型提供方（DeepSeek）**：`DEEPSEEK_BASE_URL`（默认 `https://api.deepseek.com/v1`），Stage-1/Stage-2/QA/Digest 默认模型均为 `deepseek-chat`（JSON Mode，`STAGE1_MAX_TOKENS=2048`、`STAGE2_MAX_TOKENS=4096`，`safety.py:66-126`）。
3. **28 路内置多源采集信源**（`stores.py:115-320`）：19 路国内直连信源 + 9 路海外一手源（显式标记 `use_proxy=True`，按源隔离仅在配置 `OUTBOUND_PROXY_URL` 时走代理；未配置代理时海外源以 10s 超时直连降级，`fetcher.py:501-508`）；按连接器分为 24 路 `rss`、3 路 `eastmoney_json`、1 路 `qstheory_html`（求是网首页+文章页解析）。
4. **外部通知推送通道**：
   - Webhook 白名单服务商：飞书（`open.feishu.cn`、`open.larksuite.com`）、钉钉（`oapi.dingtalk.com`）、企业微信（`qyapi.weixin.qq.com`）（`WebhookUrlValidator.java:23-27`）。
   - 可选 SMTP 邮件服务（`SMTP_HOST` 非空时激活 `SmtpMailSender`，支持 465 隐式 TLS 与 587 STARTTLS；未配置时自动降级 `DevLogMailSender` 写入日志，`MailConfiguration.java`）。
5. **可选人机校验（Cloudflare Turnstile）**：配置 `PULSEHUB_TURNSTILE_SITE_KEY` + `PULSEHUB_TURNSTILE_SECRET_KEY` 时启用，未配置密钥时自动放行跳过（`TurnstileVerifier.java`）。

### 2.4 容器与运行拓扑
- **生产全栈拓扑（`deploy/docker-compose.prod.yml`，共 7 个容器 + 1 个桥接网络 `pulsehub-net` + 3 个持久化卷）**：
  - 入口层：`web`（Nginx `:8080` -> 宿主机 `8088`，仅暴露此端口；`gzip` 压缩、安全响应头 `X-Content-Type-Options: nosniff` / `X-Frame-Options: SAMEORIGIN` / `Referrer-Policy: no-referrer`、`/assets/` 7 天不可变缓存、`/api/` 反向代理至 `http://api-java:8080`（`proxy_read_timeout 60s` 覆盖 40s AI RPC）、`/healthz` 探针、`try_files ... /index.html` SPA 回退，`deploy/nginx/default.conf:1-60`）。
  - 控制面：`api-java`（依赖 `mongo`、`redis` healthy；暴露 `/api/v1/health`）。
  - 计算面双容器分离：
    - `worker-consumer`：启动执行 `init-db`（幂等建索引+写种子），随后 `exec consume --consumer worker-prod-1`（主线程轮询 `pulse:summary_requests`/`pulse:radar_sync`/`pulse:ops_commands`，**独立守护线程**消费 `pulse:ai_requests` 保证交互式 AI 追问/简报不被长耗时采集阻塞，`cli.py:170-260`）。
    - `worker-scheduler`：依赖 `worker-consumer` healthy，执行 `run-scheduler`（按 `WORKER_POLL_INTERVAL_SECONDS=300s` 周期执行全量采集、聚簇、Stage-1/Stage-2、雷达匹配与热度趋势刷新）。
  - 存储层：`mongo`、`redis`、`qdrant`（生产编排默认不映射宿主机端口，仅在 `pulsehub-net` 内网互通）。
- **本地开发拓扑（`deploy/docker-compose.yml`）**：Docker 启动 3 个 NoSQL 容器（`27019`/`6381`/`6335-6336`）+ 宿主机 4 进程（Java `:8080` + Python `consume` + Python `run-scheduler` + Vite `:5173`）。

---

## 3. 用户角色、认证与权限体系

### 3.1 角色与访问层级（实测源码核验）
核验自 `AuthInterceptor.java:35-98`、`BootstrapAdminInitializer.java:57-147`、`AuthService.java:164-215`、`apps/web/src/router/index.ts:28-88`：

| 角色/身份 | 标识方式 | 套餐默认 (`plan_tier`) | 允许访问的接口与页面范围 |
| :--- | :--- | :--- | :--- |
| **匿名访客 (Guest)** | 无 Bearer Token | 无（受 IP 滑窗限流） | 页面：`/`、`/events/:id`、`/login`。<br>接口：`GET /health`、`GET /channels`、`GET /events`、`GET /events/{id}`、`POST /events/{clusterId}/summarize`、`GET /events/{id}/export.md`（IP 限流 30次/10min）、`GET /trends/overview`、`GET /events/{id}/trend`、`GET /auth/config`、`POST /auth/email-code/send`、`POST /auth/register`、`POST /auth/login`、`POST /auth/password/reset`。 |
| **RSS 令牌订阅客户端** | URL 路径高熵 64 位十六进制 `rss_token` | 随所属账号 | `GET /api/v1/rss/{rssToken}.xml`（仅返回所属活跃用户已成功推送的 `safety_status=="passed"` 事件，最多 30 条，支持用户主动轮换吊销旧链，`PersonalRssService.java:30-70`）。 |
| **注册普通用户** | `role = "user"`，有效 HS256 JWT | `beta_free`（可配置升级为 `pro`） | 匿名全部权限 + 页面 `/radars`、`/radars/:id`、`/notifications`、`/account`。<br>接口：所有 `@RequireAuth` 接口（账号资料/改密/登出/配额/RSS 轮换、雷达 CRUD/一键追踪/追踪台/阶段简报生成与投递、通知渠道 CRUD/测试、通知收件箱/已读/失败重试、4 作用域库内 AI 追问及历史、配额制 Markdown 导出）。 |
| **平台管理员** | `role = "admin"`，有效 HS256 JWT | `pro`（引导创建默认） | 普通用户全部权限 + 页面 `/admin`（前端 `meta.requiresAdmin: true` 守卫）+ 独占 `/api/v1/admin/*` 全部 13 个运维治理接口（类级 `@RequireAuth(roles = {"admin"})`）。<br>**引导规则**：仅当环境变量 `PULSEHUB_BOOTSTRAP_ADMIN_EMAIL` 与 `PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD` 同时配置时由 `BootstrapAdminInitializer` 启动时幂等创建/提权，**绝无硬编码默认管理员密码**。 |

### 3.2 多用户隔离与工作空间边界
- **数据隔离机制**：每个注册用户生成唯一 `user_id`（格式 `usr_<24hex>`）与 `workspace_id`（V1 中 `workspace_id == user_id`，个人单租户工作空间，`AuthService.java:176-181`）。
- **越权防护**：所有雷达、通知渠道、通知投递日志、配额与 AI 追问历史均按 JWT 中解析的 `user.userId()` 强约束查询（如 `findByRadarIdAndUserId`、`findByChannelConfigIdAndUserId`、`Criteria.where("user_id").is(userId)`），跨用户访问返回 `40401` 或 `40301`。

### 3.3 认证、加密与会话安全机制
1. **邮箱 6 位 OTP 验证码**（`AuthOtpService.java:29-180`）：
   - 用途枚举：`register` | `reset_password`。
   - 存储：Redis `pulse:auth:otp:{purpose}:{email}`（值存加盐 SHA-256 哈希与 `attempts` 计数，默认 TTL `600s`），冷却键 `pulse:auth:otp_cd:{purpose}:{email}`（默认 `60s` 冷却期，冷却内返回 `42901`）；Redis 不可用时降级至进程内 `ConcurrentHashMap` TTL 映射。
   - 防爆破：连续输错 `5` 次或单次校验成功后立即销毁验证码；发信失败自动回滚清除 OTP 与冷却锁；仅当 `PULSEHUB_ENV=dev` 且 `SMTP_HOST` 为空且 `PULSEHUB_DEV_EXPOSE_AUTH_CODE=true` 时才在响应体返回 `dev_preview_code`。
2. **密码安全**（`PasswordHasher.java:16-70`）：纯 JDK `PBKDF2WithHmacSHA256`，16 字节随机盐、`120,000` 次迭代、256-bit 派生密钥、恒定时间 `MessageDigest.isEqual` 比对；密码长度校验 `8~72` 字符。
3. **无状态 JWT + 双维度即时会话吊销**（`JwtTokenProvider.java`、`AuthSessionService.java`）：
   - 算法与载荷：纯 JDK `HmacSHA256`（HS256），默认 TTL `86400s`（24h），Claims 包含 `sub`、`email`、`role`、`plan_tier`、`tv`（token version）、`jti`（32 位随机 hex）、`iat`、`exp`。
   - 单设备登出（`POST /auth/logout`, `all_devices=false`）：将当前 Token `jti` 写入 Redis `pulse:auth:revoked_jti:{jti}`（TTL 取剩余有效期与 60s 较大值）+ 本地 fallback。
   - 全设备下线（`all_devices=true`、修改密码 `/password/change`、重置密码 `/password/reset`）：原子递增 `users.token_version + 1` 并刷新 Redis 缓存 `pulse:auth:tv:{user_id}`（TTL `300s`），旧 Token 在 `AuthInterceptor` 校验 `user.tokenVersion() >= currentVersion` 时立即失效（返回 `40101`）。
4. **敏感配置加密与脱敏**（`SecretBox.java:23-143`）：通知渠道的 Webhook URL / 邮箱地址在落库前经 `AES/GCM/NoPadding`（256-bit 密钥由 `PULSEHUB_ENCRYPTION_SECRET` 经 SHA-256 派生，12B 随机 IV + 128-bit GCM Tag，密文前缀 `v1:`）加密存入 `target_encrypted`，接口响应与日志仅返回脱敏 `target_masked`（如 `https://open.feishu.cn/.../****abcd`）。

### 3.4 套餐配额矩阵（`application.yml:38-54` & `QuotaService.java`）
| 配额维度 | `QuotaMetric` 键名 | `beta_free`（公测免费） | `pro`（专业版） | 扣减方式与超限错误码 |
| :--- | :--- | :---: | :---: | :--- |
| 雷达规则总数上限 | `radar_limit`（非按日） | 10 | 100 | `radarRuleRepository.countByUserId` 校验，超限 `40302` |
| 每日雷达命中投递 | `radar_matches` | 100 / 日 | 5,000 / 日 | MongoDB 单文档 `findAndModify(used < limit)` 原子递增，超限记录 `skipped` |
| 每日 Webhook/外部测试推送 | `webhook_pushes` | 50 / 日 | 1,000 / 日 | 同上原子扣减，超限 `40302` |
| 每日 Markdown 脉络导出 | `exports` | 30 / 日 | 500 / 日 | 已登录用户原子扣减，匿名用户走 IP 滑窗限流（30次/10min） |
| 每日库内 AI 追问 | `ai_qa` | 20 / 日 | 200 / 日 | 原子扣减，超限 `40302`（同时受每分钟 10 次滑窗限流） |
| 每日雷达阶段简报生成 | `radar_digests` | 10 / 日 | 100 / 日 | 原子扣减，超限 `40302`（同时受每分钟 5 次滑窗限流） |
| 每日 API 请求配额（预留） | `api_requests` | 500 / 日 | 10,000 / 日 | 在 `/auth/me` 中展示配额项，当前尚未做全局单请求拦截扣减（见第 7 节） |

---

## 4. 完整功能模块清单（前端 + REST API + Python Worker）

系统按业务内聚度划分为 **8 大功能模块**，贯通 **8 个前端页面**（+13 个复用组件）、**11 个 Java Controller（52 个 REST 端点，48 条唯一 Path）** 以及 **Python Worker 7 个 CLI 子命令与全链路数据/AI 引擎**。

### 4.1 8 大业务功能模块总览

| 模块编号 | 模块名称 | 核心业务能力 | 对应前端视图/组件 | 对应后端 Controller / Worker 组件 |
| :---: | :--- | :--- | :--- | :--- |
| **M1** | **脉络广场与多源事件综述** | 5 个合规频道筛选、关键词检索、按热度/最新排序分页浏览、消费级已综述默认视图（含测试模式切换）、首次访问 3 步指引卡、事件脉络详情（导语综述、关键数据指标卡、多源视角拼图、4 类中性节点时间线、可点击 `[cite_id]` 溯源引用与同文章合并高亮）、按需触发 Stage-2 综述、Markdown 脉络简报导出 | `PlazaView.vue`、`EventDetailView.vue`；组件：`SafeCoverImage`、`CitedText`、`CiteChip`、`CitationSourceList`、`CitationTimeline`、`KeyMetricsGrid`、`SourceChipStrip`、`SourceMosaicList` | `ChannelController`(1)、`EventController`(4)、`HealthController`(1)；`EventQueryService`、`EventSummaryCommandService`、`MarkdownBriefRenderer`、`SummaryCompletedHandler` |
| **M2** | **热度趋势与突发热词分析** | 零 LLM 成本的 7d/30d 全站及分频道热度趋势曲线、基于 `heat_timeseries` 与中英文规则分词的突发热词 Burst 榜单（支持点击热词联动广场检索）、单事件热度演变曲线与双端缓存兜底（Redis `pulse:cache:hot:{channel_key}` 300s TTL + Mongo 实时回源） | `PlazaView.vue`（热词与趋势区）、`EventDetailView.vue`（事件趋势图）；组件：`TrendSparklineChart.vue` | `TrendController`(2)；`TrendQueryService`；Worker `pipeline/trends.py` (`refresh-trends`) |
| **M3** | **库内有据 AI 追问** | 支持 `global`、`channel`、`event`、`radar` 四种作用域的有据问答；严格限定仅检索 `safety_status=="passed"` 语料（Qdrant 语义检索 + MongoDB 关键词回退）；强制逐句 `[cite_id]` 代码级审计；语料不足诚实返回 `insufficient_evidence=true`；命中投顾/安全红线拒答 `safety_status="refused"`；持久化至 `qa_logs`（30 天 TTL）并支持按作用域回溯历史 | `QaAskPanel.vue`（内嵌于 `PlazaView`、`EventDetailView`、`RadarWorkspaceView`） | `QaController`(2)；`QaService`、`AiRpcClient`；Worker `ai/qa_engine.py`、`ai/citations.py`、`bus/streams.py` (`cg-worker-ai`) |
| **M4** | **个人主题雷达与定时简报** | 个人主题雷达 CRUD（名称、关键词、实体、语义描述、频道范围、匹配阈值 `0.40~0.95`、启停、每日定时简报开关与 `Asia/Shanghai` `HH:mm` 时刻）、从广场/详情事件一键追踪（`/radars/from-event/{eventId}` 自动抽词并回填起源事件）、专属追踪台（未读水位线、已读标记 `mark-viewed`、7 日活跃度图表、命中进展流）、AI 阶段脉络综述生成（`/digest`）、一键即时投递外部渠道（`/digest/deliver`）与服务端每 60s 幂等定时每日简报调度 | `RadarsView.vue`、`RadarWorkspaceView.vue` | `RadarController`(9)；`RadarService`、`RadarWorkspaceService`、`RadarDigestSchedulerService`、`RadarSyncPublisher`；Worker `pipeline/radar_matcher.py`、`ai/digest_engine.py` |
| **M5** | **多渠道推送、通知中心与个人 RSS** | 通知渠道管理（默认 `in_app` + 可创建 `feishu`/`dingtalk`/`wecom`/`email`，AES-256-GCM 加密存储 + 严格 SSRF 白名单防内网探测 + 实时测试推送）、通知中心双 Tab 视图（「站内收件箱 / 外部推送异常」+「RSS 与推送渠道管理」）、未读角标与单条/全部已读、外部推送失败详情可见与自助「重新发送」（CAS 原子锁 + Fail-Closed 复核 + 最多 3 次）、高熵 Token 认证个人 RSS 2.0 XML 订阅 | `NotificationsView.vue` | `NotificationChannelController`(5)、`NotificationController`(4)、`RssController`(1)；`NotificationChannelService`、`NotificationInboxService`、`RadarMatchDeliveryService`、`PersonalRssService`、`WebhookClient`、`WebhookUrlValidator`、`SmtpMailSender`/`DevLogMailSender` |
| **M6** | **用户认证、配额与账号安全中心** | 认证配置查询（Turnstile/开发验证码预览/冷却时间）、6 位邮箱 OTP 发送与校验（注册/重置密码）、邮箱密码登录与注册、修改密码与重置密码（原子递增 `token_version` 强制全设备重新登录）、单设备/全设备安全登出、个人昵称资料修改、当日 6 项配额及雷达数量仪表盘、个人 RSS Token 轮换 | `LoginView.vue`（登录/注册/找回 3 Tab）、`AccountView.vue` | `AuthController`(10)；`AuthService`、`AuthOtpService`、`AuthSessionService`、`JwtTokenProvider`、`PasswordHasher`、`TurnstileVerifier`、`QuotaService` |
| **M7** | **多源采集、向量聚簇与两级安全综述引擎** | 28 路国内/海外源定时与按需采集（`rss`/`eastmoney_json`/`qstheory_html`，按源代理隔离、`tenacity` 指数退避、3 错 30 分钟单源熔断）、URL 规范化 + SHA-256 指纹 Mongo-First 去重、正文清洗与站点专属去噪、短正文安全全文 HTML 补全（单源单轮上限 10 篇 + 独立补全 CLI）、合规封面图抽取与 SSRF 校验、`BAAI/bge-m3` 1024 维向量化与 72h 增量聚簇（余弦阈值 `0.76`、单簇上限 `32` 篇）、Stage-1 批量安全分流（默认 25 簇/批）+ Stage-2 Top-N（默认 15）深度客观综述与引文审计、7 个 CLI 子命令 | 无独立前端页面（由 `/admin` 运维台触发与观测） | Worker 全部子包：`cli.py`、`connectors/fetcher.py`、`pipeline/{cleaner,cover_image,clustering,runner,radar_matcher,trends,ops_handler}.py`、`ai/{safety,summarizer,citations,budget}.py`、`bus/streams.py`、`storage/stores.py` |
| **M8** | **运维治理、死信观测与 AI 成本计费保护** | 管理员独占 5 Tab 控制台（运维总览、AI Token 计费与预算控制、28+ 信源矩阵与熔断重置、流水线审计日志、Redis DLQ 死信列表与一键重放）；支持手动触发全量/单源采集、查看近 N 日安全拦截统计、按日与按业务操作（`stage1_screen`/`stage2_summary`/`ai_qa`/`radar_digest`/`other`）拆解 AI Token/USD/CNY 账本、免重启动态调整每日预算上限与百万 Token 单价、重置自动熔断、一键全局 AI 急停与恢复 | `AdminView.vue`（5 Tab：`overview`/`billing`/`sources`/`runs`/`dlq`）；组件：`AdminAiBillingPanel.vue`、`AiBillingTrendChart.vue` | `AdminController`(13)；`AdminOverviewService`、`AdminOpsService`、`AdminAiBillingService`、`OpsCommandPublisher`、`DlqPublisher`；Worker `pipeline/ops_handler.py`、`ai/budget.py` |

### 4.2 前端路由与页面资产清单（`apps/web/src/router/index.ts`）
| 路由 Path | Route Name | 视图组件 | 鉴权元数据 | 核心交互与展示内容 |
| :--- | :--- | :--- | :--- | :--- |
| `/` | `plaza` | `PlazaView.vue` | 公开 | 首页模式切换（脉络广场 / 库内 AI 追问）、5 频道+全部筛选、关键词检索、热度/最新排序、首次访问 3 步指引卡、零 LLM 热度趋势与突发热词条、图文事件卡片流、一键追踪至雷达、底部测试开关（显示未综述簇） |
| `/events/:id` | `event-detail` | `EventDetailView.vue` | 公开 | 单事件 Open Editorial 8/4 布局（宽屏固定引文侧栏）、封面图、导语综述、`KeyMetricsGrid` 关键指标、`SourceMosaicList` 多源视角、`CitationTimeline` 脉络时间线、`CitationSourceList` 同文章合并引文源、事件热度 Sparkline、按需触发综述/轮询、一键追踪、Markdown 导出、事件作用域 `QaAskPanel` |
| `/radars` | `radars` | `RadarsView.vue` | `requiresAuth` | 雷达额度总览、雷达卡片列表（未读数/命中数/匹配阈值/最新简报时间/定时简报标签）、启停切换、删除确认、新建/编辑右侧抽屉表单（关键词标签、实体标签、频道多选、阈值滑块、定时简报开关与时刻） |
| `/radars/:id` | `radar-workspace` | `RadarWorkspaceView.vue` | `requiresAuth` | 雷达追踪台：规则摘要与编辑、7 日活跃度图表、未读水位线与「标记已读」、AI 阶段脉络综述卡片（生成/强制刷新/一键推送到通知渠道/带 `[cite_id]` 引文高亮）、起源事件卡、命中事件进展流、雷达作用域 `QaAskPanel` |
| `/notifications` | `notifications` | `NotificationsView.vue` | `requiresAuth` | Tab 1「命中消息与外部投递」：站内收件箱 / 外部推送异常双视图筛选、按雷达/未读/状态过滤、标记已读/全部已读、失败原因展示与自助「重新发送」按钮；Tab 2「RSS 与外部渠道」：个人 RSS 链接展示与复制、飞书/钉钉/企微/邮件渠道 CRUD（前端白名单预校验）、启停切换与实时测试推送 |
| `/account` | `account` | `AccountView.vue` | `requiresAuth` | 个人资料与昵称修改、当日 6 项配额 + 雷达数量进度条、修改登录密码（含二次确认）、全设备安全下线、个人 RSS Token 查看/复制与二次确认重置 |
| `/admin` | `admin` | `AdminView.vue` | `requiresAuth`, `requiresAdmin` | 5 Tab 运维台：`overview`（系统概览+安全拦截统计+投递健康度）、`billing`（`AdminAiBillingPanel`+`AiBillingTrendChart`：7/30/90 天 Token/成本趋势、分操作占比、动态预算与单价配置、熔断重置、一键 AI 急停）、`sources`（28 源状态矩阵、启停开关、单源熔断重置、手动触发单源/全量采集）、`runs`（流水线运行记录与单源明细）、`dlq`（死信队列消息浏览与重放） |
| `/login` | `login` | `LoginView.vue` | 公开（已登录自动跳转安全 `redirect`） | 登录 / 邮箱 OTP 注册 / 邮箱 OTP 找回密码 3 Tab、Turnstile 人机校验自动挂载、60s 验证码倒计时、开发环境预览码展示 |

> **前端状态存储（Pinia `apps/web/src/stores/`）**：`auth.ts`（JWT 持久化、用户信息、配额、未读数同步、401 自动清理）、`health.ts`（控制面 `/api/v1/health` 探针状态圆点）、`theme.ts`（明暗双主题切换与系统偏好跟随）。

### 4.3 完整 REST API 端点清单（52 个端点 / 11 个 Controller / 48 条唯一 Path）
> 除 `GET /api/v1/events/{eventId}/export.md`（返回 `text/markdown; charset=UTF-8`）和 `GET /api/v1/rss/{rssToken}.xml`（返回 `application/rss+xml; charset=UTF-8`）外，其余 50 个接口均返回统一 JSON 封套 `ApiResponse<T>`（字段全量 `snake_case`：`code`, `message`, `data`, `trace_id`, `timestamp`）。

| # | Controller | HTTP 方法与路径 | 鉴权/限流 | 用途与核心请求/响应摘要 |
| :-: | :--- | :--- | :--- | :--- |
| 1 | `HealthController` | `GET /api/v1/health` | 公开 | 健康检查；返回 `service`, `status`, `version`, `env`, `nosql_mode` |
| 2 | `ChannelController` | `GET /api/v1/channels` | 公开 | 获取已启用的配置驱动合规频道列表（按 `sort_order` 升序） |
| 3 | `EventController` | `GET /api/v1/events` | 公开 | 分页查询 `safety_status=="passed"` 事件列表；参数 `channel_key`, `q`, `sort(heat\|latest)`, `page(1)`, `page_size(20)` |
| 4 | `EventController` | `GET /api/v1/events/{eventId}` | 公开 | 获取单事件脉络详情（含 `key_metrics`, `source_mosaic`, `timeline`, `citations`, `summary_status`）；未过审返 `40401` |
| 5 | `EventController` | `POST /api/v1/events/{clusterId}/summarize` | 公开（`202 Accepted`） | 对 `passed` 事件簇按需下发 Stage-2 综述任务至 `pulse:summary_requests`；返回 `cluster_id`, `summary_status`, `queued` |
| 6 | `EventController` | `GET /api/v1/events/{eventId}/export.md` | 公开/可选 JWT（登录扣 `EXPORTS` 配额，匿名 IP 限流 30/10m） | 导出格式化 Markdown 事件简报附件（`pulsehub-{id}.md`），带完整来源与引用 |
| 7 | `TrendController` | `GET /api/v1/trends/overview` | 公开 | 零 LLM 热度趋势与突发热词总览；参数 `channel_key`, `days(1..30, 默认7)`；7 天优先读 Redis `pulse:cache:hot:{key}` |
| 8 | `TrendController` | `GET /api/v1/events/{eventId}/trend` | 公开 | 查询单事件近 `days(1..30)` 热度时间序列（`heat_timeseries`）；Fail-Closed 校验 |
| 9 | `AuthController` | `GET /api/v1/auth/config` | 公开 | 返回认证运行配置：`turnstile_enabled`, `turnstile_site_key`, `dev_code_preview`, `otp_cooldown_seconds`, `otp_ttl_seconds` |
| 10 | `AuthController` | `POST /api/v1/auth/email-code/send` | 公开（IP 15/10m + Email 5/10m + 60s 冷却 + Turnstile） | 发送 6 位邮箱 OTP（`purpose: register\|reset_password`）；开发环境无 SMTP 时附 `dev_preview_code` |
| 11 | `AuthController` | `POST /api/v1/auth/register` | 公开（`201 Created`，IP 10/10m + Turnstile） | 邮箱 + 6 位 OTP + 密码（8-72位）注册账号，自动建默认 `in_app` 渠道并签发 JWT |
| 12 | `AuthController` | `POST /api/v1/auth/login` | 公开（IP 20/5m + Turnstile） | 邮箱密码登录，校验 `status=="active"` 与 PBKDF2 哈希，返回 `access_token`, `expires_in`, `user` |
| 13 | `AuthController` | `POST /api/v1/auth/password/reset` | 公开（IP 10/10m + Turnstile） | 凭邮箱 6 位 OTP 重置密码并原子递增 `token_version`，吊销所有旧会话 |
| 14 | `AuthController` | `POST /api/v1/auth/password/change` | `@RequireAuth`（10/10m） | 校验当前密码后修改密码，递增 `token_version` 并签发新 JWT |
| 15 | `AuthController` | `POST /api/v1/auth/logout` | `@RequireAuth` | 登出；`all_devices=false` 吊销当前 `jti`，`all_devices=true` 递增 `token_version` 下线全部设备 |
| 16 | `AuthController` | `PATCH /api/v1/auth/profile` | `@RequireAuth`（20/10m） | 更新用户昵称 `display_name(1..40)` |
| 17 | `AuthController` | `GET /api/v1/auth/me` | `@RequireAuth` | 获取当前用户档案、当日 6 项配额使用情况、雷达数/上限、未读通知数与个人 RSS URL |
| 18 | `AuthController` | `POST /api/v1/auth/rss-token/rotate` | `@RequireAuth`（10/10m） | 轮换高熵 64 位十六进制 `rss_token` 并返回新 `rss_url` |
| 19 | `RadarController` | `GET /api/v1/radars` | `@RequireAuth` | 列出当前用户全部主题雷达（附未读命中数、累计命中数、最新简报摘要与定时配置） |
| 20 | `RadarController` | `POST /api/v1/radars` | `@RequireAuth`（`201 Created`，20/10m + `radar_limit`） | 新建主题雷达并发布 `radar.upserted` 至 `pulse:radar_sync` |
| 21 | `RadarController` | `PATCH /api/v1/radars/{radarId}` | `@RequireAuth` | 局部更新雷达规则、启停、阈值或定时每日简报设置，并同步 `pulse:radar_sync` |
| 22 | `RadarController` | `DELETE /api/v1/radars/{radarId}` | `@RequireAuth` | 删除雷达规则并发布 `radar.deleted` 清理 Qdrant `radars_vec` |
| 23 | `RadarController` | `POST /api/v1/radars/from-event/{eventId}` | `@RequireAuth` | 从已过审广场事件一键创建或复用对应雷达（自动提取关键词/语义查询并记录 `origin_cluster_id`） |
| 24 | `RadarController` | `GET /api/v1/radars/{radarId}/workspace` | `@RequireAuth` | 获取雷达专属追踪台聚合视图（规则、起源事件、命中进展流 `limit=30`、7 日活跃度曲线、未读数、`latest_digest`） |
| 25 | `RadarController` | `POST /api/v1/radars/{radarId}/mark-viewed` | `@RequireAuth` | 更新 `radar_rules.last_viewed_at` 水位线并将关联站内通知标为已读 |
| 26 | `RadarController` | `POST /api/v1/radars/{radarId}/digest` | `@RequireAuth`（5/60s + `RADAR_DIGESTS` 配额） | 经 `pulse:ai_requests` 同步 RPC 生成/刷新带 `cite_id` 阶段脉络综述（可选 `{ "force": true }`） |
| 27 | `RadarController` | `POST /api/v1/radars/{radarId}/digest/deliver` | `@RequireAuth` | 手动一键将雷达最新阶段简报投递至用户已启用的外部通知渠道，返回各渠道投递结果统计 |
| 28 | `NotificationChannelController` | `GET /api/v1/notification-channels` | `@RequireAuth` | 列出当前用户全部通知渠道配置（返回脱敏 `target_masked`，绝不返回密文或明文） |
| 29 | `NotificationChannelController` | `POST /api/v1/notification-channels` | `@RequireAuth`（`201 Created`，15/10m） | 新增外部通知渠道（`feishu\|dingtalk\|wecom\|email`），执行 SSRF 白名单校验与 AES-256-GCM 加密 |
| 30 | `NotificationChannelController` | `PATCH /api/v1/notification-channels/{channelConfigId}` | `@RequireAuth` | 更新渠道名称、目标地址（重做 SSRF 校验与加密）或启停状态 |
| 31 | `NotificationChannelController` | `DELETE /api/v1/notification-channels/{channelConfigId}` | `@RequireAuth` | 删除外部通知渠道（禁止删除默认 `in_app`） |
| 32 | `NotificationChannelController` | `POST /api/v1/notification-channels/{channelConfigId}/test` | `@RequireAuth`（10/5m + `WEBHOOK_PUSHES` 配额） | 向渠道发送实时测试消息，成功则置 `verified=true` |
| 33 | `NotificationController` | `GET /api/v1/notifications` | `@RequireAuth` | 分页查询通知记录；支持 `channel_scope(in_app\|external\|all)`, `status`, `unread_only`, `radar_id`, `page`, `page_size` |
| 34 | `NotificationController` | `POST /api/v1/notifications/{deliveryId}/retry` | `@RequireAuth`（15/10m） | 外部失败投递自助重试：CAS 原子锁（`failed->retrying`, `attempt_count < 3`）+ Fail-Closed 复核事件状态 + 重新投递 |
| 35 | `NotificationController` | `POST /api/v1/notifications/{deliveryId}/read` | `@RequireAuth` | 标记单条站内通知已读（写入 `read_at`） |
| 36 | `NotificationController` | `POST /api/v1/notifications/read-all` | `@RequireAuth` | 一键标记当前用户全部未读站内通知为已读 |
| 37 | `QaController` | `POST /api/v1/qa/ask` | `@RequireAuth`（10/60s + `AI_QA` 配额） | 库内有据 AI 追问；参数 `question(2..300)`, `scope_type(global\|channel\|event\|radar)`, `scope_id`；同步 RPC 最长 40s |
| 38 | `QaController` | `GET /api/v1/qa/history` | `@RequireAuth` | 按作用域查询用户近期追问历史（`scope_type`, `scope_id`, `limit=10`, 上限 20） |
| 39 | `RssController` | `GET /api/v1/rss/{rssToken}.xml` | RSS Token 认证 | 生成标准 RSS 2.0 XML（含 XML 特殊字符严格转义），仅输出 `safety_status=="passed"` 且已送达的雷达命中事件 |
| 40 | `AdminController` | `GET /api/v1/admin/overview` | `@RequireAuth(roles={"admin"})` | 运维总览：用户/雷达/渠道/事件/簇/运行统计、今日 AI 预算快照、投递成功失败统计、DLQ 积压长度 |
| 41 | `AdminController` | `GET /api/v1/admin/sources` | `admin` | 列出全部 28+ 采集信源配置、熔断状态、连续失败数与最近错误信息 |
| 42 | `AdminController` | `PATCH /api/v1/admin/sources/{sourceId}` | `admin` | 动态启用或停用单个采集信源（`{ "enabled": true\|false }`） |
| 43 | `AdminController` | `POST /api/v1/admin/sources/{sourceId}/reset-circuit` | `admin` | 发送 `source.reset_circuit` 运维指令至 `pulse:ops_commands` 重置单源熔断器 |
| 44 | `AdminController` | `GET /api/v1/admin/pipeline-runs` | `admin` | 查询近期流水线执行审计日志（`limit=20`，含单源采集耗时与报错明细） |
| 45 | `AdminController` | `POST /api/v1/admin/ops/crawl` | `admin`（`202 Accepted`，2/30s 限流） | 下发 `crawl.trigger` 指令至 `pulse:ops_commands` 手动触发全量或指定 `source_id` 采集 |
| 46 | `AdminController` | `GET /api/v1/admin/safety-stats` | `admin` | 统计近 `days(default 7)` 日安全审核放行/拦截量、通过率及按原因分布（脱敏聚合，不暴露被拦截标题） |
| 47 | `AdminController` | `GET /api/v1/admin/dlq` | `admin` | 读取 Redis `pulse:dlq` 死信列表（`limit=30`）及总长度 |
| 48 | `AdminController` | `POST /api/v1/admin/dlq/{entryId}/replay` | `admin` | 将指定 DLQ 死信条目重新投递回原 `origin_stream` 并从 DLQ 移除 |
| 49 | `AdminController` | `POST /api/v1/admin/ai-budget/reset-circuit` | `admin` | 复位当日 `ai_budget_daily.circuit_open=false` |
| 50 | `AdminController` | `GET /api/v1/admin/ai-budget/billing` | `admin` | 查询近 `days(1..90, 默认7)` 日 AI Token/USD/CNY 计费账本、按日曲线与 5 类业务操作拆解 |
| 51 | `AdminController` | `PUT /api/v1/admin/ai-budget/config` | `admin` | 免重启动态更新 `ai_budget_config` 单例（日预算 USD、日 Token 上限、输入/输出单价、USD/CNY 汇率） |
| 52 | `AdminController` | `POST /api/v1/admin/ai-budget/emergency-stop` | `admin` | 一键开启/解除全局 AI 急停（`enabled`, `reason`），立即阻断或恢复 Worker 全部 LLM 调用 |

### 4.4 Python Worker CLI 子命令与后台任务清单（`apps/worker-py/src/pulsehub_worker/cli.py`）
| CLI 子命令 | 参数 | 职责与执行机制 |
| :--- | :--- | :--- |
| `health` | 无 | 离线输出 JSON 健康状态（服务名、版本、NoSQL 模式、代理开关、预算配置、子包清单），用于 Docker HEALTHCHECK 与离线门禁 |
| `init-db` | 无 | 幂等初始化 MongoDB 全量索引（含原生 Time-Series `heat_timeseries`）、Qdrant `articles_vec`/`radars_vec` 集合与 Payload 索引、5 个内置频道与 28 个内置信源种子 |
| `run-once` | 无 | 执行单轮完整流水线：`sources` 采集（含短文补全与单源熔断）-> Mongo-First 去重入库 -> `bge-m3` 72h 增量聚簇 -> Stage-1 批量安全审核（25簇）-> Stage-2 Top-N（15）自动综述 -> 雷达匹配发布 -> 热度快照与热词缓存刷新 -> 写入 `pipeline_runs` |
| `run-scheduler` | `--interval`, `--max-runs` | 生产常驻定时调度循环（默认 `WORKER_POLL_INTERVAL_SECONDS=300s`），响应 `SIGINT`/`SIGTERM` 优雅退出，周期调用 `run_pipeline_once(trigger="scheduled")` |
| `consume` | `--consumer`, `--max-iterations`, `--once` | 生产常驻双通道流消费进程：**主线程**交替消费 `pulse:summary_requests`(`cg-worker-synthesis`)、`pulse:radar_sync`(`cg-worker-radars`)、`pulse:ops_commands`(`cg-worker-ops`)；**独立守护线程**消费 `pulse:ai_requests`(`cg-worker-ai`) 处理实时 AI 追问与雷达简报 RPC |
| `refresh-trends` | `--days(默认7)` | 单独记录小时级 `heat_timeseries` 快照并重算写入 Redis `pulse:cache:hot:{channel_key}`（300s TTL） |
| `hydrate-short-articles` | `--limit(50)`, `--source-id`, `--dry-run` | 扫描库内短正文 `raw_articles`，通过 SSRF 校验的安全 HTML 抓取消噪回填正文与 `og:image` 封面图 |

---

## 5. 完整数据库设计（一手源码核验：纯三模 NoSQL）

> **重要架构事实**：PulseHub 采用 **纯三模 NoSQL 架构（MongoDB 7.0 + Redis 7 + Qdrant v1.12.5）**，**不包含任何 MySQL / PostgreSQL 关系型表、Flyway/Liquibase SQL 迁移脚本或 JPA 实体**。全量跨语言 BSON/JSON 字段严格采用 `snake_case`。

### 5.1 MongoDB 7.0 集合详细物理设计（共 16 个集合）

#### 域一：内容、配置与运维审计域（7 个集合）

##### 1. `channels`（可配置合规频道表）
- **源码依据**：`ChannelDocument.java:14-32`、`stores.py:22-83, 1016-1020`、`MongoIndexInitializer.java:47-52`。
- **内置种子（5 个）**：`ai_tech`（AI 与科技）、`business_industry`（商业与产业，显式禁止投顾/个股推荐）、`policy_macro`（政策与宏观）、`global_pulse`（全球动态）、`general_hot`（综合热点）。

| 字段名 (`snake_case`) | BSON / Java / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | 主键 PK | MongoDB 文档内部主键 |
| `channel_key` | String | 否 | — | `uk_channel_key` (Unique) | 频道唯一业务键（如 `ai_tech`） |
| `display_name` | String | 否 | — | — | 前端展示中文频道名称 |
| `description` | String | 否 | — | — | 频道内容范围说明 |
| `sort_order` | Int32 | 否 | — | `idx_enabled_sort` 复合键 | 展示排序序号（升序） |
| `enabled` | Boolean | 否 | `true` | `idx_enabled_sort` 复合键 | 是否在前台与采集分类中启用 |
| `compliance_policy` | Embedded Object | 否 | `{false, false}` | — | 内嵌合规策略对象：`forbid_investment_advice`(Boolean)、`forbid_stock_recommendation`(Boolean) |
| `schema_version` | String | 否 | `"0.2"` | — | 文档契约版本号 |
| `updated_at` | UTC Date (`Instant`) | 否 | 当前 UTC | — | 最近更新时间 |

- **索引**：`uk_channel_key` `{ channel_key: 1 }` (Unique)；`idx_enabled_sort` `{ enabled: 1, sort_order: 1 }`。

##### 2. `sources`（多源采集信源配置与熔断状态表）
- **源码依据**：`stores.py:85-320, 1022-1026`、`fetcher.py:45-73`、`runner.py:169-217`、`AdminOpsService.java:96-153`。
- **内置种子（28 个）**：国内 19 路 + 海外 9 路（`ai_tech` 8、`business_industry` 5、`policy_macro` 4、`global_pulse` 8、`general_hot` 3）；连接器类型含 24 路 `rss`、3 路 `eastmoney_json`、1 路 `qstheory_html`。

| 字段名 (`snake_case`) | BSON / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId | 否 | 自动生成 | PK | MongoDB 主键 |
| `source_id` | String | 否 | — | `uk_source_id` (Unique) | 信源唯一标识（如 `ithome`, `qstheory`, `eastmoney`） |
| `name` | String | 否 | — | — | 信源中文/英文展示名 |
| `region` | String Enum | 否 | — | `idx_enabled_region` | 地域分组：`domestic` \| `overseas` |
| `connector_type` | String Enum | 否 | — | — | 采集连接器类型：`rss` \| `eastmoney_json` \| `qstheory_html` |
| `base_url` | String | 否 | — | — | 采集入口 URL |
| `use_proxy` | Boolean | 否 | `false` | — | 是否允许使用 `OUTBOUND_PROXY_URL`（仅海外源置 `true`） |
| `default_channel_key` | String | 否 | — | 逻辑 FK -> `channels.channel_key` | 默认归属频道键 |
| `max_items_per_run` | Int32 | 否 | `15`（求是网 `10`） | — | 单轮采集最大抓取条数上限 |
| `enabled` | Boolean | 否 | `true` | `idx_enabled_region` | 是否启用采集（管理员可在 `/admin` 动态启停） |
| `circuit_state` | String Enum | 否 | `"closed"` | — | 单源熔断状态：`closed` \| `open`（连续 3 次失败开启 30min） |
| `failure_count` | Int32 | 否 | `0` | — | 连续采集失败次数（成功时归零） |
| `circuit_open_until` | UTC Date | 是 | `null` | — | 熔断自动恢复截止时间（UTC） |
| `last_fetched_at` | UTC Date | 是 | `null` | — | 最近一次采集尝试时间 |
| `last_error` | String | 是 | `null` | — | 最近一次采集失败错误信息 |
| `schema_version` | String | 否 | `"0.4"` | — | 文档契约版本号 |

- **索引**：`uk_source_id` `{ source_id: 1 }` (Unique)；`idx_enabled_region` `{ enabled: 1, region: 1 }`。

##### 3. `raw_articles`（采集清洗后原始文章表）
- **源码依据**：`cleaner.py:70-94, 410-438`、`stores.py:1028-1045`、`clustering.py:126-340`、`safety.py:186-200`。

| 字段名 (`snake_case`) | BSON / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId | 否 | 自动生成 | PK | MongoDB 主键 |
| `article_id` | String | 否 | `art_<hex>` | `uk_article_id` (Unique) | 原始文章稳定业务 ID |
| `source_id` | String | 否 | — | 逻辑 FK -> `sources.source_id` | 来源信源 ID |
| `source_name` | String | 否 | — | — | 来源媒体名称冗余快照 |
| `url` | String | 否 | — | — | 原始文章链接 |
| `canonical_url` | String | 否 | — | — | 去追踪参数（`utm_*`等）规范化 URL |
| `fingerprint` | String (64 hex) | 否 | — | `uk_fingerprint` (Unique) | `SHA-256(canonical_url)`，跨轮采集防重主键 |
| `title` | String | 否 | — | — | 清洗后文章标题 |
| `summary` | String | 否 | `""` | — | 文章导语/摘要（最多截取 240 字） |
| `content_clean` | String | 否 | `""` | — | 正文抽取+站点正则去噪后的纯文本（供后台分析与引文摘录，前台不搬运全文） |
| `content_len` | Int32 | 否 | `0` | — | 清洗后正文字符长度 |
| `cover_image_url` | String | 是 | `null` | — | 经像素/Logo 过滤及 SSRF 校验的合规封面图 URL |
| `language` | String | 否 | `"zh"`/`"en"` | — | 语种标识 |
| `published_at` | UTC Date | 否 | — | `idx_qdrant_pub` | 报道原始发布时间（UTC） |
| `fetched_at` | UTC Date | 否 | 当前 UTC | — | 平台采集入库时间（UTC） |
| `safety_status` | String Enum | 否 | `"pending"` | `idx_cluster_safety` | 安全门控状态：`pending` \| `passed` \| `blocked`（不可逆下沉） |
| `safety_reason` | String | 否 | `""` | — | 拦截/审核原因说明 |
| `channel_key` | String | 否 | — | 逻辑 FK -> `channels.channel_key` | 归属频道键 |
| `cluster_id` | String | 是 | `null` | `idx_cluster_safety`, 逻辑 FK -> `event_clusters.cluster_id` | 所属 72h 增量事件簇 ID |
| `qdrant_point_id` | Int64 | 否 | `int(md5(fp)[:15], 16)` | — | 对应 Qdrant `articles_vec` 确定性整型 Point ID |
| `qdrant_indexed` | Boolean | 否 | `false` | `idx_qdrant_pub` | 是否已完成 `bge-m3` 向量化并写入 Qdrant |
| `schema_version` | String | 否 | `"0.2"` | — | 文档契约版本号 |

- **索引**：`uk_fingerprint` `{ fingerprint: 1 }` (Unique)；`uk_article_id` `{ article_id: 1 }` (Unique)；`idx_cluster_safety` `{ cluster_id: 1, safety_status: 1 }`；`idx_qdrant_pub` `{ qdrant_indexed: 1, published_at: -1 }`。

##### 4. `event_clusters`（72 小时滑动窗口跨源事件聚簇表）
- **源码依据**：`EventClusterDocument.java:14-35`、`clustering.py:114-354`、`stores.py:1047-1059`、`MongoIndexInitializer.java:54-64`。

| 字段名 (`snake_case`) | BSON / Java / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `cluster_id` | String | 否 | `evt_<hex>` | `uk_cluster_id` (Unique) | 不可变稳定事件簇 ID（与 `events.event_id` 对齐） |
| `channel_key` | String | 否 | — | `idx_channel_active`, 逻辑 FK -> `channels.channel_key` | 归属合规频道（Stage-1 可校正归类） |
| `representative_title` | String | 否 | — | — | 代表性报道标题 |
| `cover_image_url` | String | 是 | `null` | — | 簇内优选合规封面图 URL |
| `article_count` | Int32 | 否 | `1` | — | 簇内聚合文章数（单簇上限 `cluster_max_articles=32`） |
| `distinct_sources` | Int32 | 否 | `1` | — | 簇内覆盖独立媒体信源数 |
| `source_ids` | Array<String> | 否 | `[]` | — | 覆盖的 `source_id` 列表 |
| `source_names` | Array<String> | 否 | `[]` | — | 覆盖的媒体名称列表 |
| `article_ids` | Array<String> | 否 | `[]` | 逻辑 FK -> `raw_articles.article_id` | 簇内包含的原始文章 ID 列表 |
| `centroid_vector` | Array<Double> (1024维) | 否 | — | — | L2 归一化簇质心向量，用于后续增量聚簇与雷达语义匹配 |
| `heat_score` | Double | 否 | — | `idx_safety_heat` | 热度评分：`min(100, distinct_sources*22 + min(article_count,20)*2.5)` |
| `safety_status` | String Enum | 否 | `"pending"` | `idx_channel_active`, `idx_safety_heat` | 安全状态：`pending` \| `passed` \| `blocked`（Fail-Closed 门控） |
| `safety_reason` | String | 是 | `""` | — | 拦截/审核原因 |
| `summary_status` | String Enum | 否 | `"pending"` | — | Stage-2 综述状态：`pending` \| `generating` \| `ready` \| `failed` \| `blocked` |
| `first_seen_at` | UTC Date | 否 | — | — | 事件首次入库发现时间 |
| `last_active_at` | UTC Date | 否 | — | `idx_channel_active` | 最近一篇新报道并入时间（72h 窗口锚点） |
| `updated_at` | UTC Date | 否 | — | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.2"` | — | 文档契约版本号 |

- **索引**：`uk_cluster_id` `{ cluster_id: 1 }` (Unique)；`idx_channel_active` `{ safety_status: 1, channel_key: 1, last_active_at: -1 }`；`idx_safety_heat` `{ safety_status: 1, heat_score: -1 }`。

##### 5. `events`（Stage-2 多源客观事件综述读模型表）
- **源码依据**：`EventDocument.java:14-110`、`summarizer.py:270-450`、`stores.py:1061-1066`、`MongoIndexInitializer.java:66-73`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `event_id` | String | 否 | 与 `cluster_id` 相同 | `uk_event_id` (Unique) | 事件唯一展示 ID（`evt_...`） |
| `cluster_id` | String | 否 | — | `uk_cluster_id` (Unique), 1:1 逻辑 FK -> `event_clusters.cluster_id` | 对应事件簇 ID |
| `channel_key` | String | 否 | — | `idx_channel_heat` | 所属频道键 |
| `title` | String | 否 | — | — | Stage-2 生成的客观中性事件标题 |
| `summary_lead` | String | 否 | — | — | 带行内 `[cite_id]` 标记的客观综述导语 |
| `cover_image_url` | String | 是 | `null` | — | 封面图 URL（支持安全 `og:image` 兜底回填） |
| `key_metrics` | Array<Object> | 否 | `[]` | — | 关键数据指标卡：`{ label, value, context, cite_id }` |
| `source_mosaic` | Array<Object> | 否 | `[]` | — | 多源互补视角拼图：`{ source_id, source_name, angle, cite_id }` |
| `timeline` | Array<Object> | 否 | `[]` | — | 脉络时间线：`{ ts(Date), node_type(首发\|权威发布\|跟进\|补充细节), fact, cite_id }` |
| `citations` | Array<Object> | 否 | `[]` | — | 经代码审计的原文引文表：`{ cite_id, article_id, url, source_name, title, verbatim_quote, event_id?, cluster_id? }` |
| `source_names` | Array<String> | 否 | `[]` | — | 参与报道的信源名称列表 |
| `article_count` | Int32 | 否 | — | — | 覆盖文章数 |
| `distinct_sources` | Int32 | 否 | — | — | 覆盖独立信源数 |
| `safety_status` | String Enum | 否 | `"passed"` | `idx_channel_heat` | 安全状态：`passed` \| `blocked`（Fail-Closed 硬过滤字段） |
| `no_investment_advice_checked` | Boolean | 否 | `true` | — | 已通过非投顾/非荐股合规检查标识 |
| `heat_score` | Double | 否 | — | `idx_channel_heat` | 同步事件簇热度评分 |
| `published_at` | UTC Date | 否 | — | — | 综述首次发布时间 |
| `updated_at` | UTC Date | 否 | — | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.2"` | — | 文档契约版本号 |

- **索引**：`uk_event_id` `{ event_id: 1 }` (Unique)；`uk_cluster_id` `{ cluster_id: 1 }` (Unique)；`idx_channel_heat` `{ safety_status: 1, channel_key: 1, heat_score: -1 }`。

##### 6. `heat_timeseries`（原生时序事件热度快照集合）
- **源码依据**：`stores.py:18, 1078-1100`、`trends.py:130-180`、`TrendQueryService.java:225-260`。
- **集合属性**：MongoDB 7.0 原生 **Time-Series 集合**（`timeField: "ts"`, `metaField: "meta"`, `granularity: "hours"`, `expireAfterSeconds: 2592000` [30 天自动清理]）；仅写入 `safety_status == "passed"` 活跃事件簇。

| 字段名 (`snake_case`) | BSON / Python 类型 | 可空 | 默认值 | 约束 / 属性 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `ts` | UTC Date（整点截断） | 否 | — | `timeField`, TTL 30 天 | 小时级采样时间戳（每事件每小时幂等去重写入 1 条） |
| `meta` | Embedded Object | 否 | — | `metaField` | 时序元数据：`{ cluster_id: String, channel_key: String }` |
| `article_velocity` | Int32 | 否 | `1` | — | 该时刻事件簇累计文章量 |
| `source_diversity` | Int32 | 否 | `1` | — | 该时刻独立信源覆盖数 |
| `heat_score` | Double | 否 | `0.0` | — | 该时刻热度分值 |
| `keywords_snapshot` | Array<String> | 否 | `[]` | — | 零 LLM 规则提取的最多 10 个事件关键词快照（供突发热词 Burst 计算） |

##### 7. `pipeline_runs`（数据采集与处理流水线审计日志表）
- **源码依据**：`runner.py:45-74, 285-305`、`stores.py:17, 1068-1073`、`AdminOpsService.java:155-167`。

| 字段名 (`snake_case`) | BSON / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId | 否 | 自动生成 | PK | MongoDB 主键 |
| `run_id` | String | 否 | `run_<12hex>` | `uk_run_id` (Unique) | 单次流水线执行唯一标识 |
| `trigger` | String Enum | 否 | `"cli"` | — | 触发方式：`scheduled` \| `manual` \| `cli` |
| `trace_id` | String | 否 | `tr_<12hex>` | — | 全链路追踪 ID |
| `started_at` | UTC Date | 否 | — | `ttl_started_at` (TTL 90 天 = `7776000s`) | 开始时间 |
| `finished_at` | UTC Date | 否 | — | — | 结束时间 |
| `status` | String Enum | 否 | — | — | 运行状态：`running` \| `succeeded` \| `partial` \| `failed` |
| `sources_stats` | Array<Object> | 否 | `[]` | — | 单源运行明细：`{ source_id, fetched, inserted, status(succeeded\|failed\|circuit_open), error, duration_ms }` |
| `articles_fetched` | Int32 | 否 | `0` | — | 本轮抓取候选条数总计 |
| `articles_new` | Int32 | 否 | `0` | — | 本轮新去重入库文章数 |
| `clusters_updated` | Int32 | 否 | `0` | — | 新建与更新的事件簇总数 |
| `stage1_passed` | Int32 | 否 | `0` | — | Stage-1 放行事件簇数 |
| `stage1_blocked` | Int32 | 否 | `0` | — | Stage-1 拦截事件簇数 |
| `stage2_ready` | Int32 | 否 | `0` | — | Stage-2 自动综述成功数 |
| `error_summary` | String (≤500) | 否 | `""` | — | 截断错误摘要 |
| `schema_version` | String | 否 | `"0.2"` | — | 文档契约版本号 |

- **索引**：`uk_run_id` `{ run_id: 1 }` (Unique)；`ttl_started_at` `{ started_at: 1 }` (`expireAfterSeconds: 7776000`)。

---

#### 域二：SaaS 控制面、雷达追踪台与 AI 追问/计费域（9 个集合）

##### 8. `users`（用户账号、RBAC 角色与会话版本表）
- **源码依据**：`UserDocument.java:14-83`、`AuthService.java:175-215`、`MongoIndexInitializer.java:77-80`、`stores.py:601-604`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `user_id` | String | 否 | `usr_<24hex>` | `uk_user_id` (Unique) | 用户唯一业务 ID |
| `workspace_id` | String | 否 | 同 `user_id` | — | 个人/工作空间隔离 ID（预留团队多租户扩展） |
| `email` | String | 否 | — | `uk_email` (Unique) | 规范化小写登录邮箱 |
| `display_name` | String (1..40) | 否 | 邮箱前缀 | — | 用户昵称 |
| `password_hash` | String | 否 | — | — | `pbkdf2_sha256$120000$<salt_b64>$<hash_b64>` |
| `role` | String Enum | 否 | `"user"` | — | RBAC 角色：`user` \| `admin` |
| `plan_tier` | String Enum | 否 | `"beta_free"` | — | 套餐等级：`beta_free` \| `pro`（引导管理员默认 `pro`） |
| `preferred_channels` | Array<String> | 否 | `[]` | — | 用户偏好频道列表 |
| `rss_token` | String (64 hex) | 是 | 随机 32B hex | `uk_rss_token` (Unique, Sparse) | 个人 RSS 订阅鉴权令牌（支持轮换） |
| `status` | String Enum | 否 | `"active"` | — | 账号状态：`active` \| `disabled` |
| `email_verified` | Boolean | 是 | `true`（历史缺省按 `true`） | — | 邮箱 OTP 验证通过标识 |
| `token_version` | Int64 | 是 | `1`（历史缺省/≤0 按 `1`） | — | 会话版本号，改密/重置密码/全设备登出时原子 `+1` 令旧 JWT 失效 |
| `password_updated_at` | UTC Date | 是 | 注册/改密时间 | — | 最近一次修改或重置密码时间 |
| `created_at` | UTC Date | 否 | 当前 UTC | — | 账号创建时间 |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.7"` | — | 文档契约版本号 |

- **索引**：`uk_user_id` `{ user_id: 1 }` (Unique)；`uk_email` `{ email: 1 }` (Unique)；`uk_rss_token` `{ rss_token: 1 }` (Unique, Sparse)。

##### 9. `radar_rules`（个人主题雷达规则与追踪台状态表）
- **源码依据**：`RadarRuleDocument.java:14-119`、`RadarService.java`、`RadarWorkspaceService.java`、`RadarDigestSchedulerService.java`、`MongoIndexInitializer.java:82-87, 127-131`、`stores.py:606-608, 750-755`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `radar_id` | String | 否 | `rad_<hex>` | `uk_radar_id` (Unique) | 主题雷达唯一 ID |
| `user_id` | String | 否 | — | `idx_user_enabled`, `idx_user_origin`, 逻辑 FK -> `users.user_id` | 所属用户 ID |
| `workspace_id` | String | 否 | 同 `user_id` | — | 所属工作空间 ID |
| `name` | String (1..60) | 否 | — | — | 雷达主题名称 |
| `keywords` | Array<String> (≤20项, 每项≤32字) | 否 | `[]` | — | 词法匹配关键词列表 |
| `entities` | Array<String> (≤20项, 每项≤32字) | 否 | `[]` | — | 关注主体/实体词列表 |
| `semantic_query` | String (≤300) | 是 | `""` | — | 自然语言语义描述（用于生成 `bge-m3` 雷达向量） |
| `channel_keys` | Array<String> | 否 | `[]` | — | 限定监测的频道键列表（空表示全频道） |
| `qdrant_point_id` | Int64 | 是 | `null`（同步后写入） | — | Qdrant `radars_vec` 确定性 Point ID `int(md5("radar:"+radar_id)[:15], 16)` |
| `min_match_score` | Double (`0.40..0.95`) | 否 | `0.62` | — | 语义+词法混合匹配最低阈值 |
| `enabled` | Boolean | 否 | `true` | `idx_user_enabled` | 雷达是否启用匹配 |
| `origin_cluster_id` | String | 是 | `null` | `idx_user_origin`, 逻辑 FK -> `event_clusters.cluster_id` | 一键追踪来源事件簇 ID |
| `digest_schedule_enabled` | Boolean | 是 | `false` | — | 是否开启每日定时简报自动投递 |
| `digest_schedule_time` | String (`HH:mm`) | 是 | `"08:00"` | 正则 `^([01]\d\|2[0-3]):[0-5]\d$` | 每日定时简报发送时刻（固定 `Asia/Shanghai` 时区） |
| `last_scheduled_digest_day` | String (`YYYY-MM-DD`) | 是 | `null` | — | 最近一次定时简报幂等抢占日期（防同日重复推送） |
| `last_viewed_at` | UTC Date | 是 | `null` | — | 用户最近访问追踪台水位线（用于计算未读命中数） |
| `last_matched_at` | UTC Date | 是 | `null` | — | 最近一次命中事件时间 |
| `latest_digest` | Embedded Object | 是 | `null` | — | 最新阶段综述快照镜像：`{ digest_id, summary, key_changes:[{fact,event_id,cite_id}], citations:[...], covered_event_count, source_event_ids, generated_at }` |
| `created_at` | UTC Date | 否 | 当前 UTC | — | 创建时间 |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.5"`/`"0.8"` | — | 文档契约版本号 |

- **实测索引**：`uk_radar_id` `{ radar_id: 1 }` (Unique)；`idx_user_enabled` `{ user_id: 1, enabled: 1 }`；`idx_user_origin` `{ user_id: 1, origin_cluster_id: 1 }`。（注：契约文档另规划了 `idx_schedule_enabled`，代码尚未显式创建，详见第 7 节。）

##### 10. `notification_channels`（用户通知渠道配置表）
- **源码依据**：`NotificationChannelDocument.java:14-28`、`NotificationChannelService.java`、`MongoIndexInitializer.java:89-97`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `channel_config_id` | String | 否 | `nch_<hex>` / `chn_<hex>` | `uk_channel_config_id` (Unique) | 渠道配置唯一 ID |
| `user_id` | String | 否 | — | `idx_user_type`, 逻辑 FK -> `users.user_id` | 所属用户 ID |
| `workspace_id` | String | 否 | 同 `user_id` | — | 所属工作空间 ID |
| `channel_type` | String Enum | 否 | — | `idx_user_type` | 渠道类型：`in_app`（注册自动创建）\| `feishu` \| `dingtalk` \| `wecom` \| `email`（契约预留 `rss`） |
| `label` | String (≤50) | 否 | 类型默认名 | — | 用户自定义渠道名称 |
| `target_masked` | String | 否 | — | — | 前端展示用脱敏地址 |
| `target_encrypted` | String | 是 | `null` (`in_app`) | — | AES-256-GCM 加密后的真实 Webhook URL 或邮箱（前缀 `v1:`） |
| `enabled` | Boolean | 否 | `true` | — | 是否启用推送 |
| `verified` | Boolean | 否 | `false`（`in_app` 为 `true`） | — | 是否已通过实时测试推送验证 |
| `created_at` | UTC Date | 否 | 当前 UTC | — | 创建时间 |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.3"` | — | 文档契约版本号 |

- **索引**：`uk_channel_config_id` `{ channel_config_id: 1 }` (Unique)；`idx_user_type` `{ user_id: 1, channel_type: 1 }`。

##### 11. `delivery_logs`（站内收件箱、追踪台进展流与多渠道投递审计表）
- **源码依据**：`DeliveryLogDocument.java:14-74`、`RadarMatchDeliveryService.java`、`NotificationInboxService.java`、`MongoIndexInitializer.java:99-110, 133-139`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `delivery_id` | String | 否 | `dlv_<hex>` | — | 单条投递记录唯一标识 |
| `idempotency_key` | String | 否 | — | `uk_idempotency_key` (Unique) | 幂等防重键（如 `rm:{user_id}:{radar_id}:{event_id}:{channel_type}:{channel_config_id}` 或简报投递键） |
| `user_id` | String | 否 | — | `idx_user_created`, `idx_user_inapp_read`, `idx_user_radar_inapp`, 逻辑 FK -> `users.user_id` | 接收用户 ID |
| `radar_id` | String | 否 | — | `idx_user_radar_inapp`, 逻辑 FK -> `radar_rules.radar_id` | 触发投递的雷达 ID |
| `radar_name` | String | 否 | — | — | 雷达名称冗余快照 |
| `event_id` | String | 是 | `null`（定时简报时可空） | 逻辑 FK -> `events.event_id` | 命中事件 ID |
| `event_title` | String | 是 | — | — | 事件或简报标题快照 |
| `event_summary_lead` | String | 是 | — | — | 事件或简报导语快照 |
| `channel_key` | String | 是 | — | — | 所属事件频道键 |
| `channel_type` | String Enum | 否 | — | `idx_user_inapp_read`, `idx_user_radar_inapp` | 投递渠道类型：`in_app` \| `feishu` \| `dingtalk` \| `wecom` \| `email` |
| `channel_config_id` | String | 是 | `null`（老数据） | 逻辑 FK -> `notification_channels.channel_config_id` | 关联的外部通知渠道配置 ID（供失败重试精确寻址） |
| `match_score` | Double | 否 | `0.0` | — | 雷达匹配综合分值 |
| `matched_terms` | Array<String> | 否 | `[]` | — | 命中的关键词/实体列表 |
| `status` | String Enum | 否 | `"queued"` | — | 投递状态：`queued` \| `retrying` \| `sent` \| `failed` \| `skipped` |
| `read_at` | UTC Date | 是 | `null` | `idx_user_inapp_read` | 站内通知已读时间（`null` 表示未读） |
| `attempt_count` | Int32 | 否 | `1` | — | 已尝试投递次数（外部失败自助重试上限 `3` 次） |
| `error_message` | String | 是 | `null` | — | 失败/跳过原因详情（在「外部推送异常」视图展示） |
| `sent_at` | UTC Date | 是 | `null` | — | 实际投递成功时间 |
| `created_at` | UTC Date | 否 | 当前 UTC | `idx_user_created`, `idx_user_inapp_read`, `idx_user_radar_inapp` | 记录创建时间 |
| `schema_version` | String | 否 | `"0.8"` | — | 文档契约版本号 |

- **索引**：`uk_idempotency_key` `{ idempotency_key: 1 }` (Unique)；`idx_user_created` `{ user_id: 1, created_at: -1 }`；`idx_user_inapp_read` `{ user_id: 1, channel_type: 1, read_at: 1, created_at: -1 }`；`idx_user_radar_inapp` `{ user_id: 1, radar_id: 1, channel_type: 1, created_at: -1 }`。

##### 12. `quota_usage`（用户级按日配额使用统计表）
- **源码依据**：`QuotaUsageDocument.java:11-22`、`QuotaService.java:46-131`、`MongoIndexInitializer.java:112-118`。

| 字段名 (`snake_case`) | BSON / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `user_id` | String | 否 | — | `uk_user_day_metric` (Unique 复合), 逻辑 FK -> `users.user_id` | 用户 ID |
| `day` | String (`YYYY-MM-DD`) | 否 | 当日 UTC | `uk_user_day_metric` | 统计日期（UTC） |
| `metric` | String Enum | 否 | — | `uk_user_day_metric` | 配额指标：`radar_matches` \| `webhook_pushes` \| `exports` \| `api_requests` \| `ai_qa` \| `radar_digests` |
| `used` | Int32 | 否 | `0` | 原子 `findAndModify(used < limit)` | 当日已消耗次数 |
| `limit` | Int32 | 否 | 按套餐解析 | — | 当日上限快照 |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.3"` | — | 文档契约版本号 |

- **索引**：`uk_user_day_metric` `{ user_id: 1, day: 1, metric: 1 }` (Unique)。

##### 13. `ai_budget_daily`（全局每日 AI Token 计费账本与熔断状态表）
- **源码依据**：`budget.py:163-300`、`AdminAiBillingService.java:40, 83-140`、`MongoIndexInitializer.java:122-123`、`stores.py:1075`。

| 字段名 (`snake_case`) | BSON / Python / Java 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId | 否 | 自动生成 | PK | MongoDB 主键 |
| `day` | String (`YYYY-MM-DD`) | 否 | 当日 UTC | `uk_day` (Unique) | 计费统计日期（UTC） |
| `prompt_tokens` | Int64 | 否 | `0` | — | 当日累计输入 Token |
| `completion_tokens` | Int64 | 否 | `0` | — | 当日累计输出 Token |
| `total_tokens` | Int64 | 否 | `0` | — | 当日累计总 Token |
| `total_cost_usd` | Double | 否 | `0.0` | — | 当日累计估算费用（USD，保留 8 位小数累加） |
| `budget_limit_usd` | Double | 否 | `5.0` | — | 当日生效美元上限快照 |
| `token_limit` | Int64 | 否 | `2000000` | — | 当日生效 Token 上限快照 |
| `circuit_open` | Boolean | 否 | `false` | — | 是否已触发预算自动熔断（达上限即置 `true`，阻止后续 LLM 调用） |
| `blocked_count` | Int64 | 否 | `0` | — | 当日因熔断/急停被阻断的 LLM 调用次数 |
| `call_count` | Int64 | 否 | `0` | — | 当日实际发起 LLM 成功计费调用总次数 |
| `breakdown` | Embedded Map | 否 | `{}` | — | 按业务操作拆解：`stage1_screen` \| `stage2_summary` \| `ai_qa` \| `radar_digest` \| `other`，每项含 `{ calls, prompt_tokens, completion_tokens, total_tokens, cost_usd }` |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近更新时间 |
| `schema_version` | String | 否 | `"0.6"` | — | 文档契约版本号 |

- **索引**：`uk_day` `{ day: 1 }` (Unique)。

##### 14. `ai_budget_config`（全局运行时 AI 预算与急停配置单例表）
- **源码依据**：`AdminAiBillingService.java:39-81`、`budget.py:55-108`。

| 字段名 (`snake_case`) | BSON / Java / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | String | 否 | 固定 `"global"` | PK（单例文档） | 全局唯一配置主键 |
| `daily_budget_usd` | Double | 否 | `5.0` | — | 每日美元预算上限（免重启实时生效） |
| `daily_token_limit` | Int64 | 否 | `2000000` | — | 每日 Token 总上限 |
| `prompt_usd_per_1m` | Double | 否 | `0.27` | — | 每百万输入 Token 单价（USD） |
| `completion_usd_per_1m` | Double | 否 | `1.10` | — | 每百万输出 Token 单价（USD） |
| `usd_to_cny_rate` | Double | 否 | `7.20` | — | 美元兑人民币展示汇率 |
| `emergency_stop` | Boolean | 否 | `false` | — | 全局 AI 急停开关（`true` 时所有 LLM 调用立即 Fail-Closed 拒绝） |
| `emergency_stop_reason` | String (≤120) | 是 | `null` | — | 开启急停的操作备注 |
| `updated_by` | String | 是 | `null` | 逻辑 FK -> `users.user_id` | 最近修改该配置的管理员 `user_id` |
| `updated_at` | UTC Date | 否 | 当前 UTC | — | 最近修改时间 |
| `schema_version` | String | 否 | `"0.6"` | — | 文档契约版本号 |

##### 15. `radar_digests`（雷达 AI 阶段脉络综述历史审计表）
- **源码依据**：`RadarDigestDocument.java:14-28`、`digest_engine.py:270-320`、`MongoIndexInitializer.java:141-150`、`stores.py:19, 764-776`。

| 字段名 (`snake_case`) | BSON / Java / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `digest_id` | String | 否 | `dig_<hex>` | `uk_digest_id` (Unique) | 阶段综述唯一 ID |
| `radar_id` | String | 否 | — | `idx_radar_created`, 逻辑 FK -> `radar_rules.radar_id` | 关联雷达 ID |
| `user_id` | String | 否 | — | 逻辑 FK -> `users.user_id` | 所属用户 ID |
| `summary` | String | 否 | — | — | 带行内 `[cite_id]` 标记的阶段总体脉络摘要 |
| `key_changes` | Array<Object> | 否 | `[]` | — | 关键进展变化列表：`{ fact, event_id, cite_id }`（每事件有上限去重） |
| `citations` | Array<Object> | 否 | `[]` | — | 经审计使用的引文数组：`{ cite_id, article_id, url, source_name, title, verbatim_quote, event_id }` |
| `covered_event_count` | Int32 | 否 | `0` | — | 本期覆盖的已过审事件数 |
| `source_event_ids` | Array<String> | 否 | `[]` | 逻辑 FK -> `events.event_id` | 参与综合的事件 ID 列表 |
| `model` | String | 是 | `deepseek-chat` | — | 生成使用的 LLM 模型标识 |
| `created_at` | UTC Date | 否 | 当前 UTC | `idx_radar_created`, `ttl_created_at` (TTL 90 天 = `7776000s`) | 生成时间（90 天自动过期清理） |
| `schema_version` | String | 否 | `"0.5"` | — | 文档契约版本号 |

- **索引**：`uk_digest_id` `{ digest_id: 1 }` (Unique)；`idx_radar_created` `{ radar_id: 1, created_at: -1 }`；`ttl_created_at` `{ created_at: 1 }` (`expireAfterSeconds: 7776000`)。

##### 16. `qa_logs`（库内有据 AI 追问审计与历史表）
- **源码依据**：`QaLogDocument.java:14-37`、`qa_engine.py:291-340`、`MongoIndexInitializer.java:152-161`、`stores.py:20, 778-790`。

| 字段名 (`snake_case`) | BSON / Java / Python 类型 | 可空 | 默认值 | 约束 / 索引 | 业务说明 |
| :--- | :--- | :-: | :--- | :--- | :--- |
| `_id` | ObjectId / String | 否 | 自动生成 | PK | MongoDB 主键 |
| `qa_id` | String | 否 | `qa_<12hex>` | `uk_qa_id` (Unique) | 单次追问唯一 ID |
| `user_id` | String | 否 | — | `idx_user_created`, 逻辑 FK -> `users.user_id` | 提问用户 ID |
| `scope_type` | String Enum | 否 | — | — | 追问作用域：`global` \| `channel` \| `event` \| `radar` |
| `scope_id` | String | 是 | `null` (`global`) | — | 对应频道键 / 事件 ID / 雷达 ID |
| `question` | String (2..300) | 否 | — | — | 用户提问原文 |
| `answer` | String | 否 | — | — | 带行内 `[cite_id]` 的有据回答（或拒答/证据不足说明） |
| `key_points` | Array<Object> | 否 | `[]` | — | 结构化要点列表：`{ text, cite_id }` |
| `citations` | Array<Object> | 否 | `[]` | — | 经审计核验的原文引文列表（支持 `event_id` 站内直链） |
| `insufficient_evidence` | Boolean | 否 | `false` | — | 库内过审语料不足以回答时的诚实标注 |
| `safety_status` | String Enum | 否 | `"passed"` | — | 问答合规结果：`passed` \| `refused` |
| `model` | String | 是 | `null`（无语料未调模型时） | — | 生成模型名称 |
| `latency_ms` | Int64 | 否 | `0` | — | Worker 端处理总耗时（毫秒） |
| `created_at` | UTC Date | 否 | 当前 UTC | `idx_user_created`, `ttl_created_at` (TTL 30 天 = `2592000s`) | 创建时间（30 天自动过期清理） |
| `schema_version` | String | 否 | `"0.5"` | — | 文档契约版本号 |

- **索引**：`uk_qa_id` `{ qa_id: 1 }` (Unique)；`idx_user_created` `{ user_id: 1, created_at: -1 }`；`ttl_created_at` `{ created_at: 1 }` (`expireAfterSeconds: 2592000`)。

---

### 5.2 Qdrant 向量集合设计（共 2 个集合，写入统一归口 `worker-py`）
核验自 `stores.py:14-16, 365-590`、`contracts/mongodb-schema.md:72-75`：

| 集合名 | 向量维度与距离 | 确定性 Point ID 算法 | Payload 字段 | Payload 索引 | 用途 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`articles_vec`** | 1024 维 `COSINE`（`BAAI/bge-m3`） | `int(md5(fingerprint)[:15], 16)` | `article_id`, `source_id`, `cluster_id`, `channel_key`, `published_at_ts`, `safety_status` | `safety_status`(KEYWORD), `channel_key`(KEYWORD), `published_at_ts`(INTEGER) | 72h 增量聚簇语义召回、AI 追问 `safety_status=="passed"` 强制过滤语义检索；`blocked` 时同步 `set_payload` 下沉 |
| **`radars_vec`** | 1024 维 `COSINE`（`BAAI/bge-m3`） | `int(md5("radar:" + radar_id)[:15], 16)` | `radar_id`, `user_id`, `channel_keys`, `enabled`, `min_match_score` | `enabled`(BOOL), `user_id`(KEYWORD), `channel_keys`(KEYWORD) | 新事件过审综述就绪后反向检索匹配的启用主题雷达（硬过滤 `enabled=true` 及频道交集） |

### 5.3 Redis 7 消息总线（7 条 Streams）与键值空间（11 类 Key Prefix）
核验自 `contracts/redis-streams.md:1-73`、`StreamTopics.java`、`bus/streams.py:18-35`、`AuthOtpService.java`、`AuthSessionService.java`、`SlidingWindowRateLimiter.java`：

#### 7 条跨语言 Redis Streams（统一封套：`event_id`, `event_type`, `schema_version`, `occurred_at`, `trace_id`, `producer`, `payload`，裁剪 `MAXLEN ~ 10000`）
| Stream Key | 方向 | `event_type` | Consumer Group | 重试与 DLQ 策略 |
| :--- | :--- | :--- | :--- | :--- |
| **`pulse:summary_requests`** | Java -> Python | `summary.requested` | `cg-worker-synthesis` | `XAUTOCLAIM`(60s idle) + 最多 3 次 -> `pulse:dlq` |
| **`pulse:summary_completed`** | Python -> Java | `summary.completed` \| `summary.failed` \| `summary.blocked` | `cg-api-events` | Java 每 2s 轮询（`SummaryCompletedStreamPoller`） |
| **`pulse:radar_sync`** | Java -> Python | `radar.upserted` \| `radar.deleted` | `cg-worker-radars` | `XAUTOCLAIM` + 最多 3 次 -> `pulse:dlq` |
| **`pulse:radar_matches`** | Python -> Java | `radar.matched` | `cg-api-notifications` | Java 每 2s 轮询 + 30s `claim` + 最多 3 次 -> `pulse:dlq` |
| **`pulse:ops_commands`** | Java -> Python | `crawl.trigger` \| `source.reset_circuit` \| `trends.refresh` | `cg-worker-ops` | `XAUTOCLAIM` + 最多 3 次 -> `pulse:dlq` |
| **`pulse:ai_requests`** | Java -> Python (RPC) | `qa.ask` \| `radar.digest` | `cg-worker-ai`（独立守护线程） | 实时 RPC 单次消费即 `XACK`（`max_delivery_attempts=1`），结果写入 `reply_key` |
| **`pulse:dlq`** | 双向死信队列 | `dlq.dead_letter` | `cg-admin-ops` | 管理员在 `/admin` 检视并按 `entryId` 重放回 `origin_stream` |

#### 11 类非 Stream Redis 键前缀
| Key 前缀模式 | 结构 | TTL | 用途与源码位置 |
| :--- | :--- | :--- | :--- |
| `pulse:auth:otp:{purpose}:{email}` | STRING (JSON) | `600s` | 6 位邮箱 OTP 加盐哈希与尝试次数（`AuthOtpService.java:36`） |
| `pulse:auth:otp_cd:{purpose}:{email}` | STRING (`"1"`) | `60s` | 按 `(purpose, email)` 发送冷却锁（`AuthOtpService.java:37`） |
| `pulse:auth:revoked_jti:{jti}` | STRING (`"1"`) | 剩余 JWT TTL (≥60s) | 单设备登出 JWT `jti` 黑名单（`AuthSessionService.java:25`） |
| `pulse:auth:tv:{user_id}` | STRING (版本号) | `300s` | 用户 `token_version` 热缓存（`AuthSessionService.java:26`） |
| `pulse:dedup:fp:{YYYYMMDD}` | SET | 14 天 | 按天分桶文章指纹去重辅助集（Mongo Upsert 成功后写入，`cleaner.py`） |
| `pulse:lock:summary:{cluster_id}` | STRING (UUID) | `120s` (`PX 120000`) | Stage-2 事件综述并发分布式锁（`SET NX PX` + Lua 安全释放，`summarizer.py:181-183`） |
| `pulse:ratelimit:{scope}:{subject}` | ZSET | 按策略窗口 | 16 条原子 Lua 脚本滑动窗口限流桶（`SlidingWindowRateLimiter.java:24`） |
| `pulse:cache:events:ver:{channel_key}` | STRING (版本号) | 24h | 频道综述变更版本戳（`SummaryCompletedHandler.java:47`，预留读缓存失效） |
| `pulse:cache:hot:{channel_key}` | STRING (JSON) | `300s` | 零 LLM 7 天热度趋势与突发热词预计算缓存（`trends.py`、`TrendQueryService.java:51`） |
| `pulse:rpc:reply:{request_id}` | LIST | `60s` | `pulse:ai_requests` 同步 RPC 回调槽（Python `RPUSH`+`EXPIRE 60`，Java `BLPOP` 40s，`AiRpcClient.java:52`） |
| `pulse:heat:zset:{channel_key}` | ZSET | 7 天 | 契约预留频道实时热度榜键（`contracts/redis-streams.md:72`，见第 7 节） |

### 5.4 逻辑实体关系（E-R 映射总表）
| 源集合 | 关联目标集合 | 关系基数 | 逻辑关联键 | 业务语义 |
| :--- | :--- | :---: | :--- | :--- |
| `channels` | `sources` | **1 : N** | `channel_key` -> `sources.default_channel_key` | 每个合规频道下挂多个默认采集信源 |
| `channels` | `event_clusters` / `events` | **1 : N** | `channel_key` -> `channel_key` | 频道聚合多个事件簇与事件综述 |
| `sources` | `raw_articles` | **1 : N** | `source_id` -> `raw_articles.source_id` | 单个信源采集产生多篇原始文章 |
| `event_clusters` | `raw_articles` | **1 : N** | `cluster_id` <-> `raw_articles.cluster_id`（兼冗余 `article_ids[]`） | 72h 窗口内多篇跨源报道聚合成一个事件簇 |
| `event_clusters` | `events` | **1 : 1** | `cluster_id` == `events.cluster_id` == `events.event_id` | 过审事件簇经 Stage-2 生成唯一结构化综述读模型 |
| `event_clusters` | `heat_timeseries` | **1 : N** | `cluster_id` -> `meta.cluster_id` | 过审事件簇按小时写入多条热度时序快照 |
| `raw_articles` | Qdrant `articles_vec` | **1 : 1** | `qdrant_point_id` == Point ID | 每篇向量化文章对应唯一 1024 维向量点 |
| `users` | `radar_rules` | **1 : N** | `user_id` -> `radar_rules.user_id` | 用户可创建多个个人主题雷达（受 `radar_limit` 限制） |
| `radar_rules` | Qdrant `radars_vec` | **1 : 1** | `qdrant_point_id` == Point ID | 每条同步的雷达规则对应唯一 1024 维语义向量点 |
| `event_clusters` | `radar_rules` | **1 : N**（可选） | `cluster_id` -> `radar_rules.origin_cluster_id` | 广场事件可被多用户一键追踪为雷达起源事件 |
| `users` | `notification_channels` | **1 : N** | `user_id` -> `notification_channels.user_id` | 用户拥有 1 个默认 `in_app` 及多个外部推送渠道 |
| `users` / `radar_rules` / `events` / `notification_channels` | `delivery_logs` | **1 : N**（多维） | `user_id`, `radar_id`, `event_id`, `channel_config_id` | 记录雷达命中与简报在各渠道的幂等投递、已读与失败重试状态 |
| `radar_rules` | `radar_digests` | **1 : N** | `radar_id` -> `radar_digests.radar_id` | 雷达历次 AI 阶段脉络综述历史（最新 1 条镜像至 `latest_digest`） |
| `users` | `quota_usage` | **1 : N** | `user_id` -> `(user_id, day, metric)` | 用户每日各项配额使用计数器 |
| `users` | `qa_logs` | **1 : N** | `user_id` -> `qa_logs.user_id` | 用户多作用域库内 AI 追问审计历史 |
| `users` (`admin`) | `ai_budget_config` | **1 : 1**（审计） | `user_id` -> `updated_by` | 管理员修改全局 AI 预算与急停配置的审计归属 |
| `sources` | `pipeline_runs` | **M : N**（内嵌快照） | `sources_stats[].source_id` | 每次流水线执行内嵌记录各启用信源的采集统计 |

---

## 6. 核心内部设计机制与非功能实现

### 6.1 5 大旗舰端到端核心业务时序流（可直接绘制 UML 时序图 / 活动图）

#### 流程一：多源定时采集 -> 向量聚簇 -> 两级安全综述 -> 雷达匹配与热度刷新（`worker-scheduler`）
1. `worker-scheduler` 按 `WORKER_POLL_INTERVAL_SECONDS=300s` 周期调用 `pipeline/runner.py:run_once(trigger="scheduled")`（`runner.py:76-306`）。
2. 查询 `sources` 中 `enabled=true` 的信源；若 `circuit_state=="open"` 且 `circuit_open_until > now` 则跳过并记 `status="circuit_open"`。
3. 调用 `connectors/fetcher.py:fetch_source`：海外源按 `use_proxy` 隔离代理，`tenacity` 指数退避重试（5xx/网络超时）；成功则清零 `failure_count` 与熔断态，失败则 `failure_count+1`（达 `3` 次开启 `30min` 熔断）。
4. 对每条候选内容先做 `canonicalize_url` + `SHA-256` 指纹去重；清洗去噪后若正文过短（`needs_full_article_hydration` 且单源本轮 `< 10` 篇）则安全拉取原页 HTML 补全正文及合规 `og:image` 封面图；执行 **Mongo-First** `upsert_article_mongo_first` 写入 `raw_articles`，成功后再记录 Redis `pulse:dedup:fp:{YYYYMMDD}`。
5. 调用 `pipeline/clustering.py:cluster_new_articles`：经 SiliconFlow `BAAI/bge-m3` 批量生成 1024 维 L2 归一化向量，写入 Qdrant `articles_vec`，与近 72h 活跃簇计算质心余弦相似度（`>= 0.76` 且未达 32 篇上限则并入更新质心与热度分，否则新建 `evt_...` 事件簇）。
6. **Stage-1 批量安全审核**（`ai/safety.py:screen_clusters`，单批 25 簇）：先校验 `check_budget_allowed`（急停或超预算则保留 `pending` Fail-Closed），调 DeepSeek JSON Mode 审核并校正频道，同时叠加热点非投顾正则校验；不通过或 JSON 异常一律执行 `apply_blocked_sink` 不可逆下沉 `blocked`；通过则更新簇与关联文章/Qdrant 为 `passed`。
7. **Stage-2 Top-N 自动综述**（`auto_summarize_top_n=15`）：按 `heat_score` 降序选取 `safety_status=="passed" && summary_status=="pending"` 簇，调用 `ai/summarizer.py:summarize_cluster`：抢占 Redis 分布式锁 `pulse:lock:summary:{cluster_id}`（120s）-> 多源均衡选文构造编号语料 -> 本地投顾预检 + 预算守卫 -> 调 DeepSeek 生成结构化综述 -> `citations.py` 代码级 `cite_id` 审计清洗 -> Upsert `events` 集合、置 `summary_status="ready"`、发布 `pulse:summary_completed`。
8. 对综述就绪且 `passed` 的事件调用 `pipeline/radar_matcher.py:match_event_against_radars`：查 Qdrant `radars_vec` 结合词法+语义门控混合打分（`compute_hybrid_score`），达标则发布 `radar.matched` 至 `pulse:radar_matches`。
9. 调用 `pipeline/trends.py:record_heat_snapshots` 与 `compute_and_cache_trends`：写入 `heat_timeseries` 整点快照并刷新 Redis `pulse:cache:hot:{channel_key}`（300s TTL）；最后写入 `pipeline_runs` 审计记录。

#### 流程二：广场事件按需触发综述异步闭环（Web <-> Java <-> Redis Streams <-> Worker）
1. 读者在 `EventDetailView.vue` 点击「生成综述」，前端请求 `POST /api/v1/events/{clusterId}/summarize`。
2. Java `EventSummaryCommandService.requestSummary`（`EventSummaryCommandService.java:47-83`）校验簇存在且 `safety_status=="passed"` 且 `summary_status != "blocked"`（否则返回 `40401`）；若已 `ready`/`generating` 则幂等返回 `queued=false`；否则发布 `summary.requested`（`priority="high"`）至 `pulse:summary_requests`，条件更新簇 `summary_status="generating"` 并返回 `202 Accepted`。
3. Python `worker-consumer` 主线程从 `cg-worker-synthesis` 消费，执行 `summarize_cluster`（分布式锁防重、Stage-2 综述与引文审计、写入 `events`）并触发 `match_event_against_radars`，随后向 `pulse:summary_completed` 发布完成事件并 `XACK`。
4. Java `SummaryCompletedStreamPoller`（每 2s 轮询 `cg-api-events`）交由 `SummaryCompletedHandler` 递增 `pulse:cache:events:ver:{channel_key}`（无 `KEYS *`）并 `XACK`；前端轮询 `GET /api/v1/events/{eventId}` 展示完整脉络综述。

#### 流程三：主题雷达匹配 -> 多渠道幂等推送 -> 外部失败可见与自助重试
1. Python `match_event_against_radars` 命中达标雷达后向 `pulse:radar_matches` 发布 `radar.matched`（携带 `idempotency_key = "rm:{user_id}:{radar_id}:{event_id}"`）。
2. Java `RadarMatchesStreamPoller`（每 2s 轮询 `cg-api-notifications`，30s 回收挂起消息，连续失败 3 次入 `pulse:dlq`）调用 `RadarMatchDeliveryService.processMatchEnvelope`（`RadarMatchDeliveryService.java:87-156`）：
   - **二次 Fail-Closed 核验** `events.safety_status == "passed"`、雷达 `enabled==true`、用户 `status=="active"`。
   - 查询用户所有已启用 `notification_channels`，按 `"{matchKey}:{channel_type}:{channel_config_id}"` 过滤已投递渠道。
   - 原子扣减 `QuotaMetric.RADAR_MATCHES`（超限则记 `status="skipped"`）。
   - 更新 `radar_rules.last_matched_at`，逐渠道写入 `delivery_logs`（`uk_idempotency_key` 唯一索引防重）：`in_app` 直接置 `sent`；外部渠道用 `SecretBox` 解密目标地址，调用 `WebhookClient`（飞书/钉钉/企微，二次 SSRF 校验）或 `MailSender`（SMTP），成功置 `sent` + `sent_at`，失败置 `failed` + `error_message`。
3. 用户在 `NotificationsView.vue`「外部推送异常」中点击失败项「重新发送」，请求 `POST /api/v1/notifications/{deliveryId}/retry`：
   - Java `NotificationInboxService.retryFailedDelivery`（`NotificationInboxService.java:130-215`）先校验滑窗限流（`NOTIFICATION_RETRY` 15次/10min）。
   - 执行 MongoDB 原子 CAS `findAndModify(delivery_id, user_id, channel_type != 'in_app', status=='failed', attempt_count < 3)` -> `$set status='retrying', $inc attempt_count=1`，彻底防止并发重复重试。
   - **Fail-Closed 复核**关联 `event_id` 仍为 `safety_status=="passed"`（若已下线/拦截则置 `skipped` 并返回 `40401`）。
   - 查找对应启用渠道（按 `channel_config_id` 优先），解密重发并写回最终态 `sent` 或 `failed`。

#### 流程四：库内有据 AI 追问 / 雷达阶段综述同步 Redis RPC 闭环
1. 已登录用户在前端发起 `POST /api/v1/qa/ask`（或 `POST /api/v1/radars/{id}/digest`）。
2. Java `QaService`（或 `RadarWorkspaceService`）执行 **Fail-Closed 前置门控**（`event` 作用域校验过审、`radar` 作用域校验归属并解析已过审事件集）-> 滑动窗口限流（`AI_QA` 10/60s 或 `RADAR_DIGEST` 5/60s）-> 原子配额扣减（`AI_QA` 或 `RADAR_DIGESTS`）。
3. `AiRpcClient`（`AiRpcClient.java:50-171`）生成 `request_id = "air_<16hex>"` 与 `reply_key = "pulse:rpc:reply:air_..."`，将 `qa.ask` / `radar.digest` 写入 `pulse:ai_requests`，随后调用 `BLPOP reply_key` 阻塞等待回复（默认超时 `40s`）。
4. Python `worker-consumer` **独立守护线程**（`cg-worker-ai`，与长耗时批处理线程物理隔离）立即消费 `pulse:ai_requests`：
   - `qa_engine.py` 按作用域检索已过审原文（`event` 直接取簇内过审文章、`radar`/`global`/`channel` 先用 `bge-m3` 查 Qdrant `articles_vec` [强制过滤 `safety_status=="passed"`]，不足则 Mongo 关键词回退）；无语料直接返回 `insufficient_evidence=true` 不消耗 LLM。
   - `BudgetGuard.check_and_allow` 校验急停开关与今日 USD/Token 限额（超限返回 `AI_BUDGET_EXCEEDED` -> Java 映射 `50302`）。
   - 调用 DeepSeek JSON Mode，记录 `ai_budget_daily` 分操作计费，校验投顾/红线拒答，执行 `citations.py:audit_cited_text_and_items` 代码级引文核验（剔除伪造 `cite_id` 并同步真实 `citations` 列表），持久化至 `qa_logs`（或 `radar_digests` + 更新 `radar_rules.latest_digest`）。
   - 向 `reply_key` 执行 `RPUSH` + `EXPIRE 60s` 并 `XACK`；Java `BLPOP` 收到 JSON 响应即刻映射返回给前端（超时则返回 `50401`）。

#### 流程五：雷达每日定时简报幂等调度与投递（Java `@Scheduled`）
1. `RadarDigestSchedulerService.pollAndDeliverDueDigests`（`RadarDigestSchedulerService.java:42-86`）每 `60s`（`pulsehub.digest.poll-delay-ms`）扫描 `enabled=true && digest_schedule_enabled=true` 的雷达。
2. 按 `Asia/Shanghai` 时区比对当前 `HH:mm >= digest_schedule_time`（默认 `"08:00"`）且 `last_scheduled_digest_day != today`。
3. 通过 MongoDB 单文档原子 `findAndModify(radar_id, enabled=true, digest_schedule_enabled=true, last_scheduled_digest_day != today)` -> `$set last_scheduled_digest_day = today` 实现多实例安全幂等抢占。
4. 调用 `RadarWorkspaceService.deliverDigestToChannels(claimed, false)`：复用或通过 AI RPC 生成最新阶段综述，并向用户全部已启用外部渠道投递简报并记录 `delivery_logs`。

### 6.2 核心状态机汇总
| 实体与状态字段 | 状态枚举与合法流转 | 工程不变量 |
| :--- | :--- | :--- |
| `raw_articles` / `event_clusters` / `events` 的 `safety_status` | `pending -> passed \| blocked`；`passed -> blocked`（Stage-2 复核拦截） | **`blocked` 不可逆终态**，强制级联下沉至三张 Mongo 集合及 Qdrant `articles_vec` |
| `event_clusters.summary_status` | `pending -> generating -> ready \| failed \| blocked`；`failed -> generating`（允许重试） | 并发受 `pulse:lock:summary:{cluster_id}` 120s 分布式锁保护 |
| `sources.circuit_state` | `closed -> open`（连续失败 ≥3 次，冷却 30min）`-> closed`（冷却后成功采集或管理员 `reset-circuit`） | 单源故障隔离，不拖垮其他 27 路信源 |
| `delivery_logs.status` | `queued -> sent \| failed \| skipped`；`failed -> retrying -> sent \| failed \| skipped` | 外部失败自助重试 CAS 锁 + 上限 3 次 + Fail-Closed 二次复核 |

### 6.3 非功能性实现细节清单（源码实测）
1. **统一响应与错误处理**（`ApiResponse.java`、`ErrorCode.java`、`GlobalExceptionHandler.java`）：
   - 统一 JSON 结构：`{ code, message, data, trace_id("tr_<16hex>"), timestamp }`。
   - **15 个业务错误码**：`0`(OK)、`40001`(BAD_REQUEST)、`40005`(NO_PASSED_EVENTS)、`40101`(UNAUTHORIZED)、`40301`(FORBIDDEN)、`40302`(QUOTA_EXCEEDED)、`40303`(SAFETY_BLOCKED)、`40401`(NOT_FOUND / EVENT_NOT_FOUND)、`42901`(RATE_LIMITED)、`50001`(INTERNAL_ERROR)、`50201`(AI_RPC_ERROR)、`50301`(DEPENDENCY_UNAVAILABLE)、`50302`(AI_BUDGET_EXCEEDED)、`50401`(AI_TIMEOUT)。
   - `GlobalExceptionHandler` 统一拦截 `PulseHubException`、`MethodArgumentNotValidException`、参数绑定异常、`NoResourceFoundException` 及未知异常，对外屏蔽堆栈细节。
2. **输入校验与分页规范**：
   - Java DTO 全面采用 `jakarta.validation`（`@NotBlank`/`@Email`/`@Size`/`@Pattern`/`@DecimalMin`/`@DecimalMax`），结合 Service 层边界规整；Python Worker 全面采用 `Pydantic v2` `BaseModel` 校验。
   - 分页参数：`EventQuery`（`page>=1`, `page_size` 默认 20，支持 `sort=heat|latest`）；`NotificationQuery`（`page>=1`, `page_size` 默认 20，支持 `channel_scope`/`status`/`unread_only`/`radar_id`）。
3. **纵深安全防护**：
   - **双端 SSRF 防护**：Java `WebhookUrlValidator` 强制 `https://`、禁止 userinfo、禁止 localhost/内网/环回/CGNAT(`100.64.0.0/10`)/云元数据(`169.254.0.0/16`)/IPv6 ULA(`fc00::/7`)、强制官方域名白名单（除非显式 `PULSEHUB_WEBHOOK_ALLOW_CUSTOM_HOSTS=true`）并执行 DNS 解析后 IP 二次检验；Python `cover_image.py` 与 `cleaner.py` 的 `fetch_article_html_safe` 同样校验公网主机与 IP，且 `og:image` 限制读取上限 `32KB`。
   - **数据加密与输出安全**：`SecretBox` AES-256-GCM、`PasswordHasher` PBKDF2 120,000 次、RSS XML 严格转义、CORS 白名单（`WebConfig.java`）、Nginx 安全头（`nosniff`, `SAMEORIGIN`, `no-referrer`）、容器全非 root 用户运行。
4. **限流、熔断、高可用与优雅降级**：
   - **16 条原子 Lua Redis ZSET 滑动窗口限流策略**（`RateLimitPolicies.java:10-25`）：涵盖注册(10/10m)、登录(20/5m)、OTP IP(15/10m)与邮箱(5/10m)、改密/重置(10/10m)、资料修改(20/10m)、雷达创建(20/10m)、渠道创建(15/10m)与测试(10/5m)、RSS 轮换(10/10m)、匿名导出(30/10m)、管理员手动采集(2/30s)、AI 追问(10/60s)、雷达简报(5/60s)、通知重试(15/10m)；Redis 临时不可用时自动降级至 JVM 本地内存滑窗。
   - **消息可靠性**：Redis Streams Consumer Group + `XAUTOCLAIM`/`claim` 挂起回收 + 3 次失败自动转入 `pulse:dlq` 防毒丸消息阻塞 + 管理员重放。
   - **成本保护**：`ai_budget_daily` + `ai_budget_config` 实时追踪 5 类 AI 操作的 Token 与 USD 成本，触顶自动熔断 + 管理员一键全局急停。
   - **存储生命周期**：`heat_timeseries` 30d TTL、`qa_logs` 30d TTL、`pipeline_runs` 90d TTL、`radar_digests` 90d TTL、Streams `MAXLEN ~ 10000` 近似裁剪，防止磁盘与内存无限膨胀。
5. **可观测性、健康探针与离线质量保障**：
   - 探针：Java `GET /api/v1/health`、Nginx `GET /healthz`、Python `pulsehub-worker health`、Docker Compose 7 容器全链路 healthcheck 与 `service_healthy` 编排依赖。
   - 自动化离线测试覆盖：Java 控制面 **26 个离线单元测试类**（含跨语言契约 Fixture 测试 `ContractFixtureTest`）、Python 计算面 **16 个离线 pytest 测试模块**（含 `fakes.py` 内存模拟 Mongo/Redis/Qdrant）、前端 TypeScript 严格类型检查（`vue-tsc --noEmit`）与生产打包门禁，构成 `README.md:105-130` 的 **7 项离线质量门禁**。

---

## 7. 已实现 vs 历史原型 / 契约预留差异清单（严谨事实边界）

撰写需求与设计文档时，务必严格区分以下事实边界，避免将历史文档或预留设计误写为当前已上线功能：

1. **无任何关系型 SQL 数据库**：系统为纯三模 NoSQL（MongoDB 7.0 + Redis 7 + Qdrant v1.12.5），文档中的数据库设计章节应以 **16 个 MongoDB 文档集合 + 2 个 Qdrant 向量集合 + Redis 7 Streams/键空间** 为主（可标注逻辑 E-R 图与物理集合结构表），切勿虚构 MySQL 表或 Flyway SQL。
2. **历史原型文档（`docs/archive/legacy-prototype/`）中已在 V1 废弃/未实现的功能**（严禁误写入 V1 实装）：
   - **未使用** LangGraph `StateGraph` 编排与 `BAAI/bge-reranker-v2-m3` 精排模型（V1 采用直连 `Qdrant + Mongo 关键词回退 + DeepSeek JSON Mode + 代码级引文审计`，经 `pulse:ai_requests` 独立守护线程同步 RPC 执行）。
   - **未使用** `jieba` 分词库（V1 零 LLM 关键词提取由正则中英文切分 + 停用词表实现，无外部 NLP 分词依赖，`TrendQueryService.java:56-76`、`trends.py`）。
   - **未提供** PDF 简报导出（V1 提供 Markdown `.md` 简报下载导出）。
   - **未提供** T1/T2/T3 圈层覆盖条、网易高评论参与榜；公开广场顶部**不展示**安全拦截统计条（安全统计已按公私分治原则归口至 `/admin`）。
3. **当前 V1 契约与源码之间的 5 处轻微预留/差异（一手实测）**：
   - `radar_rules` 的 `idx_schedule_enabled`（`{ enabled: 1, digest_schedule_enabled: 1 }`）记录于 `contracts/mongodb-schema.md:45`，但尚未在 `MongoIndexInitializer.java` 或 `stores.py` 中以代码显式创建（当前 `RadarDigestSchedulerService` 仍可正常执行查询，建议在设计文档中标注为优化索引项）。
   - `pulse:cache:events:ver:{channel_key}` 已由 `SummaryCompletedHandler.java:46-50` 在综述完成后自动递增，但 `EventQueryService.listEvents` 当前直接查询 MongoDB（未启用基于该版本戳的 Redis 分页读缓存，属预留缓存失效基础设施）。
   - `pulse:heat:zset:{channel_key}` 在 `contracts/redis-streams.md:72` 中规划预留，当前代码中尚未读写该 ZSET（热度趋势由 `heat_timeseries` + `pulse:cache:hot:{channel_key}` 支撑）。
   - `users.workspace_id` 已在 `users`/`radar_rules`/`notification_channels` 中落库并透传，但 V1 固定 `workspace_id == user_id`（个人单租户隔离），多成员团队协作空间为商业化预留能力。
   - `quota_usage` 中的 `api_requests` 指标已在 `QuotaMetric`、`application.yml` 与 `/api/v1/auth/me` 响应中定义展示，但当前尚未在全局拦截器中做逐请求扣减；另 `notification_channels` 契约枚举含 `rss`，但用户可手动创建的外部渠道限定为 `feishu|dingtalk|wecom|email`（个人 RSS 直接由 `users.rss_token` 驱动）。

---

## 8. 关键源码文件索引表（Files Found）

| 路径 | 角色与职责 |
| :--- | :--- |
| `README.md` | 项目官方中文命名、Slice 1–10 核心能力、Monorepo 拓扑与 7 项离线门禁 |
| `contracts/{README,mongodb-schema,redis-streams}.md`, `contracts/openapi-skeleton.yaml` | 跨语言单一契约真相源（16 Mongo 集合、2 Qdrant 集合、7 Redis Streams、52 REST 端点） |
| `deploy/{docker-compose.yml,docker-compose.prod.yml,nginx/default.conf}` | 本地三模 NoSQL 编排、7 容器生产拓扑与 Nginx 反向代理安全配置 |
| `apps/api-java/pom.xml`, `apps/api-java/src/main/resources/application.yml` | Java 21 + Spring Boot 3.4.5 依赖与全量配置属性（含套餐配额/OTP/SMTP/Turnstile） |
| `apps/api-java/.../api/*Controller.java` (11 个) | 全部 52 个 `/api/v1/*` REST 控制器与鉴权标注 |
| `apps/api-java/.../domain/*Document.java` (10 个) + `config/MongoIndexInitializer.java` | Java 侧 MongoDB BSON 实体映射与启动索引初始化 |
| `apps/api-java/.../common/{ApiResponse,ErrorCode,GlobalExceptionHandler}.java` | 统一响应封套、15 个错误码与全局异常映射 |
| `apps/api-java/.../security/*` (11 个) | 纯 JDK HS256 JWT、PBKDF2 120k、AES-256-GCM SecretBox、邮箱 OTP、会话吊销、Turnstile、引导管理员 |
| `apps/api-java/.../ratelimit/*` & `quota/*` | 16 条 Lua ZSET 滑动窗口限流策略与 MongoDB 原子条件配额扣减 |
| `apps/api-java/.../messaging/*` (13 个) | Redis Streams 生产者/轮询消费者、DLQ 发布器、`AiRpcClient` 同步 RPC 桥 |
| `apps/api-java/.../notification/*` (10 个) | 多渠道投递、SSRF 白名单校验、纯 JDK SMTP/Webhook、失败重试 CAS 锁、个人 RSS 2.0 XML |
| `apps/api-java/.../service/*` (14 个) | 事件查询/综述指令、Markdown 渲染、趋势查询、雷达工作台与每日定时简报调度、AI 追问、Admin 运维与计费 |
| `apps/worker-py/pyproject.toml`, `src/pulsehub_worker/{cli,config}.py` | Python 3.11+ 依赖、配置与 7 个 CLI 子命令（含双线程 `consume` 与 `run-scheduler`） |
| `apps/worker-py/src/pulsehub_worker/storage/stores.py` | 16 Mongo 集合索引、原生 Time-Series 创建、5 频道 + 28 信源种子、Qdrant 双集合适配器 |
| `apps/worker-py/src/pulsehub_worker/connectors/fetcher.py` | 3 类采集连接器（`rss`/`eastmoney_json`/`qstheory_html`）、按源代理隔离与 `tenacity` 重试 |
| `apps/worker-py/src/pulsehub_worker/pipeline/*.py` (7 个) | 正文清洗与短文安全补全、SSRF 封面图校验、`bge-m3` 72h 增量聚簇、混合雷达匹配、零 LLM 趋势、单轮编排与运维指令 |
| `apps/worker-py/src/pulsehub_worker/ai/*.py` (6 个) | Stage-1 安全网关与不可逆 `blocked` 下沉、Stage-2 综述与分布锁、代码级 `cite_id` 审计、4 作用域 AI 追问、雷达阶段简报、全局预算计费与急停 |
| `apps/worker-py/src/pulsehub_worker/bus/streams.py` | 跨语言 Redis Streams 封套、Consumer Group、`XAUTOCLAIM`/DLQ 与独立 `cg-worker-ai` RPC 守护循环 |
| `apps/web/package.json`, `vite.config.ts`, `src/router/index.ts`, `src/App.vue` | Vue 3 + TS + Vite + Tailwind v4 + ECharts 配置、8 条路由守卫与 64px 极简图标栏布局 |
| `apps/web/src/views/*.vue` (8 个) & `src/components/**/*.vue` (13 个) & `src/services/*.ts` (8 个) | 全部 8 个业务页面、13 个可复用业务/图表组件与前端 API 封装 |

---

## 9. 相关 `.trellis/spec/` 候选规范文件清单
供主会话按需编入 `implement.jsonl` / `check.jsonl`：
- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/directory-structure.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

---

## 10. Caveats / 撰写 Word 文档时的关键提醒
1. **数据建模章节切勿套用传统关系型 SQL 模板话术**：PulseHub 明确采用纯三模 NoSQL（MongoDB 7.0 + Redis 7 + Qdrant v1.12.5），应以「文档集合逻辑结构 + 物理 BSON 字段/索引设计 + 向量集合设计 + Redis Streams/缓存设计 + 跨集合逻辑 E-R 图」呈现，体现架构选型与大数据多源异构信息处理场景的高度契合。
2. **明确突出差异化技术亮点**：纯 JDK 21 零第三方依赖加密/JWT/SMTP 实现、双后端异构解耦（Java 控制面 + Python 计算面经 7 条 Redis Streams + 独立守护线程同步 AI RPC 通信）、Fail-Closed 不可逆 `blocked` 跨三库联动下沉、代码级 `cite_id` 逐句引文审计、原子条件配额与 CAS 锁防重、免重启 AI 预算计费与一键急停。
3. **严格规避已归档原型幻觉**：切勿在 V1 实装功能中写入 LangGraph、Reranker、jieba、PDF 导出、T1/T2/T3 圈层条或公开页顶部安全拦截条。

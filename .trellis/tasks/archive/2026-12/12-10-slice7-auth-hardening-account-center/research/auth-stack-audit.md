# Research: PulseHub Auth, Mail, Rate-Limit, Quota & Web Auth/Nav Stack Audit

- **Query**: Read-only deep audit of PulseHub's existing auth, mail, rate-limiting, quota, frontend login/navigation, and contract baseline for Slice 7 (Auth Hardening, Email Verification & Account Center).
- **Scope**: `apps/api-java/**`, `apps/web/src/**`, `contracts/**`, `.env.example`, `.trellis/spec/**`
- **Date**: 2026-12-10

---

## 1. Java 后端认证与安全基线 (`apps/api-java`)

### 1.1 命名对照（实际类名 vs 常见别名）

| 概念 | 实际类名与路径 |
| :--- | :--- |
| JWT 服务 | `JwtTokenProvider` (`apps/api-java/src/main/java/com/pulsehub/api/security/JwtTokenProvider.java`) |
| 认证主体 | `AuthenticatedUser` + `AuthContext` (`.../security/AuthenticatedUser.java`, `.../security/AuthContext.java`) |
| 认证测试 | `AuthAndAdminControllerTest` + `SecurityPrimitivesTest` + `QuotaAndRateLimitTest`（**尚无 `AuthServiceTest.java`**） |

### 1.2 核心组件核实

1. **`AuthController`** (`apps/api-java/src/main/java/com/pulsehub/api/api/AuthController.java:26-66`)
   - `@RequestMapping("/api/v1/auth")`，目前仅有 4 个端点：
     - `POST /register` (`@ResponseStatus(HttpStatus.CREATED)`) → `authService.register(request, AuthContext.clientIp(httpRequest))` → `ApiResponse<AuthTokenResponse>`
     - `POST /login` → `authService.login(request, AuthContext.clientIp(httpRequest))` → `ApiResponse<AuthTokenResponse>`
     - `GET /me` (`@RequireAuth`) → `authService.getCurrentUser(user)` → `ApiResponse<AuthMeResponse>`
     - `POST /rss-token/rotate` (`@RequireAuth`) → `authService.rotateRssToken(user.userId())` → `ApiResponse<RssTokenResponse>`

2. **`AuthService`** (`apps/api-java/src/main/java/com/pulsehub/api/service/AuthService.java:38-234`)
   - 依赖：`UserRepository`, `NotificationChannelRepository`, `RadarRuleRepository`, `DeliveryLogRepository`, `PasswordHasher`, `JwtTokenProvider`, `QuotaService`, `SlidingWindowRateLimiter`, `PulseHubProperties`。
   - `register(RegisterRequest, String clientIp)` (`:73-110`):
     - 仅按 IP 检查 `RateLimitPolicies.AUTH_REGISTER`；
     - 邮箱规范化 `trim().toLowerCase(Locale.ROOT)`，查重抛 `ErrorCode.BAD_REQUEST("email already registered")`（并捕获 `DuplicateKeyException`）；
     - **直接创建 `status="active"` 用户并立即签发 JWT，无邮箱 OTP 校验**；自动生成 32-byte hex `rss_token`、创建默认 `in_app` 通知渠道。
   - `login(LoginRequest, String clientIp)` (`:112-124`):
     - 按 `clientIp + ":" + email` 检查 `RateLimitPolicies.AUTH_LOGIN`；
     - 过滤 `status == "active"` + `passwordHasher.verify(...)`，失败统一抛 `ErrorCode.UNAUTHORIZED("invalid email or password")`。
   - `getCurrentUser(AuthenticatedUser)` (`:126-138`):
     - 查库确认用户存在且 `status == "active"`；
     - **已完整聚合** `UserProfileResponse` + `quotaService.getTodayQuotas(userId, planTier)` + `unreadCount` + `radarCount` + `radarLimit` + `rssUrl`。
   - `rotateRssToken(String userId)` (`:140-166`):
     - 限流 `RateLimitPolicies.RSS_ROTATE`，生成新 32-byte hex token 并全字段重建 `UserDocument` 保存。

3. **`UserDocument` 与 `UserRepository`**
   - `UserDocument` (`apps/api-java/src/main/java/com/pulsehub/api/domain/UserDocument.java:13-30`)：Java `record`，`@Document(collection = "users")`，共 14 个字段：
     - `id`, `user_id`(unique), `workspace_id`, `email`(unique), `display_name`, `password_hash`, `role`, `plan_tier`, `preferred_channels`, `rss_token`(unique, sparse), `status`, `created_at`, `updated_at`, `schema_version` (`"0.3"`)。
     - **关键缺失**：目前**没有** `email_verified`、`email_verified_at`、`token_version`、`password_updated_at` 等字段。
   - `UserRepository` (`apps/api-java/src/main/java/com/pulsehub/api/repository/UserRepository.java:10-17`)：
     - 继承 `MongoRepository<UserDocument, String>`，方法：`findByUserId`, `findByEmail`, `findByRssToken`。
   - **`new UserDocument(...)` 全仓库调用点**（修改 record 字段时须同步或提供兼容重载构造器）：
     - `AuthService.java:84`, `AuthService.java:148`
     - `BootstrapAdminInitializer.java:77`, `BootstrapAdminInitializer.java:98`（**注意：引导管理员应默认 `emailVerified=true`, `tokenVersion=1` 或保留原值**）
     - `NotificationAndDeliveryTest.java:152`, `NotificationAndDeliveryTest.java:215`

4. **`JwtTokenProvider`** (`apps/api-java/src/main/java/com/pulsehub/api/security/JwtTokenProvider.java:24-124`)
   - 纯 JDK `HmacSHA256` 签发与验签，默认 TTL `86400s` (24h)。
   - 当前 JWT payload claims (`:47-53`):
     - `sub` (`userId`), `email`, `role`, `plan_tier`, `iat`, `exp`。
     - **当前无 `tv` / `token_version` claim**（也无 `jti`）。
   - 验签 (`tryVerifyToken:71-109`): 校验 `alg == "HS256"`、常量时间 `MessageDigest.isEqual` 签名比对、`exp > now`、`sub`/`email` 非空，返回 `Optional<AuthenticatedUser>`。

5. **`AuthenticatedUser` 与 `AuthContext`**
   - `AuthenticatedUser` (`apps/api-java/src/main/java/com/pulsehub/api/security/AuthenticatedUser.java:6-16`)：`record AuthenticatedUser(String userId, String email, String role, String planTier)`，含 `isAdmin()`。
   - 若新增 `long tokenVersion` 字段，建议保留 4 参兼容构造器 `AuthenticatedUser(userId, email, role, planTier)` 默认 `tokenVersion = 1L`，避免 10+ 处现有测试构造点大面积修改。
   - `AuthContext` (`apps/api-java/src/main/java/com/pulsehub/api/security/AuthContext.java:12-56`)：请求属性 `pulsehub.auth.user`，提供 `setCurrentUser`, `currentUser`, `requireUser`, `clientIp`（优先取 `X-Forwarded-For` 第一跳，回退 `getRemoteAddr()`）。

6. **`AuthInterceptor` 与 `WebConfig`**
   - `AuthInterceptor` (`apps/api-java/src/main/java/com/pulsehub/api/security/AuthInterceptor.java:20-88`):
     - 仅注入 `ObjectProvider<JwtTokenProvider>`，**完全无状态验签，目前每次请求不查库也不查 Redis**。
     - 未标注 `@RequireAuth` 的公开端点（如 `export.md`）也会尝试解析 Bearer Token 并写入 `AuthContext`。
     - 标注 `@RequireAuth(roles = ...)` 时，缺/无效 Token 抛 `40101`，角色不符抛 `40301`。
   - `WebConfig` (`apps/api-java/src/main/java/com/pulsehub/api/config/WebConfig.java:28-45`):
     - 拦截 `/api/**`；CORS 允许 `GET, POST, PUT, PATCH, DELETE, OPTIONS` 与 `*` headers。
   - **关键测试兼容性**：`AuthInterceptor` 被 3 个 `@WebMvcTest`（`AuthAndAdminControllerTest`, `RadarAndNotificationControllerTest`, `QaAndWorkspaceControllerTest`）直接 `@Import`，且这些切片测试均未注册 `UserRepository` / `StringRedisTemplate`。若在 `AuthInterceptor` 引入 `token_version` 会话校验服务，**必须通过 `ObjectProvider<SessionValidator>`（或同类可选依赖）注入**，以保证既有非认证切片测试零破坏，并在认证测试中显式验证吊销场景。

7. **`PasswordHasher`** (`apps/api-java/src/main/java/com/pulsehub/api/security/PasswordHasher.java:16-70`)
   - 纯 JDK `PBKDF2WithHmacSHA256`，16-byte 随机盐，120,000 次迭代，格式 `pbkdf2_sha256$120000$<saltB64>$<hashB64>`，常量时间验证。可直接复用做密码修改/重置与密码强度外置校验。

8. **`ErrorCode`、`GlobalExceptionHandler`、`PulseHubProperties`、`application.yml`、`MongoIndexInitializer`**
   - `ErrorCode` (`.../common/ErrorCode.java:8-46`): 现有 `OK(0)`, `BAD_REQUEST(40001)`, `NO_PASSED_EVENTS(40005)`, `UNAUTHORIZED(40101)`, `FORBIDDEN(40301)`, `QUOTA_EXCEEDED(40302)`, `SAFETY_BLOCKED(40303)`, `NOT_FOUND/EVENT_NOT_FOUND(40401)`, `RATE_LIMITED(42901)`, `INTERNAL_ERROR(50001)`, `AI_RPC_ERROR(50201)`, `DEPENDENCY_UNAVAILABLE(50301)`, `AI_BUDGET_EXCEEDED(50302)`, `AI_TIMEOUT(50401)`。
     - **注意**：暂无细分认证错误码（如 OTP 无效/过期、邮箱未验证、Turnstile 校验失败、旧密码错误等）；需要决定是复用 `40001`/`40101`/`40301` 还是增补专用码（见第 5 节前后端 401 联动陷阱）。
   - `PulseHubProperties` (`.../config/PulseHubProperties.java:10-110`): record 配置树，含 `version`, `env`, `nosqlMode`, `publicBaseUrl`, `webBaseUrl`, `corsAllowedOrigins`, `security` (`jwtSecret`, `jwtTtlSeconds`, `encryptionSecret`, `bootstrapAdminEmail`, `bootstrapAdminPassword`), `quotas` (`betaFree`, `pro`), `webhook`, `smtp`。
     - 注意：`PulseHubProperties` 在 4 个测试文件共 7 处直接 `new PulseHubProperties(...)` 构造，新增顶层 record 组件（如 `auth` / `turnstile`）时建议提供旧 10 参兼容构造器（效仿 `TierQuota` 第 84-92 行做法）。
   - `application.yml` (`apps/api-java/src/main/resources/application.yml:1-62`):
     - Jackson 全局 `property-naming-strategy: SNAKE_CASE`；
     - `pulsehub.env: ${PULSEHUB_ENV:dev}`；
     - 已配 `pulsehub.security.*`、`pulsehub.quotas.*`、`pulsehub.smtp.*`；尚无 OTP / Turnstile / `dev-otp-preview` 配置项。
   - `MongoIndexInitializer` (`.../config/MongoIndexInitializer.java:76-81`):
     - `users` 现有 3 个唯一索引：`uk_user_id`, `uk_email`, `uk_rss_token`(sparse)。

9. **现有测试模式**
   - `AuthAndAdminControllerTest` (`.../api/AuthAndAdminControllerTest.java:70-462`): `@WebMvcTest(controllers = {AuthController.class, AdminController.class, EventController.class})` + `@Import({GlobalExceptionHandler.class, WebConfig.class, AuthInterceptor.class, JwtTokenProvider.class, MarkdownBriefRenderer.class})` + `@MockitoBean`（Spring Boot 3.4 新注解）mock 各 Service，使用真实 `JwtTokenProvider` 签发 Bearer token 测试 401/403/200。
   - `SecurityPrimitivesTest` (`.../security/SecurityPrimitivesTest.java:24-146`): 纯 JUnit 5 + Mockito 离线单测，覆盖 `PasswordHasher`, `JwtTokenProvider`, `SecretBox`, `BootstrapAdminInitializer`。
   - `QuotaAndRateLimitTest` (`.../quota/QuotaAndRateLimitTest.java:31-124`): 纯 Mockito mock `MongoTemplate` / `QuotaUsageRepository` / `StringRedisTemplate`，验证 `QuotaService` 原子扣减和 `SlidingWindowRateLimiter` Lua + 本地回退。
   - **缺口**：目前没有 `AuthServiceTest.java`，Slice 7 应新增完整离线单测。

---

## 2. Java 邮件、限流、配额与 Redis/HTTP 约定

### 2.1 邮件发送与依赖 (`pom.xml` & `notification/`)

- **`pom.xml`** (`apps/api-java/pom.xml:24-46`):
  - Java 21 + Spring Boot `3.4.5`；
  - 仅 4 个运行时依赖：`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-data-mongodb`, `spring-boot-starter-data-redis`；
  - **无 `spring-boot-starter-mail`，无第三方 HTTP client**。
- **已有邮件抽象与实现**：
  - `MailSender` (`.../notification/MailSender.java:7-23`): `MailSendResult send(MailMessage(to, subject, textBody))`。
  - `MailConfiguration` (`.../notification/MailConfiguration.java:13-22`): `pulsehub.smtp.host` 非空时装配 `SmtpMailSender`，否则默认装配 `DevLogMailSender`。
  - `DevLogMailSender` (`.../notification/DevLogMailSender.java:11-24`): 仅记录脱敏邮箱 (`SecretBox.maskTarget`)、主题和 `body_chars`（**不打印正文明文**），返回 `MailSendResult(true, "delivered via DevLogMailSender (SMTP not configured)")`。
  - `SmtpMailSender` (`.../notification/SmtpMailSender.java:21-118`): 零外部依赖纯 JDK Socket SMTP 实现，支持 `EHLO`、`AUTH LOGIN`、`UTF-8 Base64 Subject`；**注意**：`openSocket` (`:78-88`) 仅对 `port == 465` 使用 `SSLSocketFactory`（隐式 SSL），其他端口（如 587）当前为明文 Socket、**未实现 STARTTLS**。
- **HTTP 客户端约定**：
  - 参考 `WebhookClient` (`.../notification/WebhookClient.java:6-36`)：使用纯 JDK `java.net.http.HttpClient`（配置连接超时与 `followRedirects(HttpClient.Redirect.NEVER)`），验证 Cloudflare Turnstile `/turnstile/v0/siteverify` 时可直接复用该零依赖模式（并注入可替换的 `HttpClient` 或 verifier 接口以支持 100% 离线单测）。

### 2.2 限流体系 (`ratelimit/`)

- `SlidingWindowRateLimiter` (`.../ratelimit/SlidingWindowRateLimiter.java:21-103`):
  - 基于 `StringRedisTemplate` 执行原子 Lua 脚本（ZSET `pulse:ratelimit:{scope}:{subject}`：`ZREMRANGEBYSCORE` + `ZCARD` + `ZADD` + `PEXPIRE`）；
  - Redis 异常时自动降级到进程内 `ConcurrentHashMap<String, Deque<Long>>` 滑动窗口；
  - 超限抛 `PulseHubException(ErrorCode.RATE_LIMITED, "rate limit exceeded for " + policy.scope())` (HTTP 429, code `42901`)。
- `RateLimitPolicies` (`.../ratelimit/RateLimitPolicies.java:8-23`):
  - 已有：`AUTH_REGISTER(10/10m)`, `AUTH_LOGIN(20/5m)`, `RSS_ROTATE(10/10m)` 等 10 条策略；
  - **可直接扩展**：新增邮箱 OTP 发送（IP 维度 + Email 维度冷却/频控）、OTP 校验防爆破、密码重置、改密等策略。

### 2.3 配额体系 (`quota/`)

- `QuotaService` (`.../quota/QuotaService.java:30-132`):
  - MongoDB `quota_usage` 集合，唯一键 `{ user_id, day, metric }`（UTC 日期 `YYYY-MM-DD`），`consume(...)` 使用条件 `findAndModify(..., used < limit)` 原子防超发；
  - **可直接复用的只读查询方法**：
    - `getTodayQuotas(String userId, String planTier)` (`:78-92`) → 返回全部 6 个 `QuotaMetric` (`radar_matches`, `webhook_pushes`, `exports`, `api_requests`, `ai_qa`, `radar_digests`) 的 `QuotaItemResponse(metric, used, limit, day)`；
    - `getRadarLimit(String planTier)` (`:94-96`) → 返回当前套餐最大雷达数（`beta_free=10`, `pro=100`）。
  - **结论**：`GET /api/v1/auth/me` 已完整返回 `/account` 所需的用户资料、套餐层、6 项今日配额用量、雷达数/上限、未读数与个人 RSS URL，无需重复造配额查询接口。

### 2.4 Redis 使用约定

- 全项目（12 个主代码类 + 9 个测试类）**100% 统一使用 `StringRedisTemplate`**，无泛型 `RedisTemplate`。
- 已有 key 前缀规范：`pulse:ratelimit:{scope}:{subject}`、`pulse:*` Streams。Slice 7 的 OTP 存储、发送冷却、重试计数与 `token_version` 缓存应沿用 `StringRedisTemplate` 与 `pulse:auth:*` 前缀（并考虑 Redis 不可用时的安全降级策略：OTP 应 fail-closed 或明确报 `50301`，`token_version` 缓存未命中/异常时回源 MongoDB `users`）。

---

## 3. Web 前端认证与导航基线 (`apps/web/src`)

1. **类型定义** (`apps/web/src/types/auth.ts:1-78`)
   - 已有：`UserProfile`, `QuotaItem`（已含 6 个 `QuotaMetric`）, `RegisterRequest`, `LoginRequest`, `AuthTokenPayload`, `AuthMePayload`, `RssTokenPayload`, `AdminOverviewPayload`。
   - 缺口：`UserProfile` 无 `email_verified` 字段；无 OTP 发送/验证、忘记密码/重置密码、修改密码、账号资料更新、Turnstile token、dev OTP preview 相关类型。

2. **HTTP 客户端与 401 处理** (`apps/web/src/services/api.ts:1-184`)
   - Token 存储 key：`pulsehub-access-token` (`localStorage`)，通过 `configureApiAuth({ getToken, onUnauthorized })` 绑定 `useAuthStore`。
   - **401 关键行为 (`:97-121`)**：
     - 只要请求自动附带了 `Authorization: Bearer ...`（`sentBearer === true`）且响应为 HTTP `401` 或 `envelope.code === 40101`，就会触发 `unauthorizedHandler()` —— 清空会话并把 `meta.requiresAuth` 页面重定向到 `/login?redirect=...`（见 `apps/web/src/main.ts:15-23`）。
     - **⚠️ 关键陷阱**：若已登录态的业务接口（如 `POST /api/v1/auth/change-password` 输入错误旧密码）返回 `401 / 40101`，`api.ts` 会将其误判为会话失效并立刻把用户踢出登录！应由后端对旧密码错误返回 `400 / 40001`（或专用非 401 业务码），或在 `api.ts` 仅对真正会话失效错误触发 `onUnauthorized`。
   - `formatApiErrorMessage` (`:151-180`)：对 `isUnauthorized` 统一映射为 `"登录状态已失效，请重新登录"`，因此 `LoginView.vue` 有单独的 `mapAuthError`。

3. **认证 API 与 Store**
   - `apps/web/src/services/auth.ts:1-37`：`registerAccount`, `loginAccount`, `fetchAuthMe`, `rotateRssTokenApi`, `fetchAdminOverview`。
   - `apps/web/src/stores/auth.ts:42-210`：
     - 状态：`token`, `user`, `quotas`, `unreadCount`, `radarCount`, `radarLimit`, `rssUrl`, `hydrated`, `loading`；
     - 已支持跨标签页 `storage` 事件同步 (`:95-108`) 与去重 `hydrate()`；
     - **`logout()` (`:174-177`) 当前为纯本地同步清理**，未调用后端吊销接口（Slice 7 需改为异步调用 `POST /api/v1/auth/logout` 并无论后端成功与否都清理本地会话）。

4. **登录/注册页** (`apps/web/src/views/LoginView.vue:1-276`)
   - 当前为 2-tab 切换（`login` / `register`），表单字段仅 `email`、`displayName`（注册）、`password`、`confirmPassword`（注册），无邮箱验证码输入/倒计时发送、无"忘记密码"流程、无 Turnstile 组件、无 dev 模式验证码预览提示。

5. **路由与导航壳**
   - `apps/web/src/router/index.ts:25-81`:
     - 现有 7 条路由：`/`, `/events/:id`, `/radars`(auth), `/radars/:id`(auth), `/notifications`(auth), `/admin`(auth+admin), `/login`。
     - 需新增 `/account`（`meta: { requiresAuth: true }`）；若重置密码采用独立路由或 `/login` 内嵌模式，需确认守卫逻辑（已登录访问 `/login` 会自动跳回 `redirect` 或 `/`）。
   - `apps/web/src/App.vue:14-125, 272-460`:
     - 并非顶部传统导航栏，而是 **Perplexity 风格 64px 左侧图标 Rail（`sm:` 及以上）+ 移动端紧凑顶栏（`< 640px`）**；
     - 两侧底部/右侧均有**账号头像按钮 + `role="menu"` 弹出菜单**（桌面端 `:305-353` 含"我的雷达"、"消息中心"、"退出登录"；移动端 `:436-457` 仅有用户信息 + "退出登录"）；
     - 两个弹出菜单都需增加 `/account`（账号中心）入口，并将 `handleLogout` 改为 `async` 等待 `authStore.logout()`。
   - **已有前端引用点**：`NotificationsView.vue:127,251` 已使用 `authStore.rssUrl` / `authStore.rotateRssToken()`，`RadarsView.vue:50-54` 已读取 `authStore.quotas` 和 `authStore.radarLimit`，多个视图调用 `authStore.refreshMe()`。

---

## 4. Contracts 现状 (`contracts/`)

1. **`contracts/openapi-skeleton.yaml`**
   - 当前版本：`1.2.0` (`:4`，Slice 1–6 冻结)。
   - 现有 `/api/v1/auth/*` 路径 (`:237-304`)：`POST /register`, `POST /login`, `GET /me`, `POST /rss-token/rotate`。
   - 现有 Auth DTO Schemas (`:1208-1274`)：`RegisterRequest`, `LoginRequest`, `UserProfile`, `QuotaItem`, `AuthTokenPayload`, `AuthMePayload`, `RssTokenPayload`。
   - **已发现的契约漂移**：`QuotaItem.metric` 枚举 (`:1241`) 仍为 `[radar_matches, webhook_pushes, exports, api_requests]`，缺少 Slice 5 已实现的 `ai_qa` 和 `radar_digests`（Slice 7 升级契约至 `1.3.0` 时应顺手补齐）。

2. **`contracts/mongodb-schema.md`**
   - 当前版本：`v0.6` (`:1`，16 个集合)。
   - `users` 集合 (`:44`)：
     - 字段：`user_id`, `workspace_id`, `email`, `display_name`, `password_hash`, `role`, `plan_tier`, `preferred_channels`, `rss_token`, `status`, `created_at`, `updated_at`, `schema_version`；
     - 索引：`uk_user_id` (unique), `uk_email` (unique), `uk_rss_token` (unique, sparse)。
   - Slice 7 升级至 `v0.7` 时需在 `users` 补充 `email_verified`, `token_version`（及按需 `email_verified_at` / `password_updated_at` 等字段），并同步说明向后兼容老用户文档缺省值规则。

---

## 5. Files Found

| Path | Role |
| :--- | :--- |
| `apps/api-java/pom.xml` | Maven 依赖清单（Java 21 + Spring Boot 3.4.5，无 mail/第三方 HTTP 依赖） |
| `apps/api-java/src/main/resources/application.yml` | 控制面配置与环境变量映射（含 `SNAKE_CASE`、`security`、`quotas`、`smtp`） |
| `apps/api-java/src/main/java/com/pulsehub/api/api/AuthController.java` | `/api/v1/auth/*` REST 控制器 |
| `apps/api-java/src/main/java/com/pulsehub/api/service/AuthService.java` | 注册、登录、`/me` 聚合、RSS Token 轮换业务逻辑 |
| `apps/api-java/src/main/java/com/pulsehub/api/domain/UserDocument.java` | `users` 集合 BSON 映射 record（暂无 `email_verified`/`token_version`） |
| `apps/api-java/src/main/java/com/pulsehub/api/repository/UserRepository.java` | `users` MongoRepository |
| `apps/api-java/src/main/java/com/pulsehub/api/security/JwtTokenProvider.java` | 纯 JDK HS256 JWT 签发与验签 |
| `apps/api-java/src/main/java/com/pulsehub/api/security/AuthInterceptor.java` | Bearer JWT 拦截与 `@RequireAuth` RBAC 校验（当前纯无状态） |
| `apps/api-java/src/main/java/com/pulsehub/api/security/AuthenticatedUser.java` | JWT 解析出的不可变用户主体 record |
| `apps/api-java/src/main/java/com/pulsehub/api/security/AuthContext.java` | 请求级主体存取与 `X-Forwarded-For` 客户端 IP 提取 |
| `apps/api-java/src/main/java/com/pulsehub/api/security/PasswordHasher.java` | PBKDF2-HMAC-SHA256 密码哈希与常量时间校验 |
| `apps/api-java/src/main/java/com/pulsehub/api/security/BootstrapAdminInitializer.java` | 启动引导管理员初始化（2 处构造 `UserDocument`） |
| `apps/api-java/src/main/java/com/pulsehub/api/common/ErrorCode.java` | 统一错误码枚举与 HTTP 状态映射 |
| `apps/api-java/src/main/java/com/pulsehub/api/common/GlobalExceptionHandler.java` | 全局异常转 `ApiResponse` |
| `apps/api-java/src/main/java/com/pulsehub/api/config/PulseHubProperties.java` | `pulsehub.*` 强类型 record 配置 |
| `apps/api-java/src/main/java/com/pulsehub/api/config/WebConfig.java` | 拦截器注册 (`/api/**`) 与 CORS 配置 |
| `apps/api-java/src/main/java/com/pulsehub/api/config/MongoIndexInitializer.java` | 启动幂等索引初始化 |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/MailSender.java` | 邮件发送抽象接口 |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/DevLogMailSender.java` | 无 SMTP 时的脱敏日志回退实现 |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/SmtpMailSender.java` | 纯 JDK Socket SMTP 实现（仅 465 走隐式 SSL，无 STARTTLS） |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/MailConfiguration.java` | 基于 `SMTP_HOST` 的 `MailSender` 自动装配 |
| `apps/api-java/src/main/java/com/pulsehub/api/notification/WebhookClient.java` | 纯 JDK `java.net.http.HttpClient` 外呼参考实现 |
| `apps/api-java/src/main/java/com/pulsehub/api/ratelimit/SlidingWindowRateLimiter.java` | Redis ZSET Lua 滑动窗口限流 + 内存回退 |
| `apps/api-java/src/main/java/com/pulsehub/api/ratelimit/RateLimitPolicies.java` | 预定义限流策略常量 |
| `apps/api-java/src/main/java/com/pulsehub/api/quota/QuotaService.java` | 原子每日配额扣减与 `getTodayQuotas` / `getRadarLimit` 查询 |
| `apps/api-java/src/main/java/com/pulsehub/api/quota/QuotaMetric.java` | 6 项配额指标枚举 |
| `apps/api-java/src/test/java/com/pulsehub/api/api/AuthAndAdminControllerTest.java` | Auth/Admin/Event `@WebMvcTest` 切片测试 |
| `apps/api-java/src/test/java/com/pulsehub/api/security/SecurityPrimitivesTest.java` | 安全原语离线单测 |
| `apps/api-java/src/test/java/com/pulsehub/api/quota/QuotaAndRateLimitTest.java` | 配额与限流离线单测 |
| `apps/web/src/types/auth.ts` | 前端认证/配额 TypeScript 类型 |
| `apps/web/src/services/api.ts` | 统一 fetch 封装、Bearer 注入、401 登出回调与错误文案映射 |
| `apps/web/src/services/auth.ts` | `/api/v1/auth/*` 前端请求函数 |
| `apps/web/src/stores/auth.ts` | Pinia 认证、配额、RSS 与跨标签页同步状态管理 |
| `apps/web/src/views/LoginView.vue` | 登录/注册页面（2-tab） |
| `apps/web/src/router/index.ts` | Vue Router 路由表与 `requiresAuth` / `requiresAdmin` 守卫 |
| `apps/web/src/App.vue` | 桌面左 Rail + 移动顶栏 + 双账号弹出菜单 |
| `apps/web/src/main.ts` | 应用启动 `registerUnauthorizedRedirect` 与静默 `hydrate` |
| `contracts/openapi-skeleton.yaml` | OpenAPI 3.0.3 契约（当前 v1.2.0） |
| `contracts/mongodb-schema.md` | MongoDB 7.0 契约（当前 v0.6） |

---

## 6. Relevant `.trellis/spec/` Files (Candidate List)

- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/backend/logging-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/directory-structure.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/frontend/state-management.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/frontend/quality-guidelines.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`
- `.trellis/spec/guides/code-reuse-thinking-guide.md`

---

## 7. Caveats / Open Questions

1. **老用户文档向后兼容（`users` 存量记录）**：MongoDB 中既有用户（含 `BootstrapAdminInitializer` 创建的管理员）缺少 `email_verified` 与 `token_version` 字段，反序列化到 Java `record` 时会为 `null`（若用包装类型 `Boolean`/`Long`）或默认值；必须明确约定：缺省 `token_version` 视为 `1`（或 `0`），存量老账号缺省 `email_verified` 视为 `true` 以防锁死既有账号，且 `BootstrapAdminInitializer` 创建/维护管理员时强制 `email_verified=true`。
2. **`AuthInterceptor` 切片测试解耦**：3 个 `@WebMvcTest` 直接 `@Import(AuthInterceptor.class)` 且无 Mongo/Redis Bean；`token_version` 校验组件须通过 `ObjectProvider` 注入（与 `JwtTokenProvider` 保持一致），并在 `AuthAndAdminControllerTest` 增补显式吊销拦截测试。
3. **前端 `api.ts` 401 自动踢出陷阱**：`sendEnvelopeRequest` 对所有携带 Bearer Token 且返回 `401 / 40101` 的响应都会触发 `onUnauthorized()` 清空会话；因此 `POST /api/v1/auth/change-password` 遇到“当前密码不正确”时**切勿返回 `40101`**，应返回 `400 / 40001`（如 `current password is incorrect`），避免用户输入手误直接被登出。
4. **Java Record 构造器兼容面**：修改 `UserDocument`（6 处构造）、`AuthenticatedUser`（13 处构造）、`UserProfileResponse`（3 处构造）、`PulseHubProperties`（7 处构造）时，为 record 增加向后兼容重载构造器可显著降低既有测试改动噪音。
5. **`SmtpMailSender` 仅支持 465 隐式 SSL**：当前未实现 587 端口 `STARTTLS`；若生产 SMTP 需用 587 端口，应评估是否顺带补齐 `STARTTLS` 升级或在配置文档明确注明使用 465 SSL。
6. **`DevLogMailSender` 脱敏原则**：`DevLogMailSender` 设计为不打印邮件明文正文；开发态 OTP 预览 (`dev_code_preview`) 应严格受限于 `env == dev`（且未配置 SMTP 或显式开关开启）通过响应字段返回，绝不在生产环境开启或写入生产日志。
7. **`contracts/openapi-skeleton.yaml` 存量枚举修复**：`QuotaItem.metric` 漏掉了 `ai_qa` 与 `radar_digests`，升级 v1.3.0 时建议一并补全。

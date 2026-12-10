# Technical Design — Slice 7: Auth Hardening, Email Verification & Account Center

## 1. Architecture Overview

Slice 7 hardens the Java Control Plane (`apps/api-java`) and Vue 3 SPA (`apps/web`) while keeping `apps/worker-py` untouched and preserving zero new Maven/npm dependencies.

```
Browser (/login, /account)
   │  GET  /api/v1/auth/config
   │  POST /api/v1/auth/email-code/send  ──► TurnstileVerifier (optional) + RateLimiter
   │                                     ──► AuthOtpService (Redis + local TTL fallback)
   │                                     ──► MailSender (SmtpMailSender SSL/STARTTLS | DevLogMailSender)
   │  POST /api/v1/auth/register         ──► verify OTP + create user (email_verified=true, tv=1) + issue JWT(jti, tv)
   │  POST /api/v1/auth/login            ──► TurnstileVerifier + RateLimiter + issue JWT(jti, tv)
   │  POST /api/v1/auth/password/reset   ──► verify OTP + update hash + tv++ + invalidate cache
   │  POST /api/v1/auth/password/change  ──► verify old pw (40001 on mismatch) + update hash + tv++ + issue fresh JWT
   │  POST /api/v1/auth/logout           ──► revoke jti (single) OR tv++ (all_devices=true)
   │  PATCH /api/v1/auth/profile         ──► update display_name
   ▼
AuthInterceptor (ObjectProvider<AuthSessionService>)
   ├─ Verify HS256 signature & exp (JwtTokenProvider)
   ├─ Check jti denylist (pulse:auth:revoked_jti:{jti})
   └─ Check token_version >= current user tv (Redis cache pulse:auth:tv:{userId} -> Mongo fallback)
```

---

## 2. Data Model & Contracts

### 2.1 MongoDB `users` (`contracts/mongodb-schema.md` v0.7)

Add 3 fields to `users` (`UserDocument`):
- `email_verified` (`Boolean`, default `true` when null on legacy docs; `true` for newly OTP-verified registrations and bootstrap admin)
- `token_version` (`Long`, default `1L` when null/<=0 on legacy docs; incremented atomically on password change, password reset, and logout `all_devices=true`)
- `password_updated_at` (`Instant`, nullable)

Keep backward-compatible 14-arg constructor on `UserDocument` delegating to the 17-arg canonical constructor with `(true, 1L, null)` so existing tests compile unchanged. Provide helper methods `effectiveEmailVerified()` and `effectiveTokenVersion()`.

### 2.2 Redis Keys (`StringRedisTemplate` + in-memory fallback)

| Key Pattern | Value | TTL | Purpose |
| :--- | :--- | :--- | :--- |
| `pulse:auth:otp:{purpose}:{email}` | JSON `{code_hash, attempts}` | `600s` (configurable) | Store PBKDF2/SHA-256 salted OTP hash + failed attempt count (max 5) |
| `pulse:auth:otp_cd:{purpose}:{email}` | `"1"` | `60s` (configurable) | Enforce per-email per-purpose send cooldown |
| `pulse:auth:revoked_jti:{jti}` | `"1"` | remaining JWT TTL (min `60s`) | Single-device logout denylist |
| `pulse:auth:tv:{user_id}` | `"{token_version}"` | `300s` | Fast token_version lookup (Mongo fallback on miss/error) |

### 2.3 JWT Claims (`JwtTokenProvider`)

Payload claims:
- Existing: `sub`, `email`, `role`, `plan_tier`, `iat`, `exp`
- Added:
  - `jti`: 16-byte random hex ID (`UUID`/SecureRandom)
  - `tv`: integer `token_version` (legacy tokens without `tv` parse as `1L`)

`AuthenticatedUser` adds `long tokenVersion`, `String tokenId`, `Instant expiresAt` (keeping 4-arg compatible constructor `(userId, email, role, planTier)` -> `(..., 1L, "", null)`).

### 2.4 REST API Endpoints (`contracts/openapi-skeleton.yaml` v1.3.0)

| Method & Path | Auth | Request Body | Response `data` | Key Errors |
| :--- | :--- | :--- | :--- | :--- |
| `GET /api/v1/auth/config` | Public | — | `{turnstile_enabled, turnstile_site_key, dev_code_preview_enabled, otp_cooldown_seconds, otp_ttl_seconds}` | — |
| `POST /api/v1/auth/email-code/send` | Public | `{email, purpose, turnstile_token?}` | `{sent, purpose, cooldown_seconds, expires_in_seconds, delivery_mode, dev_preview_code?}` | `40001` (bad email/purpose/turnstile/already registered on `register`), `42901` (cooldown / IP / email rate limit) |
| `POST /api/v1/auth/register` | Public | `{email, password, display_name?, email_code, turnstile_token?}` | `AuthTokenPayload` | `40001` (invalid/expired OTP, duplicate email, invalid turnstile), `42901` |
| `POST /api/v1/auth/login` | Public | `{email, password, turnstile_token?}` | `AuthTokenPayload` | `40001` (invalid turnstile), `40101` (bad creds), `42901` |
| `POST /api/v1/auth/password/reset` | Public | `{email, email_code, new_password, turnstile_token?}` | `{reset: true}` | `40001` (invalid/expired OTP, weak password, user not found), `42901` |
| `POST /api/v1/auth/password/change` | `@RequireAuth` | `{current_password, new_password}` | `AuthTokenPayload` (fresh token with new `tv`) | `40001` (wrong current password or same/weak new password — **never 40101**), `42901` |
| `POST /api/v1/auth/logout` | `@RequireAuth` | `{all_devices?: boolean}` (optional body) | `{logged_out: true, all_devices: boolean}` | `40101` |
| `PATCH /api/v1/auth/profile` | `@RequireAuth` | `{display_name}` | `UserProfile` | `40001`, `42901` |

`UserProfile` adds `email_verified: boolean`.
`QuotaItem.metric` enum updated to `[radar_matches, webhook_pushes, exports, api_requests, ai_qa, radar_digests]`.

---

## 3. Configuration & Mail Details

### 3.1 `PulseHubProperties` & `application.yml`

Add nested `AuthProperties` under `pulsehub.auth`:
- `otp-ttl-seconds`: `${PULSEHUB_AUTH_OTP_TTL_SECONDS:600}`
- `otp-cooldown-seconds`: `${PULSEHUB_AUTH_OTP_COOLDOWN_SECONDS:60}`
- `otp-max-attempts`: `${PULSEHUB_AUTH_OTP_MAX_ATTEMPTS:5}`
- `dev-code-preview`: `${PULSEHUB_DEV_EXPOSE_AUTH_CODE:true}`
- `turnstile-site-key`: `${PULSEHUB_TURNSTILE_SITE_KEY:}`
- `turnstile-secret-key`: `${PULSEHUB_TURNSTILE_SECRET_KEY:}`

Keep 10-arg compatible constructor on `PulseHubProperties` defaulting `auth` to safe defaults so existing tests are unaffected.

### 3.2 Dev Preview Code Strict Gate

`isDevCodePreviewActive()` returns `true` **only when all 3 hold**:
1. `"dev".equalsIgnoreCase(properties.env())`
2. `properties.smtp().host() == null || properties.smtp().host().isBlank()`
3. `properties.auth().devCodePreview()` is `true`

Otherwise `dev_preview_code` is strictly `null`.

### 3.3 `SmtpMailSender` STARTTLS Support

In `SmtpMailSender.send(...)`:
- Port `465`: implicit TLS via `SSLSocketFactory` (existing behavior).
- Non-`465` (e.g. `587`): connect plain TCP, issue `EHLO`, if server capabilities advertise `STARTTLS`, send `STARTTLS` -> expect `220` -> upgrade socket via `SSLSocketFactory.createSocket(plainSocket, host, port, true)` -> re-send `EHLO` -> `AUTH LOGIN` -> `MAIL FROM` / `RCPT TO` / `DATA`.

### 3.4 `AuthSessionService` & `AuthInterceptor`

- `AuthInterceptor` injects `ObjectProvider<AuthSessionService>` alongside `ObjectProvider<JwtTokenProvider>`.
- When `AuthSessionService` bean is present:
  1. Reject if `jti` is in revoked set (`pulse:auth:revoked_jti:{jti}`).
  2. Resolve current user `token_version` from Redis cache (`pulse:auth:tv:{userId}`), falling back to Mongo `userRepository.findByUserId(userId)` (rejecting if user is missing or `status != "active"`).
  3. Reject if `user.tokenVersion() < currentTokenVersion`.
- On invalid session: treat token as unauthenticated (throw `40101` on `@RequireAuth`, ignore on public routes).
- On logout (`all_devices=false`): store `jti` in Redis denylist with remaining TTL (+ in-memory fallback map).
- On logout (`all_devices=true`), `changePassword`, or `resetPassword`: increment `token_version` in MongoDB, write new `token_version` to Redis cache (`pulse:auth:tv:{userId}`), and update in-memory fallback.

---

## 4. Rate Limiting & Security Invariants

New policies in `RateLimitPolicies`:
- `AUTH_OTP_SEND_IP`: 15 req / 10 min per client IP
- `AUTH_OTP_SEND_EMAIL`: 5 req / 10 min per `(purpose, email)`
- `AUTH_PASSWORD_RESET`: 10 req / 10 min per `clientIp:email`
- `AUTH_PASSWORD_CHANGE`: 10 req / 10 min per `userId`
- `AUTH_PROFILE_UPDATE`: 20 req / 10 min per `userId`

Security invariants:
- `POST /email-code/send` with `purpose="register"` checks if email already exists -> returns `40001` (`"email already registered"`) so user gets immediate feedback in register UI without wasting mail quota.
- `POST /email-code/send` with `purpose="reset_password"` checks user exists & active -> returns `40001` if account does not exist (clear UX for demo/admin use; rate-limited by IP + email).
- OTP codes are stored as salted SHA-256 hashes, compared in constant time, invalidated immediately after 5 failed checks or 1 successful consumption.
- Password policy: min 8 chars, max 72 chars (consistent with existing `RegisterRequest`), and `change-password` rejects `new_password.equals(current_password)` with `40001`.

---

## 5. Frontend Design (`apps/web`)

1. **`services/auth.ts` & `types/auth.ts`**:
   - Add typed requests/responses for `fetchAuthConfig`, `sendEmailCode`, `resetPassword`, `changePassword`, `logoutAccount`, `updateProfile`.
   - Update `RegisterRequest` with `email_code` and optional `turnstile_token`; `LoginRequest` with optional `turnstile_token`; `UserProfile` with `email_verified`.
2. **`stores/auth.ts`**:
   - `logout(allDevices = false)` becomes `async`: calls `logoutAccount({ all_devices: allDevices })` in `try/finally`, always clearing local session state even if network/token already expired.
   - Add `updateDisplayName(displayName)` and `changePassword(payload)` (which updates token + user on success).
3. **`views/LoginView.vue`**:
   - 3-mode selector: **登录 (`login`) / 注册 (`register`) / 忘记密码 (`reset`)** (synced with `?mode=...`, plus "忘记密码？" shortcut link on login tab).
   - Register & Reset forms include 6-digit `email_code` input + inline "发送验证码 / 60s 后重发" button.
   - When `sendEmailCode` returns `dev_preview_code`, render a clean light-surface demo banner with the code and a **"一键填入"** button.
   - If `GET /api/v1/auth/config` reports `turnstile_enabled: true` and `turnstile_site_key`, dynamically mount Cloudflare Turnstile widget and pass `turnstile_token`.
4. **`views/AccountView.vue` (`/account`, `meta: { requiresAuth: true }`)**:
   - Quiet Editorial light/dark design consistent with existing views (`min-w-0`, clean cards, no harsh dark-only surfaces):
     - **Profile Card**: avatar badge, email + "邮箱已验证" badge, role & plan tier pill (`Beta 免费版` / `Pro`), display-name inline edit + save.
     - **Quota Usage Card**: radar usage (`radarCount / radarLimit`) + all 6 daily quota metrics from `authStore.quotas` with localized Chinese labels, progress bars, and UTC reset note.
     - **Password & Session Security Card**: Change-password form (current password, new password, confirm password — stays logged in on wrong current password!) + "退出当前设备" & "一键下线全部设备" buttons.
     - **Personal RSS Card**: copyable `rssUrl` + "重置 RSS 链接" button.
5. **`router/index.ts` & `App.vue`**:
   - Register `/account` route (`requiresAuth: true`).
   - Add "账户与配额" link in both desktop left-rail user menu and mobile top-bar user menu in `App.vue`; update logout click handlers to `await authStore.logout()`.

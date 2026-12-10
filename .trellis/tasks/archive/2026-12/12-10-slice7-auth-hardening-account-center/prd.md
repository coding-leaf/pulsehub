# PRD — Slice 7: Auth Hardening, Email Verification & Account Center

## 1. Goal

Upgrade PulseHub's authentication and account experience to production-grade SaaS security standards while keeping local demo / coursework presentation effortless:
- Require verified 6-digit email OTP before completing registration (with 60s cooldown and brute-force lockout).
- Add email-based Forgot / Reset Password and authenticated Change Password flows.
- Upgrade stateless JWT sessions with per-token revocation (`jti` denylist on logout) and `token_version` global revocation (all-device logout & automatic revocation on password change/reset).
- Add IP + email sliding-window anti-abuse rate limiting and optional Cloudflare Turnstile verification (auto-bypassed when unconfigured locally).
- Upgrade `SmtpMailSender` to support standard `STARTTLS` (port 587) alongside implicit SSL (port 465), and provide a strictly `dev`-only OTP preview fallback when SMTP is not configured so local demonstrations run smoothly without reading terminal logs.
- Add a dedicated `/account` User Profile, Quota & Session Center in `apps/web`.

## 2. In Scope

1. **Contracts (`v1.3.0` / Mongo `v0.7`)**:
   - Extend `users` schema with `email_verified`, `token_version`, and `password_updated_at` (backward-compatible defaults for existing documents: `email_verified=true`, `token_version=1`).
   - Add OpenAPI routes: `GET /api/v1/auth/config`, `POST /api/v1/auth/email-code/send`, `POST /api/v1/auth/password/reset`, `POST /api/v1/auth/password/change`, `POST /api/v1/auth/logout`, `PATCH /api/v1/auth/profile`.
   - Extend `RegisterRequest` (`email_code`, optional `turnstile_token`), `LoginRequest` (optional `turnstile_token`), `UserProfile` (`email_verified`), and align `QuotaItem.metric` enum with existing `ai_qa` and `radar_digests`.
2. **Backend (`apps/api-java`)**:
   - `AuthOtpService` (Redis `StringRedisTemplate` + in-memory TTL fallback) for 6-digit OTP generation, 60s cooldown, 10m TTL, max 5 failed attempts, and single-use consumption.
   - `AuthSessionService` (`jti` single-session revocation + `token_version` cache/Mongo validation) wired into `AuthInterceptor` via `ObjectProvider` to preserve `@WebMvcTest` isolation.
   - `TurnstileVerifier` (pure JDK `HttpClient`, enabled only when `PULSEHUB_TURNSTILE_SECRET_KEY` is configured).
   - `SmtpMailSender` `STARTTLS` support (port 587) + strict `dev`-only `dev_preview_code` gate (`env == "dev"` + no `SMTP_HOST` + `dev-code-preview=true`).
   - `AuthController` / `AuthService` endpoints + `RateLimitPolicies` expansion + comprehensive offline JUnit 5 tests (`AuthServiceTest`, `AuthAndAdminControllerTest`, `SecurityPrimitivesTest`).
3. **Frontend (`apps/web`)**:
   - Upgrade `LoginView.vue` with 3 modes (`login` / `register` / `reset`), 6-digit OTP input with 60s resend countdown, local demo OTP preview banner with one-click fill (when `dev_preview_code` is returned), and optional Cloudflare Turnstile widget.
   - Upgrade `stores/auth.ts` (`logout(allDevices?)`, `updateProfile`, `changePassword`) and `services/auth.ts` / `types/auth.ts`.
   - Add `/account` view (`AccountView.vue`) with profile & display-name editing, today's quota progress bars, password change, session logout / logout-all-devices, and personal RSS token management.
   - Add `/account` entry in both desktop left-rail and mobile top-bar user menus in `App.vue`.

## 3. Out of Scope

- Third-party OAuth2 login (GitHub / Google / WeChat).
- Payment gateway / Stripe subscription billing & pricing page.
- `/admin` tenant user management table (ban/unban, manual plan switching).
- Self-deletion / GDPR data export workflow.
- Changes to `apps/worker-py` (Python Worker does not participate in user auth).

## 4. Key Decisions

- **Registration Flow**: Send 6-digit email OTP first; `POST /api/v1/auth/register` validates `email_code` before creating the account (prevents unverified spam accounts).
- **Mail Delivery & Local Demo Mode**: Standard zero-dependency SMTP (`465` implicit SSL + `587` STARTTLS) compatible with Resend / Brevo / Aliyun DM / QQ / 163. When `PULSEHUB_ENV=dev` and `SMTP_HOST` is blank and `dev-code-preview=true`, `/email-code/send` returns `dev_preview_code` so local coursework demos can one-click fill the OTP; production or configured-SMTP mode strictly returns `null`.
- **Change-Password Error Code**: Wrong current password on authenticated `POST /api/v1/auth/password/change` returns HTTP `400 / 40001` (never `401 / 40101`) so `apps/web/src/services/api.ts` does not misclassify it as session expiration and forcibly kick the user out.
- **Backward Compatibility**: Existing `users` documents without `email_verified` or `token_version` default to `email_verified=true` and `token_version=1`. Existing `UserDocument`, `AuthenticatedUser`, and `PulseHubProperties` retain backward-compatible overloaded constructors.

## 5. Acceptance Criteria

1. Registering without a valid 6-digit `email_code` fails with `40001`; sending OTP enforces 60s cooldown (`42901`) and invalidates the code after 5 wrong guesses; valid OTP completes registration with `email_verified=true`.
2. Forgot-password flow sends `reset_password` OTP, resets password, increments `token_version`, and immediately invalidates previously issued JWTs (`40101`).
3. Authenticated `change-password` rejects wrong current password with `40001` (without logging user out), and on success increments `token_version`, returns a fresh access token, and invalidates old tokens from other sessions.
4. `POST /api/v1/auth/logout` revokes the current token's `jti` immediately (`40101` on reuse); `all_devices=true` increments `token_version` and invalidates all active tokens for that user.
5. `dev_preview_code` is returned only when `env == "dev"` and `SMTP_HOST` is empty; when `env != "dev"` or `SMTP_HOST` is configured, `dev_preview_code` is always `null`.
6. Optional Cloudflare Turnstile verifier is bypassed when secret key is empty and rejects invalid tokens with `40001` when configured.
7. `/account` displays user profile, email-verified badge, plan tier, all 6 today's quota usage bars + radar count/limit, display-name editing, change-password form, logout / logout-all-devices actions, and RSS token copy/rotate.
8. All project offline quality gates pass (`docker compose config`, OpenAPI YAML parse, `mvn test`, `pytest`, `cli health`, `pnpm type-check`, `pnpm build`) plus live local HTTP verification.

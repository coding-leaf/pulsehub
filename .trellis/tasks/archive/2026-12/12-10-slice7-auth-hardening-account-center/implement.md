# Implementation Plan — Slice 7

## Stage A — Contracts Freeze (Main Session)
1. Update `contracts/mongodb-schema.md` (`v0.7`): add `email_verified`, `token_version`, `password_updated_at` to `users` with backward-compatibility notes.
2. Update `contracts/openapi-skeleton.yaml` (`1.3.0`): add `/api/v1/auth/{config,email-code/send,password/reset,password/change,logout,profile}`, update `RegisterRequest`, `LoginRequest`, `UserProfile`, and `QuotaItem.metric` enum.
3. Update `contracts/README.md` version summary and validate YAML with `yaml.safe_load`.

## Stage B — Parallel Implementation (Backend + Frontend, strictly disjoint directories)

1. **Backend Worker (`s7-api-java`, `apps/api-java/**` only)**:
   - Update `PulseHubProperties`, `application.yml`, `.env.example` (if untouched by other worker — keep `.env.example` in main session or Stage A), `UserDocument`, `AuthenticatedUser`, `BootstrapAdminInitializer`, `JwtTokenProvider`, `RateLimitPolicies`, `SmtpMailSender` (add 587 STARTTLS).
   - Add `AuthOtpService`, `AuthSessionService`, `TurnstileVerifier`, and new Auth DTOs (`AuthConfigResponse`, `SendEmailCodeRequest`, `SendEmailCodeResponse`, `ResetPasswordRequest`, `ChangePasswordRequest`, `LogoutRequest`, `LogoutResponse`, `UpdateProfileRequest`).
   - Wire `ObjectProvider<AuthSessionService>` into `AuthInterceptor`.
   - Upgrade `AuthService` and `AuthController` with all 6 new endpoints + OTP-gated `register` + Turnstile-enabled `login`.
   - Add `AuthServiceTest`, expand `AuthAndAdminControllerTest` and `SecurityPrimitivesTest`, and verify `mvn -f apps/api-java/pom.xml test` passes.

2. **Frontend Worker (`s7-web-vue`, `apps/web/**` only)**:
   - Update `src/types/auth.ts`, `src/services/auth.ts`, `src/stores/auth.ts`.
   - Upgrade `src/views/LoginView.vue` (login/register/reset modes, 6-digit OTP + 60s countdown, `dev_preview_code` one-click fill banner, optional Turnstile widget).
   - Create `src/views/AccountView.vue` (profile edit, 6-metric quota progress bars + radar limit, change password, single/all-device logout, personal RSS management).
   - Update `src/router/index.ts` (`/account`) and `src/App.vue` (desktop + mobile user menus + async logout).
   - Verify `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build` pass.

## Stage C — Independent Review, Offline Gates & Live HTTP Verification
1. Dispatch `trellis-check` (`inherit` model) to audit contracts, Java, and Vue consistency, edge cases (40001 on wrong old password, dev_preview_code gate, token_version/jti revocation, backward compatibility), fix any findings, and run all 7 offline quality gates.
2. Restart local Java API (`:8080`) with new code and run live HTTP verification script covering:
   - `GET /api/v1/auth/config`
   - Send register OTP -> receive `dev_preview_code` -> cooldown 42901 -> register -> verify `email_verified=true`
   - `PATCH /api/v1/auth/profile` -> display name updated
   - `POST /api/v1/auth/password/change` wrong old pw -> `40001` & token stays valid; valid change -> new token works, old token returns `40101`
   - `POST /api/v1/auth/logout` -> current token returns `40101`
   - Forgot password OTP -> `POST /api/v1/auth/password/reset` -> login with new password succeeds -> cleanup temp user.
3. Update `.trellis/spec/` via `trellis-update-spec`, confirm batched commits, and archive via `/trellis-finish-work`.

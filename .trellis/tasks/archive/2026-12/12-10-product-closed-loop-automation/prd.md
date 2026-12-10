# PRD — Slice 10: Product Closed-Loop Automation, QA History, Scheduled Digests & Onboarding

## 1. Goal

Close the final 4 product & operational loops so PulseHub runs as an autonomous, cohesive, demo-ready SaaS:
1. **Autonomous Background Crawl & Match Loop**: Verify and run `pulsehub_worker` `run-scheduler` alongside `consume` so new articles are ingested, clustered, safety-screened, and matched to user radars automatically.
2. **Persistent Per-Scope AI Q&A History**: Expose `GET /api/v1/qa/history` backed by existing `qa_logs` and surface recent questions/answers per scope inside `QaAskPanel.vue` so refreshing or switching pages never loses Q&A work.
3. **Scheduled Daily Radar Digests & Self-Service Notification Retry**:
   - Add per-radar daily scheduled digest settings (`digest_schedule_enabled`, `digest_schedule_time`, default `08:00` `Asia/Shanghai`) + Java scheduler + one-click "推送简报到通知渠道" trigger for live demos.
   - Surface failed external channel deliveries in `/notifications` (`channel_scope=external` / `all`) with a safe, rate-limited `POST /api/v1/notifications/{deliveryId}/retry` self-service retry button.
4. **Onboarding & Documentation Alignment**:
   - Add a clean, dismissible 3-step onboarding card at the top of `PlazaView.vue`.
   - Rewrite `README.md` from outdated Phase 0 notes to accurately document PulseHub's full Slice 1–10 architecture, features, local/prod runbooks (`consume` + `run-scheduler`), and quality gates.

## 2. In Scope

1. **Contracts (`1.4.0` / Mongo `v0.8`)**:
   - `contracts/openapi-skeleton.yaml`: add `GET /api/v1/qa/history`, `POST /api/v1/radars/{radar_id}/digest/deliver`, `POST /api/v1/notifications/{delivery_id}/retry`; add `digest_schedule_enabled`, `digest_schedule_time`, `last_scheduled_digest_day` to Radar schemas; add `channel_scope`/`status` query params & `channel_type`/`attempt_count`/`error_message` fields to Notification schemas.
   - `contracts/mongodb-schema.md`: document `radar_rules` schedule fields and `delivery_logs.channel_config_id` + `"retrying"` status.
2. **Backend (`apps/api-java`)**:
   - `QaLogRepository` + `QaService.listHistory` + `QaController.history`.
   - `RadarRuleDocument` schedule fields (with backward-compatible constructor), `RadarWorkspaceService` schedule support + `deliverDigestToChannels`, `RadarDigestSchedulerService` (`@Scheduled` polling due radars in `Asia/Shanghai`).
   - `DeliveryLogDocument.channelConfigId`, `NotificationInboxService` `channel_scope`/`status` filtering (keeping unread count strictly `in_app`) + `retryFailedDelivery` (ownership, `status=="failed"`, `attempt_count < 3`, atomic CAS `"failed"->"retrying"`, fail-closed `safety_status=="passed"` re-check, `RateLimitPolicies.NOTIFICATION_RETRY`).
   - Full offline JUnit 5 tests (`QaServiceTest`, `RadarWorkspaceServiceTest`, `NotificationAndDeliveryTest`, `AuthAndAdminControllerTest`, `RadarAndNotificationControllerTest`).
3. **Frontend (`apps/web`)**:
   - `QaAskPanel.vue`: load & display recent 10 questions for the active `(scopeType, scopeId)` when logged in; click any item to restore its full answer, key points, and `SourceChipStrip`.
   - `RadarWorkspaceView.vue`: toggle & time input for daily scheduled digest + one-click "推送简报到通知渠道" demo action.
   - `NotificationsView.vue`: filter tab (`站内收件箱` | `外部推送异常`) + failure reason, attempt badge, and "重新发送" button.
   - `PlazaView.vue`: dismissible 3-step onboarding guide card (`localStorage`-persisted).
4. **Docs & Local Runtime**:
   - Rewrite `README.md` for Slice 1–10.
   - Start `run-scheduler` daemon alongside `consume` and verify live end-to-end.

## 3. Out of Scope

- Custom multi-day cron expressions (weekly/monthly) beyond daily `HH:mm` schedule.
- Stripe/payment billing or OAuth2 social login.

## 4. Acceptance Criteria

1. `GET /api/v1/qa/history` returns the authenticated user's recent Q&A logs filtered by `(scope_type, scope_id)` and `QaAskPanel.vue` restores them across page reloads.
2. Radars can enable daily scheduled digests (default `08:00` Beijing time), `RadarDigestSchedulerService` generates & delivers due digests to enabled external channels idempotently, and `POST /api/v1/radars/{id}/digest/deliver` delivers immediately for live demos.
3. Failed external channel deliveries appear in `/notifications` (`channel_scope=external`), and `POST /api/v1/notifications/{deliveryId}/retry` safely retries them (ownership, CAS lock, max 3 attempts, fail-closed `passed` check, rate limit) without touching `in_app` unread counts.
4. `PlazaView.vue` shows a dismissible 3-step onboarding card; `README.md` accurately reflects the current system.
5. All 7 offline quality gates pass + live local HTTP verification + `run-scheduler` daemon verified running.

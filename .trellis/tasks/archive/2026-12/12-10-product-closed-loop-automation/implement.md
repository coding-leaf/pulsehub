# Implementation Plan — Slice 10

## Stage A — 3-Way Parallel Swarm Implementation (Strictly Disjoint Directories)

1. **`s10-contracts`** (ONLY `contracts/**` and `README.md`):
   - Upgrade `contracts/mongodb-schema.md` (`v0.8`): add `radar_rules` schedule fields (`digest_schedule_enabled`, `digest_schedule_time`, `last_scheduled_digest_day`) + `delivery_logs.channel_config_id` & `"retrying"` status.
   - Upgrade `contracts/openapi-skeleton.yaml` (`1.4.0`): add `GET /api/v1/qa/history`, `POST /api/v1/radars/{radar_id}/digest/deliver`, `POST /api/v1/notifications/{delivery_id}/retry`; update Radar & Notification DTOs.
   - Update `contracts/README.md` (`1.4.0` / `v0.8`) and rewrite root `README.md` to match Slice 1–10 reality.
   - Validate OpenAPI YAML via `yaml.safe_load`.

2. **`s10-api-java`** (ONLY `apps/api-java/**`):
   - **QA History**: add `QaLogRepository`, `QaService.listHistory`, `QaController.history`.
   - **Scheduled Radar Digests**: extend `RadarRuleDocument` (with backward-compatible constructor), `RadarUpsertRequest`, `RadarPatchRequest`, `RadarResponse`, `RadarService`, `RadarWorkspaceService.deliverDigestToChannels`, `RadarController.deliverDigest`, and `RadarDigestSchedulerService` (`@Scheduled`, `Asia/Shanghai`).
   - **Failed Delivery Visibility & Retry**: extend `DeliveryLogDocument` (`channelConfigId`), `RadarMatchDeliveryService` (store `channelConfigId` + extract shared channel-send helper if clean), `NotificationItemResponse`, `NotificationInboxService` (`channel_scope` / `status` filter + `retryFailedDelivery` with atomic CAS, max 3 attempts, rate limit, fail-closed `passed` check), `NotificationController`, `RateLimitPolicies.NOTIFICATION_RETRY`.
   - Add/update offline JUnit 5 tests (`QaServiceTest`, `RadarWorkspaceServiceTest`, `NotificationAndDeliveryTest`, `AuthAndAdminControllerTest`, `RadarAndNotificationControllerTest`) and pass `mvn -f apps/api-java/pom.xml test`.

3. **`s10-web-vue`** (ONLY `apps/web/**`):
   - **QA History**: add `fetchQaHistory` in `src/services/qa.ts` and recent-questions selector inside `src/components/QaAskPanel.vue`.
   - **Scheduled Digests**: update `src/types/radars.ts` & `src/services/radars.ts`; add daily schedule toggle/time picker & "推送简报到通知渠道" demo button in `src/views/RadarWorkspaceView.vue` (and schedule indicator in `RadarsView.vue` if helpful).
   - **Failed Notification Retry**: update `src/types/notifications.ts` & `src/services/notifications.ts`; add `站内收件箱 | 外部推送异常` filter tabs, failure details, and "重新发送" button in `src/views/NotificationsView.vue`.
   - **Onboarding**: add dismissible 3-step guide card in `src/views/PlazaView.vue` (`localStorage`-persisted).
   - Pass `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build`.

## Stage B — Independent Audit, 7 Offline Gates, Scheduler Startup & Live E2E
1. Dispatch `s10-audit` (read-only verifier) to review contracts, Java, Vue, and `README.md`, fix any issues via authors, and run all 7 offline quality gates.
2. Restart Java API (`:8080`), ensure Python `consume` AND `run-scheduler` (`--interval 300`) daemons are running in background, and run a live HTTP verification script covering:
   - `GET /api/v1/qa/history` returning persisted Q&A logs;
   - `PATCH /api/v1/radars/{id}` enabling `digest_schedule_enabled=true` + `POST /api/v1/radars/{id}/digest/deliver`;
   - `GET /api/v1/notifications?channel_scope=external` & `POST /api/v1/notifications/{id}/retry` (including CAS/ownership/attempt checks).
3. Update `.trellis/spec/`, confirm batched commits, archive task, and push.

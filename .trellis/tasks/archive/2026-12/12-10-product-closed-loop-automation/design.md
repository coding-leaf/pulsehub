# Technical Design — Slice 10: Product Closed-Loop Automation, QA History, Scheduled Digests & Onboarding

## 1. Per-Scope AI Q&A History (`qa_logs`)

- **Repository**: `QaLogRepository extends MongoRepository<QaLogDocument, String>` with:
  - `List<QaLogDocument> findByUserIdAndScopeTypeOrderByCreatedAtDesc(String userId, String scopeType, Pageable pageable)`
  - `List<QaLogDocument> findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(String userId, String scopeType, String scopeId, Pageable pageable)`
- **Service (`QaService.listHistory`)**:
  - Normalize `scopeType` (default `"global"`), validate in `VALID_SCOPES`, clamp `limit` to `[1, 20]` (default `10`).
  - Map each `QaLogDocument` to `QaAskResponse` (propagating `event_id` on citations identically to `ask()`).
- **Controller (`QaController`)**:
  - `GET /api/v1/qa/history` (`@RequireAuth`) with `@RequestParam(defaultValue = "global") scope_type`, `@RequestParam(required = false) scope_id`, `@RequestParam(defaultValue = "10") int limit`.
- **Frontend (`QaAskPanel.vue`)**:
  - Fetch history on mount and whenever `[authStore.isAuthenticated, props.scopeType, props.scopeId]` changes.
  - Display a compact horizontal/collapsible "最近提问" list (up to 10 items) showing question preview + relative time; clicking an item sets `result.value = item` immediately; submitting a new question prepends/refreshes history.

---

## 2. Scheduled Daily Radar Digests

- **Data Model (`RadarRuleDocument`)**:
  - Add 3 fields: `digestScheduleEnabled` (`Boolean`, null -> `false`), `digestScheduleTime` (`String`, `"HH:mm"`, null -> `"08:00"`), `lastScheduledDigestDay` (`String`, `"YYYY-MM-DD"` in `Asia/Shanghai`, nullable).
  - Retain backward-compatible constructor overloads so existing tests compile unchanged.
- **Validation**:
  - `digest_schedule_time` validated against `^([01]\\d|2[0-3]):[0-5]\\d$` when provided (default `"08:00"`).
- **Scheduler (`RadarDigestSchedulerService`)**:
  - `@Scheduled(fixedDelayString = "${pulsehub.digest.poll-delay-ms:60000}")`
  - Query enabled radars with `digest_schedule_enabled == true`.
  - Using `ZoneId.of("Asia/Shanghai")`: `today = LocalDate.now(SHANGHAI).toString()`, `nowTime = LocalTime.now(SHANGHAI).format("HH:mm")`.
  - If `nowTime.compareTo(scheduleTime) >= 0 && !today.equals(radar.lastScheduledDigestDay())`:
    1. Atomically claim `(radar_id, last_scheduled_digest_day != today)` -> set `last_scheduled_digest_day = today` via `MongoTemplate.findAndModify` so multi-instance or overlapping ticks never double-send.
    2. Call `radarWorkspaceService.deliverDigestToChannels(radar, false)` (generates/reuses digest, formats clean Chinese digest summary + top event links, and delivers via `MailSender` / `WebhookClient` to all enabled external channels for `radar.userId()`, recording `delivery_logs` with `idempotency_key = "digest:" + radarId + ":" + today + ":" + channelType + ":" + channelConfigId`).
- **On-Demand Demo Trigger**:
  - `POST /api/v1/radars/{radarId}/digest/deliver` (`@RequireAuth`, rate-limited) calls `deliverDigestToChannels(radar, true)` and returns `{ delivered_channels, skipped_channels, digest }`, enabling immediate 1-click verification in `RadarWorkspaceView.vue`.

---

## 3. Failed External Notification Visibility & Self-Service Retry

- **Model (`DeliveryLogDocument` & `NotificationItemResponse`)**:
  - Add optional `channelConfigId` on `DeliveryLogDocument` (populated by `RadarMatchDeliveryService`; legacy logs fallback-parse the trailing segment of `idempotency_key` `...:{channelType}:{channelConfigId}`).
  - Add `channel_type`, `attempt_count`, `error_message` to `NotificationItemResponse` (retaining backward-compatible constructor).
- **Listing (`GET /api/v1/notifications`)**:
  - Add optional `@RequestParam(defaultValue = "in_app") String channel_scope` (`in_app` | `external` | `all`) and optional `@RequestParam(required = false) String status`.
  - `unreadCount` in response ALWAYS counts strictly `channel_type == "in_app"` and `read_at == null`, preserving existing badge semantics.
- **Retry Endpoint (`POST /api/v1/notifications/{deliveryId}/retry`)**:
  - `@RequireAuth`, rate-limited (`RateLimitPolicies.NOTIFICATION_RETRY`: 15 req / 10 min per user).
  - Verify ownership (`delivery_id` + `user_id`), `!"in_app".equals(channelType)`, `"failed".equals(status)`, `attemptCount < 3`.
  - Atomic CAS via `MongoTemplate.findAndModify`: match `{ delivery_id, user_id, status: "failed", attempt_count: { $lt: 3 } }` -> `$set: { status: "retrying" }, $inc: { attempt_count: 1 }`.
  - Re-verify `EventRepository` `safety_status == "passed"` (Fail-Closed — if blocked/missing, mark `"skipped"` and throw `40303`/`40401`).
  - Resolve `NotificationChannelDocument` (by `channelConfigId` or fallback `idempotency_key` / `userId + channelType`), ensure `enabled == true`, decrypt target via `SecretBox`, send via `MailSender` or `WebhookClient`, and update `DeliveryLogDocument` to `"sent"` (with `sentAt`) or `"failed"` (with localized `errorMessage`).

---

## 4. Plaza Onboarding & `README.md`

- **`PlazaView.vue`**:
  - Dismissible 3-step onboarding card above the channel filter / below hero, persisted in `localStorage.getItem("pulsehub-onboarding-dismissed")`, plus a subtle "使用指引" pill to reopen.
- **`README.md`**:
  - Accurate overview of Slice 1–10 features, 3-tier architecture, local dev startup (`docker compose`, `api-java`, `worker-py consume`, `worker-py run-scheduler`, `apps/web`), production Docker Compose, and 7 quality gates.

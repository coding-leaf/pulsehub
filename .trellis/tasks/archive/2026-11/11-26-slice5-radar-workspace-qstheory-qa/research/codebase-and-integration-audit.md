# Research: Slice 5 Codebase & Integration Audit

- **Query**: Audit PulseHub across Contracts, Java Control Plane, Python Worker, and Vue 3 Web for Slice 5 ("Radar Workspace + Qstheory Source + In-Corpus Cited AI Q&A").
- **Scope**: `contracts/`, `deploy/`, `apps/api-java/`, `apps/worker-py/`, `apps/web/`, `.trellis/spec/`
- **Date**: 2026-11-26

---

## 1. Contracts & Deployment Topology

- **MongoDB (`contracts/mongodb-schema.md`, v0.4)**: 13 collections, strict `snake_case` BSON (`@Field` in Java), Fail-Closed `safety_status: pending|passed|blocked` (`blocked` irreversible), atomic conditional updates on `quota_usage` and `ai_budget_daily`:
  - `sources` (L29): `connector_type` currently `rss | eastmoney_json`; has `circuit_state`, `failure_count`, `circuit_open_until`, `max_items_per_run`.
  - `raw_articles` (L30): `article_id`, `content_clean`, `cover_image_url`, `safety_status`, `channel_key`, `cluster_id`, `qdrant_point_id`, `qdrant_indexed`.
  - `events` (L32): `event_id == cluster_id`, `summary_lead`, `key_metrics`, `source_mosaic`, `timeline`, `citations`, `safety_status`.
  - `radar_rules` (L45): `radar_id`, `user_id`, `name`, `keywords`, `entities`, `semantic_query`, `channel_keys`, `qdrant_point_id`, `min_match_score`, `enabled`, `last_matched_at`. (Missing tracking-origin, last-viewed watermark, and stage-digest fields.)
  - `delivery_logs` (L47): stores per-channel radar matches (`uk_idempotency_key`, `radar_id`, `event_id`, `match_score`, `matched_terms`, `read_at`). Currently lacks a `(user_id, radar_id, channel_type, created_at)` index for per-radar feed queries.
  - `quota_usage` (L48): `metric` enum = `radar_matches | webhook_pushes | exports | api_requests`.
  - `ai_budget_daily` (L49): daily global token & USD circuit breaker (`circuit_open`, `total_tokens`, `total_cost_usd`).
- **Redis Streams (`contracts/redis-streams.md`, v1.0)**: 6 streams (`pulse:summary_requests`, `pulse:summary_completed`, `pulse:dlq`, `pulse:radar_sync`, `pulse:radar_matches`, `pulse:ops_commands`) with unified `StreamEnvelope`, Consumer Groups + `XAUTOCLAIM` + 3-attempt DLQ.
- **OpenAPI (`contracts/openapi-skeleton.yaml`, v1.0.0)**: Radar CRUD at `/api/v1/radars` (L303) and `/api/v1/radars/{radar_id}` (L337); no workspace feed, stage-digest, track-from-event, or Q&A routes yet.
- **Production Topology (`deploy/docker-compose.prod.yml` & `deploy/nginx/default.conf`)**:
  - `api-java` (L81–113) connects **only** to `mongo` and `redis` — zero Qdrant/DeepSeek/SiliconFlow envs.
  - `worker-consumer` (L121–143) and `worker-scheduler` (L145–164) share `&worker-env` with Mongo, Redis, Qdrant, SiliconFlow (`BAAI/bge-m3`), and DeepSeek keys.
  - Nginx (`deploy/nginx/default.conf:35–44`) proxies `/api/` to `api-java:8080` with `proxy_read_timeout 60s`.

---

## 2. Java Control Plane (`apps/api-java/`)

- **Radar CRUD & Delivery**:
  - `RadarController.java:31–68`: `GET/POST /api/v1/radars`, `PATCH/DELETE /api/v1/radars/{radarId}`.
  - `RadarService.java:52–198`: Enforces `RADAR_CREATE` rate limit + `quotaService.getRadarLimit(planTier)` (10 free / 100 pro), persists `RadarRuleDocument` (`schema_version: "0.3"`), and publishes `radar.upserted` / `radar.deleted` to `pulse:radar_sync` via `RadarSyncPublisher`.
  - `RadarMatchesStreamPoller.java:35–150` + `RadarMatchDeliveryService.java:41–200`: Polls `pulse:radar_matches` (`cg-api-notifications`), performs **hard Fail-Closed recheck** `eventRepository.findByEventIdAndSafetyStatus(eventId, "passed")` (L102–110), consumes `RADAR_MATCHES` quota, touches `radar_rules.last_matched_at`, and inserts `DeliveryLogDocument` per enabled channel with `uk_idempotency_key`.
- **Events & Queries**:
  - `EventController.java:41–95` & `EventQueryService.java:40–160`: Public plaza listing and `getEventDetail(eventId)` enforce `safety_status == "passed"` on both `event_clusters` and `events`; `EventSummaryCommandService` dispatches `pulse:summary_requests`.
- **Auth / Quota / Rate Limit**:
  - `AuthContext.java:12–55`: Request-scoped `AuthenticatedUser` + `clientIp(request)`.
  - `QuotaService.java:30–125` + `QuotaMetric.java:6` + `PulseHubProperties.java:51–79`: Atomic `findAndModify` with `used < limit`; adding `AI_QA` and `RADAR_DIGESTS` requires enum + `TierQuota` defaults.
  - `SlidingWindowRateLimiter.java:21–40` + `RateLimitPolicies.java:8–20`: Redis ZSET Lua sliding window; easy to add `AI_QA` & `RADAR_DIGEST` policies.
- **Java <-> Python Boundary**: Confirmed **zero** Qdrant/LLM/HTTP-to-Python code in `apps/api-java` (only `WebhookClient` uses HTTP). All cross-service calls use Redis Streams (`StreamTopics.java:6–20`).

---

## 3. Python Worker (`apps/worker-py/`)

- **Source Registry, Adapters & Circuit Breaker**:
  - `storage/stores.py:83–230, 883–892`: `STARTER_SOURCES` seeded idempotently via `$setOnInsert` on `source_id`. `policy_macro` currently has only 3 sources (`eastmoney_policy`, `chinanews_gn`, `people_politics`).
  - `connectors/fetcher.py:31–57, 223–370`: `SourceConfig.connector_type` is `Literal["rss", "eastmoney_json"]`; `fetch_source()` dispatches parser with `tenacity` retry + proxy isolation.
  - `pipeline/cleaner.py:210–277`: Uses `trafilatura` + BeautifulSoup fallback; **already contains `elif source_id == "qstheory":` denoise hook (`_QSTHEORY_TAIL_RE`) at L266!**
  - `pipeline/cover_image.py:114–310` & `ai/summarizer.py:500`: SSRF-safe `sanitize_image_url` + `fetch_og_image_safe` fallback during Stage-2.
  - `pipeline/runner.py:98–178`: Per-source circuit breaker opens after `SOURCE_CIRCUIT_FAILURE_THRESHOLD` failures and auto-recovers after `SOURCE_CIRCUIT_COOLDOWN`.
- **Qdrant & Embeddings**:
  - `pipeline/clustering.py:21–50, 94–354`: `SiliconFlowEmbedder` (`BAAI/bge-m3`, 1024-dim). On merge into an existing cluster, resets `safety_status` to `"pending"` unless `"blocked"` (L273, L349).
  - `storage/stores.py:353–510`: `QdrantStore` manages `articles_vec` (indexes: `safety_status`, `channel_key`, `published_at_ts`) and `radars_vec` (indexes: `enabled`, `user_id`, `channel_keys`). `safety.py:193–195, 413–415` already syncs `safety_status: "passed"|"blocked"` to `articles_vec` payloads! Missing only a `search_passed_articles(...)` helper on `QdrantStore` (+ mandatory MongoDB double-check `safety_status == "passed"`).
- **LLM, Budget & Fail-Closed Guard**:
  - `ai/safety.py:52–205`: `DeepSeekLlmClient` (OpenAI SDK JSON-mode, records `last_usage`), `has_investment_advice_signal()`, `parse_json_object()`, `apply_blocked_sink()`.
  - `ai/budget.py:58–214`: `BudgetGuard.check_and_allow` / `record_usage` enforcing `ai_budget_daily`.
  - `ai/summarizer.py:105–250`: `_build_numbered_corpus` + `_audit_items_and_build_citations` strips hallucinated `cite_id`s and back-hydrates authoritative `verbatim_quote` + `url` — directly reusable for Radar Stage Digest and In-Corpus Cited AI Q&A!
- **Runtime & Streams**:
  - `pyproject.toml:10–23`: **No FastAPI/Uvicorn/Starlette** installed (only `httpx`, `openai`, `pymongo`, `redis`, `qdrant-client`, `bs4`, `trafilatura`).
  - `cli.py:33–168` & `bus/streams.py:423–470`: Single-threaded `consume_worker_streams` polls `summary_requests`, `radar_sync`, and `ops_commands` in one loop. **Caveat**: `crawl.trigger` via `ops_commands` runs `run_pipeline_once` synchronously inside this loop and can block it for 30–60s.

---

## 4. Vue 3 Web (`apps/web/`)

- **Routing & Shell**: `router/index.ts:24–49` defines 6 routes (`/`, `/events/:id`, `/radars`, `/notifications`, `/admin`, `/login`). `App.vue:25–35` renders the 64px slim left rail (`primaryNav` has `matchPrefix: '/events'` on Plaza; `/radars` needs `matchPrefix: '/radars'` so `/radars/:id` keeps the Radar rail item active).
- **Design System (`.trellis/spec/frontend/design-system.md`)**: Light-first `#F8F9FA` canvas / `#FFFFFF` cards / `#1F7A8C` teal accent, zero neon glow, single column `<1280px`, `8/4` sticky citations rail on `xl`.
- **Current UX Gaps & Clean Insertion Points**:
  1. **`RadarsView.vue` (L282–425)**: Pure rule-CRUD list; cards show only config tags + `last_matched_at` — no unread match badge, no click-through to a tracking workspace, no AI digest preview. Upgrade cards to clickable workspace entry tiles linking to `/radars/:id` (`RadarWorkspaceView.vue`) with unread count & latest digest snippet.
  2. **`EventDetailView.vue` (L431–460)**: Top action bar has only `生成综述` + `导出 Markdown`. Add a primary/secondary `一键持续追踪` button right next to `导出 Markdown` (calls `POST /api/v1/radars/from-event/{eventId}` or redirects to `/login?redirect=...`, showing "已追踪 · 进入雷达" if already tracked).
  3. **In-Corpus Cited AI Q&A**: Fits natively in two places without cluttering the 64px rail: (a) a clean Perplexity-style Q&A drawer/panel triggered from `PlazaView.vue` hero search bar (toggle "检索事件 / 站内追问") and (b) a scoped contextual Q&A tab/panel inside `/events/:id` (scoped to `cluster_id`) and `/radars/:id` (scoped to `radar_id`), reusing `CiteChip.vue` and `CitationSourceList.vue` (`[cite_id]` zero-lag highlight).

---

## 5. Key Architectural Recommendations

### A. Java <-> Python Bridge for Sync AI Q&A & On-Demand Radar Stage Digest

| Option | Fit with Spec & Compose | Latency / Blocking Risk | Verdict |
| :--- | :--- | :--- | :--- |
| **1. Redis Stream/List Request-Reply + Dedicated Python Worker Thread** | 100% aligned with `.trellis/spec/backend/index.md:19`, zero new deps in `pyproject.toml`, zero new ports/secrets in `docker-compose.prod.yml` | Low (3–15s, fits Nginx 60s timeout) **only if** handled by a dedicated thread/queue separate from `ops_commands` crawl loop | **Recommended** |
| **2. Internal Python HTTP (`FastAPI`/`http.server`)** | Requires new deps/port + `WORKER_AI_BASE_URL` in Compose & local dev; bends "no HTTP APIs in Python" rule | Low, supports future SSE streaming | Viable fallback if SSE streaming is required in Slice 5 |
| **3. Java-native Qdrant + DeepSeek HTTP** | Violates backend boundary; duplicates embedding, safety, citation audit & `ai_budget_daily` logic; leaks AI keys into `api-java` | Low | **Reject** |

**Concrete Bridge Design (Option 1)**:
- Add Redis Stream `pulse:ai_requests` (Consumer Group `cg-worker-ai`) with `event_type`: `qa.ask` | `radar.digest`.
- In `apps/worker-py/src/pulsehub_worker/cli.py` (`consume`), spawn a lightweight daemon thread running `consume_ai_requests` exclusively (so `ops_commands` crawls never stall interactive Q&A).
- Worker writes result JSON to Redis list `pulse:rpc:reply:{request_id}` (`RPUSH` + `EXPIRE 60`) and persists `radar_digests` / `qa_sessions` (or `radar_rules.latest_digest`) in MongoDB.
- Java publishes envelope, blocks on `redisTemplate.opsForList().leftPop("pulse:rpc:reply:" + requestId, Duration.ofSeconds(40))`, and returns `ApiResponse<T>` (504/408 friendly error on timeout; `429`/`403` on quota/budget circuit open).
- **Alternative for Radar Digest**: Because digests are cached & multi-second, Java can either use the same RPC (cache hit returns in <20ms; miss generates in ~6–12s) or async dispatch + poll like `summary_requests`. Using unified RPC with TTL cache (e.g., skip regeneration if no new matches since `latest_digest.generated_at` unless `force=true`) keeps UX instant and avoids polling boilerplate.

### B. Exact Schema Additions (`contracts/mongodb-schema.md` -> `v0.5`)

1. **`radar_rules`** (additive, backward-compatible):
   - `origin_cluster_id: string | null` (event from which one-click track was created; enables idempotent "已追踪" detection + `idx_user_origin: { user_id: 1, origin_cluster_id: 1 }`)
   - `last_viewed_at: datetime | null` (watermark for unread match count in workspace)
   - `latest_digest: { digest_id, summary, key_changes: [{ fact, event_id, cite_id }], citations: [...], covered_event_count, generated_at } | null`
2. **`delivery_logs`** (index addition only):
   - `idx_user_radar_inapp: { user_id: 1, radar_id: 1, channel_type: 1, created_at: -1 }` to power `/api/v1/radars/{radar_id}/feed` and incremental unread counts without scanning all notifications.
3. **`sources`**:
   - Extend `connector_type` enum to `rss | eastmoney_json | qstheory_html` (add `qstheory` seed in `STARTER_SOURCES` under `policy_macro`, `use_proxy: false`, `max_items_per_run: 10`, with two-step list HTML -> article HTML fetch using `trafilatura` + existing `_QSTHEORY_TAIL_RE`).
4. **Optional / Audit Collections**:
   - **`radar_digests`** (recommended if keeping digest history): `digest_id` (unique), `radar_id`, `user_id`, `summary`, `key_changes`, `citations`, `event_ids`, `model`, `created_at` (90d TTL). (Also mirrored onto `radar_rules.latest_digest` for O(1) card reads.)
   - **`qa_logs` / `qa_sessions`** (lightweight audit + optional history): `qa_id` (unique), `user_id` (nullable if anonymous allowed, or auth-required), `scope_type` (`global | channel | event | radar`), `scope_id`, `question`, `answer`, `citations`, `insufficient_evidence: bool`, `safety_status` (`passed | refused`), `created_at` (30d TTL).
5. **`quota_usage` & `PulseHubProperties`**:
   - Add metrics `ai_qa` (e.g., `beta_free: 20/day`, `pro: 200/day`) and `radar_digests` (e.g., `beta_free: 10/day`, `pro: 100/day`).

---

## 6. Files Found

| Path | Role |
| :--- | :--- |
| `contracts/mongodb-schema.md`, `redis-streams.md`, `openapi-skeleton.yaml` | Shared DB, Stream, and REST contracts |
| `deploy/docker-compose.prod.yml`, `deploy/nginx/default.conf` | Container network boundaries & 60s `/api/` proxy timeout |
| `apps/api-java/.../api/RadarController.java`, `service/RadarService.java` | Radar CRUD, quota check, `pulse:radar_sync` publish |
| `apps/api-java/.../notification/RadarMatchDeliveryService.java`, `messaging/RadarMatchesStreamPoller.java` | Fail-Closed match delivery & `delivery_logs` persistence |
| `apps/api-java/.../domain/RadarRuleDocument.java`, `DeliveryLogDocument.java`, `EventDocument.java` | MongoDB BSON `snake_case` record mappings |
| `apps/api-java/.../quota/QuotaService.java`, `QuotaMetric.java`, `ratelimit/RateLimitPolicies.java` | Atomic daily quotas & Redis Lua sliding-window rate limits |
| `apps/worker-py/src/pulsehub_worker/connectors/fetcher.py`, `pipeline/cleaner.py` | Source fetchers + existing `qstheory` denoise hook (`L266`) |
| `apps/worker-py/src/pulsehub_worker/storage/stores.py` | `STARTER_SOURCES`, `MongoStore`, `QdrantStore` (`articles_vec`, `radars_vec`) |
| `apps/worker-py/src/pulsehub_worker/ai/safety.py`, `budget.py`, `summarizer.py` | DeepSeek client, Fail-Closed guard, `BudgetGuard`, citation audit |
| `apps/worker-py/src/pulsehub_worker/bus/streams.py`, `cli.py` | Stream consumer loop & CLI entrypoints |
| `apps/web/src/router/index.ts`, `App.vue`, `services/api.ts`, `services/radars.ts` | SPA routes, 64px rail, API envelope client |
| `apps/web/src/views/RadarsView.vue`, `EventDetailView.vue`, `PlazaView.vue` | Primary UI extension surfaces for Slice 5 |

## 7. Relevant `.trellis/spec/` Candidate Paths

- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

## 8. Caveats / Open Questions

1. **Q&A Auth Scope**: Should In-Corpus AI Q&A require login (`@RequireAuth`, enforced via `QuotaMetric.AI_QA`) or also allow anonymous users via IP sliding-window rate limit? Auth-required is safer for DeepSeek budget protection.
2. **Qstheory Live HTML Structure**: Before implementing `qstheory_html`, inspect live `qstheory.cn` list & detail HTML (encoding, relative URLs, anti-bot headers, article publish date format) and cap per-run detail fetches (`<= 10`) to keep `run-once` fast.
3. **Fail-Closed Double-Check in Q&A**: Even though `articles_vec` indexes `safety_status`, Q&A retrieval **must** verify both `raw_articles.safety_status == "passed"` and parent `event_clusters.safety_status == "passed"` in MongoDB, run `has_investment_advice_signal()` on the generated answer, and return an explicit "站内已审核语料不足，无法回答" refusal when similarity/hits fall below threshold.
4. **Single-Threaded Consumer Bottleneck**: Do **not** attach `pulse:ai_requests` to the sequential loop that runs `ops_commands` (`crawl.trigger`); isolate it in a dedicated worker thread inside `cli consume`.

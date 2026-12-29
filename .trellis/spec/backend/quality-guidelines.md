---
covers:
  - apps/api-java/**
  - apps/worker-py/**
  - contracts/**
  - deploy/**
  - .env.example
watch: []
---

# Backend Quality Guidelines

> Executable code quality, modular design, and reliability standards for `apps/api-java` and `apps/worker-py`.

---

## Core Design Philosophy

1. **KISS & Rule of Three (No Premature Abstraction)**:
   - Write direct, readable implementations first. Extract shared base classes, factories, or strategy hierarchies only when the same pattern genuinely repeats ≥ 3 times.
   - Reserve lightweight data fields for future slices (`schema_version`, `workspace_id`) without building speculative framework layers.
2. **Deep Modules**:
   - Expose narrow, high-cohesion public entry points that hide internal complexity (retries, proxy routing, dedup ordering, distributed locks, citation auditing, state transitions).
   - Example: `fetch_source(source, proxy_url=None)`, `EventQueryService.listEvents(EventQuery query)`, `summarize_cluster(stores, llm, cluster_id)`.
3. **Low-Parameter Public Signatures**:
   - Keep public function/method signatures to ≤ 3 parameters. Never expose sprawling flat parameter lists or multiple boolean flags; group related inputs into immutable typed objects (Python Pydantic models / dataclasses, Java `record` types like `EventQuery`).
4. **Vertical Slices & Contract-First**:
   - Update `contracts/` (`mongodb-schema.md`, `redis-streams.md`, `openapi-skeleton.yaml`, `contracts/fixtures/*.json`) before changing cross-language payloads, and verify roundtrips in both Java and Python unit tests.

---

## Forbidden Patterns

- **Fail-Open Safety Defaults**: Never default `safety_status` to `"passed"` on missing LLM fields, malformed JSON, timeouts, or uncaught exceptions. Always fail closed (`"blocked"`).
- **Resurrecting `blocked` Content**: Never bulk-reset `safety_status` or overwrite `"blocked"` back to `"pending"` / `"passed"` during re-clustering or re-ingestion.
- **Leaking Unpassed Titles**: Never return `pending` or `blocked` cluster/event titles or URLs in public REST APIs; always return HTTP `404` (`EVENT_NOT_FOUND` / `40401`).
- **Redis-First Dedup**: Never add an article fingerprint to Redis before MongoDB upsert succeeds (risks permanent silent drops on DB write failure).
- **Blocking Redis `KEYS *`**: Never use `KEYS *` for cache invalidation; use versioned cache keys (`pulse:cache:events:ver:{channel_key}`) with TTL.
- **Swallowing Consumer Group Init Errors**: Never mark a Redis Stream consumer group initialized when `XGROUP CREATE` fails with a non-`BUSYGROUP` transient error; retry on subsequent polls and reset initialization on `NOGROUP`.
- **Non-Atomic Cluster Rewrites**: Never run `delete_many({})` + `insert_many(...)` on `event_clusters`; use stable immutable `evt_{uuid}` IDs and atomic upserts.
- **Online Dependencies in Unit Tests**: Never write unit tests that require Docker MongoDB, Redis, Qdrant, external network access, or live API keys.
- **`@ConditionalOnBean` / `@ConditionalOnMissingBean` on User `@Component` / `@Configuration`**: Never place `@ConditionalOnBean(MongoTemplate.class | RedisConnectionFactory.class)` or same-package `@ConditionalOnMissingBean` on `@ComponentScan`-discovered classes. Spring Boot AutoConfiguration runs *after* user component scanning, causing pollers, index initializers, or default beans (like `DevLogMailSender`) to be silently skipped or fail wiring at runtime even when `@WebMvcTest` passes. Use `@ConditionalOnProperty` or an explicit `@Configuration` `@Bean` factory method instead.
- **Charging Quotas Before Idempotency Deduplication**: Never deduct `quota_usage` before checking whether an incoming `pulse:radar_matches` delivery already exists in `delivery_logs` (replays or 72h backfills on radar edit would over-charge user quotas).
- **Projecting Partial MongoDB Fields into Primitive Java `record`s**: Never call `mongoTemplate.find(projectedQuery, SomeRecord.class)` when the `record` contains primitive fields (`int`, `double`, `boolean`) omitted by `.fields().include(...)` — Spring Data's instantiator throws `IllegalArgumentException: Parameter ... must not be null` at runtime. Always map single-field/partial projections to `org.bson.Document.class` with an explicit collection name.

---

## Required Patterns

- **Explicit `snake_case` Everywhere**: All MongoDB BSON fields (`@Field("snake_case")`), REST DTOs, and Redis Streams `StreamEnvelope` keys must be explicit `snake_case`.
- **Irreversible `blocked` Sink**: Whenever Stage-1 or Stage-2 blocks a cluster, propagate `safety_status = "blocked"` to `event_clusters`, associated `raw_articles`, `events`, and Qdrant `articles_vec` payload.
- **Programmatic Citation Audit**: Strip any LLM-emitted `cite_id` not present in the numbered source corpus and back-hydrate `verbatim_quote` + `url` + optional `event_id` from source records (with `source_id` fallback from the cited article). Split Chinese sentences on `。！？!?` without requiring trailing whitespace (preserving closing quotes/decimals and capping snippets ≤ 220 chars), include real `published_at` in corpus headers (never hardcode example dates in prompts), pass `max_tokens` explicitly to `complete_json` instead of sniffing `"Stage-2"` in prompt text, and never leak raw `[Ax-Sy]` codes or Java class names into user-facing emails, exports, RSS, or channel test responses.
- **Atomic Status Transition on Async Dispatch**: When `POST /api/v1/events/{cluster_id}/summarize` accepts a `pending` or `failed` cluster, atomically transition `event_clusters.summary_status` to `"generating"` alongside publishing `pulse:summary_requests` so immediate client polls observe consistent state.
- **Graceful Overseas Degradation & Env/Proxy Resolution**: When `use_proxy=true` and `OUTBOUND_PROXY_URL` is absent or unreachable, record per-source failure stats in `pipeline_runs` and continue domestic ingestion without blocking. Always check proxy enablement via `settings.resolved_proxy_for_source(use_proxy=True)` (which trims whitespace — never check truthiness of raw `settings.outbound_proxy_url`), and bind unified + service-specific env keys like `WORKER_LOG_LEVEL` / `PULSEHUB_LOG_LEVEL` via Pydantic `AliasChoices`.
- **Dedup-Before-Hydration for Short RSS Teasers**: In `pipeline/runner.py`, check article `fingerprint` deduplication BEFORE calling `fetch_article_html_safe` so already-ingested articles never trigger extra HTTP fetches; only hydrate when `needs_full_article_hydration(clean_text)` (`""`, `< 100` chars, or `"点击查看原文"`/`"阅读原文"` teaser) and within `MAX_HYDRATIONS_PER_SOURCE = 10`, enforcing SSRF validation (`check_dns=False` when `proxy_url` is set), `follow_redirects=False`, `trust_env=False`, and 1MB streaming cap.
- **Double Fail-Closed Gate for Radars, RSS & In-Corpus AI Q&A**: Both Python (`radar_matcher.py`, `qa_engine.py`, `digest_engine.py`) and Java (`RadarMatchDeliveryService`, `RadarWorkspaceService`, `QaService`, `PersonalRssService`) must independently enforce `safety_status == "passed"` (for Qdrant vector search, always re-verify both `raw_articles.safety_status == "passed"` and parent `event_clusters.safety_status == "passed"` in MongoDB, short-circuit with `insufficient_evidence=True` on zero hits without calling LLM, and run `has_investment_advice_signal()` on outputs).
- **Semantic-Gated Radar Matching & High-Signal Keyword Extraction**: Both Java (`RadarKeywordExtractor.deriveKeywords` — reused by `EventCohesionScorer`, which also forbids pure `sameChannel` low-cosine/zero-overlap bypass) and Python (`radar_matcher._filter_match_keywords`) must reject pure numeric/date/percent tokens (`10`, `2023`, `3.3%`, `11月`, `月核心`), generic metric labels (`数据发布时点`), and standalone broad stopwords (`美国`, `中国`, `市场`, `同比`, etc.) while preserving compound entities (`美联储`, `核心PCE`); enforce ASCII word boundaries `(?<![A-Za-z0-9])term(?![A-Za-z0-9])`; never let a single lexical keyword cross match threshold without semantic corroboration (`sem < 0.45` capped at `0.50`), and cap 2+ lexical hits at `0.58` when vector search confirms irrelevance (`vector_available and sem < 0.35`) while keeping 2+ valid keyword fallback when embeddings are unavailable.
- **Dedicated Thread for Interactive Redis RPC (`pulse:ai_requests`)**: Never run interactive sync RPC streams (`qa.ask`, `radar.digest`) inside the same sequential loop that executes blocking crawls (`ops_commands`); isolate them in a dedicated daemon thread with independent `StorageContext` and wrap `_ensure_consumer_group` inside the retry loop (handling transient Redis startup / `NOGROUP`) so the thread never exits silently.
- **Cache/Idempotency Check Before Quota & Rate-Limit**: Idempotent endpoints (`trackFromEvent`) and cache-hit paths (`generateDigest` when `!force` and `latest_digest` already covers current events) must return before consuming sliding-window rate limits or daily `quota_usage`.
- **Runtime AI Budget Precedence & Manual Emergency Stop**: Global runtime AI caps, unit prices, and `emergency_stop` live in MongoDB singleton `ai_budget_config` (`_id: "global"`) and take precedence over static `.env` defaults; when `ai_budget_config` exists, all Java admin endpoints (`/overview`, today's row in `/billing`, and `/reset-circuit`) must report today's limits from global config (keeping historical daily snapshots immutable); clamp unit prices with `max(0.0, ...)` in Worker; `emergency_stop=true` survives UTC midnight rollover, fails closed immediately without mutating `circuit_open`, and must NEVER be cleared by `reset-circuit`; runtime unit-price changes apply to future `cost_delta` only without rewriting historical `total_cost_usd`.
- **Transient Redis Timeout Resilience in Stream Consumers**: Catch `(redis.exceptions.TimeoutError, redis.exceptions.ConnectionError)` in Python stream batch readers—including inside `NOGROUP` recovery branches (`_ensure_consumer_group` and `xautoclaim`)—without masking `NOGROUP`, so consumers survive host sleep/wake cycles and transient disconnects cleanly.
- **Auth Session Revocation & Non-401 Authenticated Validation**: Use `jti` Redis denylist (`pulse:auth:revoked_jti:*`) for single-device logout and `token_version` (`tv` claim + `pulse:auth:tv:*` cache with MongoDB fallback) for all-device logout, password change, and password reset; inject `AuthSessionService` into `AuthInterceptor` via `ObjectProvider` to preserve `@WebMvcTest` isolation; authenticated password-change validation failures (wrong current password) MUST return `400 / 40001` (never `401 / 40101`) so `apps/web/src/services/api.ts` does not forcibly log the user out.
- **Email OTP Delivery Rollback & Strict Dev Preview Gate**: Always clear both the stored OTP hash (`pulse:auth:otp:*`) and send cooldown (`pulse:auth:otp_cd:*`) whenever `MailSender.send(...)` throws or returns `delivered=false` so failed delivery never causes a 60s lockout; expose `dev_preview_code` strictly when `env == "dev"` AND `smtp.host` is blank AND `devCodePreview == true` (always `null` otherwise).
- **Credential Encryption & SSRF Whitelist**: Encrypt sensitive webhook/email targets at rest with AES-256-GCM (`SecretBox`), return only `target_masked` in APIs, enforce HTTPS + exact official host whitelist + private/loopback IP rejection (`WebhookUrlValidator`), and disable HTTP redirects on outbound webhook clients. For `ops_alert_config` (`_id: "default"`), runtime DB overrides take precedence over `PULSEHUB_OPS_ALERT_*` env defaults; omitting/blanking `webhook_url` on `PUT` MUST preserve the stored DB secret, explicit `clear_webhook_url` / `clear_alert_email` clears the DB override to fall back to env, and audit logs MUST strip `webhook_url*`.
- **Idempotent Scheduled Digest & Safe CAS Notification Retry**: Schedule daily radar digests in `Asia/Shanghai` using atomic `MongoTemplate.findAndModify` (`last_scheduled_digest_day != today`) and daily `digest:` idempotency keys (using distinct `digest_manual:` keys for manual demo triggers); keep `GET /api/v1/notifications` `unread_count` strictly scoped to `channel_type == "in_app"` even when `channel_scope=external|all`; guard `POST /notifications/{id}/retry` with `RateLimitPolicies.NOTIFICATION_RETRY`, ownership check, `attempt_count < 3`, atomic CAS `"failed" -> "retrying"`, and Fail-Closed `safety_status == "passed"` event re-verification.
- **Built-in Tiered Sensitive Word Guard & Dual-End Lexicon Parity**: Keep mandatory built-in compliance filtering tiered across both Python write/AI paths and Java read/API paths (sharing byte-identical `sensitive_lexicon.json`, enforced by offline unit tests): **Tier-1** redline terms (NFKC/zero-width normalized, digit/ASCII boundary + `allow_contexts` anti-FP guards) fail closed to `"blocked"`/`"refused"` before LLM/quota calls; **Tier-2** state leader names are stripped before trend n-gram extraction (never on hot trends) while legitimate official news remains visible via prompt constraints + longest-first title-aware sanitization and redundant suffix cleanup *(rejected: hard-blocking all Tier-2 leader news; re-evaluate only if product policy requires zero political news coverage)*.
- **Implicit-Title Grouping Contract for `POST /api/v1/library/export.md`**: `LibraryService.exportMarkdown` activates mixed-folder anthology grouping (`PulseHub 个人情报库汇编` + `## 分组：<folder>`) **only** when both `folder` and `title` are blank/omitted and entries span ≥ 2 folders; callers exporting the unfiltered full library must omit `title` from the request payload (use it only for the local download filename), otherwise the backend silently reverts to flat export.
- **Library Q&A Dual-Branch Retrieval & Scope Framing**: In `qa_engine.py` under `scope_type == "library"`, specific topic/entity questions must never unconditionally backfill unrelated articles (on Qdrant unavailable/zero hits, fall back strictly to lexical filtering and return `[]` → `insufficient_evidence=True`); pure collection-wide overview questions (e.g., `主要主题` / `关键数据` / `时间节点` / `后续进展` with no residual entity) must pick 1 representative article per saved cluster so Qdrant cannot drop most items, and `user_prompt` must explicitly state that the supplied corpus *is* the user's saved library (preventing false `"未提供收藏夹内容"` refusals).
- **Prod Compose `--env-file .env`, `--no-deps` & Cached Worker Dockerfile**: Running `docker compose -f deploy/docker-compose.prod.yml` from the repo root resolves env placeholders relative to `deploy/` unless `--env-file .env` is passed — omitting it silently substitutes placeholder passwords and breaks `worker-consumer` with MongoDB `AuthenticationFailed` (stalling AI queues). Always pass `--no-deps` when updating app containers alone (use `deploy/deploy-aliyun.ps1`), and keep `apps/worker-py/Dockerfile` installing dependencies from a `pyproject.toml` stub layer before `COPY src` + `pip install --no-deps --no-build-isolation`.

---

## Testing Requirements

- Every compliance/reliability invariant must have an **offline negative (anti-case) unit test**:
  - Malformed JSON / missing fields / exceptions in Stage-1 & Stage-2 → `"blocked"`
  - Business channel investment advice / stock recommendation → `"blocked"`
  - Re-clustering never unblocks `"blocked"` clusters
  - Hallucinated `cite_id` stripped in Stage-2
  - Mongo upsert failure leaves Redis dedup set untouched
  - Public Java endpoints return `404` with zero title leakage for `pending`/`blocked`
  - Shared `contracts/fixtures/*.json` roundtrip verified in both Python and Java
  - Whitespace-only `OUTBOUND_PROXY_URL` resolves to `None` (`proxy_configured: false`) and `PULSEHUB_LOG_LEVEL` fallback resolves via `AliasChoices`

> Run all backend/compose acceptance commands listed in `AGENTS.md` before completion.

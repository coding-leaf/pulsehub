---
covers:
  - contracts/mongodb-schema.md
  - contracts/redis-streams.md
  - apps/api-java/src/main/java/com/pulsehub/api/domain/**
  - apps/api-java/src/main/java/com/pulsehub/api/config/**
  - apps/api-java/src/main/java/com/pulsehub/api/repository/**
  - apps/worker-py/src/pulsehub_worker/storage/**
watch:
  - contracts/mongodb-schema.md
  - contracts/redis-streams.md
  - apps/api-java/src/main/java/com/pulsehub/api/config/MongoIndexInitializer.java
  - apps/worker-py/src/pulsehub_worker/storage/stores.py
---

# Database & NoSQL Guidelines

> Conventions for PulseHub's pure 3-mode NoSQL persistence layer (`MongoDB 7.0` + `Redis 7` + `Qdrant`).

---

## 1. Scope / Trigger

Mandatory whenever creating or modifying MongoDB collections/documents, Redis keys/Streams, or Qdrant collections/payloads across `apps/api-java` or `apps/worker-py`.

---

## 2. Engine Ownership & Contracts

All schema changes **must** be reflected first in `contracts/mongodb-schema.md` and `contracts/redis-streams.md`:

| Engine | Owned Data & Workload | Source of Truth |
| :--- | :--- | :--- |
| **MongoDB 7.0** | `channels`, `sources`, `raw_articles`, `event_clusters`, `events`, native Time-Series `heat_timeseries`, `users` (with reserved `workspace_id`), `radar_rules`, `notification_channels`, `delivery_logs`, `quota_usage`, `ai_budget_daily` | `contracts/mongodb-schema.md` |
| **Redis 7** | URL/title fingerprint `SET` dedup, query/radar cache, Stage-2 distributed lock, sliding-window rate limits, weighted heat `ZSET`, and cross-language **Redis Streams** (`pulse:summary_requests`, `pulse:summary_completed`, `pulse:radar_matches`, `pulse:dlq`) | `contracts/redis-streams.md` |
| **Qdrant** | 1024-dim `BAAI/bge-m3` vectors: `articles_vec` (72h sliding-window clustering) and `radars_vec` (cross-lingual semantic radar matching) | `contracts/mongodb-schema.md` |

---

## 3. Non-Negotiable Invariants

1. **`snake_case` Everywhere in BSON & JSON**:
   - Every MongoDB field and Redis Streams key uses `snake_case`.
   - Java `@Document` classes MUST explicitly annotate multi-word fields with `@Field("snake_case_name")`.
   - All timestamps are UTC ISO-8601 strings or BSON UTC `Date` (`Instant` in Java, timezone-aware `datetime` in Python).
2. **Fail-Closed Content Safety**:
   - User-facing queries against `event_clusters`, `events`, and `raw_articles` MUST filter explicitly for `safety_status == "safe"` / `safety_blocked != true`. Missing/unknown safety state is treated as blocked.
   - Finance/business summaries strictly prohibit investment advice or unverified regulatory/market rumors.
3. **NoSQL Multi-User Consistency (No RDBMS)**:
   - Enforce unique indexes on natural keys (`users.email`, `raw_articles.fingerprint`, `delivery_logs.idempotency_key`, `quota_usage.(user_id, day, metric)`).
   - Quota deductions and daily global AI budget increments MUST use atomic single-document conditional updates (`$lt` limit predicate + `$inc`) to prevent race over-consumption.
4. **Offline Unit Test Isolation**:
   - Never require a live MongoDB/Redis/Qdrant instance for `mvn test` or `pytest` unit tests. Use `@WebMvcTest` / mocked repositories for unit suites; reserve live container checks for explicit integration tests.

---

## 4. Wrong vs Correct

- **Wrong**: Letting Spring Data Mongo serialize camelCase Java field `updatedAt` directly while Python Worker writes `updated_at`, or querying `events` without a Fail-Closed safety predicate.
- **Correct**: Declaring `@Field("updated_at") private Instant updatedAt;` matching `contracts/mongodb-schema.md`, and always filtering public reads by `safety_status = "safe"`.

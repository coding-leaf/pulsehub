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

> Storage-layer invariants for PulseHub's pure 3-mode NoSQL stack (`MongoDB 7.0` + `Redis 7` + `Qdrant`).
> Authoritative collection schemas, indexes, Redis Streams topics, and key prefixes live in `contracts/mongodb-schema.md` and `contracts/redis-streams.md` (update contracts first; do not mirror tables here).

---

## 1. Non-Negotiable Storage Invariants

1. **`snake_case` Everywhere in BSON & Redis Streams**:
   - Every MongoDB field and Redis Streams payload key uses `snake_case`.
   - Java `@Document` classes MUST explicitly annotate multi-word fields with `@Field("snake_case_name")`.
   - All timestamps are UTC ISO-8601 strings or BSON UTC `Date` (`Instant` in Java, timezone-aware `datetime` in Python).
2. **Fail-Closed Content Safety (`safety_status == "passed"`)**:
   - `raw_articles`, `event_clusters`, and `events` use enum `safety_status`: `"pending" | "passed" | "blocked"`.
   - User-facing queries MUST filter explicitly for `safety_status == "passed"` (missing/unknown state is treated as blocked; never use `"safe"`).
   - `"blocked"` is an irreversible sink: when Stage-1/Stage-2 blocks a cluster, propagate `safety_status = "blocked"` to `event_clusters`, associated `raw_articles`, `events`, and Qdrant `articles_vec` payload; re-clustering must never reset `"blocked"`.
3. **Pure NoSQL Consistency (No RDBMS)**:
   - Enforce unique indexes on natural/idempotency keys (`users.email`, `raw_articles.fingerprint`, `delivery_logs.idempotency_key`, `quota_usage.(user_id, day, metric)`), synced between `MongoIndexInitializer.java` and `stores.py`.
   - Write article fingerprints to Redis dedup `SET` strictly **after** MongoDB upsert succeeds.
   - Quota deductions (`quota_usage`) and daily global AI budget increments (`ai_budget_daily`) MUST use atomic single-document conditional updates (`$lt` limit predicate + `$inc`).
4. **Partial Projection Safety in Spring Data Mongo**:
   - Never call `mongoTemplate.find(projectedQuery, SomeRecord.class)` when the Java `record` has primitive fields omitted by `.fields().include(...)` (throws `IllegalArgumentException` at runtime). Map partial projections to `org.bson.Document.class` with an explicit collection name.
5. **Offline Unit Test Isolation**:
   - Never require live MongoDB/Redis/Qdrant containers for `mvn test` or `pytest` unit suites.
6. **Cross-Language `sources.connector_type` Parity**:
   - Whenever adding a new `sources.connector_type` value in `contracts/mongodb-schema.md` (e.g., `xinhua_html`), sync all 6 allowlists together: `contracts/openapi-skeleton.yaml`, Python `connectors/fetcher.py`, Java `AdminSourceChannelService`, and Web `src/types/admin.ts` + `AdminSourcesPanel.vue`; keep disabled seed sources in `seeds.py` (`enabled=False`) rather than deleting them so `$setOnInsert` and ops tests stay intact.

---

## 2. Wrong vs Correct

- **Wrong**: Letting Spring Data Mongo serialize camelCase `updatedAt` while Python writes `updated_at`, filtering by `safety_status == "safe"`, or adding a fingerprint to Redis before MongoDB upsert commits.
- **Correct**: Declaring `@Field("updated_at") private Instant updatedAt;`, filtering public reads strictly by `safety_status == "passed"`, and updating Redis dedup sets only after MongoDB upsert succeeds.

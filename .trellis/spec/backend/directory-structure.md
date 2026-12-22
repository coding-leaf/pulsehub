---
covers:
  - apps/api-java/**
  - apps/worker-py/**
  - contracts/**
  - deploy/**
watch:
  - .env.example
  - deploy/docker-compose.yml
  - apps/api-java/src/main/resources/application.yml
  - apps/worker-py/src/pulsehub_worker/config.py
---

# Backend Directory Structure & Cross-Language Conventions

> Executable layout, module boundaries, env wiring, and lessons learned for `apps/api-java` and `apps/worker-py`.

---

## 1. Scope / Trigger

Applies whenever adding files, packages, env vars, CLI commands, or cross-service messaging to `apps/api-java/`, `apps/worker-py/`, `contracts/`, or `deploy/`.

---

## 2. Directory Layout

```text
pulsehub/
├── contracts/                          # Cross-language source of truth (v0.1-draft)
│   ├── mongodb-schema.md               # BSON collections, snake_case fields, unique indexes
│   ├── redis-streams.md                # StreamEnvelope, topics, Consumer Groups, DLQ
│   └── openapi-skeleton.yaml           # /api/v1 routes & ApiResponseEnvelope
├── deploy/
│   └── docker-compose.yml              # MongoDB 7.0 (27019), Redis 7 (6381), Qdrant (6335/6336)
└── apps/
    ├── api-java/                       # Java 21 + Spring Boot 3.4.5 (Maven)
    │   ├── pom.xml
    │   └── src/
    │       ├── main/java/com/pulsehub/api/
    │       │   ├── api/                # REST Controllers (/api/v1/*) & DTOs
    │       │   ├── common/             # ApiResponse<T>, ErrorCode, PulseHubException, GlobalExceptionHandler
    │       │   ├── config/             # PulseHubProperties, WebConfig, Mongo/Redis config
    │       │   ├── domain/             # Mongo @Document entities & enums
    │       │   ├── messaging/          # StreamEnvelope, StreamTopics, Streams adapters
    │       │   ├── repository/         # Spring Data Mongo repositories
    │       │   └── service/            # Application services
    │       ├── main/resources/application.yml
    │       └── test/java/com/pulsehub/api/
    └── worker-py/                      # Python 3.11+ package
        ├── pyproject.toml
        ├── src/pulsehub_worker/
        │   ├── config.py               # WorkerSettings (pydantic-settings)
        │   ├── cli.py                  # `health` / `run` entrypoint
        │   ├── connectors/             # Domestic & overseas source fetchers
        │   ├── pipeline/               # Cleaning, 72h incremental clustering, zero-LLM analytics
        │   ├── ai/                     # Stage-1 safety/channel gate & Stage-2 summaries
        │   ├── storage/                # Mongo / Redis / Qdrant adapters
        │   └── bus/                    # Redis Streams topics & consumers
        └── tests/
            ├── conftest.py             # Ensures apps/worker-py/src is on sys.path from repo root
            └── test_health.py
```

---

## 3. Signatures & Env Contracts

- **API Health**: `GET /api/v1/health` → `ApiResponse<HealthResponse>` (`code`, `message`, `data`, `trace_id`), `SNAKE_CASE` JSON.
- **Worker Health CLI**: `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"` → exits `0`, prints JSON with `service`, `status`, `proxy_configured`, etc.
- **Shared Default Ports (`.env.example` ↔ `deploy/docker-compose.yml` ↔ app configs)**:
  - API: `API_PORT=8080`, Web: `WEB_PORT=5173`
  - MongoDB: `MONGO_PORT=27019`
  - Redis: `REDIS_PORT=6381`
  - Qdrant: `QDRANT_PORT=6335` (HTTP), `QDRANT_GRPC_PORT=6336`
- **Env Alias Rule**: When `.env.example` exposes a unified key like `PULSEHUB_LOG_LEVEL` alongside a worker-specific key `WORKER_LOG_LEVEL`, bind both via Pydantic `AliasChoices("WORKER_LOG_LEVEL", "PULSEHUB_LOG_LEVEL")`.
- **Proxy Resolution Rule**: Always check proxy enablement through `settings.resolved_proxy_for_source(use_proxy=True)` (which trims whitespace) rather than truthiness of raw `settings.outbound_proxy_url`.

---

## 4. Validation & Error Matrix

| Boundary | Condition | Expected Behavior |
| :--- | :--- | :--- |
| REST API | Unmatched route / validation error / domain error | Handled by `GlobalExceptionHandler`, returning unified `ApiResponse` JSON (`code != 0`, `trace_id` populated) |
| Worker `config.py` | `OUTBOUND_PROXY_URL="   "` (whitespace only) | `resolved_proxy_for_source(use_proxy=True)` returns `None`; `health` reports `"proxy_configured": false` |
| Worker `config.py` | Only `PULSEHUB_LOG_LEVEL` set in `.env` | `WorkerSettings.worker_log_level` resolves to that value via `AliasChoices` |

---

## 5. Tests Required

- **Java**: Controller tests use `@WebMvcTest` with mocked services so `mvn -f apps/api-java/pom.xml test` passes offline with no live MongoDB/Redis.
- **Python**: `python -m pytest apps/worker-py/tests` runs from repo root without manual `PYTHONPATH` setup (via `tests/conftest.py`), asserting env alias resolution, whitespace proxy handling, CLI JSON health payload, and `bus` stream topic parity.

---

## 6. Wrong vs Correct

- **Wrong (env drift & whitespace bug)**:
  ```python
  worker_log_level: str = Field(default="INFO", alias="WORKER_LOG_LEVEL")
  proxy_configured = bool(settings.outbound_proxy_url)
  ```
- **Correct (aligned with `.env.example` & trimmed helper)**:
  ```python
  worker_log_level: str = Field(
      default="INFO",
      validation_alias=AliasChoices("WORKER_LOG_LEVEL", "PULSEHUB_LOG_LEVEL"),
  )
  proxy_configured = bool(settings.resolved_proxy_for_source(use_proxy=True))
  ```

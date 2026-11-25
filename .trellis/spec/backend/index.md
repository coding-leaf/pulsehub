# Backend Development Guidelines

> Executable contracts and conventions for PulseHub's dual-service backend (`apps/api-java` + `apps/worker-py`) and pure 3-mode NoSQL layer (`MongoDB 7.0` + `Redis 7` + `Qdrant`).

---

## Overview

PulseHub strictly separates two backend processes:
- **Control Plane (`apps/api-java`)**: Java 21 + Spring Boot 3.4.x (Maven) — auth, quotas/rate-limiting, public & admin REST APIs (`/api/v1/*`), user radars, delivery scheduling, personal RSS, and Redis Streams job dispatch.
- **Data & AI Plane (`apps/worker-py`)**: Python 3.11+ (`src/pulsehub_worker/`) — multi-source ingestion (per-source optional `OUTBOUND_PROXY_URL`), extraction/cleaning, `bge-m3` embeddings, 72h incremental clustering, two-stage AI safety/summary pipeline, and Redis Streams consumption.
- **Shared Contracts (`contracts/`)**: Single source of truth for cross-language MongoDB BSON fields (`contracts/mongodb-schema.md`), Redis Streams envelopes (`contracts/redis-streams.md`), and REST envelopes (`contracts/openapi-skeleton.yaml`).

---

## Pre-Development Checklist

- [ ] Check `contracts/mongodb-schema.md`, `contracts/redis-streams.md`, and `contracts/openapi-skeleton.yaml` before adding/changing any shared field, stream topic, or `/api/v1/*` payload.
- [ ] Keep Java and Python responsibilities strictly separated (no web scraping/LLM pipelines in Java; no end-user auth/HTTP APIs in Python).
- [ ] Ensure every MongoDB BSON field and REST/Stream JSON key uses `snake_case` (Java explicitly maps via `@Field("snake_case")` and Jackson `SNAKE_CASE`).
- [ ] Keep all unit tests runnable **completely offline** without running Docker MongoDB/Redis/Qdrant containers.

---

## Guidelines Index

| Guide | Description | Status |
|-------|-------------|--------|
| [Directory Structure](./directory-structure.md) | Dual-service layout, module ownership, env & CLI conventions | Active |
| [Database Guidelines](./database-guidelines.md) | Pure 3-mode NoSQL boundaries, `snake_case`, atomic quotas, offline tests | Active |
| [Error Handling](./error-handling.md) | `ApiResponse<T>`, `ErrorCode`, `GlobalExceptionHandler` | Baseline |
| [Quality Guidelines](./quality-guidelines.md) | Code standards, forbidden patterns | Baseline |
| [Logging Guidelines](./logging-guidelines.md) | Structured logging, `PULSEHUB_LOG_LEVEL` / `WORKER_LOG_LEVEL` | Baseline |

---

## Quality Check

```powershell
docker compose -f deploy/docker-compose.yml config -q
mvn -f apps/api-java/pom.xml test
python -m pytest apps/worker-py/tests
python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"
```

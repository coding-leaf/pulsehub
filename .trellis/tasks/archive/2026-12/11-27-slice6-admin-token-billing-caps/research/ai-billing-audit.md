# Research: Slice 6 AI Token Billing, Dynamic Caps & Emergency Stop Audit

- **Query**: Audit AI budget/token tracking and `/admin` control plane across Python worker, Java API, Vue 3 web, and `contracts/`.
- **Scope**: `apps/worker-py/`, `apps/api-java/`, `apps/web/`, `contracts/`
- **Date**: 2026-11-27

## 1. Python Worker (`apps/worker-py/`)

### 1.1 Budget Ledger & Pricing (`ai/budget.py`, `config.py`)
- **Hardcoded pricing** (`apps/worker-py/src/pulsehub_worker/ai/budget.py:10-12`): `PROMPT_USD_PER_1M = 0.27`, `COMPLETION_USD_PER_1M = 1.10`, `SCHEMA_VERSION = "0.4"`. Not env- or DB-configurable.
- **Static env caps** (`apps/worker-py/src/pulsehub_worker/config.py:64-68`): `WorkerSettings.ai_daily_budget_usd` (`AI_DAILY_BUDGET_USD=5.0`), `ai_daily_token_limit` (`AI_DAILY_TOKEN_LIMIT=2_000_000`). No pricing or emergency-stop fields exist.
- **Functions & signatures (`ai/budget.py`)**:
  - `estimate_usage_tokens(llm, prompt_text, response_raw=None) -> tuple[int, int]` (`L35-55`): reads `llm.last_usage` (`prompt_tokens`, `completion_tokens`), fallback `len // 3`.
  - `check_budget_allowed(stores, settings=None, *, now=None) -> bool` (`L58-87`): returns `False` if env cap `<= 0` or `doc["circuit_open"] is True`; compares `total_cost_usd`/`total_tokens` against static `cfg` (NOT DB cap); trips `circuit_open=True` via `update_one` if exceeded.
  - `record_budget_blocked(stores, settings=None, *, now=None) -> dict` (`L90-122`): upserts `day`, `$inc: {blocked_count: 1}`, `$set: {circuit_open: True, budget_limit_usd, token_limit, updated_at, schema_version}`.
  - `record_ai_usage(stores, settings=None, *, prompt_tokens=0, completion_tokens=0, now=None) -> dict` (`L125-181`): computes `cost_delta` from hardcoded constants, upserts `day` with `$inc` (`prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `call_count`) and `$set` (`budget_limit_usd`, `token_limit` from static `cfg`), then re-reads `doc` and trips `circuit_open=True` in a 2nd `update_one` if over `cfg`. **No `operation` param or `breakdown` map yet.**
  - `BudgetGuard.check_and_allow(...)` (`L188-194`) and `BudgetGuard.record_usage(stores, settings=None, *, prompt_tokens=0, completion_tokens=0, blocked=False, now=None)` (`L197-214`): thin wrappers over the 3 functions above.

### 1.2 Budget Callers (None Pass Operation Tag Yet)
- `ai/safety.py:243-244, 282-288` (`screen_clusters`): `check_budget_allowed`, `record_budget_blocked`, `record_ai_usage` -> candidate tag `stage1_screen`.
- `ai/summarizer.py:236-237, 278-284` (`summarize_cluster`): `check_budget_allowed`, `record_budget_blocked`, `record_ai_usage` -> candidate tag `stage2_summary`.
- `ai/qa_engine.py:371-372, 397-403` (`answer_question`): `BudgetGuard.check_and_allow`, `BudgetGuard.record_usage(blocked=True)`, `BudgetGuard.record_usage(...)` -> candidate tag `ai_qa`.
- `ai/digest_engine.py:172-173, 206-212` (`generate_radar_digest`): `BudgetGuard.check_and_allow`, `BudgetGuard.record_usage(blocked=True)`, `BudgetGuard.record_usage(...)` -> candidate tag `radar_digest`.
- `pipeline/runner.py:195`: `check_budget_allowed(stores, settings)` pre-gates auto-summarize loop before calling `summarize_cluster`.

### 1.3 Storage & Stream Note (`storage/stores.py`, `bus/streams.py`)
- `PulseHubStores.ai_budget_daily` (`stores.py:971-972`): `self.mongo_db["ai_budget_daily"]`; index `uk_day` (`[("day", 1)], unique=True`) at `stores.py:1071`.
- **No runtime settings/config collection** exists yet across all 15 collections in `stores.py:923-980`.
- **Stream timeout note (`bus/streams.py:178-188, 430-516`)**: `_fetch_stream_batch` only catches `"NOGROUP"` on `redis_client.xreadgroup(...)` and re-raises everything else, so `redis.exceptions.TimeoutError` propagates uncaught out of `consume_worker_streams`.

## 2. Java Control Plane (`apps/api-java/`)

- **No `AiBudgetDailyDocument` or `AiBudgetDailyRepository` exists**; services query `"ai_budget_daily"` directly via `MongoTemplate` + `org.bson.Document`.
- **Routes (`AdminController.java:39-40, 60-63, 126-129`, `@RequireAuth(roles={"admin"})`)**:
  - `GET /api/v1/admin/overview` -> `ApiResponse<AdminOverviewResponse>`
  - `POST /api/v1/admin/ai-budget/reset-circuit` -> `ApiResponse<AdminAiBudgetPayload>` (note: `/reset-circuit`, not `/reset`).
- **Services**:
  - `AdminOverviewService.getOverview()` (`L33, 81-136`): hardcoded `DEFAULT_BUDGET_LIMIT_USD = 5.0`; reads today's UTC doc from `ai_budget_daily` (`total_cost_usd`, `budget_limit_usd`, `circuit_open`).
  - `AdminOpsService.resetAiBudgetCircuit()` (`L317-340`): `mongoTemplate.findAndModify` on `day == todayUtc` setting `circuit_open = false, updated_at = Instant.now()` (no upsert; returns fallback `0.0 / 5.0` if doc absent).
- **DTOs & Indexes**:
  - `AdminOverviewResponse.java:8-21`: exposes `ai_budget_used_usd`, `ai_budget_limit_usd`, `ai_circuit_open` (no token totals or `emergency_stop`).
  - `AdminAiBudgetPayload.java:8-13`: `day`, `circuit_open`, `total_cost_usd`, `budget_limit_usd`.
  - `MongoIndexInitializer.java:121-124`: ensures `uk_day` unique index on `ai_budget_daily.day`. `PulseHubProperties.java` has no AI budget fields.

## 3. Vue 3 Web (`apps/web/`)

- **Tabs (`views/AdminView.vue:87, 364-370, 658-737`)**: 4 tabs: `'overview'` (总览与安全), `'sources'` (信源矩阵), `'runs'` (流水线审计), `'dlq'` (死信队列).
- **Current AI Budget UI (`AdminView.vue:741-795`)**: Single card in `overview` tab showing USD usage vs limit progress bar, `已触发熔断` / `额度正常` badge, and a conditional `解除当日熔断` button (`v-if="aiCircuitOpen"`). No token metrics, breakdown, cap/pricing editor, emergency stop toggle, or history table/chart.
- **API & Types**: `services/admin.ts:15-17, 71-75` (`fetchAdminOverview`, `resetAdminAiBudgetCircuit`); `types/admin.ts:104-109` (`AdminAiBudgetPayload`); `types/auth.ts:62-75` (`AdminOverviewPayload`).
- **ECharts Ready**: `echarts` `^5.6.0` is installed (`apps/web/package.json:13`); `components/trends/TrendSparklineChart.vue:2-14` already uses tree-shaken `echarts/core` (`LineChart`, `GridComponent`, `TooltipComponent`, `CanvasRenderer`). Adding `BarChart`/`LegendComponent` needs no new dependencies.

## 4. Contracts (`contracts/`)

- `contracts/mongodb-schema.md:12, 49`: defines 15 collections; `ai_budget_daily` fields: `day`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `total_cost_usd`, `budget_limit_usd`, `token_limit`, `circuit_open`, `blocked_count`, `call_count`, `updated_at`, `schema_version` (`uk_day` unique). No settings collection yet.
- `contracts/openapi-skeleton.yaml`: `GET /api/v1/admin/overview` (`L703-716`, `AdminOverviewPayload` `L1342-1357`) and `POST /api/v1/admin/ai-budget/reset-circuit` (`L897-910`, `AdminAiBudgetPayload` `L1489-1496`).

## 5. Files Found

| Path | Role |
| :--- | :--- |
| `apps/worker-py/src/pulsehub_worker/ai/budget.py` | Daily AI budget check, usage/block recording, hardcoded pricing |
| `apps/worker-py/src/pulsehub_worker/config.py` | Static env defaults (`AI_DAILY_BUDGET_USD`, `AI_DAILY_TOKEN_LIMIT`) |
| `apps/worker-py/src/pulsehub_worker/ai/{safety,summarizer,qa_engine,digest_engine}.py` | All 4 LLM budget callers (no op tags yet) |
| `apps/worker-py/src/pulsehub_worker/pipeline/runner.py` | Pre-loop budget gate before auto-summarize |
| `apps/worker-py/src/pulsehub_worker/storage/stores.py` | Mongo collection accessors & `ai_budget_daily` index |
| `apps/worker-py/src/pulsehub_worker/bus/streams.py` | Redis Streams consumer loop (`xreadgroup` timeout propagation) |
| `apps/api-java/src/main/java/com/pulsehub/api/api/AdminController.java` | `/api/v1/admin/*` routes (`overview`, `ai-budget/reset-circuit`) |
| `apps/api-java/src/main/java/com/pulsehub/api/service/Admin{Overview,Ops}Service.java` | Raw `MongoTemplate` reads & `resetAiBudgetCircuit` |
| `apps/api-java/src/main/java/com/pulsehub/api/api/dto/Admin{OverviewResponse,AiBudgetPayload}.java` | Existing admin overview & AI budget DTOs |
| `apps/api-java/src/main/java/com/pulsehub/api/config/MongoIndexInitializer.java` | Java-side `ai_budget_daily.uk_day` index setup |
| `apps/web/src/views/AdminView.vue` | 4-tab admin console & current AI budget card |
| `apps/web/src/services/admin.ts` & `apps/web/src/types/{admin,auth}.ts` | Admin API client & TypeScript contracts |
| `apps/web/src/components/trends/TrendSparklineChart.vue` | Reference tree-shaken `echarts/core` component |
| `contracts/mongodb-schema.md` & `contracts/openapi-skeleton.yaml` | Cross-language Mongo & OpenAPI source of truth |

## 6. Relevant `.trellis/spec/` Candidates

- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/frontend/type-safety.md`
- `.trellis/spec/frontend/quality-guidelines.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

## 7. Caveats & Edge Cases

1. **Reset-circuit re-trip trap**: `AdminOpsService.resetAiBudgetCircuit()` sets `circuit_open=false`, but `check_budget_allowed()` immediately re-trips `circuit_open=True` on the next call if `used_usd >= limit` or `used_tokens >= limit` still holds; raising dynamic caps (or explicit override) is needed to actually resume.
2. **Manual emergency stop vs auto-circuit**: Store `emergency_stop` in a persistent runtime config doc (e.g. `system_settings` / `ai_budget_config`) so it survives UTC midnight rollover and overrides `circuit_open=false`; `reset-circuit` must NOT silently clear an active manual emergency stop (use dedicated stop/resume or explicit flag).
3. **Static env clobbering**: `record_ai_usage` & `record_budget_blocked` currently `$set` `budget_limit_usd` and `token_limit` from `WorkerSettings`; worker must resolve runtime config from MongoDB (fallback to env) so it does not overwrite admin-updated caps.
4. **Backward compatibility (`breakdown`)**: Existing `ai_budget_daily` docs have no `breakdown` subdoc; Mongo `$inc` on dotted paths (`breakdown.<op>.total_tokens`) safely creates nested objects on legacy docs, while Java/Vue must default missing `breakdown` or op keys to `0`.
5. **Historical cost stability & zero-filled ledger**: Runtime unit-price edits should affect future `cost_delta` only (do not retroactively rewrite past `total_cost_usd`); 7d/30d ledger queries must zero-fill missing UTC days for clean ECharts rendering.
6. **Non-atomic trip & existing tests**: `record_ai_usage` does `update_one` + `find_one` + conditional `update_one` (consider `find_one_and_update(..., return_document=AFTER)`); existing offline tests live in `AdminOpsServiceTest`, `AdminOverviewServiceTest`, `AuthAndAdminControllerTest`, `test_slice3_features.py`, `test_slice5_ai_rpc.py`, `test_storage_dedup.py`.

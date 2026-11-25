# Research: Prototype Audit (`truth-pulse-demo`)

- **Query**: Read-only architecture, storage, ingestion, cleaning, AI pipeline, safety gateway, Agentic RAG, and API audit of `D:\code\Workspace\bigdata\truth-pulse-demo` to inform PulseHub (`d:\code\Workspace\pulsehub`) Milestone 1 architecture design and `.trellis/spec/` conventions.
- **Scope**: `docker-compose.yml`, `requirements.txt`, `src/*.py`, `scripts/{incremental_crawl,scale_crawl,cluster_and_verify}.py`, `static/index.html` (targeted scan), `docs/{requirements-v1,project-report}.md`. Excluded `.env`, `.venv`, `outputs/`, and `probe*` scripts.
- **Date**: 2026-11-25

---

## 1. Prototype Directory Layout & Runtime Dependencies

### 1.1 Directory Overview
- **Core package (`src/`)**: 10 flat modules (`config.py`, `storage.py`, `extractors.py`, `cleaners.py`, `sources.py`, `sources_extra.py`, `ai_pipeline.py`, `analytics.py`, `rag_agent.py`, `app.py`) totaling ~2,740 lines (excluding blank/comments). No subpackages, no domain/service/repository layering, no Pydantic models, and **no `tests/` directory**.
- **Operational scripts (`scripts/`)**: `incremental_crawl.py` (143L), `scale_crawl.py` (342L), `backfill_history.py` (209L), `backfill_mega.py` (161L), `cluster_and_verify.py` (435L), `stress_probe.py` (158L). Offline batch logic (embedding, Qdrant upsert, clustering, Stage-1 screening) lives in `scripts/cluster_and_verify.py` rather than importable `src/` services.
- **Frontend (`static/index.html`)**: Single **2,422-line monolithic vanilla HTML/CSS/JS** file (`static/index.html:1-2422`) with inline `<style>` (CSS `light-dark()` + `:has()` theme toggle at `static/index.html:17-39`), zero CDN/npm dependencies, and 15 direct `fetch("/api/...")` calls (`static/index.html:1510-2406`).
- **Infrastructure (`docker-compose.yml:1-36`)**:
  - `mongo:7.0` (`27018:27017`, DB `truth_pulse_demo`, no auth, no healthcheck)
  - `redis:7-alpine` (`6380:6379`, `--appendonly yes`, no password, no maxmemory/eviction policy, no healthcheck)
  - `qdrant/qdrant:latest` (`6333:6333`, `6334:6334`, unpinned `:latest` tag, no healthcheck)
  - App itself is **not** containerized (run directly via `python src/app.py` on `127.0.0.1:8050`).

### 1.2 Dependency Manifest Drift (`requirements.txt:1-12`)
`requirements.txt` only declares 12 packages (`httpx`, `beautifulsoup4`, `lxml`, `trafilatura`, `feedparser`, `akshare`, `pymongo`, `redis`, `qdrant-client`, `openai`, `python-dotenv`, `rich`), **omitting at least 4 runtime-critical packages imported directly in `src/`**:
- `fastapi` (`src/app.py:9`)
- `uvicorn` (`src/app.py:375`)
- `langgraph` (`src/rag_agent.py:9`)
- `jieba` (`src/analytics.py:9`)

### 1.3 Configuration (`src/config.py:10-24`)
Frozen dataclass reading `os.getenv(...)` at import time (`load_dotenv()` side effect on import). Missing config entries that are instead **hardcoded in source**:
- `SILICONFLOW_RERANK_URL` / `SILICONFLOW_RERANK_MODEL = "BAAI/bge-reranker-v2-m3"` (`src/rag_agent.py:17-18`)
- `COLLECTION_NAME = "truth_pulse_articles"` (`src/ai_pipeline.py:12`)
- `VECTOR_DIM = 1024`, `MIN_UTC_ISO = "2026-10-15T00:00:00"`, `sim_threshold = 0.74` (`scripts/cluster_and_verify.py:32-33,168`)
- `MIN_UTC_ISO = "2026-11-01T00:00:00"` (`scripts/scale_crawl.py:24` — inconsistent with `cluster_and_verify.py`!)

---

## 2. Storage & Data Layer Audit

### 2.1 Actual Multi-Store Schemas

#### MongoDB 7.0 (`truth_pulse_demo`) — 6 Active Collections + 1 Dead Collection
1. **`raw_articles`** (written in `src/storage.py:83-107`, mutated in `scripts/cluster_and_verify.py:118-121,305-307`, `src/app.py:206`):
   - Fields: `source_id`, `source_name`, `layer` (`L1_FULL` | `L2_HOT` | `L2_STUB`), `tier` (`T1` | `T2` | `T3`), `title`, `url`, `published_at` (raw), `published_at_utc` (ISO-8601 **string**, not BSON `datetime`), `summary` (`content[:240]`), `content`, `content_len`, `fingerprint` (SHA-256), `is_video_stub` (bool), `fetched_at` (BSON UTC `datetime`), optional `last_seen_at`, `rank`, `heat_score`, `raw_meta` (`{media_source, comment_count}`), later patched with `qdrant_indexed` (bool), `qdrant_point_id` (int), `safety_blocked` (bool).
   - Existing indexes (`src/storage.py:32-33`): `(fingerprint ASC, unique=True)`, `(source_id ASC, fetched_at DESC)`.
2. **`heat_timeseries`** (MongoDB native Time-Series collection, `timeField="ts"`, `metaField="meta"`, `granularity="minutes"`, `src/storage.py:36-43,111-122`):
   - Document: `{ts: datetime, meta: {source_id, title[:80]}, rank: int, heat_score: float}`.
3. **`event_clusters`** (written in `scripts/cluster_and_verify.py:272-302`, updated in `src/app.py:201-216`):
   - Document: `{cluster_id, safe_to_display, category, risk_tag, screened_at, distinct_sources, article_count, l1_long_count, sources[], tier_breakdown{T1,T2,T3}, coverage_tag, sample_titles[], article_refs[{source_name, tier, title, url, published_at_utc, content_len}]}`.
   - **Zero indexes created.**
4. **`events`** (Stage-2 summarized output, `src/ai_pipeline.py:307-330`, `src/app.py:212`):
   - Document: `{cluster_id, safe_to_display, category, risk_tag, sources[], tier_breakdown, coverage_tag, distinct_sources, article_count, article_refs[], summary_data{neutral_title, summary, is_coherent_event, excluded_articles[], key_metrics[], entities[], timeline[], facets[]}, schema_version: 2}`.
   - **Zero indexes created.**
5. **`subscriptions`** (`src/app.py:233-239`): `{cluster_id, subscribed_at}`. **Zero indexes created.**
6. **`keyword_subscriptions`** (`src/app.py:332,359-363`): `{keyword, created_at}`. **Zero indexes created.**
7. **`hot_snapshots`** (`src/storage.py:34`): Index `(source_id ASC, fetched_at DESC)` is created, **but the collection is never read or written anywhere in `src/`** (dead schema).

#### Redis 7 (`src/storage.py:82,126`, `src/analytics.py:81-85,172`, `src/app.py:208,271`)
- `truth_pulse:seen_fingerprints` (**SET**, no TTL): unbounded SHA-256 fingerprint dedup set.
- `truth_pulse:realtime_titles` (**ZSET**, no TTL/decay): weighted title counter (`+3.0` for `L1_FULL`, `+1.5` for others); written in `src/storage.py:125-126` and **never read by any API endpoint**.
- `truth_pulse:kw_stats:v3:{days}:{limit}` (**STRING JSON**, TTL `300s`): cached `compute_keywords_and_bursts` result. Invalidated via blocking `redis_client.keys("truth_pulse:kw_stats:*")` (`src/app.py:208,271`, `scripts/cluster_and_verify.py:401`).

#### Qdrant (`truth_pulse_articles`, `scripts/cluster_and_verify.py:66-70,96-115`)
- Vector config: `1024`-dim `Distance.COSINE` (`BAAI/bge-m3`).
- Point ID: 60-bit integer from MD5 of SHA-256 fingerprint: `int(hashlib.md5(fp.encode()).hexdigest()[:15], 16)` (`scripts/cluster_and_verify.py:36-37`).
- Payload: `{mongo_id, fingerprint, source_id, source_name, tier, layer, title, url, published_at_utc, content_len}`.
- **No payload indexes created** (causes filter-delete fallback warning at `scripts/cluster_and_verify.py:59-60`), and **`safety_blocked` is never synced to Qdrant payload**.

### 2.2 Critical Storage & Connection Debt to Fix in PulseHub
1. **Severe Connection Leak on Every Request (`src/app.py:44-45`)**: `get_storage()` instantiates a fresh `DemoStorage()` — creating new `MongoClient`, `redis.Redis`, and `QdrantClient` pools and re-running `_ensure_collections()` (`create_index` x3 + `list_collection_names`) — on **every single HTTP request**, and never closes them. Must become FastAPI `lifespan` singleton pools with clean shutdown.
2. **Broken `heat_timeseries` Updates (`src/storage.py:95-122`)**: Because `if added == 0: ... continue` exits early on duplicate fingerprints, `heat_timeseries.insert_one(...)` only executes the **first** time a hot-board item is seen. Subsequent rank/heat changes for the same URL/title are silently discarded, breaking hotness trajectory tracking.
3. **Redis-Before-Mongo Dedup Race (`src/storage.py:82-107`)**: `redis_client.sadd` executes *before* `db.raw_articles.update_one(..., upsert=True)`. If MongoDB fails, Redis permanently marks the article seen and drops it forever.
4. **Missing Indexes on Hot Query Paths**:
   - `raw_articles` is queried by `url` (`$in`), `published_at_utc` (`$gte`/sort), `safety_blocked`, `is_video_stub`, `raw_meta.comment_count` (sort), and unanchored `$regex` on `title`/`summary` (`src/rag_agent.py:195-253`, `src/analytics.py:92-105,199-216,280-296`) — **none** of those fields are indexed!
   - `event_clusters.cluster_id`, `event_clusters.safe_to_display`, `event_clusters.article_refs.url`, `events.cluster_id`, `subscriptions.cluster_id`, `keyword_subscriptions.keyword` all lack indexes.
5. **Non-Atomic Cluster Replacement (`scripts/cluster_and_verify.py:300-302`)**: `event_clusters.delete_many({})` followed by `insert_many(...)` exposes an empty-feed window (or total data loss on crash) to live API readers.
6. **String Timestamps (`published_at_utc`)**: Stored as ISO strings rather than BSON `datetime`, complicating range queries, timezone safety, and TTL policies.
7. **Unprotected Redis Cache Calls (`src/analytics.py:83,172`)** & **Blocking `KEYS *` (`src/app.py:208,271`)**: Redis outage crashes analytics endpoints; `KEYS` blocks single-threaded Redis.

---

## 3. Ingestion, Extraction & Cleaning Audit

### 3.1 Exact Connector Inventory (Reconciling 24 Functions vs 28 Active Channels vs 30 Total `source_id`s)
There are **27 raw `fetch_*` functions** across `src/sources.py` (12) and `src/sources_extra.py` (15). Removing **3 legacy duplicates** (`fetch_chinanews` superseded by `fetch_chinanews_scroll`; `fetch_sina_roll` superseded by `fetch_sina_channel(lid="2509")`; `fetch_163_hot` superseded by `fetch_netease_channel(board_id="BBM54PGAwangning")`) yields **24 unique connector functions**. When parameterized channels (CCTV x2, Sina x4, NetEase x3) are instantiated, **`scripts/incremental_crawl.py:58-87` runs 28 active channels** (plus 2 inactive functions in `src/sources.py`: `fetch_36kr` and `fetch_thepaper`). Note: `docs/project-report.md:75` mentions `B站公开热门榜`, which **does not exist in code**.

| # | Connector Function | File:Line | Protocol | Instantiated `source_id`(s) | Tier | Layer | Active in `incremental_crawl`? |
|---|---|---|---|---|---|---|---|
| 1 | `fetch_cls_telegraph` | `sources.py:193` | AKShare (`stock_news_global_cls` / `stock_info_global_cls`) | `cls_telegraph` | T1 | `L1_FULL` | Yes (`app.py:253` too) |
| 2 | `fetch_thepaper_hot` | `sources.py:359` | JSON (`rightSidebar`) + detail HTML | `thepaper_hot` | T1 | `L1_FULL` | Yes (`app.py:255` too) |
| 3 | `fetch_thepaper` | `sources.py:117` | HTML homepage scrape + detail HTML | `thepaper` | T1 | `L1_FULL` | **No** (not in `SOURCE_REGISTRY`) |
| 4 | `fetch_chinanews_scroll` *(dup: `fetch_chinanews` RSS at `sources.py:99`)* | `sources_extra.py:198` | HTML scroll pages (`news{pg}.html`) + detail | `chinanews` | T1 | `L1_FULL` | Yes (`scale_chinanews`) |
| 5 | `fetch_cctv_channel` | `sources_extra.py:26` | JSONP (`{channel}_{pg}.jsonp`) + detail | `cctv_china`, `cctv_society` | T1 | `L1_FULL` | Yes (`scale_cctv`, 2 channels) |
| 6 | `fetch_qstheory` | `sources_extra.py:246` | HTML homepage + URL regex + detail | `qstheory` | T1 | `L1_FULL` | Yes |
| 7 | `fetch_xinhua` | `sources_extra.py:302` | HTML homepage + URL regex + detail | `xinhua` | T1 | `L1_FULL` | Yes |
| 8 | `fetch_qq_hot` | `sources.py:270` | JSON (`hot_ranking_list`) + detail | `qq_hot` | T2 | `L1_FULL` | Yes (`app.py:258` too) |
| 9 | `fetch_netease_channel` *(dup: `fetch_163_hot` at `sources.py:315`)* | `sources_extra.py:110` | JSONP (`artiList(...)`) + detail | `netease_hot` (`BBM54PGAwangning`), `netease_tech` (`BA8D4A3Rwangning`), `netease_finance` (`BA8E6OEOwangning`) | T2 | `L1_FULL` | Yes (`scale_netease`, 3 channels) |
| 10 | `fetch_sina_channel` *(dup: `fetch_sina_roll` at `sources.py:157`)* | `sources_extra.py:156` | JSON (`feed.mix.sina.com.cn/api/roll/get`) + detail | `sina_roll` (`2509`), `sina_tech` (`2515`), `sina_finance` (`2516`), `sina_china` (`2510`) | T2 | `L1_FULL` | Yes (`scale_sina`, 4 channels) |
| 11 | `fetch_yicai` | `sources_extra.py:73` | JSON AJAX (`getlatest`) + detail | `yicai` | T2 | `L1_FULL` | Yes (`scale_yicai`) |
| 12 | `fetch_eastmoney` | `sources_extra.py:349` | JSON (`getNewsByColumns`) + detail | `eastmoney` | T2 | `L1_FULL` | Yes |
| 13 | `fetch_wallstreetcn_live` | `sources_extra.py:391` | JSON (`apiv1/content/lives`) | `wallstreetcn_live` | T2 | `L1_FULL` | Yes (`app.py:254` too) |
| 14 | `fetch_wallstreetcn_articles` | `sources_extra.py:421` | JSON (`information-flow`, skips `is_paid`/`is_priced`) + detail | `wallstreetcn` | T2 | `L1_FULL` | Yes |
| 15 | `fetch_ithome` | `sources.py:75` | RSS (`_fetch_rss_entries`) + detail fallback | `ithome` | T2 | `L1_FULL` | Yes (`app.py:256` too) |
| 16 | `fetch_sspai` | `sources.py:83` | RSS + detail fallback | `sspai` | T2 | `L1_FULL` | Yes |
| 17 | `fetch_36kr` | `sources.py:91` | RSS + detail fallback | `36kr` | T2 | `L1_FULL` | **No** (not in `SOURCE_REGISTRY`) |
| 18 | `fetch_oschina` | `sources.py:109` | RSS + detail fallback | `oschina` | T2 | `L1_FULL` | Yes |
| 19 | `fetch_ifanr` | `sources_extra.py:16` | RSS + detail fallback | `ifanr` | T2 | `L1_FULL` | Yes |
| 20 | `fetch_geekpark` | `sources_extra.py:21` | RSS + detail fallback | `geekpark` | T2 | `L1_FULL` | Yes |
| 21 | `fetch_tmtpost` | `sources_extra.py:461` | RSS + detail fallback | `tmtpost` | T2 | `L1_FULL` | Yes |
| 22 | `fetch_qbitai` | `sources_extra.py:466` | RSS + detail fallback | `qbitai` | T2 | `L1_FULL` | Yes (`app.py:257` too) |
| 23 | `fetch_solidot` | `sources_extra.py:471` | RSS + detail fallback | `solidot` | T2 | `L1_FULL` | Yes |
| 24 | `fetch_baidu_hot` | `sources.py:228` | HTML regex `<!--s-data:(.*?)-->` | `baidu_hot` | T3 | `L2_HOT` | Yes (`app.py:259` too) |

*(Discontinued/purged sources in `REMOVED_SOURCES`: `{"bbc_zh", "sina_world"}` at `src/ai_pipeline.py:13`.)*

### 3.2 Connector Signature, Return Shape & Duplication Debt
- **Inconsistent signatures**: Simple connectors accept `(client: httpx.Client, limit: int = ...)`, while paginated ones take `(client, pages=..., pagesize=...)` or `(client, board_id, source_id, source_name, offsets=...)`, and `scripts/scale_crawl.py:32-253` **copy-pastes** 5 connectors (`sina`, `netease`, `yicai`, `chinanews`, `cctv`) just to inject `_is_seen(storage, ...)` pre-fetch dedup and `MIN_UTC_ISO` cutoff.
- **Untyped `dict[str, Any]` return items**: Common keys `{source_id, source_name, layer, tier, title, url, published_at, summary, content}`, optional `{rank, heat_score, raw_meta}`. No Pydantic validation.
- **Synchronous blocking I/O**: Every connector uses sync `httpx.Client` + hardcoded `time.sleep(0.08..0.25)` between detail requests. Concurrency is ad-hoc `ThreadPoolExecutor(max_workers=6)` in scripts, while `POST /api/ingest/refresh` runs 7 sources **sequentially** inside a FastAPI endpoint (`src/app.py:251-260`).
- **Zero retry / backoff / rate-limit / circuit-breaker**: Transient 429/5xx/timeouts fail the entire channel (`resp.raise_for_status()`); no per-domain concurrency cap or jittered backoff; single static `User-Agent` (`src/extractors.py:9-16`).

### 3.3 Extraction & Cleaning Rules (`src/extractors.py`, `src/cleaners.py`)
1. **Dual-Engine Extraction (`src/extractors.py:25-44`)**:
   - Primary: `trafilatura.extract(html, url=..., include_comments=False, include_tables=False, favor_precision=True)`; accepted if `len >= 80`.
   - Fallback: `BeautifulSoup(html, "lxml")` decomposing `script/style/nav/header/footer/aside`, joining `<p>` tags with `len >= 12`.
2. **Site-Specific Boilerplate Regexes (`src/cleaners.py:9-40`)**:
   - `thepaper*`: strip title prefix `^(推荐\s*\d+\s*|置顶\s+)`, body prefix `^(-\s*\+1\s*\n+|\+1\s*\n+)`, and duplicate leading title in body.
   - `sina*`: strip head `^炒股就看金麒麟分析师研报[^\n]*\n?` and tail `\n?(责任编辑[:：]|海量资讯、精准解读|VIP课程推荐|APP专享直播).*$`.
   - `netease*`: strip tail `\n?(本文来源[:：].*|责任编辑[:：].*)$`.
   - `yicai`: strip head `^\{\{aisd\}\}\s*(?:AI生成\s*免责声明\s*)?`.
   - `qstheory`: strip tail `\s*网站编辑\s*[-–—].*$`.
3. **Timestamp Normalization (`src/cleaners.py:44-92`)**:
   - Handles: `int`/`float` epoch, numeric string epoch (with `> 10_000_000_000` ms conversion), ISO-8601 (naive assumed `UTC+8`), Chinese portal formats (`%Y-%m-%d %H:%M:%S`, `%Y-%m-%d %H:%M`, `%Y/%m/%d %H:%M:%S`, `%Y-%m-%d`), yearless portal dates (`%m-%d %H:%M:%S`, `%m-%d %H:%M`), and RFC 2822 RSS (`parsedate_to_datetime`).
4. **Video-Stub Isolation (`src/cleaners.py:95-106`)**:
   - `L2_HOT` bypasses check (`("L2_HOT", False)`).
   - Video URL/title heuristic: `view\.inews\.qq\.com/a/\d+V0|m\.163\.com/news/article/V` or title starting with `("视频丨", "现场画面！")`.
   - Exempts `cls_telegraph` (short financial flashes). Otherwise, if `(is_video_url and len(content) < 120) or len(content) < 80`, downgrades to `("L2_STUB", True)`.

### 3.4 Hidden Edge Cases & Real Bugs Found in Ingestion/Cleaning
- **Bug 1 (`src/sources_extra.py:277-280`)**: `fetch_qstheory` unpacks `body, _, pub_raw = fetch_article_body(client, link)`, but `fetch_article_body` returns `(text, status_code, error)` (`src/extractors.py:47-56`)! `pub_raw` is actually `error` (`None` on success), so it always falls back to `{yyyy}-{mm}-{dd} 08:00:00`.
- **Bug 2 (`src/cleaners.py:50-51`)**: `normalize_published_at` handles millisecond timestamps for `str.isdigit()` (dividing by 1000 when `> 10_000_000_000`), **but forgets the ms check for `isinstance(raw_ts, (int, float))`**, which raises `OSError`/`ValueError` on ms numeric timestamps!
- **Bug 3 (`src/cleaners.py:78-83`)**: Yearless dates (`%m-%d %H:%M`) blindly assign `year=fb.year`. Around Jan 1, a Dec 31 article gets shifted +1 year into the future.
- **Bug 4 (`src/storage.py:16-18`)**: `make_fingerprint` hashes raw `url.strip()` without stripping tracking query params (`utm_*`, `from`, fragments) or normalizing `http` vs `https`, causing cross-crawl duplicates.
- **Bug 5 (`src/sources_extra.py:402` vs `src/cleaners.py:104`)**: `wallstreetcn_live` allows flashes with `len >= 25`, yet `classify_quality` only exempts `cls_telegraph` from the `<80` char `L2_STUB` downgrade — silently flagging legitimate short `wallstreetcn_live` flashes as video stubs!
- **Bug 6 (`src/sources.py:283`)**: `fetch_qq_hot` skips `articletype == "560"` (video/topic cards), and `fetch_cls_telegraph` (`sources.py:194`) imports `akshare` lazily (heavy pandas dependency, sync call, no timeout control).

---

## 4. AI Pipeline, Safety Gateway, Analytics & Agentic RAG Audit

### 4.1 Architecture & Coupling Points
- **Offline Clustering + Stage-1/Stage-2 (`scripts/cluster_and_verify.py` + `src/ai_pipeline.py`)**:
  - Incremental embedding via `BAAI/bge-m3` (`batch_size=16`, `title + "\n" + summary[:200]`, max 500 chars).
  - Full-corpus cross-source clustering: scrolls **all** Qdrant vectors into RAM, runs **N sequential HTTP `query_points(limit=8, score_threshold=0.74)`**, unions edges where `source_id_a != source_id_b`, filters `distinct_sources >= 2`, `l1_long (>=200c) >= 1`, `len(members) <= 25`.
  - Stage-1 `screen_clusters_batch`: batches 25 clusters/call to `deepseek-chat` (`temperature=0.0`, JSON mode) for `safe_to_display`, 5 `SAFE_CATEGORIES`, and `risk_tag`.
  - Stage-2 `summarize_cluster_with_deepseek`: selects up to 6 diverse articles (`_select_diverse_articles`), splits into `[A{i}-S{j}]` sentences (max 12 sents/article), calls `deepseek-chat` (`temperature=0.1`), back-hydrates `verbatim_quote` + `url` for `key_metrics`, `timeline`, `facets`.
- **Agentic RAG (`src/rag_agent.py`)**:
  - Cyclical `LangGraph` `StateGraph(RAGState)`: `START -> safety_and_rewrite -> hybrid_retrieve (Qdrant dense top-32 + MongoDB regex sparse top-30 -> RRF k=60 top-18) -> rerank_and_grade (SiliconFlow BAAI/bge-reranker-v2-m3, retry rewrite if top_score < 0.20 & attempts < 2) -> synthesize_and_verify (DeepSeek cited JSON + regex [Dn] programmatic audit) -> END`.
  - Supports `mode="search"` (exits after rerank) and `mode="rag_qa"`.
- **Zero-LLM Analytics (`src/analytics.py`)**:
  - `jieba.posseg` noun/entity extraction (`ALLOWED_POS = {"n","nr","ns","nt","nz","eng","vn"}`), Burst Detector (`r24 >= 4`, `distinct_sources >= 2`, `r24 / prior_daily_avg >= 1.8`), 30-day tier trend (`T1/T2/T3` + comment sum), Who-Watches overview, Markdown brief builders.

### 4.2 Critical Fail-Closed & Safety Enforcement Gaps
1. **Stage-2 Fail-OPEN Default (`src/ai_pipeline.py:226`)**: `safe_flag = bool(parsed.get("safe_to_display", True))` — if DeepSeek omits `safe_to_display` or returns empty JSON, Stage-2 defaults to **`True` (unsafe fail-open)**, contradicting Stage-1's fail-closed `False` (`src/ai_pipeline.py:119`).
2. **RAG Query Safety Fail-OPEN (`src/rag_agent.py:136,142-146`)**: Both missing `query_safe` (`parsed.get("query_safe", True)`) and **any LLM exception** (`except Exception: q_safe = True`) silently allow queries through!
3. **Stage-2 Blocked Articles Unblocked on Next Clustering Run (`scripts/cluster_and_verify.py:305-307`)**: Resets *all* `raw_articles.safety_blocked` to `False` before applying only Stage-1 blocks. Any cluster outside top-12 that was previously blocked by on-demand Stage-2 (`/summarize`) is silently resurrected!
4. **No JSON Parse / Timeout Protection in Stage-2 & RAG Synthesis (`src/ai_pipeline.py:218`, `src/rag_agent.py:473`)**: Bare `json.loads(...)` and bare `llm.chat.completions.create(...)` without retries, timeouts, or structured fallback crash requests with HTTP 500.
5. **Hallucinated Citations Not Dropped in Stage-2 (`src/ai_pipeline.py:231-294`)**: Unlike RAG's `[Dn]` stripper (`src/rag_agent.py:497-498`), Stage-2 keeps `key_metrics`, `timeline`, and `facets` contributions even when `cite_id` does not exist in `cite_lookup` (just omits `verbatim_quote`/`url`). Also `excluded_articles` returned by LLM is **never actually used** to prune `article_refs` or `article_count`.
6. **Inconsistent `risk_tag` Vocabulary**: Prompts specify `none | domestic_negative | domestic_sensitive | china_redline`, while code fallbacks emit `"parse_fallback"`, `"sensitive_politics"`, `"stage2_guard"` (`src/ai_pipeline.py:115,121,228`, `src/app.py:203`).

### 4.3 Performance, Sync/Async & API Contract Issues
1. **Per-Request Graph Recompilation & Client Recreation (`src/rag_agent.py:585-587`, `src/rag_agent.py:62`)**: Every `/api/search/semantic` call constructs new `OpenAI` clients, rebuilds & compiles the LangGraph `StateGraph`, and opens an unpooled `httpx.post` for reranking.
2. **Sync Routes Blocking / Threadpool Exhaustion (`src/app.py`)**: All routes are sync `def` (running in FastAPI's AnyIO threadpool), including long-running multi-second operations (`POST /api/ingest/refresh` crawls 7 sources synchronously; `POST /api/events/{id}/summarize` blocks on DeepSeek; `POST /api/search/semantic` chains 3-5 external API calls). No SSE streaming, no background job queue, no request deduplication/locking (concurrent clicks on `/summarize` trigger duplicate paid LLM calls!).
3. **Fragile `cluster_id` & Temporal Drift (`scripts/cluster_and_verify.py:168-193`)**:
   - `cluster_id = "evt_" + ordered[0]["fingerprint"][:10]` changes whenever an earlier article is backfilled, breaking `events` cache and `subscriptions`.
   - No publish-time window constraint on cosine edges (articles weeks apart merge), and single-linkage Union-Find chaining silently discards clusters exceeding 25 articles.
4. **API Route & Schema Inconsistencies (`src/app.py`)**:
   - No `/api/v1` versioning, no Pydantic request/response models (raw `payload: dict[str, Any]` at `app.py:284,354`), no unified error envelope or pagination on `GET /api/events` (loads entire `events` & `event_clusters` collections into memory on every call, `app.py:112-122`).
   - Legacy compatibility aliases baked into surface: `/api/events/{id}/verify` duplicates `/summarize` (`app.py:220-227`); `filter_mode` accepts both `"summarized"/"verified"` and `"coverage_focus"/"blindspot"` (`app.py:149-151`).
   - Mixed naming: `/api/analytics/who_watches` (snake_case) vs `/api/keyword-subscriptions` (kebab-case).
   - `category_filter` in `/api/search/semantic` only filters `related_clusters`, **not** retrieved `documents` (`src/rag_agent.py:319-325`).
   - N+1 MongoDB queries in `GET /api/keyword-subscriptions` (runs full regex `get_keyword_trend` per subscription, `app.py:336-338`) and `hybrid_retrieve_node` (`events.find_one` per cluster, `rag_agent.py:338`).
   - Redundant tokenization in `analytics.py:61,116` (`f"{title}。{title}..."` is immediately deduplicated by `set(...)`), plus hardcoded date stopwords (`"2026"`, `"11"`, `"apec"`, `analytics.py:40`).
   - `POST /api/keyword-subscriptions` does not check `_SENSITIVE_RE` on subscribed keyword (unlike `get_keyword_trend`).

---

## 5. What to Keep vs What to Redesign

| Area | **KEEP (Proven Domain Logic & Algorithms)** | **REDESIGN (Architecture, Contracts & Conventions)** |
|---|---|---|
| **Ingestion & Connectors** | Exact 24 public no-login domestic endpoints/APIs (RSS, JSON, JSONP, HTML regexes, AKShare CLS), T1/T2/T3 authority tier taxonomy, `REMOVED_SOURCES` blocklist policy | Unify under an async `BaseConnector` interface (`httpx.AsyncClient`), declarative registry (eliminate `sources.py` / `sources_extra.py` / `scale_crawl.py` duplication), shared pre-fetch dedup, retries/backoff, per-host rate limiter, and Pydantic `RawArticleIn` output |
| **Extraction & Cleaning** | `trafilatura` (precision-first, >=80c) + BS4 `<p>` fallback; 5 site-specific boilerplate regexes (`thepaper`, `sina`, `netease`, `yicai`, `qstheory`); 6-format UTC timestamp parser; `L2_STUB` video isolation concept | Fix numeric-ms timestamp bug & yearless New-Year rollover; normalize URLs before SHA-256 fingerprinting; make short-flash exemption data-driven (include `wallstreetcn_live` alongside `cls_telegraph`); store BSON `datetime` |
| **Multi-Store Data Layer** | 3-store separation of concerns: MongoDB (docs + native Time-Series), Redis (dedup + hot cache), Qdrant (`BAAI/bge-m3` 1024-dim cosine) | FastAPI `lifespan` singleton async pools (`motor` or `pymongo.AsyncMongoClient`, `redis.asyncio`, `AsyncQdrantClient`); Mongo-first or atomic dedup; fix `heat_timeseries` to log every rank observation; full index bootstrap + Qdrant payload indexes + `safety_blocked` sync; replace `KEYS *` with versioned keys/`SCAN`; atomic cluster upsert (no `delete_many({})`) |
| **Clustering & AI Pipeline** | Cross-source similarity clustering (`>=0.74`), two-stage safety funnel (cheap batch Stage-1 + on-demand Stage-2), `[A{i}-S{j}]` sentence-level citation grounding & back-hydration, neutral non-adversarial 5-category taxonomy & `facets`/`key_metrics`/`entities`/`timeline` schema | Move out of `scripts/` into modular async services; sliding time-window incremental clustering (72h window, stable `cluster_id`, no O(N) full rescan); **strict Fail-Closed everywhere** (Stage-1, Stage-2, RAG safety); single source of truth for `risk_tag` enum; drop unverified citations & honor `excluded_articles`; preserve Stage-2 blocks across re-clustering; per-cluster distributed lock to prevent duplicate LLM spend |
| **Agentic RAG & Analytics** | Cyclical LangGraph workflow (`safety_and_rewrite -> hybrid_retrieve (Dense+Sparse+RRF k=60) -> rerank_and_grade (bge-reranker-v2-m3, retry <0.20) -> synthesize_and_verify` with `[Dn]` audit); zero-LLM `jieba` Burst Detector (`>=1.8x`, `r24>=4`, `>=2` sources) & 30-day tier trends | Compile LangGraph once at startup with injected pooled async clients; fail-closed on LLM/network errors; apply `category_filter` to retrieval too; replace Mongo `$regex` full scans with text index or BM25/Qdrant sparse vectors; remove hardcoded date stopwords; graceful Redis cache fallback |
| **API & Frontend** | Functional scope (Event Workspace, 5 safe tracks, Safety Gateway stats capsule, Semantic RAG Q&A/Search, Keyword Radar/Burst/30d Trend, Brief Markdown/PDF export, Subscriptions) | Versioned `/api/v1/...` REST API with Pydantic v2 schemas, pagination, standardized error envelopes, consistent kebab-case paths, OpenAPI docs, background jobs (APScheduler/worker) for ingest & clustering; replace 2,422-line `static/index.html` with modern componentized frontend |

---

## 6. Files Found & Relevant `.trellis/spec/` Candidates

### Prototype Files Audited (Read-Only Reference)
| Path | Role |
|---|---|
| `D:\code\Workspace\bigdata\truth-pulse-demo\docker-compose.yml` | Docker stack: MongoDB 7.0 (`27018`), Redis 7 (`6380`), Qdrant (`6333/6334`) |
| `D:\code\Workspace\bigdata\truth-pulse-demo\requirements.txt` | Incomplete dependency manifest (missing `fastapi`, `uvicorn`, `langgraph`, `jieba`) |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\config.py` | Env-var settings dataclass |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\storage.py` | Multi-store wrapper, fingerprinting, dedup, `heat_timeseries` insert |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\extractors.py` | `trafilatura` + BeautifulSoup HTML body extraction |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\cleaners.py` | Site regex cleaning, timestamp normalization, `L2_STUB` isolation |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\sources.py` | 12 core connectors + `SOURCE_REGISTRY` |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\sources_extra.py` | 15 expanded connectors (CCTV, Yicai, NetEase, Sina, Qstheory, Xinhua, Eastmoney, WSCN, RSS) |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\ai_pipeline.py` | Stage-1 batch safety gateway & Stage-2 multi-facet objective summarizer |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\rag_agent.py` | LangGraph cyclical Agentic RAG (Hybrid RRF + BGE Reranker + Citation Audit) |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\analytics.py` | `jieba` keyword/burst radar, 30-day tier trends, Markdown brief generators |
| `D:\code\Workspace\bigdata\truth-pulse-demo\src\app.py` | FastAPI application (15 routes + static mount) |
| `D:\code\Workspace\bigdata\truth-pulse-demo\scripts\incremental_crawl.py` | 28-channel concurrent incremental crawl runner |
| `D:\code\Workspace\bigdata\truth-pulse-demo\scripts\scale_crawl.py` | Duplicated paginated crawlers with Redis pre-fetch dedup |
| `D:\code\Workspace\bigdata\truth-pulse-demo\scripts\cluster_and_verify.py` | Qdrant incremental embedding, Union-Find clustering, Stage-1/Stage-2 batch runner |
| `D:\code\Workspace\bigdata\truth-pulse-demo\static\index.html` | 2,422-line monolithic vanilla frontend calling 15 `/api/*` endpoints |
| `D:\code\Workspace\bigdata\truth-pulse-demo\docs\requirements-v1.md` | V1.1 product positioning & compliance boundary baseline |
| `D:\code\Workspace\bigdata\truth-pulse-demo\docs\project-report.md` | Architecture overview & productionization roadmap |

### Relevant `.trellis/spec/` Files (PulseHub — Currently Placeholder Templates to Populate)
- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/logging-guidelines.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/frontend/index.md` (plus `directory-structure.md`, `component-guidelines.md`, `hook-guidelines.md`, `state-management.md`, `type-safety.md`, `quality-guidelines.md` when frontend milestone starts)
- `.trellis/spec/guides/cross-layer-thinking-guide.md`
- `.trellis/spec/guides/code-reuse-thinking-guide.md`

---

## 7. Key Architecture & Convention Decisions to Align Before `design.md` & `.trellis/spec/`

1. **Async Stack Standard**: Standardize backend I/O on async (`pymongo` 4.x `AsyncMongoClient` or `motor`, `redis.asyncio`, `AsyncQdrantClient`, `httpx.AsyncClient`, `AsyncOpenAI`) vs sync-in-threadpool? (Async is strongly recommended for 24+ concurrent connectors + FastAPI + LangGraph `ainvoke`, with `akshare` isolated via `asyncio.to_thread`.)
2. **Package & Dependency Management**: Adopt `pyproject.toml` + `uv` (or `pip`/`ruff`/`mypy`/`pytest`) with strict lockfile and `pydantic-settings` for typed config (eliminating `requirements.txt` drift and hardcoded constants).
3. **Connector Scope & Registry**: Confirm whether PulseHub M1 includes all **28 active channels** (from 24 unique connectors) plus whether to revive or drop `36kr`, `thepaper` homepage, and unimplemented `bilibili_hot`.
4. **MongoDB Schema & Indexing Contract**: Store `published_at_utc` as native BSON `datetime` (UTC), define explicit Pydantic v2 models + startup index initializer for all 6 collections (dropping dead `hot_snapshots` & unused `realtime_titles` ZSET unless redesigned), and fix `heat_timeseries` to record every poll snapshot for hot-board items.
5. **Fail-Closed & Safety Audit Invariant**: Enforce strict Fail-Closed (`safe_to_display=False` / `query_safe=False`) on *all* LLM parse/timeout/network failures across Stage-1, Stage-2, and RAG; persist Stage-2 safety overrides independently so batch re-clustering can never unblock a previously archived cluster; sync `safety_blocked` to Qdrant payload filters.
6. **Incremental Clustering & Stable IDs**: Replace full-corpus O(N) Qdrant re-query + `delete_many({})` with a 72h sliding-window incremental clustering algorithm, stable cluster IDs (e.g., UUID preserved across member additions), and atomic upserts.
7. **API Contract & Frontend Target**: Confirm `/api/v1/*` prefix, unified response/error envelope, pagination defaults, and whether the fresh PulseHub frontend will be a dedicated SPA (e.g., React/Vite + TypeScript) served separately from FastAPI.

### Caveats / Open Questions
- Live database data/metrics in `outputs/` and `.env` were intentionally not inspected per read-only security constraints; corpus counts cited in Section 1/3 reflect `docs/project-report.md` and code logic only.
- External news site HTML/JSON schemas (especially JSONP endpoints for CCTV/NetEase and `s-data` HTML comment for Baidu) may drift over time; PulseHub M1 should pair connectors with fixture-based offline unit tests (`pytest` + `respx`/HTML fixtures) plus an optional live smoke test mark.

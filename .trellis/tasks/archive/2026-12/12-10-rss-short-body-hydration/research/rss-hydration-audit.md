# Research: RSS Short-Body Full-Article Hydration Audit

- **Query**: Audit `apps/worker-py` RSS ingestion, HTML body extraction, proxy/SSRF/rate-limit boundaries, and local MongoDB `raw_articles` short-body distribution.
- **Scope**: `apps/worker-py/pyproject.toml`, `connectors/fetcher.py`, `pipeline/cleaner.py`, `pipeline/cover_image.py`, `pipeline/runner.py`, `config.py`, `storage/stores.py`, and local MongoDB `pulsehub.raw_articles`.
- **Date**: 2026-12-10

---

## Findings

### 1. RSS 条目解析 `summary` / `content` / `content_clean` / `cover_image_url`

1. **抓取与解析入口 (`connectors/fetcher.py`)**：
   - `fetch_source()` (`fetcher.py:484-548`) 按 `connector_type` 分发：`eastmoney_json` -> `_parse_eastmoney_json`、`qstheory_html` -> `_fetch_qstheory_html`，其余走 `_parse_rss()` (`fetcher.py:193-234`)。
   - `_parse_rss()` 优先使用 `feedparser.parse(raw_bytes)` (`fetcher.py:200`)，若 `entries` 为空且 `bozo=True` 则回退到标准库 XML 解析 `_parse_rss_xml()` (`fetcher.py:121-190`)。
   - **Feedparser 路径 (`fetcher.py:207-233`)**：
     - `summary`: `entry.get("summary") or entry.get("description") or ""` (`fetcher.py:210`)
     - `content_html`: 取 `entry.get("content")[0].get("value")`；若无 `content` 列表则**直接回退为 `summary`** (`fetcher.py:211-216`)
     - `cover_image_url`: 调用 `extract_rss_cover_image(entry, content_html or summary, base_url=link)` (`fetcher.py:218`)，依次检查 `media_content`、`media_thumbnail`、`enclosures`/`links(rel=enclosure)`，最后回退到正文 HTML `<img>` (`cover_image.py:204-247`)。
   - **Stdlib XML 回退路径 (`fetcher.py:129-190`)**：
     - Atom (`feed/entry`)：`summary = _child_text(entry, "summary")`，`content_html = _child_text(entry, "content") or summary` (`fetcher.py:142-143`)。
     - RSS 2.0 (`item`)：`summary = _child_text(item, "description")`，`content_html = _child_text(item, "encoded", "content") or summary` (`fetcher.py:171-172`)。
   - 两条路径均仅截取 `entries[: source.effective_max_items()]`（默认 `max_items_per_run=15`，`fetcher.py:60,67-71`）。

2. **清洗与入库 (`pipeline/cleaner.py` & `pipeline/runner.py`)**：
   - `run_once()` (`runner.py:123-128`) 对每个 `RawCandidate` 依次执行 `clean_article(raw_item)` 和 `upsert_article_mongo_first(stores, cleaned)`。
   - `clean_article()` (`cleaner.py:279-314`)：
     - 分别对 `raw.content_html` 和 `raw.summary` 调用 `_extract_html_text()` (`cleaner.py:285-286`)。
     - `body = extracted or summary_text or raw.title` (`cleaner.py:287`)。
     - `_denoise_text(raw.title, body, raw.source_id)` (`cleaner.py:252-276`)：先做站点正则去噪，随后若 `clean_body.startswith(clean_title)` 则**剥离标题前缀** (`cleaner.py:271-272`)。注意：当 RSS 无 `summary`/`content` 时（如 `huggingface_blog`），`body` 回退为 `raw.title`，随后被 271-272 行剥离成空串 `""`。
     - `summary`: `clean_summary[:500]`（取 `summary_text or clean_body[:240]`，`cleaner.py:290,305`）。
     - `content_clean`: `clean_body`；`content_len`: `len(clean_body)` (`cleaner.py:306-307`)。
     - `cover_image_url`: `sanitize_image_url(raw.cover_image_url, base_url=article_url) or extract_rss_cover_image(None, raw.content_html or raw.summary, base_url=article_url)` (`cleaner.py:293-295`)。另：Stage-2 摘要时若仍缺封面图且 `og_fallback_enabled=True`，`summarizer.py:403-407` 会调用 `fetch_og_image_safe()` 抓取前 32KB 提取 `og:image`。
   - `upsert_article_mongo_first()` (`cleaner.py:317-341`) 使用 `{"$setOnInsert": doc}` 按 `fingerprint` 幂等插入 `raw_articles`（已存在文章不会被覆盖，因此历史短正文需要专门回填逻辑）。

---

### 2. 已安装 HTML 解析库与 `qstheory` HTML 适配器机制

1. **已安装依赖 (`apps/worker-py/pyproject.toml:10-23`)**：
   - HTTP：`httpx>=0.27`、`tenacity>=8.3`
   - RSS/HTML 解析：`feedparser>=6.0`、`trafilatura>=1.12`、`beautifulsoup4>=4.12`、`lxml>=5.2`
   - 未安装 `readability-lxml` 等其他抽取库。

2. **现有正文抽取器 (`cleaner.py:210-249`, `_extract_html_text`)**：
   - 若文本不含 `<` 和 `>` 直接原样返回 (`cleaner.py:216-217`)。
   - 优先使用 `trafilatura.extract(raw, include_comments=False, include_tables=False, favor_precision=True)`，但**仅当抽取结果 `len >= 80` 时采纳** (`cleaner.py:222-229`)。
   - 否则回退到 `BeautifulSoup(raw, "lxml")`（异常时降级 `html.parser`），移除 `script/style/nav/header/footer/aside/noscript` 标签，优先拼接 `len >= 12` 的 `<p>` 段落，无 `<p>` 时取 `soup.get_text("\n", strip=True)` (`cleaner.py:233-249`)。

3. **`qstheory_html` 适配器两段式抓取 (`fetcher.py:272-426`)**：
   - 编码解码：`_decode_html_bytes()` 先尝试 `utf-8`，失败则回退 `gb18030` (`fetcher.py:272-276`)。
   - 列表页解析：`_extract_qstheory_links()` (`fetcher.py:279-311`) 用 `BeautifulSoup(..., "html.parser")` + 正则 `_QSTHEORY_ARTICLE_RE` 提取去重文章链接并按日期倒序，截断至 `source.effective_max_items()` (`stores.py:222` 配置为 `10`)。
   - 复用连接池：`_fetch_qstheory_html()` (`fetcher.py:381-426`) 复用外部传入的 `client` 或创建一个共享的 `httpx.Client(proxy=proxy_url, timeout=article_timeout, follow_redirects=True, trust_env=False)`。
   - 单篇隔离与超时：单篇超时 `min(10.0, source.timeout_seconds)`，重试次数 `min(2, source.retry_attempts)`；单篇失败记录 warning 并 `continue`，不拖垮整源 (`fetcher.py:394-414`)。
   - 详情页解析：`_parse_qstheory_article_html()` (`fetcher.py:325-378`) 提取 `meta` 标签（`title/og:title`、`publishdate/pubdate/article:published_time`、`description/og:description`、`og:image/twitter:image`），正文复用 `cleaner._extract_html_text(article_html)` 并去噪。

---

### 3. 代理隔离、SSRF 防护与超时/限流安全边界

1. **代理隔离 (`config.py:33,71-76` & `fetcher.py:499-507`)**：
   - `WorkerSettings.resolved_proxy_for_source(cfg.use_proxy)` 仅在 `cfg.use_proxy=True` 且配置了 `OUTBOUND_PROXY_URL` 时返回代理 URL，否则返回 `None` (`config.py:71-76`)。
   - 所有自建 `httpx.Client` 均显式设置 `trust_env=False` (`fetcher.py:423,466`、`cover_image.py:339`)，防止环境变量 `HTTP_PROXY`/`HTTPS_PROXY` 污染国内直连源。
   - 若 `cfg.use_proxy=True` 但未配置 `OUTBOUND_PROXY_URL`，`fetcher.py:506-507` 将超时收紧到 `min(cfg.timeout_seconds, 10.0)` 后尝试直连。
   - 注意：`cover_image.py:303-356` 的 `fetch_og_image_safe()` 当前**未接收 `proxy_url` 参数**，回抓文章原文若要支持海外源（如 `huggingface_blog`、`wired`、`bbc_*`、`techcrunch`）必须显式透传 `proxy_url` 并保持 `trust_env=False`。

2. **SSRF 防护 (`cover_image.py:49-112,311`)**：
   - 现有 `_validate_public_fetch_url(url, check_dns=True)` (`cover_image.py:82-111`) 已实现：仅允许 `http/https`，拒绝 `localhost`/`.local`/`.internal`/`.arpa`/单标签主机名，解析 DNS 并校验所有返回 IP 均为公网 IP（排除 `private/loopback/link_local/reserved/multicast/unspecified`）。
   - 注意点：
     1. `fetcher.py` 的 `_http_get_with_retry()` 使用 `follow_redirects=True` (`fetcher.py:465`) 且**未做 SSRF 校验**；而 `cover_image.py:323,338` 使用 `follow_redirects=False` 并限制 `MAX_OG_HTML_BYTES = 32KB` 流式读取。
     2. 若使用代理（`proxy_url` 不为空）时，本地 DNS 解析可能失败或受限于内网环境，直接 `check_dns=True` 可能导致海外源被误拦截；且若允许重定向，需对每一跳 `Location` 重检 SSRF 或禁用重定向。
     3. 全文 HTML 抓取需要比 32KB 更大的流式字节上限（如 1MB–2MB），同时防止超大响应内存溢出。

3. **超时 / 限流 / 熔断边界 (`fetcher.py` & `runner.py`)**：
   - 单源抓取条数上限：`SourceConfig.effective_max_items()` 默认 `15`（`fetcher.py:60,67-71`），`run_once` 按 `capped_items` 截断 (`runner.py:119`)。
   - 源级熔断：`runner.py:24-25,99-115,161-163` 对连续失败 ≥ 3 次的源熔断 30 分钟。
   - 若对 RSS 条目做回抓，需避免对已入库（`fingerprint` 已存在）的文章重复回抓，且需限制单次 `run_once` / 单源回抓篇数、单篇超时（如 5–10s）、复用 `httpx.Client`、以及单篇异常隔离。

---

### 4. 本地 MongoDB `raw_articles` 短正文分布（只读查询）

查询条件：`content_len < 80` 或 `content_clean` 包含 `"点击查看原文"`（连接 `WorkerSettings()` 默认 `mongodb://127.0.0.1:27019/pulsehub`）：

- **总文章数**：`1202`
- **命中总数（`content_len < 80` OR 包含 `"点击查看原文"`）**：`221`（占比 `18.39%`）
  - `content_len < 80`：`221`
  - `content_len < 100`：`345`（`28.70%`）
  - `content_clean` 包含 `"点击查看原文"`：`36`（全部来自 `infoq_cn`）

**按 `source_id` 分布（`matched=221`）**：

| `source_id` | 数量 | 典型样本特征 |
|---|---:|---|
| `huggingface_blog` | 46 | `content_clean == ""`（RSS 无正文，title 被 `_denoise_text` 剥离为空） |
| `infoq_cn` | 36 | `"点击查看原文>"` |
| `qbitai` | 25 | 仅标题或极短导语 |
| `chinanews_gj` | 20 | 短讯导语（<80 字） |
| `eastmoney_industry` | 19 | `eastmoney_json` 快讯短摘要 |
| `chinanews_gn` | 18 | 短讯导语（<80 字） |
| `chinanews_cj` | 11 | 短讯导语（<80 字） |
| `eastmoney_policy` | 11 | `eastmoney_json` 快讯短摘要 |
| `chinanews_sh` | 9 | 短讯导语（<80 字） |
| `cnbeta` | 5 | 短导语 |
| `wired` | 5 | 英文短导语（`use_proxy=True`） |
| `bbc_business` | 4 | 英文短导语（`use_proxy=True`） |
| `eastmoney` | 3 | `eastmoney_json` 快讯短摘要 |
| `techcrunch` | 3 | 英文短导语（`use_proxy=True`） |
| `people_finance` / `people_politics` / `people_world` | 各 1 (共 3) | 短讯/来源行 |
| `bbc_world` / `qstheory` / `mit_tech_review` | 各 1 (共 3) | 短导语 / 空正文 |

---

## Files Found

| Path | Role |
|---|---|
| `apps/worker-py/pyproject.toml` | 依赖声明（`httpx`, `tenacity`, `feedparser`, `trafilatura`, `beautifulsoup4`, `lxml`） |
| `apps/worker-py/src/pulsehub_worker/connectors/fetcher.py` | RSS/Atom/Eastmoney/Qstheory 抓取与解析、代理与重试控制 |
| `apps/worker-py/src/pulsehub_worker/pipeline/cleaner.py` | `_extract_html_text` 正文抽取、`_denoise_text` 去噪、`clean_article` 与 Mongo-first 去重 |
| `apps/worker-py/src/pulsehub_worker/pipeline/cover_image.py` | 封面图提取与 `_validate_public_fetch_url` SSRF 防护、32KB 流式抓取 |
| `apps/worker-py/src/pulsehub_worker/pipeline/runner.py` | `run_once` 单轮采集编排、单源熔断与数量截断 |
| `apps/worker-py/src/pulsehub_worker/config.py` | `OUTBOUND_PROXY_URL` 与 `resolved_proxy_for_source()` 代理隔离 |
| `apps/worker-py/src/pulsehub_worker/storage/stores.py` | `STARTER_SOURCES` 源配置与 `use_proxy`/`max_items_per_run` 默认值 |

---

## Relevant `.trellis/spec/` Files

- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/quality-guidelines.md`
- `.trellis/spec/guides/index.md`
- `.trellis/spec/guides/code-reuse-thinking-guide.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

---

## Caveats / Open Questions

1. **去重前过滤 vs 清洗后回抓**：`upsert_article_mongo_first` 使用 `$setOnInsert` 按 `fingerprint` 幂等写入；若在 `runner.py` 先用 `canonicalize_url` / `compute_fingerprint` 跳过已存在文章再做 HTML 回抓，可大幅降低重复抓取开销。
2. **标题被剥离为空的边界**：`huggingface_blog`（46 篇）`content_clean` 为 `""`，是因为 `body` 回退为 `raw.title` 后被 `cleaner.py:271-272` 剥离。回抓判定条件需包含空串/`content_len < 阈值` 或 `"点击查看原文"`。
3. **代理与 SSRF DNS 检查的冲突**：对 `use_proxy=True` 且配置了 `OUTBOUND_PROXY_URL` 的海外源（如 `huggingface_blog`、`wired`、`bbc_*`、`techcrunch`），若在无外网直连 DNS 的环境下执行 `socket.getaddrinfo`，`_validate_public_fetch_url(..., check_dns=True)` 可能直接返回 `False`。

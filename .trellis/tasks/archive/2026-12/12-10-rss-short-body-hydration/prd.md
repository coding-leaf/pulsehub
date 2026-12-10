# PRD — Slice 11: RSS Short-Body Full-Article Hydration & Backfill

## 1. Goal

Ensure RSS feeds that only emit titles, empty summaries, or short teaser text (e.g., `infoq_cn` `"点击查看原文>"`, `huggingface_blog` empty body, short `qbitai`/`chinanews`/`eastmoney` snippets) automatically hydrate full article body text from the article URL during ingestion—and backfill existing short-body articles in MongoDB—so Stage-2 summaries and AI Q&A have rich, factual source text.

## 2. Root Causes (Verified from `research/rss-hydration-audit.md`)

1. RSS ingestion (`fetcher.py` + `cleaner.py`) only parses XML `<content>` / `<description>` and never fetches the article HTML page when the RSS body is empty or a short teaser (`len < 100` or contains `"点击查看原文"`).
2. `cleaner.py` strips repeated title prefixes from fallback `raw.title`, leaving `huggingface_blog` with `content_clean == ""` (46 articles).
3. Out of `1202` local `raw_articles`, `221` have `content_len < 80` or `"点击查看原文"` (36 `infoq_cn` stubs, 46 `huggingface_blog`, etc.).

## 3. In Scope

1. **Safe Full-Article HTML Hydrator (`apps/worker-py`)**:
   - New helper `fetch_article_html_safe(url, *, proxy_url=None, timeout_seconds=10.0, max_bytes=1_048_576, client=None)` reusing SSRF public-URL validation (`_validate_public_fetch_url`), `follow_redirects=False` (or safe validated hop), `trust_env=False`, optional `proxy_url` support (skipping local DNS resolution when `proxy_url` is set so overseas proxied sources work cleanly), and streaming byte cap (`1 MB`).
   - Extract full text via existing `_extract_html_text` (`trafilatura` -> `BeautifulSoup(lxml)` `<p>` fallback) + `_denoise_text` + optional `cover_image_url` fallback (`og:image`) if missing.
2. **Ingest Pipeline Integration (`runner.py` / `cleaner.py`)**:
   - Trigger full-article hydration ONLY after dedup check (`is_duplicate` == False) AND when RSS cleaned body is short/stub (`content_len < 100` or `"点击查看原文"` in text or empty) AND per-source hydration cap (e.g. max 10 article fetches per source per poll cycle) to protect poll latency.
   - Adopt hydrated text only when it is strictly longer/richer than the RSS teaser (preserving existing text on fetch failure — graceful degradation).
3. **CLI Backfill Command & Local Data Backfill**:
   - Add `hydrate-short-articles` CLI subcommand in `cli.py` (`--limit`, `--source-id`, `--requeue-ready`) to safely backfill existing short-body `raw_articles` (updating `content_clean`, `content_len`, `cover_image_url` if missing) and optionally re-run `evt_5bdd3a5394b8` (`infoq_cn` Google Agent article) so the user can immediately verify the fix!
4. **Offline Unit Tests**:
   - Test short-body detection (`""`, `"点击查看原文>"`, `< 100` chars vs `>= 100` chars skipped), SSRF rejection (`127.0.0.1` / `169.254.169.254` / non-HTTP), `proxy_url` pass-through, per-source cap, graceful fallback on timeout/404, and mocked `trafilatura` HTML extraction.

## 4. Out of Scope

- Headless browser (Playwright/Selenium) rendering for heavy SPA paywalled sites.
- Rewriting Java API or Web frontend.

## 5. Acceptance Criteria

1. `needs_full_article_hydration(clean_text)` returns `True` for empty strings, `"点击查看原文>"`, and `< 100` chars, and `False` for normal full articles (`>= 100` chars without teaser markers).
2. `fetch_article_html_safe` enforces SSRF validation (`_validate_public_fetch_url`), `1 MB` cap, `proxy_url` isolation, and degrades gracefully without crashing ingestion on network/parse errors.
3. Deduplicated already-seen articles are NOT re-fetched during normal polling; new short-body RSS items are hydrated automatically up to the per-source cap.
4. `python -m pytest apps/worker-py/tests` and `cli health` pass; local `evt_5bdd3a5394b8` (`infoq_cn`) is backfilled with full article text and passes live AI Q&A verification.

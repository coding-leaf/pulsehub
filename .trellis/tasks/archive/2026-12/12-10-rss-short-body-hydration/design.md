# Technical Design — Slice 11: RSS Short-Body Full-Article Hydration & Backfill

## 1. Architecture & Data Flow

```
RSS Fetch (fetcher.py)
  └─► Per-article fingerprint check (runner.py: skip already-seen articles BEFORE hydration)
       └─► Initial clean (cleaner.py: _extract_html_text + _denoise_text)
            └─► needs_full_article_hydration(clean_text)?
                 ├─ NO (>= 100 chars, no stub marker) -> proceed to Mongo upsert
                 └─ YES (< 100 chars or "点击查看原文") & source_hydrated < cap (default 10):
                      └─► fetch_article_html_safe(url, proxy_url=...)
                           ├─ SSRF check (_validate_public_fetch_url; skip local DNS if proxy_url set)
                           ├─ httpx.Client(proxy=proxy_url, follow_redirects=False, trust_env=False) + 1MB cap
                           ├─ Re-run _extract_html_text + _denoise_text (+ extract og:image if cover missing)
                           └─ Adopt if len(hydrated_text) > len(clean_text) (else keep original)
```

## 2. Key Modules (`apps/worker-py`)

1. **`ingest/cover_image.py`**:
   - Parameterize `_validate_public_fetch_url(url, check_dns=True)` so proxied overseas fetches (`proxy_url` non-empty) validate scheme/host/literal-IP without failing on local DNS.
2. **`ingest/cleaner.py`**:
   - Export `extract_html_text(html)` (wrapper around `_extract_html_text`), `denoise_text(text)` (wrapper around `_denoise_text`), and `needs_full_article_hydration(clean_text: str) -> bool`:
     - True if `not clean_text.strip()`, or `"点击查看原文"` / `"阅读原文"` in `clean_text` with `len < 200`, or `len(clean_text.strip()) < 100`.
   - Add `fetch_article_html_safe(url, *, proxy_url=None, timeout_seconds=10.0, max_bytes=1_048_576, client=None) -> tuple[str, str | None]` returning `(extracted_clean_text, og_image_url)`:
     - Validates URL via `_validate_public_fetch_url(url, check_dns=not bool(proxy_url))`.
     - Streams response up to `max_bytes`, decodes UTF-8/charset fallback, extracts clean text (`extract_html_text` + `denoise_text`), and extracts `og:image` via `sanitize_image_url`.
     - Never raises to callers; returns `("", None)` on network/SSRF/parse errors.
3. **`pipeline/runner.py`**:
   - During per-source ingestion loop, check duplicate fingerprint BEFORE calling `clean_article` / hydration so existing articles never trigger extra HTTP requests.
   - When `needs_full_article_hydration(cleaned.content_clean)` and `hydrated_count < MAX_HYDRATIONS_PER_SOURCE` (10), call `fetch_article_html_safe(raw.url, proxy_url=proxy_url)` and update `cleaned` if `len(hydrated_text) > len(cleaned.content_clean)` (and fill `cover_image_url` if absent).
4. **`cli.py`**:
   - Add `hydrate-short-articles` (`--limit 50`, `--source-id`, `--recluster-events` optional) to backfill existing `raw_articles` matching `content_len < 100` or `"点击查看原文"` in MongoDB.

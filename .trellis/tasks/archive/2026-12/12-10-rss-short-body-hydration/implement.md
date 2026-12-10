# Implementation Plan — Slice 11

1. **`s11-worker-py`** (Inline or single `trellis-implement` worker in `apps/worker-py/**` only):
   - Update `ingest/cover_image.py` (`check_dns` option on `_validate_public_fetch_url`).
   - Update `ingest/cleaner.py` (`needs_full_article_hydration`, `fetch_article_html_safe`).
   - Update `pipeline/runner.py` (dedup-before-hydration + per-source hydration cap 10 + proxy isolation).
   - Update `cli.py` (`hydrate-short-articles` subcommand).
   - Add offline pytest unit tests in `apps/worker-py/tests/test_slice11_rss_hydration.py`.
2. **Verification & Backfill**:
   - Run `python -m pytest apps/worker-py/tests`, `cli health`, and all 7 project offline gates.
   - Run `hydrate-short-articles` on `infoq_cn` (and `evt_5bdd3a5394b8`) to backfill real article text locally, then verify live AI Q&A on `evt_5bdd3a5394b8` returns a rich, factual answer!
   - Restart `consume` + `run-scheduler`, update `.trellis/spec/`, confirm commit, archive, and push.

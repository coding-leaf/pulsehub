# Slice 3 Source Connectivity Probe Summary

> Real probe executed on 2026-11-25 against 46 candidate domestic/overseas whitelisted sources.

## Key Findings
1. **Direct-reachable Domestic Sources (High reliability, 200ms–3.7s)**:
   - `ai_tech`: `ithome` (60), `qbitai` (10), `36kr` (feedparser-tolerant), `infoq_cn` (20), `solidot` (20), `people_tech` (100, with images), `ruanyifeng` (with images), `pingwest` (feedparser-tolerant)
   - `business_industry`: `eastmoney` (`column=350&req_trace=1`, 25), `eastmoney_industry` (`column=351&req_trace=1`, 25), `chinanews_cj` (30), `people_finance` (100, with images)
   - `policy_macro`: `eastmoney_policy` (`column=345&req_trace=1`, 25), `chinanews_gn` (30), `people_politics` (100, with images)
   - `global_pulse`: `chinanews_gj` (30), `people_world` (100, with images)
   - `general_hot`: `chinanews_sh` (30), `cnbeta` (150), `gcores` (20, rich images)
2. **Overseas Whitelisted Sources (Reachable directly or via `OUTBOUND_PROXY_URL`)**:
   - `global_pulse`: `hackernews` (20), `techcrunch` (20), `theverge` (10, images), `arstechnica` (20, images), `wired` (50, images), `bbc_world` (29, images)
   - `business_industry`: `bbc_business` (51, images)
   - `ai_tech`: `mit_tech_review` (10, images), `huggingface_blog` (latest slice)
3. **Critical Engineering Takeaway**:
   - Previously `use_proxy=True` skipped overseas sources completely when `OUTBOUND_PROXY_URL` was blank. Updating `fetcher.py` to use proxy *when configured* and attempt direct fetch with strict timeout + per-source circuit breaker unlocks all 9 overseas sources immediately without compromising graceful degradation.
   - `eastmoney_json` endpoints require `&req_trace=1` to return non-empty news lists.
   - Some domestic feeds (e.g., `36kr`, `pingwest`) emit loose XML entities; `feedparser` handles them cleanly whereas strict `ET.fromstring` fails.
   - Cover image coverage can be boosted close to 100% on summarized Plaza events by combining RSS `media:content`/`enclosure`/`<img>` extraction during ingestion with a lightweight 3s/32KB `og:image` fallback for ready/summarizing clusters.

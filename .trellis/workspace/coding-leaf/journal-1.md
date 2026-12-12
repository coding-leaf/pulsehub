# Journal - coding-leaf (Part 1)

> AI development session journal
> Started: 2026-11-25

---



## Session 1: PulseHub V1 Blueprint & Monorepo Foundation
<!-- trellis-session: v=2 fp=fde318666e27159b -->

**Date**: 2026-11-25
**Task**: PulseHub V1 Blueprint & Monorepo Foundation
**Branch**: `main`

### Summary

Initialized Trellis (AGY/Claude/Codex/CodeBuddy) + trellis-agy overlay, aligned PulseHub V1 generalized multi-source event & radar SaaS architecture via /grill-me, scaffolded Java Spring Boot 3 + Python Worker + Vue 3 Monorepo with shared NoSQL/Streams/OpenAPI contracts and Docker Compose, passed all 6 offline quality gates, and updated .trellis/spec.

### Git Commits

| Hash | Message |
|------|---------|
| `c12cad0` | chore: initialize Trellis workflow, AGY overlay, and project specs |
| `f838e81` | feat: scaffold PulseHub V1 Monorepo foundation and shared contracts |

### Status

[OK] **Completed**


## Session 2: Slice 1: Core Pulse End-to-End MVP
<!-- trellis-session: v=2 fp=730c1f0bf9aa5336 -->

**Date**: 2026-11-25
**Task**: Slice 1: Core Pulse End-to-End MVP
**Branch**: `main`

### Summary

Archived legacy handover docs and obsolete tasks, upgraded contracts to v0.2 with shared fixtures, delivered Slice 1 vertical-slice MVP via 3-stack Swarm + independent verifier across worker-py (21 pytest), api-java (24 JUnit), and Vue 3 web, verified live Docker + run-once + Java API end-to-end, and updated backend/frontend quality guidelines.

### Git Commits

| Hash | Message |
|------|---------|
| `a7e535e` | docs(archive): archive legacy prototype handover docs and obsolete tasks |
| `b60109e` | feat(contracts): upgrade shared contracts to v0.2 with cross-language fixtures |
| `2b32cbd` | feat(slice1): deliver end-to-end core pulse MVP across worker-py, api-java, and web |
| `4a0489c` | docs(spec): record KISS, deep-module, and Slice 1 quality guidelines |

### Status

[OK] **Completed**


## Session 3: UI Design System Redesign & Stage-2 Depth Polish
<!-- trellis-session: v=2 fp=b0153c88d7a1d522 -->

**Date**: 2026-11-25
**Task**: UI Design System Redesign & Stage-2 Depth Polish
**Branch**: `main`

### Summary

Established .trellis/spec/frontend/design-system.md, redesigned apps/web into a Perplexity-style 64px slim icon-rail light-first editorial canvas (zero glow, natural Chinese copy, borderless Event Detail with adaptive metrics and instant cite highlighting, ready-only plaza feed), upgraded worker-py Stage-2 summary depth and configurable max_tokens (2048/4096) with live verification, and passed all web/worker gates.

### Git Commits

| Hash | Message |
|------|---------|
| `2e76051` | docs(spec): add frontend visual design system specification |
| `95227ad` | feat(web): redesign UI into Perplexity 64px icon-rail light-first editorial canvas |
| `f97ab5b` | feat(worker): deepen Stage-2 summary prompt, context window, and configurable max_tokens |

### Status

[OK] **Completed**


## Session 4: Slice 2: Auth RBAC, Quotas, Personal Topic Radars & Multi-Channel Delivery
<!-- trellis-session: v=2 fp=c4edd8de78b8c656 -->

**Date**: 2026-11-25
**Task**: Slice 2: Auth RBAC, Quotas, Personal Topic Radars & Multi-Channel Delivery
**Branch**: `main`

### Summary

Upgraded contracts to v0.3, delivered JWT/PBKDF2/AES-GCM auth & RBAC, atomic Mongo quotas & Redis Lua sliding-window rate limits, Qdrant radars_vec hybrid matching via pulse:radar_sync and pulse:radar_matches, SSRF-hardened webhooks, DevLog/SMTP MailSender, personal RSS 2.0 XML, and Vue 3 /login, /radars, /notifications views. Verified 6/6 offline gates, 8/8 live E2E checks, and dual-viewport browser screenshots.

### Git Commits

| Hash | Message |
|------|---------|
| `d94b079` | feat(contracts): upgrade to v0.3 for Slice 2 auth, radars, and delivery |
| `0c437b1` | feat(slice2): implement auth RBAC, atomic quotas, semantic radars, delivery, and web views |
| `a5debe1` | docs(spec): capture Slice 2 Spring wiring, quota idempotency, and SSRF guidelines |

### Status

[OK] **Completed**


## Session 5: Slice 3: 27 Whitelisted Sources, Cover Images, Zero-LLM Trends & AI Budget Breaker
<!-- trellis-session: v=2 fp=6cfa0380bb7e8f86 -->

**Date**: 2026-11-25
**Task**: Slice 3: 27 Whitelisted Sources, Cover Images, Zero-LLM Trends & AI Budget Breaker
**Branch**: `main`

### Summary

Upgraded contracts to v0.4, expanded to 27 whitelisted domestic/overseas sources with per-source circuit breaker, added SSRF-safe cover_image_url extraction and zero-broken-image Plaza/Detail cards, enabled heat_timeseries 7d trends and burst hot keywords with async ECharts, enforced Fail-Closed ai_budget_daily circuit breaker, and fixed MongoDB partial projection search 500 + 960px layout overflow.

### Git Commits

| Hash | Message |
|------|---------|
| `eecbf21` | feat(contracts): upgrade to v0.4 for Slice 3 covers, trends, and AI budget |
| `2dfaab3` | feat(slice3): expand 27 sources, zero-broken-image cards, ECharts trends, and AI budget breaker |
| `c7cad98` | docs(spec): capture MongoDB partial projection rule for primitive Java records |

### Status

[OK] **Completed**


## Session 6: Slice 4 (V1 Complete): Admin Ops Console, DLQ Replay & Production Docker
<!-- trellis-session: v=2 fp=bc6d1989eeaf7700 -->

**Date**: 2026-11-26
**Task**: Slice 4 (V1 Complete): Admin Ops Console, DLQ Replay & Production Docker
**Branch**: `main`

### Summary

Froze contracts v1.0, delivered full RBAC /admin 4-tab observability console (27 sources matrix, pipeline_runs audit, strictly desensitized safety-stats, AI budget reset, DLQ inspect/whitelist replay), closed Java-to-Python pulse:ops_commands async loop with single-source manual crawl and run-scheduler CLI, and packaged non-root multi-stage Dockerfiles + Nginx reverse proxy + 7-service docker-compose.prod.yml. Verified 7/7 offline gates, live admin E2E, and dual-viewport browser checks.

### Git Commits

| Hash | Message |
|------|---------|
| `10c787b` | feat(contracts): freeze v1.0 with admin ops endpoints and pulse:ops_commands |
| `e72afa2` | feat(slice4): implement /admin console, pulse:ops_commands loop, and DLQ replay |
| `27a1bb8` | feat(deploy): add non-root production Dockerfiles, Nginx proxy, and docker-compose.prod.yml |

### Status

[OK] **Completed**


## Session 7: Slice 5: Radar Workspace, Qstheory Source & In-Corpus AI Q&A
<!-- trellis-session: v=2 fp=7304ab8bd8b45bf5 -->

**Date**: 2026-11-26
**Task**: Slice 5: Radar Workspace, Qstheory Source & In-Corpus AI Q&A
**Branch**: `main`

### Summary

Upgraded contracts to v1.1; implemented one-click event tracking, /radars/:id workspace with AI stage digests & unread delta, qstheory.cn direct HTML adapter (28 sources), and pulse:ai_requests dedicated daemon thread for strictly passed-corpus cited AI Q&A. Passed all 7 offline gates (82 Java + 51 Python tests, 624 web modules) and live E2E checks.

### Git Commits

| Hash | Message |
|------|---------|
| `5bd08c6` | feat(contracts): upgrade to v1.1 for Slice 5 radar workspace, qstheory, and AI Q&A |
| `5f624c3` | feat(slice5): add radar workspace, qstheory HTML adapter, and in-corpus cited AI Q&A |
| `c534d4a` | docs(spec): capture Slice 5 AI RPC thread, double passed gate, and cache-first quota rules |

### Status

[OK] **Completed**


## Session 8: Slice 6: Admin AI Token Billing, Dynamic Caps & Emergency Stop
<!-- trellis-session: v=2 fp=dfa747de43646d9b -->

**Date**: 2026-12-10
**Task**: Slice 6: Admin AI Token Billing, Dynamic Caps & Emergency Stop
**Branch**: `main`

### Summary

Completed Slice 6 dynamic AI budget caps, model pricing, manual emergency stop, per-operation breakdown, and 7d/30d billing ledger across contracts v1.2, worker-py, api-java, and web /admin. Passed independent Stage C code review, all 7 offline quality gates, and live local HTTP end-to-end verification (40301, 7d zero-fill, config update, 50302 emergency stop non-bypassable by reset-circuit, and post-resume ai_qa billing increment).

### Git Commits

| Hash | Message |
|------|---------|
| `62e7812` | feat(contracts): upgrade to v1.2 for Slice 6 AI token billing, dynamic caps, and emergency stop |
| `9e602bf` | feat(slice6): implement dynamic AI budget caps, emergency stop, and 7d/30d billing ledger |
| `9a59049` | docs(spec): capture Slice 6 AI budget precedence, Redis NOGROUP resilience, and admin form rules |
| `13bb025` | chore(trellis): update workflow and agent skill rules for Swarm authorization |

### Status

[OK] **Completed**


## Session 9: Slice 7: Auth Hardening, Email Verification & Account Center
<!-- trellis-session: v=2 fp=e1e5efa398d15763 -->

**Date**: 2026-12-10
**Task**: Slice 7: Auth Hardening, Email Verification & Account Center
**Branch**: `main`

### Summary

Upgraded authentication and account management across OpenAPI 1.3.0, MongoDB v0.7, apps/api-java, and apps/web: 6-digit email OTP for registration/password-reset with 60s cooldown, 5-attempt lockout, and failed-mail rollback; jti single-device logout and token_version all-device/password-change revocation via ObjectProvider; SmtpMailSender 587 STARTTLS + strict dev-only OTP preview; optional Cloudflare Turnstile and IP/email rate limiting; 3-mode LoginView and /account profile/quota/session/RSS center. Passed Swarm independent audit, all 7 offline gates (100 Java + 57 Python tests), and 9 live HTTP E2E checks.

### Git Commits

| Hash | Message |
|------|---------|
| `9b15bc9` | feat(contracts): upgrade to v1.3 for Slice 7 email OTP, session revocation, and profile endpoints |
| `d43cdf1` | feat(slice7): add email OTP auth, session revocation, STARTTLS, Turnstile, and /account center |
| `c7c17c5` | docs(spec): capture Slice 7 auth revocation, OTP rollback, and auth error mapping rules |

### Status

[OK] **Completed**


## Session 10: Slice 8: Global AI Copy, Citation UX & Anti-Robot-Speak Overhaul
<!-- trellis-session: v=2 fp=3d569bba4ea95600 -->

**Date**: 2026-12-10
**Task**: Slice 8: Global AI Copy, Citation UX & Anti-Robot-Speak Overhaul
**Branch**: `main`

### Summary

Conducted a 3-track global audit of AI prompts/DB outputs, web citation rendering, and full-stack product copy, then delivered P0+P1 remediation: OpenAPI 1.3.1 optional CitationItem.event_id; Chinese sentence splitting (<=220 chars), corpus published_at injection, explicit max_tokens decoupling, and anti-robot prompts in worker-py; localized channel tests, emails, RSS, and clickable Markdown exports in api-java; safe zero-v-html CitedText & top SourceChipStrip across all 12 web AI surfaces plus unified Chinese terminology and error localization. Passed Swarm audit, 7 offline gates (104 Java + 64 Python tests), and live QA/export E2E verification.

### Git Commits

| Hash | Message |
|------|---------|
| `a8fec37` | feat(contracts): upgrade OpenAPI to v1.3.1 with optional CitationItem.event_id |
| `edaafdb` | feat(slice8): overhaul AI prompts, Chinese citations, Perplexity source UX, and full-stack copy |
| `7481e7b` | docs(spec): capture Slice 8 citation splitting, max_tokens decoupling, and CitedText UX rules |

### Status

[OK] **Completed**


## Session 11: Slice 9: Radar Keyword Precision, Semantic-Gated Matching & Source Card Dedup
<!-- trellis-session: v=2 fp=1734995a718a4ac4 -->

**Date**: 2026-12-10
**Task**: Slice 9: Radar Keyword Precision, Semantic-Gated Matching & Source Card Dedup
**Branch**: `main`

### Summary

Fixed false-positive radar matching caused by noisy numeric/generic keywords (#10/#美国): upgraded RadarWorkspaceService.deriveKeywords with 4-tier priority, noise/stopword filtering, and 60-char name limit; upgraded radar_matcher.py with aligned noise filtering, ASCII word boundaries, and semantic-gated hybrid scoring (preserving embedder-fallback 2-keyword matching); deduplicated SourceChipStrip cards by article/URL with compact range badges (1–3); cleaned 23 false-positive delivery_logs and synced Qdrant vectors for all 9 local radars. Passed Swarm audit and all 7 offline gates (108 Java + 67 Python tests).

### Git Commits

| Hash | Message |
|------|---------|
| `04f3231` | feat(slice9): fix radar keyword precision, semantic-gated matching, and source card dedup |
| `2cc65d5` | docs(spec): capture Slice 9 semantic-gated radar matching and article-grouped source chip rules |

### Status

[OK] **Completed**


## Session 12: Slice 10: Product Closed-Loop Automation, QA History, Scheduled Digests & Onboarding
<!-- trellis-session: v=2 fp=be73392cc573bee4 -->

**Date**: 2026-12-10
**Task**: Slice 10: Product Closed-Loop Automation, QA History, Scheduled Digests & Onboarding
**Branch**: `main`

### Summary

Closed the final 4 product and operational loops: verified and launched worker-py run-scheduler alongside consume; added per-scope GET /api/v1/qa/history backed by qa_logs with QaAskPanel recent-questions restore; added daily Asia/Shanghai scheduled radar digests (RadarDigestSchedulerService + atomic claim + POST /digest/deliver demo trigger); exposed external failed deliveries in /notifications with rate-limited atomic CAS POST /retry; added dismissible Plaza onboarding guide and rewrote README.md for Slice 1-10. Passed Swarm audit, 7 offline gates (111 Java + 67 Python tests), and live HTTP E2E checks.

### Git Commits

| Hash | Message |
|------|---------|
| `7fb7911` | feat(contracts): upgrade to OpenAPI 1.4.0 and MongoDB v0.8 for QA history, digest schedule, and notification retry |
| `2fe2712` | feat(slice10): add QA history, scheduled radar digests, notification retry, and Plaza onboarding |
| `f549742` | docs: rewrite README.md for Slice 1-10 architecture and local/prod runbooks |
| `078af68` | docs(spec): capture Slice 10 scheduled digest, CAS retry, and QA history rules |

### Status

[OK] **Completed**


## Session 13: Slice 11: RSS Short-Body Full-Article Hydration & Backfill
<!-- trellis-session: v=2 fp=9093e3bcb72e226e -->

**Date**: 2026-12-10
**Task**: Slice 11: RSS Short-Body Full-Article Hydration & Backfill
**Branch**: `main`

### Summary

Added SSRF-safe full-article HTML hydration (fetch_article_html_safe + needs_full_article_hydration) for short/teaser RSS entries (<100 chars or 点击查看原文), enforced dedup-before-hydration and MAX_HYDRATIONS_PER_SOURCE=10 in runner.py, added hydrate-short-articles CLI backfill command, and backfilled 36/36 infoq_cn articles (verified evt_5bdd3a5394b8 hydrated from 7 to 2,960 chars with live Q&A returning 10 citations). Passed all offline gates (75 Python tests + Java + Web).

### Git Commits

| Hash | Message |
|------|---------|
| `914c6a3` | feat(slice11): add SSRF-safe RSS short-body full-article hydration and backfill CLI |
| `86c1329` | docs(spec): capture Slice 11 dedup-before-hydration and SSRF proxy rules |

### Status

[OK] **Completed**


## Session 14: Generate PulseHub Requirements & Design Word Docs
<!-- trellis-session: v=2 fp=0c678672a8253d2f -->

**Date**: 2026-12-12
**Task**: Generate PulseHub Requirements & Design Word Docs
**Branch**: `main`

### Summary

Generated template-aligned Requirements (19p, 15 figs) and System Design (39p, 23 figs) Word deliverables verified via Word COM PDF export, kept binary docs untracked.

### Main Changes

- Archived research, PRD, and design artifacts under .trellis/tasks/archive/2026-12/12-12-pulsehub-req-design-docs

### Git Commits

(No commits - planning session)

### Testing

- [OK] Microsoft Word 16.0 COM TOC update + PyMuPDF 0-blank/0-field-error visual check

### Status

[OK] **Completed**

"""Offline tests for Slice 3: 26+ sources, circuit breaker, cover images, trends, and AI budget."""

from __future__ import annotations

import json
import os
import socket
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx

from fakes import make_fake_stores
from pulsehub_worker.ai.budget import (
    BudgetGuard,
    check_budget_allowed,
    record_ai_usage,
)
from pulsehub_worker.ai.safety import screen_clusters
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, RawCandidate, SourceConfig, fetch_source
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.pipeline.clustering import cluster_new_articles
from pulsehub_worker.pipeline.cover_image import (
    extract_eastmoney_cover_image,
    extract_rss_cover_image,
    fetch_og_image_safe,
    sanitize_image_url,
)
from pulsehub_worker.pipeline.runner import run_once
from pulsehub_worker.pipeline.trends import (
    TREND_CACHE_KEY_PREFIX,
    compute_and_cache_trends,
    extract_keywords,
    record_heat_snapshots,
)
from pulsehub_worker.storage.stores import STARTER_SOURCES

FIXTURE_PATH = (
    Path(__file__).resolve().parents[3] / "contracts" / "fixtures" / "event_detail_sample.json"
)


class _SpyLlm:
    def __init__(self, response=None) -> None:
        self.response = response
        self.calls = 0

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        self.calls += 1
        return self.response


class _StaticEmbedder:
    def embed_texts(self, texts):
        return [[1.0, 0.0, 0.0] for _ in texts]


def test_starter_sources_26_plus_coverage_and_non_destructive_upsert() -> None:
    assert len(STARTER_SOURCES) == 29
    expected_disabled = {
        "people_politics",
        "people_tech",
        "people_finance",
        "people_world",
        "36kr",
    }
    enabled_sources = [s for s in STARTER_SOURCES if s["enabled"]]
    disabled_sources = [s for s in STARTER_SOURCES if not s["enabled"]]
    assert len(enabled_sources) == 24
    assert len(disabled_sources) == 5
    assert {s["source_id"] for s in disabled_sources} == expected_disabled

    channels = {}
    by_id = {}
    for src in STARTER_SOURCES:
        by_id[src["source_id"]] = src
        ch = src["default_channel_key"]
        channels[ch] = channels.get(ch, 0) + 1
        expected_cap = 10 if src["source_id"] in {"qstheory", "xinhua_politics"} else 15
        assert src["max_items_per_run"] == expected_cap
        assert src["circuit_open_until"] is None

    assert by_id["xinhua_politics"]["enabled"] is True
    assert by_id["xinhua_politics"]["connector_type"] == "xinhua_html"
    assert by_id["xinhua_politics"]["default_channel_key"] == "policy_macro"

    assert channels["ai_tech"] == 8
    assert channels["business_industry"] == 5
    assert channels["policy_macro"] == 5
    assert channels["global_pulse"] == 8
    assert channels["general_hot"] == 3

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    stores.sources.update_one(
        {"source_id": "ithome"},
        {"$set": {"enabled": False, "failure_count": 2}},
    )
    # Re-seeding must not overwrite manual toggles or runtime state
    stores.ensure_indexes_and_seeds()
    ithome = stores.sources.find_one({"source_id": "ithome"})
    assert ithome is not None
    assert ithome["enabled"] is False
    assert ithome["failure_count"] == 2


def test_source_circuit_breaker_opens_after_3_failures_and_half_open_recovers() -> None:
    stores = make_fake_stores()
    stores.sources.update_one(
        {"source_id": "ithome"},
        {
            "$setOnInsert": {
                "source_id": "ithome",
                "name": "IT之家",
                "region": "domestic",
                "connector_type": "rss",
                "base_url": "https://www.ithome.com/rss/",
                "use_proxy": False,
                "default_channel_key": "ai_tech",
                "max_items_per_run": 15,
                "enabled": True,
                "circuit_state": "closed",
                "failure_count": 0,
                "circuit_open_until": None,
            }
        },
        upsert=True,
    )
    settings = WorkerSettings(_env_file=None)
    calls = 0

    def _always_fail(cfg: SourceConfig, proxy_url: str | None = None) -> FetchResult:
        nonlocal calls
        calls += 1
        return FetchResult(source_id=cfg.source_id, ok=False, error="upstream 503")

    for _ in range(3):
        run_once(stores, settings, fetcher=_always_fail)

    src = stores.sources.find_one({"source_id": "ithome"})
    assert src is not None
    assert src["failure_count"] == 3
    assert src["circuit_state"] == "open"
    assert src["circuit_open_until"] is not None
    assert calls == 3

    # 4th run while circuit is open skips fetching completely
    report_open = run_once(stores, settings, fetcher=_always_fail)
    assert calls == 3
    assert report_open.sources_stats[0].status == "circuit_open"

    # Simulate cooldown expiry -> half-open probe succeeds and resets circuit
    stores.sources.update_one(
        {"source_id": "ithome"},
        {"$set": {"circuit_open_until": datetime.now(timezone.utc) - timedelta(minutes=1)}},
    )

    def _recover(cfg: SourceConfig, proxy_url: str | None = None) -> FetchResult:
        nonlocal calls
        calls += 1
        return FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=[
                RawCandidate(
                    source_id=cfg.source_id,
                    source_name=cfg.name,
                    url="https://www.ithome.com/0/800/999.htm",
                    title="恢复测试文章",
                    summary="测试正文内容",
                    channel_key=cfg.default_channel_key,
                )
            ],
        )

    report_rec = run_once(stores, settings, fetcher=_recover)
    assert calls == 4
    assert report_rec.sources_stats[0].status == "succeeded"
    src_after = stores.sources.find_one({"source_id": "ithome"})
    assert src_after["circuit_state"] == "closed"
    assert src_after["failure_count"] == 0
    assert src_after["circuit_open_until"] is None


def test_per_source_max_items_per_run_and_overseas_direct_timeout() -> None:
    items_xml = "\n".join(
        f"""<item><title>条目 {i}</title><link>https://www.cnbeta.com.tw/articles/{i}.htm</link><description>正文 {i}</description></item>"""
        for i in range(40)
    )
    rss_bytes = f"<rss version='2.0'><channel>{items_xml}</channel></rss>".encode("utf-8")
    client = httpx.Client(
        transport=httpx.MockTransport(lambda req: httpx.Response(200, content=rss_bytes))
    )
    cfg = SourceConfig(
        source_id="cnbeta",
        name="cnBeta",
        region="domestic",
        connector_type="rss",
        base_url="https://www.cnbeta.com.tw/backend.php",
        max_items_per_run=15,
    )
    res = fetch_source(cfg, client=client)
    assert res.ok is True
    assert len(res.items) == 15

    # Overseas source without proxy uses short timeout <= 10.0s in direct fallback
    seen_timeouts: list[float] = []

    def _inspect_timeout(request: httpx.Request) -> httpx.Response:
        seen_timeouts.append(float(request.extensions.get("timeout", {}).get("read", 0.0)))
        return httpx.Response(200, content=rss_bytes)

    overseas_cfg = SourceConfig(
        source_id="theverge",
        name="The Verge",
        region="overseas",
        connector_type="rss",
        base_url="https://www.theverge.com/rss/index.xml",
        use_proxy=True,
        timeout_seconds=25.0,
    )
    overseas_client = httpx.Client(transport=httpx.MockTransport(_inspect_timeout))
    overseas_res = fetch_source(overseas_cfg, proxy_url="", client=overseas_client)
    assert overseas_res.ok is True
    assert seen_timeouts and seen_timeouts[0] <= 10.0


def test_cover_image_sanitization_ssrf_and_extractors(monkeypatch) -> None:
    assert sanitize_image_url("javascript:alert(1)") is None
    assert sanitize_image_url("data:image/png;base64,AAAA") is None
    assert sanitize_image_url("http://127.0.0.1/img.jpg") is None
    assert sanitize_image_url("http://localhost/img.jpg") is None
    assert sanitize_image_url("http://192.168.1.10/img.jpg") is None
    assert sanitize_image_url("http://10.0.0.5/img.jpg") is None
    assert sanitize_image_url("http://169.254.169.254/latest.png") is None
    assert sanitize_image_url("http://[::1]/img.jpg") is None
    assert sanitize_image_url("http://redis/img.jpg") is None
    assert sanitize_image_url("https://example.com/pixel.png") is None
    assert sanitize_image_url("https://example.com/1x1.gif") is None
    assert sanitize_image_url("https://example.com/spacer.jpg") is None
    assert sanitize_image_url("https://example.com/favicon.ico") is None
    assert sanitize_image_url("https://example.com/icon.svg") is None
    assert sanitize_image_url("https://example.com/avatar/u1.png") is None
    assert sanitize_image_url("https://example.com/site-logo.png") is None
    assert sanitize_image_url("https://example.com/badge/gold.png") is None
    assert sanitize_image_url("https://example.com/img.png?w=1&h=1") is None
    assert (
        sanitize_image_url("/uploads/hero.jpg", base_url="https://img.ithome.com/news/1.htm")
        == "https://img.ithome.com/uploads/hero.jpg"
    )

    rss_entry = {
        "media_content": [{"url": "https://cdn.example.com/cover-main.jpg", "medium": "image"}]
    }
    assert extract_rss_cover_image(rss_entry) == "https://cdn.example.com/cover-main.jpg"
    assert (
        extract_rss_cover_image(
            {},
            raw_html='<img src="https://example.com/1x1.gif"><img src="https://cdn.example.com/real.webp">',
        )
        == "https://cdn.example.com/real.webp"
    )
    assert (
        extract_eastmoney_cover_image({"titleImg": "https://dfscdn.eastmoney.com/a.jpg"})
        == "https://dfscdn.eastmoney.com/a.jpg"
    )

    # og:image extraction + 32KB limit + DNS SSRF guard
    html_head = (
        '<html><head><meta property="og:image" content="https://cdn.example.com/og.jpg"></head>'
        + ("a" * 50_000)
        + "</html>"
    ).encode("utf-8")
    og_client = httpx.Client(
        transport=httpx.MockTransport(lambda req: httpx.Response(200, content=html_head))
    )
    assert (
        fetch_og_image_safe("https://news.example.com/post/1", client=og_client)
        == "https://cdn.example.com/og.jpg"
    )
    assert fetch_og_image_safe("http://127.0.0.1/secret", client=og_client) is None

    # DNS resolution returning private IP must be blocked when client is None
    monkeypatch.setattr(
        socket,
        "getaddrinfo",
        lambda *args, **kwargs: [(socket.AF_INET, socket.SOCK_STREAM, 6, "", ("127.0.0.1", 80))],
    )
    assert fetch_og_image_safe("https://rebind.example.com/post/1") is None


def test_cover_image_propagates_to_cluster_and_event_with_og_fallback_and_fixture_parity() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)

    art = clean_article(
        RawCandidate(
            source_id="ithome",
            source_name="IT之家",
            url="https://www.ithome.com/0/800/001.htm",
            title="新一代开源多语言嵌入模型发布",
            summary="默认支持 1024 维向量输出。",
            content_html='<p>正文内容足够长。</p><img src="https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg">',
            channel_key="ai_tech",
        ),
        now=now,
    )
    assert art.cover_image_url == "https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg"
    upsert_article_mongo_first(stores, art, now=now)
    cluster_new_articles(stores, _StaticEmbedder(), now=now)

    cluster = stores.event_clusters.find({})[0]
    cid = cluster["cluster_id"]
    assert cluster["cover_image_url"] == art.cover_image_url
    stores.event_clusters.update_one({"cluster_id": cid}, {"$set": {"safety_status": "passed"}})

    llm = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "新一代开源多语言嵌入模型发布",
                "summary_lead": "多家科技媒体披露模型发布进展。",
                "key_metrics": [],
                "source_mosaic": [],
                "timeline": [
                    {
                        "ts": "2026-11-25T10:00:00Z",
                        "node_type": "首发",
                        "fact": "默认支持 1024 维向量输出。",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        )
    )
    outcome = summarize_cluster(stores, llm, cid)
    assert outcome.status == "ready"
    event_doc = stores.events.find_one({"event_id": cid})
    assert event_doc is not None
    assert event_doc["cover_image_url"] == art.cover_image_url

    fixture = json.loads(FIXTURE_PATH.read_text(encoding="utf-8"))
    assert "cover_image_url" in fixture
    assert fixture["cover_image_url"].startswith("https://")
    for key in fixture.keys():
        assert key in event_doc

    # Cluster without cover image triggers og_fetcher fallback and persists to cluster + event
    stores2 = make_fake_stores()
    art_no_img = clean_article(
        RawCandidate(
            source_id="qbitai",
            source_name="量子位",
            url="https://www.qbitai.com/2026/11/888.html",
            title="无图文章补抓测试",
            summary="正文内容没有图片标签。",
            channel_key="ai_tech",
        ),
        now=now,
    )
    assert art_no_img.cover_image_url is None
    upsert_article_mongo_first(stores2, art_no_img, now=now)
    cluster_new_articles(stores2, _StaticEmbedder(), now=now)
    cid2 = stores2.event_clusters.find({})[0]["cluster_id"]
    stores2.event_clusters.update_one({"cluster_id": cid2}, {"$set": {"safety_status": "passed"}})

    outcome2 = summarize_cluster(
        stores2,
        llm,
        cid2,
        og_fetcher=lambda url: "https://cdn.qbitai.com/og-fallback.jpg",
    )
    assert outcome2.status == "ready"
    assert (
        stores2.events.find_one({"event_id": cid2})["cover_image_url"]
        == "https://cdn.qbitai.com/og-fallback.jpg"
    )
    assert (
        stores2.event_clusters.find_one({"cluster_id": cid2})["cover_image_url"]
        == "https://cdn.qbitai.com/og-fallback.jpg"
    )


def test_zero_llm_trends_burst_and_fail_closed_filtering() -> None:
    kws = extract_keywords("多家机构报道 DeepSeek 发布新版开源推理模型，华为鸿蒙适配进展顺利")
    assert "DeepSeek" in kws
    assert "报道" not in kws
    assert "发布" not in kws

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 15, 0, 0, tzinfo=timezone.utc)

    passed_c1 = {
        "cluster_id": "evt_pass_1",
        "channel_key": "ai_tech",
        "representative_title": "华为鸿蒙 HarmonyOS 开发者大会开启",
        "article_count": 5,
        "distinct_sources": 3,
        "heat_score": 82.0,
        "safety_status": "passed",
        "last_active_at": now - timedelta(hours=2),
    }
    passed_c2 = {
        "cluster_id": "evt_pass_2",
        "channel_key": "ai_tech",
        "representative_title": "鸿蒙 生态工具链持续完善",
        "article_count": 3,
        "distinct_sources": 2,
        "heat_score": 65.0,
        "safety_status": "passed",
        "last_active_at": now - timedelta(hours=1),
    }
    blocked_c = {
        "cluster_id": "evt_blocked_1",
        "channel_key": "business_industry",
        "representative_title": "绝密内幕牛股推荐目标价翻倍",
        "article_count": 9,
        "distinct_sources": 4,
        "heat_score": 99.0,
        "safety_status": "blocked",
        "last_active_at": now - timedelta(hours=1),
    }
    pending_c = {
        "cluster_id": "evt_pending_1",
        "channel_key": "general_hot",
        "representative_title": "未审核待处理事件标题",
        "article_count": 2,
        "distinct_sources": 1,
        "heat_score": 40.0,
        "safety_status": "pending",
        "last_active_at": now - timedelta(hours=1),
    }
    for doc in (passed_c1, passed_c2, blocked_c, pending_c):
        stores.event_clusters.insert_one(doc)

    # Even if caller passes blocked/pending clusters, record_heat_snapshots MUST ignore them
    recorded = record_heat_snapshots(stores, [passed_c1, passed_c2, blocked_c, pending_c], now=now)
    assert recorded == 2
    assert len(stores.heat_timeseries.find({})) == 2

    # Poison heat_timeseries with a blocked cluster snapshot -> compute_and_cache_trends must still exclude it
    stores.heat_timeseries.insert_one(
        {
            "ts": now - timedelta(hours=1),
            "meta": {"cluster_id": "evt_blocked_1", "channel_key": "business_industry"},
            "article_velocity": 9,
            "source_diversity": 4,
            "heat_score": 99.0,
            "keywords_snapshot": ["内幕牛股"],
        }
    )

    cached = compute_and_cache_trends(stores, days=7, now=now)
    assert {
        "all",
        "ai_tech",
        "business_industry",
        "policy_macro",
        "global_pulse",
        "general_hot",
    }.issubset(cached.keys())
    all_payload = cached["all"]
    assert all_payload["total_passed_events"] == 2
    assert len(all_payload["series"]) == 7
    kw_names = [item["keyword"] for item in all_payload["hot_keywords"]]
    assert "内幕牛股" not in kw_names
    assert any("鸿蒙" in kw or "HarmonyOS" in kw for kw in kw_names)
    assert stores.redis.get(f"{TREND_CACHE_KEY_PREFIX}all") is not None
    assert stores.redis.ttls[f"{TREND_CACHE_KEY_PREFIX}all"] == 300


def test_ai_budget_daily_circuit_breaker_fail_closed() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(
        _env_file=None,
        AI_DAILY_BUDGET_USD=0.001,
        AI_DAILY_TOKEN_LIMIT=500,
    )
    stores.settings = settings
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)

    assert check_budget_allowed(stores, settings, now=now) is True
    record_ai_usage(stores, settings, prompt_tokens=300, completion_tokens=250, now=now)
    assert BudgetGuard.check_and_allow(stores, settings, now=now) is False

    # Seed pending cluster -> Stage-1 MUST NOT call LLM and MUST keep safety_status='pending'
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_pend_budget",
            "channel_key": "ai_tech",
            "representative_title": "预算熔断测试待审事件",
            "article_ids": ["art_b1"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "pending",
            "summary_status": "pending",
            "updated_at": now,
        }
    )
    spy_llm = _SpyLlm(
        response=json.dumps(
            {
                "results": [
                    {
                        "cluster_id": "evt_pend_budget",
                        "safety_status": "passed",
                        "channel_key": "ai_tech",
                    }
                ]
            }
        )
    )
    s1_stats = screen_clusters(stores, spy_llm, now=now)
    assert spy_llm.calls == 0
    assert s1_stats.passed == 0
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_pend_budget"})["safety_status"]
        == "pending"
    )

    # Seed passed cluster -> Stage-2 MUST NOT call LLM and MUST mark failed with ai_budget_circuit_open
    stores.raw_articles.insert_one(
        {
            "article_id": "art_b2",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/0/800/002.htm",
            "title": "已审核待综述事件",
            "content_clean": "已审核事件的正文内容足够长。",
            "safety_status": "passed",
            "cluster_id": "evt_pass_budget",
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_pass_budget",
            "channel_key": "ai_tech",
            "representative_title": "已审核待综述事件",
            "article_ids": ["art_b2"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "passed",
            "summary_status": "pending",
            "updated_at": now,
        }
    )
    outcome = summarize_cluster(stores, spy_llm, "evt_pass_budget", now=now)
    assert spy_llm.calls == 0
    assert outcome.status == "failed"
    assert outcome.reason == "ai_budget_circuit_open"
    assert stores.events.find_one({"event_id": "evt_pass_budget"}) is None
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_pass_budget"})["summary_status"]
        == "failed"
    )

    ledger = stores.ai_budget_daily.find_one({"day": "2026-11-25"})
    assert ledger is not None
    assert ledger["circuit_open"] is True
    assert ledger["blocked_count"] >= 2


def test_slice3_new_modules_import_cleanly_without_circular_imports() -> None:
    src_dir = str(Path(__file__).resolve().parents[1] / "src")
    env = {**os.environ, "PYTHONPATH": src_dir}
    for target in (
        "pulsehub_worker.ai.budget",
        "pulsehub_worker.pipeline.cover_image",
        "pulsehub_worker.pipeline.trends",
        "pulsehub_worker.cli",
    ):
        proc = subprocess.run(
            [sys.executable, "-c", f"import {target}"],
            capture_output=True,
            text=True,
            env=env,
            check=False,
        )
        assert proc.returncode == 0, f"Failed importing {target}: {proc.stderr}"

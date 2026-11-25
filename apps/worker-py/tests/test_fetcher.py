"""Offline tests for RSS & Eastmoney fetching and overseas proxy graceful degradation."""

from __future__ import annotations

import json

import httpx

from fakes import make_fake_stores
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import SourceConfig, fetch_source
from pulsehub_worker.pipeline.runner import run_once

RSS_FIXTURE = """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0">
  <channel>
    <title>IT之家</title>
    <item>
      <title>开源多语言向量模型发布</title>
      <link>https://www.ithome.com/0/800/001.htm?utm_source=rss</link>
      <description><![CDATA[<p>默认输出 1024 维向量，支持长上下文检索。</p>]]></description>
      <pubDate>Wed, 25 Nov 2026 08:00:00 +0000</pubDate>
    </item>
  </channel>
</rss>
""".encode("utf-8")

EASTMONEY_FIXTURE = json.dumps(
    {
        "code": 1,
        "data": {
            "list": [
                {
                    "title": "工信部公布制造业数字化转型最新进展",
                    "url": "https://finance.eastmoney.com/a/202611250001.html",
                    "summary": "今年前十个月重点行业规上工业企业数字化研发工具普及率持续提升。",
                    "showTime": "2026-11-25 16:00:00",
                }
            ]
        },
    }
).encode("utf-8")


def test_fetch_rss_and_eastmoney_fixtures_offline() -> None:
    rss_client = httpx.Client(
        transport=httpx.MockTransport(
            lambda req: httpx.Response(200, content=RSS_FIXTURE)
        )
    )
    ithome = SourceConfig(
        source_id="ithome",
        name="IT之家",
        region="domestic",
        connector_type="rss",
        base_url="https://www.ithome.com/rss/",
        use_proxy=False,
        default_channel_key="ai_tech",
    )
    rss_res = fetch_source(ithome, client=rss_client)
    assert rss_res.ok is True
    assert len(rss_res.items) == 1
    assert rss_res.items[0].title == "开源多语言向量模型发布"

    em_client = httpx.Client(
        transport=httpx.MockTransport(
            lambda req: httpx.Response(200, content=EASTMONEY_FIXTURE)
        )
    )
    eastmoney = SourceConfig(
        source_id="eastmoney",
        name="东方财富网",
        region="domestic",
        connector_type="eastmoney_json",
        base_url="https://np-listapi.eastmoney.com/comm/web/getNewsByColumns",
        use_proxy=False,
        default_channel_key="business_industry",
    )
    em_res = fetch_source(eastmoney, client=em_client)
    assert em_res.ok is True
    assert len(em_res.items) == 1
    assert em_res.items[0].source_id == "eastmoney"


def test_overseas_missing_proxy_and_timeout_degrade_without_blocking_domestic() -> None:
    hn = SourceConfig(
        source_id="hackernews",
        name="Hacker News",
        region="overseas",
        connector_type="rss",
        base_url="https://hnrss.org/frontpage",
        use_proxy=True,
        default_channel_key="global_pulse",
        retry_wait_seconds=0.0,
    )
    # Slice 3: when proxy_url is blank, overseas source falls back to direct attempt with <=10s timeout
    direct_client = httpx.Client(
        transport=httpx.MockTransport(lambda req: httpx.Response(200, content=RSS_FIXTURE))
    )
    direct_res = fetch_source(hn, proxy_url="   ", client=direct_client)
    assert direct_res.ok is True
    assert len(direct_res.items) == 1

    def _timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("simulated overseas timeout", request=request)

    timeout_client = httpx.Client(transport=httpx.MockTransport(_timeout_handler))
    timeout_res = fetch_source(hn, proxy_url="   ", client=timeout_client)
    assert timeout_res.ok is False
    assert "ReadTimeout" in (timeout_res.error or "")

    # End-to-end run_once: overseas failure must not block domestic sources
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings(_env_file=None, OUTBOUND_PROXY_URL="")

    def _fake_fetcher(cfg: SourceConfig, proxy_url: str | None = None):
        if cfg.use_proxy and not proxy_url:
            return fetch_source(cfg, proxy_url=proxy_url, client=timeout_client)
        client = httpx.Client(
            transport=httpx.MockTransport(
                lambda req: httpx.Response(
                    200,
                    content=EASTMONEY_FIXTURE if cfg.connector_type == "eastmoney_json" else RSS_FIXTURE,
                )
            )
        )
        return fetch_source(cfg, proxy_url=proxy_url, client=client)

    report = run_once(stores, settings, trigger="cli", fetcher=_fake_fetcher)
    assert report.status == "partial"
    assert report.articles_new >= 1
    assert len(stores.pipeline_runs.docs) == 1

"""Offline unit tests for the qstheory.cn direct HTML adapter (qstheory_html)."""

from __future__ import annotations

from datetime import datetime, timezone

import httpx

from fakes import make_fake_stores
from pulsehub_worker.connectors.fetcher import SourceConfig, fetch_source
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first

HOMEPAGE_HTML = """
<!doctype html>
<html>
  <head><meta charset="utf-8"><title>求是网</title></head>
  <body>
    <a href="https://www.qstheory.cn/20261124/aaaa1111bbbb2222/c.html">旧文章</a>
    <a href="/20261126/cccc3333dddd4444/c.html">最新文章</a>
    <a href="https://www.qstheory.cn/20261126/cccc3333dddd4444/c.html">重复链接</a>
    <a href="https://www.qstheory.cn/20261125/eeee5555ffff6666/c.html">失败隔离文章</a>
    <a href="https://www.qstheory.cn/about.html">非文章链接</a>
  </body>
</html>
""".encode("utf-8")

ARTICLE_NEWEST_HTML = """
<!doctype html>
<html>
  <head>
    <meta charset="utf-8">
    <title>推动制造业高质量发展 - 求是网</title>
    <meta name="publishdate" content="2026-11-26 09:30:00">
    <meta name="source" content="求是网">
    <meta name="description" content="深入推进新型工业化与制造业数字化转型。">
    <meta property="og:image" content="https://www.qstheory.cn/images/cover2026.jpg">
  </head>
  <body>
    <h1>推动制造业高质量发展</h1>
    <div class="highlight">
      <p>推进新型工业化是构建现代化产业体系的关键任务，各地区加快布局智能制造产线。</p>
      <p>数据显示，重点行业数字化研发设计工具普及率稳步提高，产业链韧性持续增强。</p>
      <p>网站编辑 - 张三</p>
    </div>
  </body>
</html>
""".encode("utf-8")

ARTICLE_OLDER_HTML = """
<!doctype html>
<html>
  <head>
    <meta charset="utf-8">
    <title>扎实推进区域协调发展</title>
    <meta property="og:image" content="http://127.0.0.1/internal-secret.png">
  </head>
  <body>
    <h1>扎实推进区域协调发展</h1>
    <div class="content">
      <p>围绕区域重大战略，加强基础设施互联互通与创新要素协同配置。</p>
      <img src="/assets/logo.png" alt="logo">
      <p>网站编辑 — 李四</p>
    </div>
  </body>
</html>
""".encode("utf-8")


def _qstheory_source(max_items_per_run: int = 10) -> SourceConfig:
    return SourceConfig(
        source_id="qstheory",
        name="求是网",
        region="domestic",
        connector_type="qstheory_html",
        base_url="https://www.qstheory.cn/",
        use_proxy=False,
        default_channel_key="policy_macro",
        max_items_per_run=max_items_per_run,
        retry_wait_seconds=0.0,
    )


def test_qstheory_html_extracts_sorted_articles_isolates_failures_and_cleans() -> None:
    requested_urls: list[str] = []

    def _handler(req: httpx.Request) -> httpx.Response:
        url = str(req.url)
        requested_urls.append(url)
        if url.rstrip("/") == "https://www.qstheory.cn":
            return httpx.Response(200, content=HOMEPAGE_HTML)
        if "cccc3333dddd4444" in url:
            return httpx.Response(200, content=ARTICLE_NEWEST_HTML)
        if "eeee5555ffff6666" in url:
            raise httpx.ReadTimeout("simulated article timeout", request=req)
        if "aaaa1111bbbb2222" in url:
            return httpx.Response(200, content=ARTICLE_OLDER_HTML)
        return httpx.Response(404)

    client = httpx.Client(transport=httpx.MockTransport(_handler))
    res = fetch_source(_qstheory_source(max_items_per_run=10), client=client)

    assert res.ok is True
    # 1 homepage + 1 newest + 2 retry attempts on timed-out article + 1 older (duplicate cccc3333dddd4444 deduplicated)
    assert len(requested_urls) == 5
    assert requested_urls.count("https://www.qstheory.cn/20261126/cccc3333dddd4444/c.html") == 1
    # Newest date (20261126) comes first, failed 20261125 is isolated, 20261124 still succeeds
    assert len(res.items) == 2

    newest, older = res.items
    assert newest.url == "https://www.qstheory.cn/20261126/cccc3333dddd4444/c.html"
    assert newest.title == "推动制造业高质量发展"
    assert newest.source_name == "求是网"
    assert newest.published_at_raw == "2026-11-26 09:30:00"
    assert newest.summary == "深入推进新型工业化与制造业数字化转型。"
    assert newest.cover_image_url == "https://www.qstheory.cn/images/cover2026.jpg"
    assert "推进新型工业化" in newest.content_html
    assert "网站编辑" not in newest.content_html

    # Older article tests URL date fallback + SSRF/logo rejection + tail denoising
    assert older.url == "https://www.qstheory.cn/20261124/aaaa1111bbbb2222/c.html"
    assert str(older.published_at_raw).startswith("2026-11-24")
    assert older.cover_image_url is None
    assert "区域重大战略" in older.content_html
    assert "网站编辑" not in older.content_html

    # Integrates seamlessly into clean_article + Mongo-first upsert
    stores = make_fake_stores()
    cleaned = clean_article(newest, now=datetime(2026, 11, 26, 2, 0, tzinfo=timezone.utc))
    outcome = upsert_article_mongo_first(stores, cleaned)
    assert outcome.inserted is True
    assert cleaned.published_at == datetime(2026, 11, 26, 1, 30, tzinfo=timezone.utc)
    assert cleaned.channel_key == "policy_macro"


def test_qstheory_html_respects_max_items_per_run() -> None:
    def _handler(req: httpx.Request) -> httpx.Response:
        if str(req.url).rstrip("/") == "https://www.qstheory.cn":
            return httpx.Response(200, content=HOMEPAGE_HTML)
        return httpx.Response(200, content=ARTICLE_NEWEST_HTML)

    client = httpx.Client(transport=httpx.MockTransport(_handler))
    res = fetch_source(_qstheory_source(max_items_per_run=1), client=client)
    assert res.ok is True
    assert len(res.items) == 1
    assert "20261126" in res.items[0].url

"""Offline unit tests for the news.cn direct HTML adapter (xinhua_html)."""

from __future__ import annotations

from datetime import datetime, timezone

import httpx

from fakes import make_fake_stores
from pulsehub_worker.connectors.fetcher import (
    SourceConfig,
    _extract_xinhua_links,
    fetch_source,
)
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first

HOMEPAGE_HTML = """
<!doctype html>
<html>
  <head><meta charset="utf-8"><title>新华网时政</title></head>
  <body>
    <a href="https://www.news.cn/politics/20261227/aaaa1111bbbb2222/c.html">旧文章</a>
    <a href="/politics/20261229/cccc3333dddd4444/c.html">最新文章</a>
    <a href="http://www.news.cn/politics/20261229/cccc3333dddd4444/c.html">重复链接HTTP</a>
    <a href="//www.news.cn/politics/20261228/eeee5555ffff6666/c.html">失败隔离文章</a>
    <a href="https://evil.example.com/politics/20261230/9999888877776666/c.html">外站伪造链接</a>
    <a href="https://www.news.cn/politics/about.html">非文章链接</a>
  </body>
</html>
""".encode("utf-8")

ARTICLE_NEWEST_HTML = """
<!doctype html>
<html>
  <head>
    <meta charset="utf-8">
    <title>深化改革推动高质量发展 - 新华网</title>
    <meta name="publishdate" content="2026-12-29 09:30:00">
    <meta name="description" content="围绕重点领域持续推进制度型开放与现代化产业体系建设。">
    <meta property="og:image" content="https://www.news.cn/images/wx_qrcode.png">
  </head>
  <body>
    <h1>深化改革推动高质量发展</h1>
    <div id="detail" class="main-aticle">
      <img src="https://www.news.cn/images/site-logo.png" alt="新华网">
      <img src="/politics/20261229/ewm_follow.jpg" alt="扫码关注二维码">
      <img src="https://www.news.cn/politics/20261229/scene-photo.jpg" alt="会议现场">
      <p>各地区各部门围绕高质量发展目标，持续推进重点领域改革与现代化产业体系建设。</p>
      <p>数据显示，高技术制造业投资保持较快增长，科技创新与产业创新加快融合。</p>
      <p>【纠错】 【责任编辑：王五】</p>
    </div>
  </body>
</html>
""".encode("utf-8")

ARTICLE_BODY_DATE_HTML = """
<!doctype html>
<html>
  <head>
    <meta charset="utf-8">
    <title>区域协同发展取得新进展 - 新华社</title>
    <meta property="og:image" content="http://127.0.0.1/internal.png">
  </head>
  <body>
    <h1>区域协同发展取得新进展</h1>
    <div class="info">
      <span class="time">2026年12月27日 14:20:15</span>
    </div>
    <div class="detail">
      <img src="/assets/icon-share.png" alt="图标">
      <p>围绕区域重大战略，加强基础设施互联互通与创新要素协同配置。</p>
      <p>跨区域产业链协作机制持续完善，重点节点城市联动效应进一步显现。</p>
      <p>责任编辑：赵六</p>
    </div>
  </body>
</html>
""".encode("utf-8")

ARTICLE_URL_DATE_FALLBACK_HTML = """
<!doctype html>
<html>
  <head><meta charset="utf-8"><title>无日期元信息稿件</title></head>
  <body>
    <h1>无日期元信息稿件</h1>
    <div id="detail">
      <p>该稿件用于验证缺少 meta 与正文时间戳时的 URL 日期兜底解析逻辑。</p>
    </div>
  </body>
</html>
""".encode("utf-8")


def _xinhua_source(max_items_per_run: int = 10) -> SourceConfig:
    return SourceConfig(
        source_id="xinhua_politics",
        name="新华网时政",
        region="domestic",
        connector_type="xinhua_html",
        base_url="https://www.news.cn/politics/",
        use_proxy=False,
        default_channel_key="policy_macro",
        max_items_per_run=max_items_per_run,
        retry_wait_seconds=0.0,
    )


def test_extract_xinhua_links_dedup_sort_and_domain_guard() -> None:
    links = _extract_xinhua_links(
        HOMEPAGE_HTML.decode("utf-8"),
        "https://www.news.cn/politics/",
    )
    assert links == [
        ("20261229", "https://www.news.cn/politics/20261229/cccc3333dddd4444/c.html"),
        ("20261228", "https://www.news.cn/politics/20261228/eeee5555ffff6666/c.html"),
        ("20261227", "https://www.news.cn/politics/20261227/aaaa1111bbbb2222/c.html"),
    ]


def test_xinhua_html_extracts_articles_isolates_failures_and_skips_qr_images() -> None:
    requested_urls: list[str] = []

    def _handler(req: httpx.Request) -> httpx.Response:
        url = str(req.url)
        requested_urls.append(url)
        if url.rstrip("/") == "https://www.news.cn/politics":
            return httpx.Response(200, content=HOMEPAGE_HTML)
        if "cccc3333dddd4444" in url:
            return httpx.Response(200, content=ARTICLE_NEWEST_HTML)
        if "eeee5555ffff6666" in url:
            raise httpx.ReadTimeout("simulated article timeout", request=req)
        if "aaaa1111bbbb2222" in url:
            return httpx.Response(200, content=ARTICLE_BODY_DATE_HTML)
        return httpx.Response(404)

    client = httpx.Client(transport=httpx.MockTransport(_handler))
    res = fetch_source(_xinhua_source(max_items_per_run=10), client=client)

    assert res.ok is True
    # 1 list page + 1 newest + 2 attempts on failed article + 1 older
    assert len(requested_urls) == 5
    assert (
        requested_urls.count("https://www.news.cn/politics/20261229/cccc3333dddd4444/c.html") == 1
    )
    assert len(res.items) == 2

    newest, older = res.items
    assert newest.url == "https://www.news.cn/politics/20261229/cccc3333dddd4444/c.html"
    assert newest.title == "深化改革推动高质量发展"
    assert newest.source_name == "新华网时政"
    assert newest.published_at_raw == "2026-12-29 09:30:00"
    assert newest.summary == "围绕重点领域持续推进制度型开放与现代化产业体系建设。"
    # Skipped og:image qrcode, site-logo, and ewm image; picked real scene photo
    assert newest.cover_image_url == "https://www.news.cn/politics/20261229/scene-photo.jpg"
    assert "现代化产业体系建设" in newest.content_html
    assert "纠错" not in newest.content_html
    assert "责任编辑" not in newest.content_html

    # Older article tests body date parsing + SSRF/icon rejection + suffix/tail cleanup
    assert older.url == "https://www.news.cn/politics/20261227/aaaa1111bbbb2222/c.html"
    assert older.title == "区域协同发展取得新进展"
    assert older.published_at_raw == "2026-12-27 14:20:15"
    assert older.cover_image_url is None
    assert "跨区域产业链协作机制" in older.content_html
    assert "责任编辑" not in older.content_html

    stores = make_fake_stores()
    cleaned = clean_article(newest, now=datetime(2026, 12, 29, 2, 0, tzinfo=timezone.utc))
    outcome = upsert_article_mongo_first(stores, cleaned)
    assert outcome.inserted is True
    assert cleaned.published_at == datetime(2026, 12, 29, 1, 30, tzinfo=timezone.utc)
    assert cleaned.channel_key == "policy_macro"


def test_xinhua_html_url_date_fallback_and_max_items_and_empty_list() -> None:
    single_html = (
        '<html><body><a href="/politics/20261225/1111222233334444/c.html">稿件</a></body></html>'
    ).encode("utf-8")

    def _fallback_handler(req: httpx.Request) -> httpx.Response:
        if str(req.url).rstrip("/") == "https://www.news.cn/politics":
            return httpx.Response(200, content=single_html)
        return httpx.Response(200, content=ARTICLE_URL_DATE_FALLBACK_HTML)

    client_fb = httpx.Client(transport=httpx.MockTransport(_fallback_handler))
    res_fb = fetch_source(_xinhua_source(max_items_per_run=10), client=client_fb)
    assert res_fb.ok is True
    assert len(res_fb.items) == 1
    assert res_fb.items[0].published_at_raw == "2026-12-25 08:00:00"

    # Empty list page returns ok=True and zero items
    empty_client = httpx.Client(
        transport=httpx.MockTransport(
            lambda req: httpx.Response(200, content=b"<html><body><p>empty</p></body></html>")
        )
    )
    res_empty = fetch_source(_xinhua_source(), client=empty_client)
    assert res_empty.ok is True
    assert res_empty.items == []

    # max_items_per_run cap
    cap_client = httpx.Client(
        transport=httpx.MockTransport(
            lambda req: httpx.Response(
                200,
                content=(
                    HOMEPAGE_HTML
                    if str(req.url).rstrip("/") == "https://www.news.cn/politics"
                    else ARTICLE_NEWEST_HTML
                ),
            )
        )
    )
    res_cap = fetch_source(_xinhua_source(max_items_per_run=1), client=cap_client)
    assert res_cap.ok is True
    assert len(res_cap.items) == 1
    assert "20261229" in res_cap.items[0].url

"""Offline unit tests for Slice 11: RSS short-body full-article hydration & backfill."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from typing import Any

import httpx
import pytest

from fakes import make_fake_stores
from pulsehub_worker import cli
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, RawCandidate
from pulsehub_worker.pipeline import cleaner as cleaner_mod
from pulsehub_worker.pipeline import runner as runner_mod
from pulsehub_worker.pipeline.cleaner import (
    FULL_ARTICLE_HYDRATION_MIN_CHARS,
    clean_article,
    fetch_article_html_safe,
    needs_full_article_hydration,
    upsert_article_mongo_first,
)
from pulsehub_worker.pipeline.cover_image import _validate_public_fetch_url


def test_needs_full_article_hydration_cases() -> None:
    assert FULL_ARTICLE_HYDRATION_MIN_CHARS == 300
    assert needs_full_article_hydration("") is True
    assert needs_full_article_hydration("   \n\t ") is True
    assert needs_full_article_hydration("点击查看原文>") is True
    assert needs_full_article_hydration("本文为摘要，请阅读原文了解更多。") is True
    assert needs_full_article_hydration("短正文" * 20) is True  # 60 chars < 300
    assert needs_full_article_hydration("短" * 188) is True  # 188 chars < 300
    assert needs_full_article_hydration("a " * 299) is True  # 299 non-space chars < 300
    assert needs_full_article_hydration("正文" * 160 + " 点击查看原文") is True  # < 400 with teaser

    long_body = (
        "谷歌今日正式发布新一代多智能体协作框架，支持跨工具链状态编排与企业级审计追踪，"
        "并在开源社区提供完整的 Python 与 TypeScript SDK 以及本地沙箱运行时环境。"
        "该方案已在多个生产级研发团队完成灰度验证，显著降低了复杂任务编排的延迟与出错率。"
        "同时该框架提供统一的观测指标导出能力，支持接入主流链路追踪与告警平台，便于工程团队"
        "在多租户场景下实施细粒度权限控制、成本核算与回归评估。项目文档与示例工程已同步开源，"
        "包含完整的离线回放套件与安全边界检测用例，帮助开发者在受控环境下快速完成方案验证、"
        "灰度上线与持续迭代优化。未来版本还将补充更多跨语言运行时适配器、企业级审计报表与自动回归基准，"
        "确保在生产环境中长期稳定运行。"
    )
    assert len(re_body_compact := "".join(long_body.split())) >= FULL_ARTICLE_HYDRATION_MIN_CHARS
    assert len(long_body) >= FULL_ARTICLE_HYDRATION_MIN_CHARS
    assert needs_full_article_hydration(long_body) is False
    assert needs_full_article_hydration(long_body + " 点击查看原文" + "扩展说明" * 40) is False


def test_validate_public_fetch_url_respects_check_dns_flag(monkeypatch: pytest.MonkeyPatch) -> None:
    def _boom(*args: Any, **kwargs: Any) -> Any:
        raise AssertionError("socket.getaddrinfo should not be called when check_dns=False")

    monkeypatch.setattr("pulsehub_worker.pipeline.cover_image.socket.getaddrinfo", _boom)

    assert _validate_public_fetch_url("https://huggingface.co/blog/post", check_dns=False) is True
    assert _validate_public_fetch_url("http://127.0.0.1/admin", check_dns=False) is False
    assert (
        _validate_public_fetch_url("http://169.254.169.254/latest/meta-data/", check_dns=False)
        is False
    )
    assert _validate_public_fetch_url("ftp://example.com/file.html", check_dns=False) is False


def test_fetch_article_html_safe_blocks_ssrf_before_http() -> None:
    called = False

    def _handler(_request: httpx.Request) -> httpx.Response:
        nonlocal called
        called = True
        return httpx.Response(200, text="<html><body><p>Secret</p></body></html>")

    with httpx.Client(transport=httpx.MockTransport(_handler)) as client:
        for bad_url in (
            "http://127.0.0.1:8080/internal",
            "http://169.254.169.254/latest/meta-data/",
            "http://localhost/health",
            "http://redis/keys",
            "file:///etc/passwd",
        ):
            text, og = fetch_article_html_safe(bad_url, client=client)
            assert text == ""
            assert og is None
    assert called is False


def test_fetch_article_html_safe_extracts_body_and_og_image() -> None:
    html = """
    <html>
      <head>
        <meta property="og:image" content="https://cdn.example.com/cover.jpg" />
      </head>
      <body>
        <nav>首页 | 资讯 | 关于</nav>
        <article>
          <p>第一段正文：谷歌发布全新企业级智能体开发套件，支持多模型路由与工具调用审计。</p>
          <p>第二段正文：开发者可以通过声明式工作流定义多智能体协作流程，并在本地完成离线回放测试。</p>
          <p>第三段正文：该架构已在金融与研发场景落地，显著提升了复杂长链路任务的可靠性与可观测性。</p>
        </article>
      </body>
    </html>
    """

    def _handler(request: httpx.Request) -> httpx.Response:
        assert str(request.url) == "https://www.infoq.cn/article/demo"
        return httpx.Response(
            200,
            headers={"content-type": "text/html; charset=utf-8"},
            text=html,
        )

    with httpx.Client(transport=httpx.MockTransport(_handler)) as client:
        text, og = fetch_article_html_safe("https://www.infoq.cn/article/demo", client=client)

    assert "谷歌发布全新企业级智能体开发套件" in text
    assert "声明式工作流" in text
    assert og == "https://cdn.example.com/cover.jpg"


def test_fetch_article_html_safe_graceful_degradation_and_max_bytes() -> None:
    # 1) 404 & non-HTML & timeout
    def _error_handler(request: httpx.Request) -> httpx.Response:
        if "404" in str(request.url):
            return httpx.Response(404, headers={"content-type": "text/html"}, text="Not Found")
        if "json" in str(request.url):
            return httpx.Response(
                200, headers={"content-type": "application/json"}, json={"ok": True}
            )
        raise httpx.ReadTimeout("timed out", request=request)

    with httpx.Client(transport=httpx.MockTransport(_error_handler)) as client:
        assert fetch_article_html_safe("https://example.com/404", client=client) == ("", None)
        assert fetch_article_html_safe("https://example.com/json", client=client) == ("", None)
        assert fetch_article_html_safe("https://example.com/timeout", client=client) == ("", None)

    # 2) max_bytes truncation
    huge_body = "<p>" + ("A" * 5000) + "</p>"
    html = f"<html><body>{huge_body}</body></html>"

    with httpx.Client(
        transport=httpx.MockTransport(
            lambda _req: httpx.Response(200, headers={"content-type": "text/html"}, text=html)
        )
    ) as client:
        text, _ = fetch_article_html_safe("https://example.com/huge", max_bytes=256, client=client)
        assert len(text) <= 256


def test_fetch_article_html_safe_passes_proxy_url_and_skips_dns(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured_kwargs: dict[str, Any] = {}

    class _FakeResp:
        status_code = 200
        headers = {"content-type": "text/html; charset=utf-8"}
        encoding = "utf-8"

        def __enter__(self) -> "_FakeResp":
            return self

        def __exit__(self, *args: Any) -> None:
            return None

        def iter_bytes(self):
            yield (
                "<html><body><p>Hugging Face releases new open weights model with full benchmarks "
                "and reproducible evaluation scripts for community developers.</p></body></html>"
            ).encode("utf-8")

    class _FakeClient:
        def __init__(self, **kwargs: Any) -> None:
            captured_kwargs.update(kwargs)

        def __enter__(self) -> "_FakeClient":
            return self

        def __exit__(self, *args: Any) -> None:
            return None

        def stream(self, method: str, url: str, **kwargs: Any) -> _FakeResp:
            return _FakeResp()

    def _no_dns(*args: Any, **kwargs: Any) -> Any:
        raise AssertionError("DNS must be skipped when proxy_url is set")

    monkeypatch.setattr("pulsehub_worker.pipeline.cover_image.socket.getaddrinfo", _no_dns)
    monkeypatch.setattr(cleaner_mod.httpx, "Client", _FakeClient)

    text, _ = fetch_article_html_safe(
        "https://huggingface.co/blog/new-model",
        proxy_url="http://127.0.0.1:7890",
    )
    assert "Hugging Face releases new open weights model" in text
    assert captured_kwargs["proxy"] == "http://127.0.0.1:7890"
    assert captured_kwargs["trust_env"] is False
    assert captured_kwargs["follow_redirects"] is False


def test_runner_dedup_before_hydration_and_per_source_cap(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings()

    # Pre-insert one already-seen short article
    existing_raw = RawCandidate(
        source_id="infoq_cn",
        source_name="InfoQ",
        channel_key="ai_tech",
        url="https://www.infoq.cn/article/already-seen",
        title="已入库旧文章",
        summary="点击查看原文>",
        content_html="点击查看原文>",
        language="zh",
    )
    upsert_article_mongo_first(stores, clean_article(existing_raw))

    # Build 12 new short-body items + 1 existing item
    items = [existing_raw]
    for idx in range(12):
        items.append(
            RawCandidate(
                source_id="infoq_cn",
                source_name="InfoQ",
                channel_key="ai_tech",
                url=f"https://www.infoq.cn/article/new-{idx}",
                title=f"新短正文文章 {idx}",
                summary="点击查看原文>",
                content_html="点击查看原文>",
                language="zh",
            )
        )

    hydrated_urls: list[str] = []

    def _fake_hydrate(
        url: str, *, proxy_url: str | None = None, **kwargs: Any
    ) -> tuple[str, str | None]:
        hydrated_urls.append(url)
        return (
            f"完整回抓正文内容（{url}）：谷歌与开源社区发布多智能体编排最佳实践，覆盖评测、沙箱隔离与可观测性全链路细节。",
            "https://cdn.example.com/hydrated.png",
        )

    monkeypatch.setattr(runner_mod, "fetch_article_html_safe", _fake_hydrate)

    def _fake_fetcher(cfg: Any, proxy_url: str | None = None) -> FetchResult:
        return FetchResult(source_id=cfg.source_id, ok=True, items=items)

    report = runner_mod.run_once(
        stores,
        settings,
        only_source_id="infoq_cn",
        fetcher=_fake_fetcher,
    )

    assert report.articles_new == 12
    assert "https://www.infoq.cn/article/already-seen" not in hydrated_urls
    assert len(hydrated_urls) == runner_mod.MAX_HYDRATIONS_PER_SOURCE == 10

    first_doc = stores.raw_articles.find_one({"url": "https://www.infoq.cn/article/new-0"})
    assert first_doc is not None
    assert "完整回抓正文内容" in first_doc["content_clean"]
    assert first_doc["content_len"] == len(first_doc["content_clean"])
    assert first_doc["cover_image_url"] == "https://cdn.example.com/hydrated.png"


def test_cli_hydrate_short_articles_offline(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    now = datetime.now(timezone.utc)
    stores.raw_articles.insert_one(
        {
            "article_id": "art_infoq_stub_1",
            "source_id": "infoq_cn",
            "source_name": "InfoQ",
            "url": "https://www.infoq.cn/article/stub-1",
            "canonical_url": "https://www.infoq.cn/article/stub-1",
            "fingerprint": "fp_stub_1",
            "title": "Google Agent 开发架构深度解析",
            "summary": "点击查看原文>",
            "content_clean": "点击查看原文>",
            "content_len": 7,
            "cover_image_url": None,
            "language": "zh",
            "published_at": now,
            "fetched_at": now,
            "channel_key": "ai_tech",
        }
    )

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )
    monkeypatch.setattr(
        cleaner_mod,
        "fetch_article_html_safe",
        lambda url, proxy_url=None, **kw: (
            "回抓后的完整深度解析正文：Google 提出多智能体协同通信协议 A2A 与工具上下文标准，支持企业级权限审计与可追溯执行。",
            "https://cdn.example.com/a2a.png",
        ),
    )

    # Dry-run should not mutate DB
    rc_dry = cli.main(
        ["hydrate-short-articles", "--source-id", "infoq_cn", "--limit", "10", "--dry-run"]
    )
    assert rc_dry == 0
    dry_out = json.loads(capsys.readouterr().out)
    assert dry_out["dry_run"] is True
    assert dry_out["updated"] == 1
    assert (
        stores.raw_articles.find_one({"article_id": "art_infoq_stub_1"})["content_clean"]
        == "点击查看原文>"
    )

    # Real run updates MongoDB atomically
    rc_real = cli.main(["hydrate-short-articles", "--source-id", "infoq_cn", "--limit", "10"])
    assert rc_real == 0
    real_out = json.loads(capsys.readouterr().out)
    assert real_out["dry_run"] is False
    assert real_out["updated"] == 1

    updated_doc = stores.raw_articles.find_one({"article_id": "art_infoq_stub_1"})
    assert updated_doc is not None
    assert "回抓后的完整深度解析正文" in updated_doc["content_clean"]
    assert updated_doc["content_len"] == len(updated_doc["content_clean"])
    assert updated_doc["cover_image_url"] == "https://cdn.example.com/a2a.png"

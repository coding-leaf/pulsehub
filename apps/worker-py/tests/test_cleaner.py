"""Offline tests for HTML cleaning, site denoising, UTC timestamps, and URL fingerprints."""

from __future__ import annotations

from datetime import datetime, timezone

from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import (
    canonicalize_url,
    clean_article,
    compute_fingerprint,
    normalize_utc_timestamp,
)


def test_normalize_ms_epoch_and_yearless_jan1_rollover() -> None:
    # 1732531200000 ms == 2024-11-25T10:40:00Z
    ms_dt = normalize_utc_timestamp(1732531200000)
    assert ms_dt == datetime(2024, 11, 25, 10, 40, 0, tzinfo=timezone.utc)

    ms_str_dt = normalize_utc_timestamp("1732531200000")
    assert ms_str_dt == ms_dt

    # On 2026-01-01 00:10 UTC, a yearless "12-31 23:50" must roll back to 2025, not 2026
    jan1_now = datetime(2026, 1, 1, 0, 10, 0, tzinfo=timezone.utc)
    rolled = normalize_utc_timestamp("12-31 23:50", now=jan1_now)
    assert rolled.year == 2025
    assert rolled.month == 12
    assert rolled.day == 31


def test_url_canonicalization_strips_tracking_and_fragment() -> None:
    u1 = "HTTPS://www.ITHome.com/0/800/001.htm?utm_source=rss&utm_medium=feed&id=42#comment"
    u2 = "https://www.ithome.com/0/800/001.htm?id=42&fbclid=xyz"
    c1 = canonicalize_url(u1)
    c2 = canonicalize_url(u2)
    assert c1 == "https://www.ithome.com/0/800/001.htm?id=42"
    assert c1 == c2
    assert compute_fingerprint(c1) == compute_fingerprint(c2)


def test_clean_article_extracts_html_and_denoises_site_boilerplate() -> None:
    raw = RawCandidate(
        source_id="sina_tech",
        source_name="新浪科技",
        url="https://tech.sina.com.cn/roll/2026-11-25/doc-1.shtml?utm_source=feed#top",
        title="开源模型发布新版本",
        content_html=(
            "<html><body><nav>导航栏</nav>"
            "<p>炒股就看金麒麟分析师研报，权威，专业，及时，全面。</p>"
            "<p>多家开源社区今日联合发布新一代多语言嵌入模型，默认输出 1024 维稠密向量。</p>"
            "<p>责任编辑：张某</p>"
            "<script>alert(1)</script></body></html>"
        ),
        published_at_raw="2026-11-25 14:30:00",
        channel_key="ai_tech",
    )
    cleaned = clean_article(raw, now=datetime(2026, 11, 25, 8, 0, 0, tzinfo=timezone.utc))
    assert "多家开源社区今日联合发布新一代多语言嵌入模型" in cleaned.content_clean
    assert "金麒麟" not in cleaned.content_clean
    assert "责任编辑" not in cleaned.content_clean
    assert "导航栏" not in cleaned.content_clean
    assert "alert(1)" not in cleaned.content_clean
    # CST 14:30 == UTC 06:30
    assert cleaned.published_at == datetime(2026, 11, 25, 6, 30, 0, tzinfo=timezone.utc)

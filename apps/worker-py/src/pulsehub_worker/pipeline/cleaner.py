"""Article HTML extraction, site-specific denoising, UTC normalization, and Mongo-first dedup."""

from __future__ import annotations

import hashlib
import logging
import re
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import httpx
from pydantic import BaseModel

from pulsehub_worker.bus.keys import DEDUP_FP_KEY_PREFIX
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cover_image import (
    _parse_og_image_from_html,
    _validate_public_fetch_url,
    extract_rss_cover_image,
    sanitize_image_url,
)
from pulsehub_worker.storage.seeds import CURRENT_MONGO_SCHEMA_VERSION
from pulsehub_worker.utils.http_safe import (
    FETCH_HEADERS,
)
from pulsehub_worker.utils.http_safe import (
    QSTHEORY_TAIL_RE as _QSTHEORY_TAIL_RE,
)
from pulsehub_worker.utils.http_safe import (
    extract_html_text as _extract_html_text,
)
from pulsehub_worker.utils.http_safe import (
    read_html_from_stream as _read_html_from_stream,
)
from pulsehub_worker.utils.time import ensure_utc, utc_now

CST = timezone(timedelta(hours=8))
logger = logging.getLogger(__name__)
FULL_ARTICLE_HYDRATION_MIN_CHARS = 300

_TRACKING_PARAM_EXACT = {
    "fbclid",
    "gclid",
    "spm",
    "from",
    "isappinstalled",
    "ref",
    "source",
    "mc_cid",
    "mc_eid",
}

_NUMERIC_RE = re.compile(r"^\s*-?\d+(?:\.\d+)?\s*$")
_YEARLESS_RE = re.compile(
    r"^\s*(\d{1,2})[-/月](\d{1,2})日?(?:\s+(\d{1,2}):(\d{2})(?::(\d{2}))?)?\s*$"
)
_NAIVE_DT_FORMATS: tuple[str, ...] = (
    "%Y-%m-%d %H:%M:%S",
    "%Y-%m-%d %H:%M",
    "%Y/%m/%d %H:%M:%S",
    "%Y/%m/%d %H:%M",
    "%Y年%m月%d日 %H:%M:%S",
    "%Y年%m月%d日 %H:%M",
    "%Y-%m-%d",
    "%Y/%m/%d",
)

_SINA_HEAD_RE = re.compile(r"^炒股就看金麒麟分析师研报[^\n]*\n?")
_SINA_TAIL_RE = re.compile(
    r"\n?(?:责任编辑[:：]|海量资讯、精准解读|VIP课程推荐|APP专享直播).*$",
    re.DOTALL,
)
_THEPAPER_TITLE_RE = re.compile(r"^(?:推荐\s*\d+\s*|置顶\s+)")
_THEPAPER_HEAD_RE = re.compile(r"^(?:-\s*\+1\s*\n+|\+1\s*\n+)")
_NETEASE_TAIL_RE = re.compile(r"\n?(?:本文来源[:：].*|责任编辑[:：].*)$", re.DOTALL)
_YICAI_HEAD_RE = re.compile(r"^\{\{aisd\}\}\s*(?:AI生成\s*免责声明\s*)?")
_GENERIC_TAIL_RE = re.compile(
    r"\n?(?:责任编辑[:：].*|原文链接[:：].*|文章来源[:：].*|IT之家.*报道\s*$|量子位\s*公众号.*$)$",
    re.DOTALL,
)


class CleanArticle(BaseModel):
    """Normalized article ready for MongoDB raw_articles upsert."""

    article_id: str
    source_id: str
    source_name: str
    url: str
    canonical_url: str
    fingerprint: str
    title: str
    summary: str
    content_clean: str
    content_len: int
    cover_image_url: str | None = None
    language: str
    published_at: datetime
    fetched_at: datetime
    safety_status: str = "pending"
    safety_reason: str = ""
    channel_key: str
    cluster_id: str | None = None
    qdrant_point_id: int
    qdrant_indexed: bool = False
    schema_version: str = CURRENT_MONGO_SCHEMA_VERSION


class UpsertOutcome(BaseModel):
    """Result of Mongo-first article persistence and Redis dedup recording."""

    inserted: bool
    article_id: str
    fingerprint: str
    dedup_key: str


def canonicalize_url(url: str) -> str:
    """Normalize URL by lowercasing host, stripping utm_*/tracking params and fragments."""
    raw = url.strip()
    parts = urlsplit(raw)
    scheme = (parts.scheme or "https").lower()
    netloc = parts.netloc.lower()
    if scheme == "http" and netloc.endswith(":80"):
        netloc = netloc[:-3]
    elif scheme == "https" and netloc.endswith(":443"):
        netloc = netloc[:-4]

    filtered_query = [
        (k, v)
        for k, v in parse_qsl(parts.query, keep_blank_values=True)
        if not k.lower().startswith("utm_") and k.lower() not in _TRACKING_PARAM_EXACT
    ]
    filtered_query.sort(key=lambda pair: (pair[0], pair[1]))
    query = urlencode(filtered_query, doseq=True)
    path = parts.path.rstrip("/") or "/"
    return urlunsplit((scheme, netloc, path, query, ""))


def compute_fingerprint(canonical_url: str) -> str:
    """Compute SHA-256 hex digest of a canonical URL."""
    return hashlib.sha256(canonical_url.encode("utf-8")).hexdigest()


def compute_qdrant_point_id(fingerprint: str) -> int:
    """Compute deterministic 60-bit integer Qdrant point ID from SHA-256 fingerprint."""
    digest = hashlib.md5(fingerprint.encode("utf-8")).hexdigest()
    return int(digest[:15], 16)


def normalize_utc_timestamp(
    raw: str | int | float | datetime | None,
    *,
    now: datetime | None = None,
) -> datetime:
    """Normalize epoch seconds/ms, ISO-8601, RFC-2822, or yearless dates to UTC datetime."""
    ref_now = _ensure_utc(now) if now is not None else datetime.now(timezone.utc)
    if raw is None or (isinstance(raw, str) and not raw.strip()):
        return ref_now

    if isinstance(raw, datetime):
        return _ensure_utc(raw)

    if isinstance(raw, (int, float)) or _NUMERIC_RE.match(str(raw)):
        epoch = float(raw)
        if abs(epoch) >= 1e11:
            epoch /= 1000.0
        return datetime.fromtimestamp(epoch, tz=timezone.utc)

    text = str(raw).strip()

    yearless_match = _YEARLESS_RE.match(text)
    if yearless_match:
        month = int(yearless_match.group(1))
        day = int(yearless_match.group(2))
        hour = int(yearless_match.group(3) or 0)
        minute = int(yearless_match.group(4) or 0)
        second = int(yearless_match.group(5) or 0)
        local_ref = ref_now.astimezone(CST)
        year = local_ref.year
        candidate = _safe_local_dt(year, month, day, hour, minute, second)
        if candidate > local_ref + timedelta(days=1):
            candidate = _safe_local_dt(year - 1, month, day, hour, minute, second)
        return candidate.astimezone(timezone.utc)

    try:
        iso_dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if iso_dt.tzinfo is None:
            iso_dt = iso_dt.replace(tzinfo=CST)
        return iso_dt.astimezone(timezone.utc)
    except ValueError:
        pass

    try:
        rfc_dt = parsedate_to_datetime(text)
        return _ensure_utc(rfc_dt)
    except (TypeError, ValueError):
        pass

    for fmt in _NAIVE_DT_FORMATS:
        try:
            parsed = datetime.strptime(text, fmt).replace(tzinfo=CST)
            return parsed.astimezone(timezone.utc)
        except ValueError:
            continue

    return ref_now


def _safe_local_dt(
    year: int,
    month: int,
    day: int,
    hour: int,
    minute: int,
    second: int,
) -> datetime:
    try:
        return datetime(year, month, day, hour, minute, second, tzinfo=CST)
    except ValueError:
        return datetime(year, month, min(day, 28), hour, minute, second, tzinfo=CST)


def _ensure_utc(dt: datetime) -> datetime:
    return ensure_utc(dt) or utc_now()


def _denoise_text(title: str, body: str, source_id: str) -> tuple[str, str]:
    clean_title = re.sub(r"\s+", " ", title).strip()
    clean_body = body.replace("\r\n", "\n").replace("\r", "\n").strip()

    if source_id.startswith("sina"):
        clean_body = _SINA_HEAD_RE.sub("", clean_body)
        clean_body = _SINA_TAIL_RE.sub("", clean_body)
    elif source_id.startswith("thepaper"):
        clean_title = _THEPAPER_TITLE_RE.sub("", clean_title).strip()
        clean_body = _THEPAPER_HEAD_RE.sub("", clean_body)
    elif source_id.startswith("netease"):
        clean_body = _NETEASE_TAIL_RE.sub("", clean_body)
    elif source_id == "yicai":
        clean_body = _YICAI_HEAD_RE.sub("", clean_body)
    elif source_id == "qstheory":
        clean_body = _QSTHEORY_TAIL_RE.sub("", clean_body)

    clean_body = _GENERIC_TAIL_RE.sub("", clean_body)

    if clean_title and clean_body.startswith(clean_title):
        clean_body = clean_body[len(clean_title) :].lstrip(" ：:-\n\t")

    lines = [re.sub(r"[ \t]+", " ", ln).strip() for ln in clean_body.splitlines()]
    clean_body = "\n".join(ln for ln in lines if ln)
    return clean_title, clean_body


def needs_full_article_hydration(clean_text: str) -> bool:
    """Return True when cleaned RSS body is empty, a short teaser, or a stub marker."""
    text = (clean_text or "").strip()
    if not text:
        return True
    if len(text) < 400 and ("点击查看原文" in text or "阅读原文" in text):
        return True
    compact_len = len(re.sub(r"\s+", "", text))
    return compact_len < FULL_ARTICLE_HYDRATION_MIN_CHARS


def fetch_article_html_safe(
    url: str,
    *,
    proxy_url: str | None = None,
    timeout_seconds: float = 10.0,
    max_bytes: int = 1_048_576,
    client: httpx.Client | None = None,
) -> tuple[str, str | None]:
    """Fetch public article HTML with SSRF guard, proxy isolation, and 1MB streaming cap."""
    try:
        eff_check_dns = (client is None) and (not bool(proxy_url))
        if not _validate_public_fetch_url(url, check_dns=eff_check_dns):
            return "", None

        html_text: str | None = None
        if client is not None:
            with client.stream(
                "GET",
                url,
                headers=FETCH_HEADERS,
                timeout=timeout_seconds,
                follow_redirects=False,
            ) as resp:
                html_text = _read_html_from_stream(resp, max_bytes)
        else:
            with httpx.Client(
                proxy=proxy_url,
                follow_redirects=False,
                trust_env=False,
                timeout=timeout_seconds,
            ) as owned_client:
                with owned_client.stream("GET", url, headers=FETCH_HEADERS) as resp:
                    html_text = _read_html_from_stream(resp, max_bytes)

        if not html_text:
            return "", None

        extracted = _extract_html_text(html_text)
        _, clean_body = _denoise_text("", extracted, "")
        og_image = _parse_og_image_from_html(html_text, url)
        return clean_body, og_image
    except Exception as exc:
        logger.warning("Failed hydrating article HTML url=%s: %s", url, exc)
        return "", None


def clean_article(raw: RawCandidate, *, now: datetime | None = None) -> CleanArticle:
    """Extract body, denoise boilerplate, normalize timestamps, and compute canonical fingerprint."""
    ref_now = _ensure_utc(now) if now is not None else datetime.now(timezone.utc)
    canonical_url = canonicalize_url(raw.url)
    fingerprint = compute_fingerprint(canonical_url)

    extracted = _extract_html_text(raw.content_html)
    summary_text = _extract_html_text(raw.summary)
    body = extracted or summary_text or raw.title

    clean_title, clean_body = _denoise_text(raw.title, body, raw.source_id)
    clean_summary = summary_text or clean_body[:240]
    published_at = normalize_utc_timestamp(raw.published_at_raw, now=ref_now)
    article_url = raw.url.strip()
    cover_image_url = sanitize_image_url(
        raw.cover_image_url, base_url=article_url
    ) or extract_rss_cover_image(None, raw.content_html or raw.summary, base_url=article_url)

    return CleanArticle(
        article_id=f"art_{fingerprint[:16]}",
        source_id=raw.source_id,
        source_name=raw.source_name,
        url=article_url,
        canonical_url=canonical_url,
        fingerprint=fingerprint,
        title=clean_title,
        summary=clean_summary[:500],
        content_clean=clean_body,
        content_len=len(clean_body),
        cover_image_url=cover_image_url,
        language=raw.language,
        published_at=published_at,
        fetched_at=ref_now,
        channel_key=raw.channel_key,
        qdrant_point_id=compute_qdrant_point_id(fingerprint),
    )


def upsert_article_mongo_first(
    stores: Any,
    article: CleanArticle,
    *,
    now: datetime | None = None,
) -> UpsertOutcome:
    """Persist article to MongoDB first, updating Redis 14-day dedup bucket only after Mongo succeeds."""
    doc = article.model_dump(mode="python")
    result = stores.raw_articles.update_one(
        {"fingerprint": article.fingerprint},
        {"$setOnInsert": doc},
        upsert=True,
    )

    ref_dt = _ensure_utc(now) if now is not None else article.fetched_at
    dedup_key = f"{DEDUP_FP_KEY_PREFIX}{ref_dt.strftime('%Y%m%d')}"
    stores.redis.sadd(dedup_key, article.fingerprint)
    stores.redis.expire(dedup_key, 14 * 86400)

    return UpsertOutcome(
        inserted=getattr(result, "upserted_id", None) is not None,
        article_id=article.article_id,
        fingerprint=article.fingerprint,
        dedup_key=dedup_key,
    )

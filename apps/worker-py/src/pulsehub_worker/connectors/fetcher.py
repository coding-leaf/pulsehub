"""Configuration-driven source fetcher with proxy isolation and graceful degradation."""

from __future__ import annotations

import json
import logging
import re
import time
import xml.etree.ElementTree as ET
from collections.abc import Mapping
from datetime import datetime
from html import unescape
from typing import Any, Literal
from urllib.parse import urljoin, urlsplit

import httpx
from bs4 import BeautifulSoup
from pydantic import BaseModel, ConfigDict, Field
from tenacity import retry, retry_if_exception_type, stop_after_attempt, wait_exponential

from pulsehub_worker.pipeline.cover_image import (
    extract_eastmoney_cover_image,
    extract_rss_cover_image,
    sanitize_image_url,
)
from pulsehub_worker.utils.http_safe import (
    QSTHEORY_TAIL_RE,
    extract_html_text,
)

logger = logging.getLogger(__name__)

ConnectorType = Literal["rss", "eastmoney_json", "qstheory_html", "xinhua_html"]

_QSTHEORY_ARTICLE_RE = re.compile(
    r"(?:https?:)?//(?:www\.)?qstheory\.cn/(\d{8})/([0-9a-fA-F]{6,64})/c\.html"
    r"|(?<![\w/])/(\d{8})/([0-9a-fA-F]{6,64})/c\.html"
)
_QSTHEORY_TITLE_SUFFIX_RE = re.compile(r"\s*[-_|—–]\s*求是网\s*$")
QSTHEORY_ARTICLE_TIMEOUT_SECONDS = 10.0

_XINHUA_ARTICLE_RE = re.compile(
    r"(?:https?:)?//(?:[a-z0-9-]+\.)*(?:news\.cn|xinhuanet\.com)"
    r"(/(?:[a-z0-9_-]+/)*(\d{8})/([0-9a-fA-F]{6,64})/c\.html)"
    r"""|(?<=["'\s])(/(?:[a-z0-9_-]+/)*(\d{8})/([0-9a-fA-F]{6,64})/c\.html)""",
    re.IGNORECASE,
)
_XINHUA_HOST_RE = re.compile(r"(?:^|\.)(?:news\.cn|xinhuanet\.com)$", re.IGNORECASE)
_XINHUA_TITLE_SUFFIX_RE = re.compile(r"\s*[-_|—–]\s*(?:新华网|新华社)\s*$")
_XINHUA_TAIL_RE = re.compile(
    r"\s*(?:【\s*纠错\s*】|【\s*责任编辑\s*[:：]|责任编辑\s*[:：]).*$",
    re.DOTALL,
)
_XINHUA_BODY_DATE_RE = re.compile(
    r"(20\d{2})[-/年](\d{1,2})[-/月](\d{1,2})日?(?:\s+(\d{1,2}):(\d{2})(?::(\d{2}))?)?"
)
_XINHUA_IGNORED_IMG_RE = re.compile(
    r"(?:qr[-_]?code|[/_\-]qr(?:[/_\-.]|$)|ewm|erweima|logo|icon|favicon|avatar|badge|wx[-_]?code)",
    re.IGNORECASE,
)
_XINHUA_IGNORED_ALT_RE = re.compile(r"(?:二维码|扫码|logo|图标)", re.IGNORECASE)
XINHUA_ARTICLE_TIMEOUT_SECONDS = 10.0

DEFAULT_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "application/rss+xml, application/atom+xml, application/json, text/xml;q=0.9, */*;q=0.8",
}


class SourceConfig(BaseModel):
    """Typed source configuration aligned with MongoDB sources collection."""

    model_config = ConfigDict(extra="ignore")

    source_id: str
    name: str
    region: Literal["domestic", "overseas"] = "domestic"
    connector_type: ConnectorType = "rss"
    base_url: str
    use_proxy: bool = False
    default_channel_key: str = "general_hot"
    enabled: bool = True
    timeout_seconds: float = 15.0
    max_items: int | None = None
    max_items_per_run: int = 15
    circuit_state: str = "closed"
    failure_count: int = 0
    circuit_open_until: datetime | None = None
    retry_attempts: int = 3
    retry_wait_seconds: float = 0.3

    def effective_max_items(self) -> int:
        limit = max(1, self.max_items_per_run)
        if self.max_items is not None:
            return max(1, min(self.max_items, limit))
        return limit


class RawCandidate(BaseModel):
    """Raw item emitted by a source parser prior to cleaning and deduplication."""

    source_id: str
    source_name: str
    url: str
    title: str
    summary: str = ""
    content_html: str = ""
    cover_image_url: str | None = None
    published_at_raw: str | int | float | datetime | None = None
    channel_key: str = "general_hot"
    language: str = "zh"


class FetchResult(BaseModel):
    """Outcome of fetching a single configured source."""

    source_id: str
    ok: bool
    items: list[RawCandidate] = Field(default_factory=list)
    error: str | None = None
    status_code: int | None = None
    duration_ms: int = 0
    skipped_reason: str | None = None


def _coerce_source(source: SourceConfig | Mapping[str, Any]) -> SourceConfig:
    if isinstance(source, SourceConfig):
        return source
    return SourceConfig.model_validate(dict(source))


def _local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1].lower() if "}" in tag else tag.lower()


def _child_text(elem: ET.Element, *names: str) -> str:
    wanted = {n.lower() for n in names}
    for child in elem:
        if _local_name(child.tag) in wanted:
            text = "".join(child.itertext()).strip()
            if text:
                return unescape(text)
    return ""


def _parse_rss_xml(raw_bytes: bytes, source: SourceConfig) -> list[RawCandidate]:
    """Parse RSS 2.0 or Atom XML directly without requiring external C extensions."""
    text = raw_bytes.decode("utf-8", errors="ignore").lstrip("\ufeff \t\r\n")
    root = ET.fromstring(text)
    root_name = _local_name(root.tag)
    language = "en" if source.region == "overseas" else "zh"
    items: list[RawCandidate] = []

    if root_name == "feed":
        entries = [el for el in root if _local_name(el.tag) == "entry"]
        for entry in entries[: source.effective_max_items()]:
            title = _child_text(entry, "title")
            link = ""
            for child in entry:
                if _local_name(child.tag) == "link":
                    rel = child.attrib.get("rel", "alternate")
                    href = child.attrib.get("href", "").strip()
                    if href and (rel == "alternate" or not link):
                        link = href
            if not link:
                link = _child_text(entry, "id")
            summary = _child_text(entry, "summary")
            content_html = _child_text(entry, "content") or summary
            published = _child_text(entry, "published", "updated")
            cover_url = extract_rss_cover_image(entry, content_html or summary, base_url=link)
            if title and link:
                items.append(
                    RawCandidate(
                        source_id=source.source_id,
                        source_name=source.name,
                        url=link,
                        title=title,
                        summary=summary,
                        content_html=content_html,
                        cover_image_url=cover_url,
                        published_at_raw=published or None,
                        channel_key=source.default_channel_key,
                        language=language,
                    )
                )
        return items

    channel_items: list[ET.Element] = []
    for elem in root.iter():
        if _local_name(elem.tag) == "item":
            channel_items.append(elem)

    for item in channel_items[: source.effective_max_items()]:
        title = _child_text(item, "title")
        link = _child_text(item, "link") or _child_text(item, "guid")
        summary = _child_text(item, "description")
        content_html = _child_text(item, "encoded", "content") or summary
        published = _child_text(item, "pubdate", "published", "updated", "date")
        cover_url = extract_rss_cover_image(item, content_html or summary, base_url=link)
        if title and link:
            items.append(
                RawCandidate(
                    source_id=source.source_id,
                    source_name=source.name,
                    url=link,
                    title=title,
                    summary=summary,
                    content_html=content_html,
                    cover_image_url=cover_url,
                    published_at_raw=published or None,
                    channel_key=source.default_channel_key,
                    language=language,
                )
            )
    return items


def _parse_rss(raw_bytes: bytes, source: SourceConfig) -> list[RawCandidate]:
    """Parse RSS/Atom feeds via feedparser when installed, falling back to stdlib XML."""
    try:
        import feedparser  # type: ignore[import-not-found]
    except ImportError:
        return _parse_rss_xml(raw_bytes, source)

    parsed = feedparser.parse(raw_bytes)
    entries = getattr(parsed, "entries", None) or []
    if not entries and getattr(parsed, "bozo", False):
        return _parse_rss_xml(raw_bytes, source)

    language = "en" if source.region == "overseas" else "zh"
    items: list[RawCandidate] = []
    for entry in entries[: source.effective_max_items()]:
        title = unescape(str(entry.get("title") or "").strip())
        link = str(entry.get("link") or entry.get("id") or "").strip()
        summary = str(entry.get("summary") or entry.get("description") or "").strip()
        content_list = entry.get("content") or []
        content_html = (
            str(content_list[0].get("value") or "").strip()
            if content_list and isinstance(content_list[0], Mapping)
            else summary
        )
        published = entry.get("published") or entry.get("updated") or None
        cover_url = extract_rss_cover_image(entry, content_html or summary, base_url=link)
        if title and link:
            items.append(
                RawCandidate(
                    source_id=source.source_id,
                    source_name=source.name,
                    url=link,
                    title=title,
                    summary=summary,
                    content_html=content_html,
                    cover_image_url=cover_url,
                    published_at_raw=published,
                    channel_key=source.default_channel_key,
                    language=language,
                )
            )
    return items


def _parse_eastmoney_json(raw_bytes: bytes, source: SourceConfig) -> list[RawCandidate]:
    """Parse Eastmoney column news JSON payload."""
    payload = json.loads(raw_bytes.decode("utf-8", errors="ignore"))
    data = payload.get("data") if isinstance(payload, dict) else None
    rows = data.get("list") if isinstance(data, dict) else None
    if not isinstance(rows, list):
        raise ValueError("eastmoney response missing data.list")

    items: list[RawCandidate] = []
    for row in rows[: source.effective_max_items()]:
        if not isinstance(row, Mapping):
            continue
        title = str(row.get("title") or row.get("Art_Title") or "").strip()
        url = str(row.get("url") or row.get("Art_Url") or "").strip()
        summary = str(row.get("summary") or row.get("digest") or "").strip()
        published = row.get("showTime") or row.get("displayTime") or row.get("Art_CreateTime")
        cover_url = extract_eastmoney_cover_image(row, base_url=url)
        if title and url:
            items.append(
                RawCandidate(
                    source_id=source.source_id,
                    source_name=source.name,
                    url=url,
                    title=title,
                    summary=summary,
                    content_html=summary,
                    cover_image_url=cover_url,
                    published_at_raw=published,
                    channel_key=source.default_channel_key,
                    language="zh",
                )
            )
    return items


def _decode_html_bytes(raw_bytes: bytes) -> str:
    try:
        return raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        return raw_bytes.decode("gb18030", errors="replace")


def _extract_qstheory_links(homepage_html: str, base_url: str) -> list[tuple[str, str]]:
    """Extract deduplicated (YYYYMMDD, canonical_https_url) pairs sorted newest-first."""
    seen_keys: set[tuple[str, str]] = set()
    ordered: list[tuple[str, str]] = []

    def _add(date_str: str, hex_id: str) -> None:
        key = (date_str, hex_id.lower())
        if key in seen_keys:
            return
        seen_keys.add(key)
        ordered.append((date_str, f"https://www.qstheory.cn/{date_str}/{hex_id}/c.html"))

    try:
        soup = BeautifulSoup(homepage_html, "html.parser")
        for anchor in soup.find_all("a", href=True):
            href = urljoin(base_url, str(anchor["href"]).strip())
            m = _QSTHEORY_ARTICLE_RE.search(href)
            if m:
                date_str = m.group(1) or m.group(3)
                hex_id = m.group(2) or m.group(4)
                if date_str and hex_id:
                    _add(date_str, hex_id)
    except Exception as exc:
        logger.debug("BeautifulSoup parse failed for qstheory homepage %s: %s", base_url, exc)

    for m in _QSTHEORY_ARTICLE_RE.finditer(homepage_html):
        date_str = m.group(1) or m.group(3)
        hex_id = m.group(2) or m.group(4)
        if date_str and hex_id:
            _add(date_str, hex_id)

    ordered.sort(key=lambda pair: pair[0], reverse=True)
    return ordered


def _extract_meta_content(soup: BeautifulSoup, *names: str) -> str:
    wanted = {n.lower() for n in names}
    for meta in soup.find_all("meta"):
        key = str(meta.get("name") or meta.get("property") or "").strip().lower()
        if key in wanted:
            content = str(meta.get("content") or "").strip()
            if content:
                return unescape(content)
    return ""


def _parse_qstheory_article_html(
    article_html: str,
    article_url: str,
    date_str: str,
    source: SourceConfig,
) -> RawCandidate | None:
    soup = BeautifulSoup(article_html, "html.parser")
    h1 = soup.find("h1")
    title = (
        _extract_meta_content(soup, "title", "og:title")
        or (h1.get_text(" ", strip=True) if h1 else "")
        or (soup.title.get_text(" ", strip=True) if soup.title else "")
    )
    title = _QSTHEORY_TITLE_SUFFIX_RE.sub("", re.sub(r"\s+", " ", title).strip()).strip()
    if not title:
        return None

    published_raw = _extract_meta_content(soup, "publishdate", "pubdate", "article:published_time")
    if not published_raw:
        published_raw = f"{date_str[:4]}-{date_str[4:6]}-{date_str[6:8]} 08:00:00"

    meta_desc = _extract_meta_content(soup, "description", "og:description")

    cover_raw = _extract_meta_content(soup, "og:image", "twitter:image")
    cover_url = sanitize_image_url(cover_raw, base_url=article_url)
    if not cover_url:
        content_node = soup.find(
            attrs={"class": re.compile(r"highlight|content|article|main", re.I)}
        )
        cover_url = extract_rss_cover_image(
            None,
            str(content_node) if content_node is not None else article_html,
            base_url=article_url,
        )

    body_text = extract_html_text(article_html)
    body_text = QSTHEORY_TAIL_RE.sub("", body_text).strip()
    if not body_text:
        body_text = meta_desc or title

    return RawCandidate(
        source_id=source.source_id,
        source_name=source.name,
        url=article_url,
        title=title,
        summary=meta_desc or body_text[:240],
        content_html=body_text,
        cover_image_url=cover_url,
        published_at_raw=published_raw,
        channel_key=source.default_channel_key,
        language="zh",
    )


def _fetch_qstheory_html(
    homepage_bytes: bytes,
    source: SourceConfig,
    *,
    proxy_url: str | None = None,
    client: httpx.Client | None = None,
) -> list[RawCandidate]:
    """Two-step direct HTML scraper for qstheory.cn isolating single-article failures."""
    homepage_html = _decode_html_bytes(homepage_bytes)
    links = _extract_qstheory_links(homepage_html, source.base_url)[: source.effective_max_items()]
    if not links:
        return []

    article_timeout = min(QSTHEORY_ARTICLE_TIMEOUT_SECONDS, float(source.timeout_seconds))
    items: list[RawCandidate] = []

    def _fetch_all(active_client: httpx.Client | None) -> None:
        for date_str, article_url in links:
            try:
                resp = _http_get_with_retry(
                    article_url,
                    proxy_url=proxy_url,
                    timeout_seconds=article_timeout,
                    max_attempts=min(2, source.retry_attempts),
                    retry_wait_seconds=source.retry_wait_seconds,
                    client=active_client,
                )
                article_html = _decode_html_bytes(resp.content)
                candidate = _parse_qstheory_article_html(
                    article_html, article_url, date_str, source
                )
                if candidate is not None:
                    items.append(candidate)
            except Exception as exc:
                logger.warning("qstheory article fetch failed url=%s err=%s", article_url, exc)
                continue

    if client is not None:
        _fetch_all(client)
    else:
        with httpx.Client(
            proxy=proxy_url,
            timeout=article_timeout,
            follow_redirects=True,
            trust_env=False,
        ) as owned_client:
            _fetch_all(owned_client)
    return items


def _extract_xinhua_links(homepage_html: str, base_url: str) -> list[tuple[str, str]]:
    """Extract deduplicated (YYYYMMDD, canonical_https_url) pairs sorted newest-first."""
    seen_keys: set[tuple[str, str]] = set()
    ordered: list[tuple[str, str]] = []

    def _add_url(raw_url: str, date_str: str, hex_id: str) -> None:
        key = (date_str, hex_id.lower())
        if key in seen_keys:
            return
        parsed = urlsplit(raw_url)
        host = (parsed.hostname or "").lower()
        if not host or not _XINHUA_HOST_RE.search(host):
            return
        canonical = f"https://{host}{parsed.path}"
        seen_keys.add(key)
        ordered.append((date_str, canonical))

    try:
        soup = BeautifulSoup(homepage_html, "html.parser")
        for anchor in soup.find_all("a", href=True):
            href = urljoin(base_url, str(anchor["href"]).strip())
            m = _XINHUA_ARTICLE_RE.search(href)
            if m:
                path = m.group(1) or m.group(4)
                date_str = m.group(2) or m.group(5)
                hex_id = m.group(3) or m.group(6)
                if path and date_str and hex_id:
                    resolved = href if m.group(1) else urljoin(base_url, path)
                    _add_url(resolved, date_str, hex_id)
    except Exception as exc:
        logger.debug("BeautifulSoup parse failed for xinhua homepage %s: %s", base_url, exc)

    for m in _XINHUA_ARTICLE_RE.finditer(homepage_html):
        path = m.group(1) or m.group(4)
        date_str = m.group(2) or m.group(5)
        hex_id = m.group(3) or m.group(6)
        if path and date_str and hex_id:
            if m.group(1):
                matched = m.group(0)
                resolved = f"https:{matched}" if matched.startswith("//") else matched
            else:
                resolved = urljoin(base_url, path)
            _add_url(resolved, date_str, hex_id)

    ordered.sort(key=lambda pair: pair[0], reverse=True)
    return ordered


def _extract_xinhua_published_at(soup: BeautifulSoup, body_text: str, date_str: str) -> str:
    meta_pub = _extract_meta_content(
        soup, "publishdate", "pubdate", "article:published_time", "og:article:published_time"
    )
    if meta_pub:
        return meta_pub

    for candidate_node in soup.find_all(
        attrs={"class": re.compile(r"time|date|info|pub|source", re.I)}
    ):
        node_text = candidate_node.get_text(" ", strip=True)
        m = _XINHUA_BODY_DATE_RE.search(node_text)
        if m:
            y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
            hh = int(m.group(4) or 8)
            mm = int(m.group(5) or 0)
            ss = int(m.group(6) or 0)
            return f"{y:04d}-{mo:02d}-{d:02d} {hh:02d}:{mm:02d}:{ss:02d}"

    m = _XINHUA_BODY_DATE_RE.search((body_text or "")[:1200])
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        hh = int(m.group(4) or 8)
        mm = int(m.group(5) or 0)
        ss = int(m.group(6) or 0)
        return f"{y:04d}-{mo:02d}-{d:02d} {hh:02d}:{mm:02d}:{ss:02d}"

    return f"{date_str[:4]}-{date_str[4:6]}-{date_str[6:8]} 08:00:00"


def _extract_xinhua_cover_image(soup: BeautifulSoup, article_url: str) -> str | None:
    cover_raw = _extract_meta_content(soup, "og:image", "twitter:image", "twitter:image:src")
    cover_url = sanitize_image_url(cover_raw, base_url=article_url)
    if cover_url and not _XINHUA_IGNORED_IMG_RE.search(cover_url):
        return cover_url

    content_node = (
        soup.find(id="detail")
        or soup.find(attrs={"class": re.compile(r"main-aticle|detail|content|article|body", re.I)})
        or soup
    )
    for img in content_node.find_all("img"):
        alt_text = str(img.get("alt") or "")
        if alt_text and _XINHUA_IGNORED_ALT_RE.search(alt_text):
            continue
        width_raw = str(img.get("width") or "").strip().rstrip("px")
        height_raw = str(img.get("height") or "").strip().rstrip("px")
        if (width_raw.isdigit() and int(width_raw) <= 32) or (
            height_raw.isdigit() and int(height_raw) <= 32
        ):
            continue
        for attr in ("src", "data-src", "data-original", "data-lazy-src"):
            raw_src = img.get(attr)
            if not isinstance(raw_src, str):
                continue
            cleaned = sanitize_image_url(raw_src, base_url=article_url)
            if cleaned and not _XINHUA_IGNORED_IMG_RE.search(cleaned):
                return cleaned
    return None


def _parse_xinhua_article_html(
    article_html: str,
    article_url: str,
    date_str: str,
    source: SourceConfig,
) -> RawCandidate | None:
    soup = BeautifulSoup(article_html, "html.parser")
    h1 = soup.find("h1")
    title = (
        _extract_meta_content(soup, "title", "og:title")
        or (h1.get_text(" ", strip=True) if h1 else "")
        or (soup.title.get_text(" ", strip=True) if soup.title else "")
    )
    title = _XINHUA_TITLE_SUFFIX_RE.sub("", re.sub(r"\s+", " ", title).strip()).strip()
    if not title:
        return None

    meta_desc = _extract_meta_content(soup, "description", "og:description")
    cover_url = _extract_xinhua_cover_image(soup, article_url)

    body_text = extract_html_text(article_html)
    body_text = _XINHUA_TAIL_RE.sub("", body_text).strip()
    if not body_text:
        body_text = meta_desc or title

    published_raw = _extract_xinhua_published_at(soup, body_text, date_str)

    return RawCandidate(
        source_id=source.source_id,
        source_name=source.name,
        url=article_url,
        title=title,
        summary=meta_desc or body_text[:240],
        content_html=body_text,
        cover_image_url=cover_url,
        published_at_raw=published_raw,
        channel_key=source.default_channel_key,
        language="zh",
    )


def _fetch_xinhua_html(
    homepage_bytes: bytes,
    source: SourceConfig,
    *,
    proxy_url: str | None = None,
    client: httpx.Client | None = None,
) -> list[RawCandidate]:
    """Two-step direct HTML scraper for news.cn/xinhuanet isolating single-article failures."""
    homepage_html = _decode_html_bytes(homepage_bytes)
    links = _extract_xinhua_links(homepage_html, source.base_url)[: source.effective_max_items()]
    if not links:
        return []

    article_timeout = min(XINHUA_ARTICLE_TIMEOUT_SECONDS, float(source.timeout_seconds))
    items: list[RawCandidate] = []

    def _fetch_all(active_client: httpx.Client | None) -> None:
        for date_str, article_url in links:
            try:
                resp = _http_get_with_retry(
                    article_url,
                    proxy_url=proxy_url,
                    timeout_seconds=article_timeout,
                    max_attempts=min(2, source.retry_attempts),
                    retry_wait_seconds=source.retry_wait_seconds,
                    client=active_client,
                )
                article_html = _decode_html_bytes(resp.content)
                candidate = _parse_xinhua_article_html(
                    article_html, article_url, date_str, source
                )
                if candidate is not None:
                    items.append(candidate)
            except Exception as exc:
                logger.warning("xinhua article fetch failed url=%s err=%s", article_url, exc)
                continue

    if client is not None:
        _fetch_all(client)
    else:
        with httpx.Client(
            proxy=proxy_url,
            timeout=article_timeout,
            follow_redirects=True,
            trust_env=False,
        ) as owned_client:
            _fetch_all(owned_client)
    return items


class _TransientHttpError(Exception):
    """Retryable upstream 5xx response."""

    def __init__(self, response: httpx.Response) -> None:
        super().__init__(f"upstream HTTP {response.status_code}")
        self.response = response


def _http_get_with_retry(
    url: str,
    *,
    proxy_url: str | None,
    timeout_seconds: float,
    max_attempts: int,
    retry_wait_seconds: float,
    client: httpx.Client | None = None,
) -> httpx.Response:
    @retry(
        reraise=True,
        stop=stop_after_attempt(max(1, max_attempts)),
        wait=wait_exponential(
            multiplier=retry_wait_seconds,
            min=retry_wait_seconds,
            max=max(retry_wait_seconds, 2.0),
        ),
        retry=retry_if_exception_type(
            (httpx.TransportError, httpx.TimeoutException, _TransientHttpError)
        ),
    )
    def _do_get() -> httpx.Response:
        if client is not None:
            resp = client.get(url, headers=DEFAULT_HEADERS, timeout=timeout_seconds)
        else:
            with httpx.Client(
                proxy=proxy_url,
                timeout=timeout_seconds,
                follow_redirects=True,
                trust_env=False,
            ) as owned_client:
                resp = owned_client.get(url, headers=DEFAULT_HEADERS)
        if resp.status_code >= 500:
            raise _TransientHttpError(resp)
        resp.raise_for_status()
        return resp

    try:
        return _do_get()
    except _TransientHttpError as exc:
        raise httpx.HTTPStatusError(
            str(exc),
            request=exc.response.request,
            response=exc.response,
        ) from exc


def fetch_source(
    source: SourceConfig | Mapping[str, Any],
    proxy_url: str | None = None,
    client: httpx.Client | None = None,
) -> FetchResult:
    """Fetch and parse a single configured source, degrading gracefully on overseas proxy/network failure."""
    cfg = _coerce_source(source)
    if not cfg.enabled:
        return FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=[],
            skipped_reason="source_disabled",
        )

    effective_proxy: str | None = None
    effective_timeout = cfg.timeout_seconds
    if cfg.use_proxy:
        cleaned = proxy_url.strip() if proxy_url else ""
        if cleaned:
            effective_proxy = cleaned
        else:
            # Slice 3 policy: allow direct attempt with strict 10s timeout when proxy is unconfigured
            effective_timeout = min(cfg.timeout_seconds, 10.0)

    started = time.perf_counter()
    try:
        response = _http_get_with_retry(
            cfg.base_url,
            proxy_url=effective_proxy,
            timeout_seconds=effective_timeout,
            max_attempts=cfg.retry_attempts,
            retry_wait_seconds=cfg.retry_wait_seconds,
            client=client,
        )
        if cfg.connector_type == "eastmoney_json":
            items = _parse_eastmoney_json(response.content, cfg)
        elif cfg.connector_type == "qstheory_html":
            items = _fetch_qstheory_html(
                response.content,
                cfg,
                proxy_url=effective_proxy,
                client=client,
            )
        elif cfg.connector_type == "xinhua_html":
            items = _fetch_xinhua_html(
                response.content,
                cfg,
                proxy_url=effective_proxy,
                client=client,
            )
        else:
            items = _parse_rss(response.content, cfg)
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        return FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=items,
            status_code=response.status_code,
            duration_ms=elapsed_ms,
        )
    except Exception as exc:
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        status_code = exc.response.status_code if isinstance(exc, httpx.HTTPStatusError) else None
        return FetchResult(
            source_id=cfg.source_id,
            ok=False,
            items=[],
            error=f"{type(exc).__name__}: {exc}",
            status_code=status_code,
            duration_ms=elapsed_ms,
        )

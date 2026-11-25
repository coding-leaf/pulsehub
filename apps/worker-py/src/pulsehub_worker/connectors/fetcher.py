"""Configuration-driven source fetcher with proxy isolation and graceful degradation."""

from __future__ import annotations

import json
import time
import xml.etree.ElementTree as ET
from collections.abc import Mapping
from datetime import datetime
from html import unescape
from typing import Any, Literal

import httpx
from pydantic import BaseModel, ConfigDict, Field
from tenacity import retry, retry_if_exception_type, stop_after_attempt, wait_exponential

from pulsehub_worker.pipeline.cover_image import (
    extract_eastmoney_cover_image,
    extract_rss_cover_image,
)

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
    connector_type: Literal["rss", "eastmoney_json"] = "rss"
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

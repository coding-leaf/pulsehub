"""Shared SSRF-safe URL validation, capped HTTP streaming reads, and HTML text extraction."""

from __future__ import annotations

import ipaddress
import logging
import re
import socket
from collections.abc import Callable
from typing import Any
from urllib.parse import urlsplit

import httpx
from bs4 import BeautifulSoup

FETCH_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
}

QSTHEORY_TAIL_RE = re.compile(r"\s*网站编辑\s*[-–—].*$", re.DOTALL)

logger = logging.getLogger(__name__)


def is_public_ip(ip_obj: ipaddress.IPv4Address | ipaddress.IPv6Address) -> bool:
    """Return True when ip_obj is a globally routable public IP address."""
    return not (
        ip_obj.is_private
        or ip_obj.is_loopback
        or ip_obj.is_link_local
        or ip_obj.is_reserved
        or ip_obj.is_multicast
        or ip_obj.is_unspecified
    )


def is_public_hostname(hostname: str | None) -> bool:
    """Validate hostname is not localhost, internal domain, or non-public IP literal."""
    if not hostname:
        return False
    host = hostname.strip().rstrip(".").lower()
    if not host:
        return False
    if host == "localhost" or host.endswith((".localhost", ".local", ".internal", ".arpa")):
        return False

    try:
        ip_obj = ipaddress.ip_address(host)
        return is_public_ip(ip_obj)
    except ValueError:
        pass

    # Reject single-label hostnames (e.g., http://redis/img.png or http://metadata)
    if "." not in host:
        return False
    return True


def validate_public_fetch_url(
    url: str,
    *,
    check_dns: bool = True,
    getaddrinfo: Callable[..., Any] | None = None,
) -> bool:
    """Enforce http(s) public-host SSRF guard before making outbound HTTP requests."""
    if not url or not isinstance(url, str):
        return False
    parts = urlsplit(url.strip())
    if parts.scheme.lower() not in ("http", "https"):
        return False
    if not is_public_hostname(parts.hostname):
        return False

    if not check_dns:
        return True

    host = parts.hostname or ""
    port = parts.port or (443 if parts.scheme.lower() == "https" else 80)
    resolver = getaddrinfo or socket.getaddrinfo
    try:
        addr_info = resolver(host, port, type=socket.SOCK_STREAM)
    except OSError:
        return False

    if not addr_info:
        return False
    for _family, _socktype, _proto, _canonname, sockaddr in addr_info:
        ip_str = str(sockaddr[0]).split("%", 1)[0]
        try:
            if not is_public_ip(ipaddress.ip_address(ip_str)):
                return False
        except ValueError:
            return False
    return True


def read_bytes_capped(resp: httpx.Response, max_bytes: int) -> bytes:
    """Read at most max_bytes from a streaming httpx response."""
    raw_chunks: list[bytes] = []
    total_bytes = 0
    for chunk in resp.iter_bytes():
        remaining = max_bytes - total_bytes
        if remaining <= 0:
            break
        raw_chunks.append(chunk[:remaining])
        total_bytes += min(len(chunk), remaining)
        if total_bytes >= max_bytes:
            break
    return b"".join(raw_chunks)


def decode_html_bytes(raw_bytes: bytes, declared_encoding: str | None) -> str:
    """Decode HTML bytes using declared encoding, falling back to UTF-8 then GB18030."""
    if declared_encoding:
        try:
            return raw_bytes.decode(declared_encoding)
        except (LookupError, UnicodeDecodeError):
            pass
    try:
        return raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        return raw_bytes.decode("gb18030", errors="replace")


def read_html_from_stream(resp: httpx.Response, max_bytes: int) -> str | None:
    """Read and decode HTML from a 2xx HTML streaming response capped at max_bytes."""
    if resp.status_code < 200 or resp.status_code >= 300:
        return None
    content_type = (resp.headers.get("content-type") or "").lower()
    if content_type and "html" not in content_type:
        return None
    raw_bytes = read_bytes_capped(resp, max_bytes)
    if not raw_bytes:
        return None
    return decode_html_bytes(raw_bytes, resp.encoding)


def extract_html_text(html_or_text: str) -> str:
    """Extract clean article text via trafilatura (if installed) with BeautifulSoup fallback."""
    raw = (html_or_text or "").strip()
    if not raw:
        return ""

    if "<" not in raw and ">" not in raw:
        return raw

    try:
        import trafilatura  # type: ignore[import-not-found]

        extracted = trafilatura.extract(
            raw,
            include_comments=False,
            include_tables=False,
            favor_precision=True,
        )
        if extracted and len(extracted.strip()) >= 80:
            return extracted.strip()
    except Exception as exc:
        logger.debug("trafilatura extraction failed; falling back to BeautifulSoup: %s", exc)

    parser = "lxml"
    try:
        soup = BeautifulSoup(raw, parser)
    except Exception:
        soup = BeautifulSoup(raw, "html.parser")

    for tag in soup(["script", "style", "nav", "header", "footer", "aside", "noscript"]):
        tag.decompose()

    paragraphs = [
        p.get_text(" ", strip=True)
        for p in soup.find_all("p")
        if len(p.get_text(" ", strip=True)) >= 12
    ]
    if paragraphs:
        return "\n".join(paragraphs)
    return soup.get_text("\n", strip=True)

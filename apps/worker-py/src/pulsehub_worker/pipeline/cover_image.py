"""Cover image extraction, pixel/logo filtering, and SSRF-safe og:image fallback."""

from __future__ import annotations

import ipaddress
import re
import socket
import xml.etree.ElementTree as ET
from collections.abc import Mapping
from typing import Any
from urllib.parse import parse_qsl, urljoin, urlsplit

import httpx
from bs4 import BeautifulSoup

MAX_OG_HTML_BYTES = 32 * 1024
MAX_IMAGE_URL_LEN = 2048

_BLOCKED_EXTENSIONS = (".svg", ".ico", ".bmp")
_BLOCKED_TOKENS = (
    "1x1",
    "pixel",
    "spacer",
    "favicon",
    "avatar",
    "logo",
    "badge",
    "blank.gif",
    "tracking",
    "beacon",
)
_IMAGE_EXTENSIONS = (".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif")
_TINY_DIM_KEYS = {"w", "width", "h", "height"}
_META_OG_IMAGE_RE = re.compile(
    r'<meta\s+[^>]*(?:property|name)\s*=\s*["\'](?:og:image|twitter:image|twitter:image:src)["\'][^>]*>',
    re.IGNORECASE,
)
_META_CONTENT_RE = re.compile(r'content\s*=\s*["\']([^"\']+)["\']', re.IGNORECASE)

_FETCH_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
}


def _is_public_ip(ip_obj: ipaddress.IPv4Address | ipaddress.IPv6Address) -> bool:
    return not (
        ip_obj.is_private
        or ip_obj.is_loopback
        or ip_obj.is_link_local
        or ip_obj.is_reserved
        or ip_obj.is_multicast
        or ip_obj.is_unspecified
    )


def _is_public_hostname(hostname: str | None) -> bool:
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
        return _is_public_ip(ip_obj)
    except ValueError:
        pass

    # Reject single-label hostnames (e.g., http://redis/img.png or http://metadata)
    if "." not in host:
        return False
    return True


def _validate_public_fetch_url(url: str, *, check_dns: bool = True) -> bool:
    """Enforce http(s) public-host SSRF guard before making outbound HTTP requests."""
    if not url or not isinstance(url, str):
        return False
    parts = urlsplit(url.strip())
    if parts.scheme.lower() not in ("http", "https"):
        return False
    if not _is_public_hostname(parts.hostname):
        return False

    if not check_dns:
        return True

    host = parts.hostname or ""
    port = parts.port or (443 if parts.scheme.lower() == "https" else 80)
    try:
        addr_info = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    except OSError:
        return False

    if not addr_info:
        return False
    for _family, _socktype, _proto, _canonname, sockaddr in addr_info:
        ip_str = str(sockaddr[0]).split("%", 1)[0]
        try:
            if not _is_public_ip(ipaddress.ip_address(ip_str)):
                return False
        except ValueError:
            return False
    return True


def sanitize_image_url(url: str | None, base_url: str | None = None) -> str | None:
    """Validate and normalize an image URL, blocking SSRF hosts and pixel/logo/icon assets."""
    if not url or not isinstance(url, str):
        return None
    raw = url.strip()
    if not raw:
        return None
    lowered_raw = raw.lower()
    if lowered_raw.startswith(("data:", "javascript:", "vbscript:", "file:", "mailto:")):
        return None

    resolved = urljoin(base_url.strip(), raw) if base_url and base_url.strip() else raw
    if len(resolved) > MAX_IMAGE_URL_LEN:
        return None

    parts = urlsplit(resolved)
    if parts.scheme.lower() not in ("http", "https"):
        return None
    if not _is_public_hostname(parts.hostname):
        return None

    path_lower = parts.path.lower()
    if path_lower.endswith(_BLOCKED_EXTENSIONS):
        return None

    path_and_query = f"{path_lower}?{parts.query.lower()}" if parts.query else path_lower
    if any(token in path_and_query for token in _BLOCKED_TOKENS):
        return None

    for key, val in parse_qsl(parts.query, keep_blank_values=False):
        if key.lower() in _TINY_DIM_KEYS and val.strip() in ("0", "1"):
            return None

    return resolved


def _iter_mapping_candidates(value: Any) -> list[Mapping[str, Any]]:
    if isinstance(value, Mapping):
        return [value]
    if isinstance(value, list):
        return [item for item in value if isinstance(item, Mapping)]
    return []


def _extract_from_html_imgs(raw_html: str, base_url: str | None) -> str | None:
    if not raw_html or "<img" not in raw_html.lower():
        return None
    try:
        soup = BeautifulSoup(raw_html, "html.parser")
    except Exception:
        return None

    for img in soup.find_all("img"):
        width_raw = str(img.get("width") or "").strip().rstrip("px")
        height_raw = str(img.get("height") or "").strip().rstrip("px")
        if (width_raw.isdigit() and int(width_raw) <= 32) or (
            height_raw.isdigit() and int(height_raw) <= 32
        ):
            continue
        for attr in ("src", "data-src", "data-original", "data-lazy-src"):
            val = img.get(attr)
            if isinstance(val, str):
                cleaned = sanitize_image_url(val, base_url=base_url)
                if cleaned:
                    return cleaned
    return None


def _extract_from_xml_element(entry: ET.Element, base_url: str | None) -> str | None:
    def _local(tag: str) -> str:
        return tag.rsplit("}", 1)[-1].lower() if "}" in tag else tag.lower()

    for elem in entry.iter():
        name = _local(elem.tag)
        if name in ("content", "thumbnail", "enclosure"):
            url_val = (elem.attrib.get("url") or elem.attrib.get("href") or "").strip()
            if not url_val:
                continue
            media_type = (elem.attrib.get("type") or "").lower()
            medium = (elem.attrib.get("medium") or "").lower()
            if medium and medium != "image":
                continue
            if media_type and not media_type.startswith("image/"):
                continue
            cleaned = sanitize_image_url(url_val, base_url=base_url)
            if cleaned:
                return cleaned
    return None


def extract_rss_cover_image(
    entry: Any,
    raw_html: str = "",
    *,
    base_url: str | None = None,
) -> str | None:
    """Extract a safe cover image from RSS/Atom media tags, enclosures, or body HTML."""
    if isinstance(entry, ET.Element):
        xml_img = _extract_from_xml_element(entry, base_url)
        if xml_img:
            return xml_img
    elif isinstance(entry, Mapping):
        for media in _iter_mapping_candidates(entry.get("media_content")):
            medium = str(media.get("medium") or "").lower()
            mtype = str(media.get("type") or "").lower()
            if medium and medium != "image":
                continue
            if mtype and not mtype.startswith("image/"):
                continue
            cleaned = sanitize_image_url(media.get("url"), base_url=base_url)
            if cleaned:
                return cleaned

        for thumb in _iter_mapping_candidates(entry.get("media_thumbnail")):
            cleaned = sanitize_image_url(thumb.get("url"), base_url=base_url)
            if cleaned:
                return cleaned

        enclosures = list(_iter_mapping_candidates(entry.get("enclosures")))
        for link in _iter_mapping_candidates(entry.get("links")):
            if str(link.get("rel") or "").lower() == "enclosure":
                enclosures.append(link)
        for enc in enclosures:
            etype = str(enc.get("type") or "").lower()
            href = str(enc.get("href") or enc.get("url") or "").strip()
            is_image = etype.startswith("image/") or (
                not etype and urlsplit(href).path.lower().endswith(_IMAGE_EXTENSIONS)
            )
            if is_image:
                cleaned = sanitize_image_url(href, base_url=base_url)
                if cleaned:
                    return cleaned

    return _extract_from_html_imgs(raw_html, base_url)


def extract_eastmoney_cover_image(
    item: Mapping[str, Any],
    *,
    base_url: str | None = None,
) -> str | None:
    """Extract a safe cover image URL from an Eastmoney JSON news item."""
    if not isinstance(item, Mapping):
        return None
    for key in ("image", "titleImg", "pic", "mediaImg"):
        raw_val = item.get(key)
        candidates: list[str] = []
        if isinstance(raw_val, str) and raw_val.strip():
            candidates.append(raw_val.strip())
        elif isinstance(raw_val, list):
            for entry in raw_val:
                if isinstance(entry, str) and entry.strip():
                    candidates.append(entry.strip())
                elif isinstance(entry, Mapping):
                    for sub_key in ("url", "src", "img"):
                        sub_val = entry.get(sub_key)
                        if isinstance(sub_val, str) and sub_val.strip():
                            candidates.append(sub_val.strip())
        for cand in candidates:
            cleaned = sanitize_image_url(cand, base_url=base_url)
            if cleaned:
                return cleaned
    return None


def _parse_og_image_from_html(html_snippet: str, base_url: str) -> str | None:
    if not html_snippet:
        return None
    try:
        soup = BeautifulSoup(html_snippet, "html.parser")
        for attr_name in ("property", "name"):
            for key in ("og:image", "twitter:image", "twitter:image:src"):
                tag = soup.find("meta", attrs={attr_name: re.compile(f"^{re.escape(key)}$", re.I)})
                if tag and tag.get("content"):
                    cleaned = sanitize_image_url(str(tag["content"]), base_url=base_url)
                    if cleaned:
                        return cleaned
    except Exception:
        pass

    for match in _META_OG_IMAGE_RE.finditer(html_snippet):
        content_match = _META_CONTENT_RE.search(match.group(0))
        if content_match:
            cleaned = sanitize_image_url(content_match.group(1), base_url=base_url)
            if cleaned:
                return cleaned
    return None


def fetch_og_image_safe(
    article_url: str,
    timeout_s: float = 3.0,
    *,
    client: httpx.Client | None = None,
) -> str | None:
    """Fetch first 32KB of a public article URL with SSRF guard to extract og:image/twitter:image."""
    try:
        if not _validate_public_fetch_url(article_url, check_dns=(client is None)):
            return None

        raw_chunks: list[bytes] = []
        total_bytes = 0

        if client is not None:
            with client.stream(
                "GET",
                article_url,
                headers=_FETCH_HEADERS,
                timeout=timeout_s,
                follow_redirects=False,
            ) as resp:
                if resp.status_code >= 400:
                    return None
                for chunk in resp.iter_bytes():
                    remaining = MAX_OG_HTML_BYTES - total_bytes
                    if remaining <= 0:
                        break
                    raw_chunks.append(chunk[:remaining])
                    total_bytes += min(len(chunk), remaining)
                    if total_bytes >= MAX_OG_HTML_BYTES:
                        break
        else:
            with httpx.Client(
                timeout=timeout_s,
                follow_redirects=False,
                trust_env=False,
            ) as owned_client:
                with owned_client.stream("GET", article_url, headers=_FETCH_HEADERS) as resp:
                    if resp.status_code >= 400:
                        return None
                    for chunk in resp.iter_bytes():
                        remaining = MAX_OG_HTML_BYTES - total_bytes
                        if remaining <= 0:
                            break
                        raw_chunks.append(chunk[:remaining])
                        total_bytes += min(len(chunk), remaining)
                        if total_bytes >= MAX_OG_HTML_BYTES:
                            break

        snippet = b"".join(raw_chunks).decode("utf-8", errors="ignore")
        return _parse_og_image_from_html(snippet, article_url)
    except Exception:
        return None

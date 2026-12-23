"""Shared numbered-corpus builder and verbatim citation auditor across Summary, Q&A, and Digest."""

from __future__ import annotations

import re
from collections.abc import Mapping, Sequence
from datetime import datetime, timezone
from typing import Any

from pulsehub_worker.pipeline.cleaner import normalize_utc_timestamp

MAX_SENTENCES_PER_ARTICLE = 24
MAX_QUOTE_CHARS = 220
ALLOWED_NODE_TYPES = {"首发", "权威发布", "跟进", "补充细节"}

# Match sentence-ending punctuation (Chinese punctuation without requiring whitespace;
# ASCII !/? without requiring whitespace except inside URL query params; ASCII . only
# before whitespace/EOL) while keeping trailing closing quotes/brackets attached.
_SENTENCE_SPLIT_RE = re.compile(
    r"(?:(?<=[。！？])|(?<=[!?])(?!\w)|(?<=\.)(?=\s|$))[”’」』】》）)\"'\]]*\s*|\n+"
)
_SENTENCE_BOUNDARY_RE = re.compile(r"([。！？]+|[!?]+|\.)([”’」』】》）)\"'\]]*)")
_COMMON_ABBREV_RE = re.compile(
    r"(?:^|[\s(（\"“'‘])(?:Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|vs|etc|Inc|Ltd|Co|Corp|No|Fig|"
    r"Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec|U\.S|U\.K|e\.g|i\.e|[A-Z])\.$"
)
_SINGLE_CITE_ID_RE = re.compile(r"A\d+-S\d+")
_CITE_GROUP_BODY = r"A\d+-S\d+(?:\s*[,，;；、]\s*A\d+-S\d+)*"
_INLINE_CITE_RE = re.compile(
    rf"(?:\[\s*({_CITE_GROUP_BODY})\s*\]|【\s*({_CITE_GROUP_BODY})\s*】)"
)
_DUPLICATE_ADJ_CITE_RE = re.compile(r"(\[A\d+-S\d+\])(?:\s*\1)+")
_SPACE_BEFORE_CJK_PUNCT_RE = re.compile(r"[^\S\n]+([，。！？；：、）】》」』])")
_SEMICOLON_BOUNDARY_RE = re.compile(r"([；;])([”’」』】》）)\"'\]]*)")


def extract_inline_cite_ids(text: str) -> list[str]:
    """Extract individual Ai-Sj IDs from single, grouped, or full-width inline citations."""
    ids: list[str] = []
    for match in _INLINE_CITE_RE.finditer(str(text or "")):
        body = match.group(1) or match.group(2) or ""
        ids.extend(_SINGLE_CITE_ID_RE.findall(body))
    return ids


def strip_inline_citations(text: str) -> str:
    """Remove inline [Ai-Sj] tokens and normalize leftover spaces before punctuation."""
    cleaned = _INLINE_CITE_RE.sub("", str(text or "")).strip()
    cleaned = re.sub(r"[^\S\n]{2,}", " ", cleaned)
    cleaned = _SPACE_BEFORE_CJK_PUNCT_RE.sub(r"\1", cleaned)
    return cleaned.strip()


def _truncate_quote(text: str, max_chars: int = MAX_QUOTE_CHARS) -> str:
    """Cap a single quote snippet cleanly at <= max_chars without mid-clause jaggedness."""
    clean = text.strip()
    if len(clean) <= max_chars:
        return clean
    limit = max_chars - 1
    window = clean[:limit]
    best_cut = -1
    for sep in ("；", "，", "、", ";", ",", " "):
        idx = window.rfind(sep)
        if idx >= max_chars // 2 and idx > best_cut:
            best_cut = idx
    if best_cut >= max_chars // 2:
        prefix = window[: best_cut + (0 if window[best_cut] == " " else 1)].rstrip()
        if prefix and len(prefix) <= limit:
            return f"{prefix}…"
    return f"{window.rstrip()}…"


def _split_long_clause(sentence: str, max_chars: int = MAX_QUOTE_CHARS) -> list[str]:
    """Sub-split overly long sentences on semicolons before applying clean length cap."""
    if len(sentence) <= max_chars:
        return [sentence]
    chunks: list[str] = []
    start = 0
    for match in _SEMICOLON_BOUNDARY_RE.finditer(sentence):
        end = match.end()
        part = sentence[start:end].strip()
        if len(part) >= 4:
            chunks.append(_truncate_quote(part, max_chars=max_chars))
        start = end
    tail = sentence[start:].strip()
    if len(tail) >= 4:
        chunks.append(_truncate_quote(tail, max_chars=max_chars))
    if not chunks:
        return [_truncate_quote(sentence, max_chars=max_chars)]
    return chunks


def _split_paragraph_sentences(paragraph: str) -> list[str]:
    """Split a single paragraph into sentences preserving closing quotes and English decimals."""
    results: list[str] = []
    start = 0
    text_len = len(paragraph)
    for match in _SENTENCE_BOUNDARY_RE.finditer(paragraph):
        punct = match.group(1)
        punct_start = match.start(1)
        end = match.end()

        if punct[0] in "。！？":
            is_boundary = True
        elif punct[0] in "!?":
            prev_ch = paragraph[punct_start - 1] if punct_start > 0 else ""
            next_ch = paragraph[end] if end < text_len else ""
            # Avoid splitting URL query strings like https://example.com?id=1
            is_url_query = (
                punct == "?"
                and prev_ch.isascii()
                and (prev_ch.isalnum() or prev_ch in "/-_")
                and next_ch.isascii()
                and (next_ch.isalnum() or next_ch in "_-")
            )
            is_boundary = not is_url_query
        else:
            # ASCII period '.': require whitespace or EOL after optional closing quotes,
            # skip ellipsis internal dots, and preserve common English abbreviations.
            if end < text_len and paragraph[end] == ".":
                is_boundary = False
            elif end < text_len and not paragraph[end].isspace():
                is_boundary = False
            elif _COMMON_ABBREV_RE.search(paragraph[start : punct_start + 1]):
                is_boundary = False
            else:
                is_boundary = True

        if not is_boundary:
            continue

        segment = paragraph[start:end].strip()
        if len(segment) >= 4:
            results.append(segment)
        start = end
        while start < text_len and paragraph[start].isspace():
            start += 1

    remainder = paragraph[start:].strip()
    if len(remainder) >= 4:
        results.append(remainder)
    return results


def _parse_published_at(value: Any) -> datetime | None:
    """Parse an article's published_at into UTC datetime, returning None if absent/unparseable."""
    if value is None:
        return None
    if isinstance(value, datetime):
        return (
            value.replace(tzinfo=timezone.utc)
            if value.tzinfo is None
            else value.astimezone(timezone.utc)
        )
    text = str(value).strip()
    if not text or text in {"未知", "unknown", "none", "null", "N/A"}:
        return None
    sentinel = datetime(1900, 1, 1, 0, 0, 0, tzinfo=timezone.utc)
    parsed = normalize_utc_timestamp(text, now=sentinel)
    if parsed == sentinel:
        return None
    return parsed


def extract_article_published_at(articles: Sequence[Mapping[str, Any]]) -> dict[str, datetime]:
    """Build an article_id -> UTC published_at mapping for deterministic timeline backfill."""
    mapping: dict[str, datetime] = {}
    for art in articles:
        aid = str(art.get("article_id") or "").strip()
        if not aid:
            continue
        dt = _parse_published_at(art.get("published_at"))
        if dt is not None:
            mapping[aid] = dt
    return mapping


def split_sentences(
    article: Mapping[str, Any],
    *,
    max_sentences: int = MAX_SENTENCES_PER_ARTICLE,
    max_quote_chars: int = MAX_QUOTE_CHARS,
) -> list[str]:
    """Split article body/summary/title into concise citable sentences."""
    raw_text = str(
        article.get("content_clean") or article.get("summary") or article.get("title") or ""
    ).strip()
    parts: list[str] = []
    for paragraph in re.split(r"\n+", raw_text):
        para = paragraph.strip()
        if not para:
            continue
        for sent in _split_paragraph_sentences(para):
            parts.extend(_split_long_clause(sent, max_chars=max_quote_chars))
            if len(parts) >= max_sentences:
                return parts[:max_sentences]
    if not parts and article.get("title"):
        parts = [_truncate_quote(str(article["title"]).strip(), max_chars=max_quote_chars)]
    return parts[:max_sentences]


def build_numbered_corpus(
    articles: Sequence[Mapping[str, Any]],
    *,
    max_sentences: int = MAX_SENTENCES_PER_ARTICLE,
    include_cluster_header: bool = False,
) -> tuple[str, dict[str, dict[str, Any]], dict[str, str]]:
    """Number article sentences as [A{i}-S{j}] and build authoritative citation lookup."""
    lines: list[str] = []
    lookup: dict[str, dict[str, Any]] = {}
    source_ids_by_cite: dict[str, str] = {}
    for a_idx, art in enumerate(articles, start=1):
        source_id = str(art.get("source_id") or "").strip()
        raw_event_id = str(art.get("cluster_id") or art.get("event_id") or "").strip() or None
        published_dt = _parse_published_at(art.get("published_at"))
        published_label = (
            published_dt.strftime("%Y-%m-%dT%H:%M:%SZ") if published_dt is not None else "未知"
        )
        cluster_part = (
            f" | event_id={raw_event_id}" if include_cluster_header and raw_event_id else ""
        )
        lines.append(
            f"### A{a_idx}{cluster_part} | source_id={source_id} "
            f"| source_name={art.get('source_name', '')} "
            f"| published_at={published_label} | title={art.get('title', '')}"
        )
        for s_idx, sentence in enumerate(
            split_sentences(art, max_sentences=max_sentences), start=1
        ):
            cite_id = f"A{a_idx}-S{s_idx}"
            lines.append(f"[{cite_id}] {sentence}")
            source_ids_by_cite[cite_id] = source_id
            lookup[cite_id] = {
                "cite_id": cite_id,
                "article_id": str(art.get("article_id") or ""),
                "url": str(art.get("canonical_url") or art.get("url") or ""),
                "source_name": str(art.get("source_name") or ""),
                "title": str(art.get("title") or ""),
                "verbatim_quote": sentence,
                "event_id": raw_event_id,
            }
    return "\n".join(lines), lookup, source_ids_by_cite


def audit_summary_items(
    parsed: Mapping[str, Any],
    lookup: Mapping[str, Mapping[str, Any]],
    source_ids_by_cite: Mapping[str, str],
    ref_now: datetime,
    *,
    article_published_at: Mapping[str, datetime] | None = None,
) -> tuple[
    list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]], int
]:
    """Strip hallucinated cite_ids in Stage-2 summary items and back-hydrate verbatim quotes."""
    stripped = 0
    seen_cite_ids: list[str] = []

    def _register(cid: str) -> bool:
        nonlocal stripped
        if cid not in lookup:
            stripped += 1
            return False
        if cid not in seen_cite_ids:
            seen_cite_ids.append(cid)
        return True

    audited_metrics: list[dict[str, Any]] = []
    for item in parsed.get("key_metrics") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        label = strip_inline_citations(str(item.get("label") or ""))
        value = strip_inline_citations(str(item.get("value") or ""))
        context = strip_inline_citations(str(item.get("context") or ""))
        if not label and not value:
            continue
        audited_metrics.append(
            {
                "label": label,
                "value": value,
                "context": context,
                "cite_id": cid,
            }
        )

    audited_mosaic: list[dict[str, Any]] = []
    seen_mosaic_sources: set[str] = set()
    for item in parsed.get("source_mosaic") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if cid not in lookup:
            stripped += 1
            continue
        source_id = str(item.get("source_id") or "").strip() or source_ids_by_cite.get(cid, "")
        source_name = str(item.get("source_name") or "").strip() or str(lookup[cid]["source_name"])
        dedup_key = (source_name or source_id).strip().lower()
        if dedup_key and dedup_key in seen_mosaic_sources:
            continue
        if dedup_key:
            seen_mosaic_sources.add(dedup_key)
        _register(cid)
        audited_mosaic.append(
            {
                "source_id": source_id,
                "source_name": source_name,
                "angle": strip_inline_citations(str(item.get("angle") or "")),
                "cite_id": cid,
            }
        )

    audited_timeline: list[dict[str, Any]] = []
    for item in parsed.get("timeline") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        node_type = str(item.get("node_type") or "补充细节").strip()
        if node_type not in ALLOWED_NODE_TYPES:
            node_type = "补充细节"
        art_id = str(lookup[cid].get("article_id") or "")
        fallback_dt = (
            article_published_at.get(art_id) if article_published_at else None
        ) or ref_now
        raw_ts = item.get("ts")
        if isinstance(raw_ts, str) and raw_ts.strip().lower() in {
            "",
            "未知",
            "unknown",
            "n/a",
            "null",
            "none",
        }:
            raw_ts = None
        ts_dt = normalize_utc_timestamp(raw_ts, now=fallback_dt)
        audited_timeline.append(
            {
                "ts": ts_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
                "node_type": node_type,
                "fact": strip_inline_citations(str(item.get("fact") or "")),
                "cite_id": cid,
            }
        )

    citations = [dict(lookup[cid]) for cid in seen_cite_ids]
    return audited_metrics, audited_mosaic, audited_timeline, citations, stripped


def audit_cited_text_and_items(
    *,
    text: str,
    raw_items: Sequence[Any],
    lookup: Mapping[str, Mapping[str, Any]],
    item_text_key: str,
    allowed_event_ids: set[str] | None = None,
    article_cluster_map: Mapping[str, str] | None = None,
) -> tuple[str, list[dict[str, Any]], list[dict[str, Any]], int]:
    """Audit inline [Ai-Sj] refs in prose plus structured items, stripping hallucinated IDs."""
    stripped = 0
    seen_cite_ids: list[str] = []

    def _register(cid: str) -> bool:
        nonlocal stripped
        if cid not in lookup:
            stripped += 1
            return False
        if cid not in seen_cite_ids:
            seen_cite_ids.append(cid)
        return True

    def _replace_inline(match: re.Match[str]) -> str:
        body = match.group(1) or match.group(2) or ""
        valid_in_group: list[str] = []
        for cid in _SINGLE_CITE_ID_RE.findall(body):
            if _register(cid) and cid not in valid_in_group:
                valid_in_group.append(cid)
        if not valid_in_group:
            return ""
        return f"[{', '.join(valid_in_group)}]"

    cleaned_text = _INLINE_CITE_RE.sub(_replace_inline, str(text or "")).strip()
    cleaned_text = _DUPLICATE_ADJ_CITE_RE.sub(r"\1", cleaned_text)
    cleaned_text = re.sub(r"[^\S\n]{2,}", " ", cleaned_text)
    cleaned_text = _SPACE_BEFORE_CJK_PUNCT_RE.sub(r"\1", cleaned_text)

    audited_items: list[dict[str, Any]] = []
    for item in raw_items or []:
        if not isinstance(item, Mapping):
            continue
        item_text = strip_inline_citations(str(item.get(item_text_key) or ""))
        if not item_text:
            continue
        raw_cid = str(item.get("cite_id") or "").strip()
        if raw_cid:
            if not _register(raw_cid):
                continue
            cid: str | None = raw_cid
        else:
            cid = None

        entry: dict[str, Any] = {item_text_key: item_text, "cite_id": cid}
        if allowed_event_ids is not None:
            raw_eid = str(item.get("event_id") or "").strip()
            resolved_eid: str | None = raw_eid if raw_eid in allowed_event_ids else None
            if resolved_eid is None and cid and article_cluster_map:
                art_id = str(lookup[cid].get("article_id") or "")
                cand_eid = article_cluster_map.get(art_id)
                if cand_eid and cand_eid in allowed_event_ids:
                    resolved_eid = cand_eid
            entry["event_id"] = resolved_eid
        audited_items.append(entry)

    citations = [dict(lookup[cid]) for cid in seen_cite_ids]
    return cleaned_text, audited_items, citations, stripped


def sync_used_citations(
    text: str,
    items: Sequence[Mapping[str, Any]],
    citations: Sequence[Mapping[str, Any]],
) -> list[dict[str, Any]]:
    """Keep only citations still referenced by `text` or `items`, preserving order."""
    used: set[str] = set(extract_inline_cite_ids(str(text or "")))
    for item in items:
        cid = str(item.get("cite_id") or "").strip()
        if cid:
            used.add(cid)
    return [dict(c) for c in citations if str(c.get("cite_id") or "") in used]

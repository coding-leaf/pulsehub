"""Shared numbered-corpus builder and verbatim citation auditor across Summary, Q&A, and Digest."""

from __future__ import annotations

import re
from collections.abc import Mapping, Sequence
from datetime import datetime
from typing import Any

from pulsehub_worker.pipeline.cleaner import normalize_utc_timestamp

MAX_SENTENCES_PER_ARTICLE = 24
ALLOWED_NODE_TYPES = {"首发", "权威发布", "跟进", "补充细节"}

_SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？!?\.])\s+|\n+")
_INLINE_CITE_RE = re.compile(r"\[(A\d+-S\d+)\]")


def split_sentences(
    article: Mapping[str, Any],
    *,
    max_sentences: int = MAX_SENTENCES_PER_ARTICLE,
) -> list[str]:
    """Split article body/summary/title into citable sentences."""
    raw_text = str(
        article.get("content_clean")
        or article.get("summary")
        or article.get("title")
        or ""
    ).strip()
    parts = [s.strip() for s in _SENTENCE_SPLIT_RE.split(raw_text) if len(s.strip()) >= 4]
    if not parts and article.get("title"):
        parts = [str(article["title"]).strip()]
    return parts[:max_sentences]


def build_numbered_corpus(
    articles: Sequence[Mapping[str, Any]],
    *,
    max_sentences: int = MAX_SENTENCES_PER_ARTICLE,
    include_cluster_header: bool = False,
) -> tuple[str, dict[str, dict[str, str]], dict[str, str]]:
    """Number article sentences as [A{i}-S{j}] and build authoritative citation lookup."""
    lines: list[str] = []
    lookup: dict[str, dict[str, str]] = {}
    source_ids_by_cite: dict[str, str] = {}
    for a_idx, art in enumerate(articles, start=1):
        source_id = str(art.get("source_id") or "").strip()
        cluster_part = (
            f" | event_id={art.get('cluster_id', '')}"
            if include_cluster_header and art.get("cluster_id")
            else ""
        )
        lines.append(
            f"### A{a_idx}{cluster_part} | source_id={source_id} "
            f"| source_name={art.get('source_name', '')} | title={art.get('title', '')}"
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
            }
    return "\n".join(lines), lookup, source_ids_by_cite


def audit_summary_items(
    parsed: Mapping[str, Any],
    lookup: Mapping[str, Mapping[str, str]],
    source_ids_by_cite: Mapping[str, str],
    ref_now: datetime,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]], list[dict[str, str]], int]:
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
        audited_metrics.append(
            {
                "label": str(item.get("label") or "").strip(),
                "value": str(item.get("value") or "").strip(),
                "context": str(item.get("context") or "").strip(),
                "cite_id": cid,
            }
        )

    audited_mosaic: list[dict[str, Any]] = []
    for item in parsed.get("source_mosaic") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        audited_mosaic.append(
            {
                "source_id": str(item.get("source_id") or "").strip()
                or source_ids_by_cite.get(cid, ""),
                "source_name": str(item.get("source_name") or "").strip()
                or str(lookup[cid]["source_name"]),
                "angle": str(item.get("angle") or "").strip(),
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
        ts_dt = normalize_utc_timestamp(item.get("ts"), now=ref_now)
        audited_timeline.append(
            {
                "ts": ts_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
                "node_type": node_type,
                "fact": str(item.get("fact") or "").strip(),
                "cite_id": cid,
            }
        )

    citations = [dict(lookup[cid]) for cid in seen_cite_ids]
    return audited_metrics, audited_mosaic, audited_timeline, citations, stripped


def audit_cited_text_and_items(
    *,
    text: str,
    raw_items: Sequence[Any],
    lookup: Mapping[str, Mapping[str, str]],
    item_text_key: str,
    allowed_event_ids: set[str] | None = None,
    article_cluster_map: Mapping[str, str] | None = None,
) -> tuple[str, list[dict[str, Any]], list[dict[str, str]], int]:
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
        cid = match.group(1)
        if _register(cid):
            return match.group(0)
        return ""

    cleaned_text = _INLINE_CITE_RE.sub(_replace_inline, str(text or "")).strip()
    cleaned_text = re.sub(r"[^\S\n]{2,}", " ", cleaned_text)

    audited_items: list[dict[str, Any]] = []
    for item in raw_items or []:
        if not isinstance(item, Mapping):
            continue
        item_text = str(item.get(item_text_key) or "").strip()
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

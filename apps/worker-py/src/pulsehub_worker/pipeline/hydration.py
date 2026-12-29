"""Shared short-article HTML hydration backfill service."""

from __future__ import annotations

from typing import Any

from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.utils.time import ensure_utc


def _sort_key_published_at(doc: dict[str, Any]) -> float:
    dt = ensure_utc(doc.get("published_at") or doc.get("fetched_at"))
    return dt.timestamp() if dt is not None else 0.0


def hydrate_short_articles(
    stores: Any,
    settings: WorkerSettings,
    *,
    limit: int = 50,
    source_id: str | None = None,
    dry_run: bool = False,
    fetcher: Any | None = None,
) -> dict[str, Any]:
    """Scan short-body raw_articles and backfill longer text via fetch_article_html_safe."""
    from pulsehub_worker.pipeline.cleaner import (
        FULL_ARTICLE_HYDRATION_MIN_CHARS,
        _denoise_text,
        fetch_article_html_safe,
        needs_full_article_hydration,
    )

    fetch_fn = fetcher or fetch_article_html_safe
    source_proxy_map: dict[str, str | None] = {}
    for src in stores.sources.find({}):
        src_id = src.get("source_id")
        if src_id:
            use_proxy = bool(src.get("use_proxy", False))
            source_proxy_map[src_id] = settings.resolved_proxy_for_source(use_proxy)

    query: dict[str, Any] = {}
    eff_source_id = (source_id or "").strip() or None
    if eff_source_id is not None:
        query["source_id"] = eff_source_id

    all_docs = list(stores.raw_articles.find(query))
    candidates: list[dict[str, Any]] = []
    for doc in all_docs:
        content_clean = doc.get("content_clean") or ""
        content_len = int(doc.get("content_len") or 0)
        if (
            content_len < FULL_ARTICLE_HYDRATION_MIN_CHARS
            or "点击查看原文" in content_clean
            or "阅读原文" in content_clean
            or needs_full_article_hydration(content_clean)
        ):
            candidates.append(doc)

    candidates.sort(key=_sort_key_published_at, reverse=True)
    eff_limit = max(0, int(limit))
    selected = candidates[:eff_limit]

    updated = 0
    skipped = 0
    failed = 0
    for doc in selected:
        url = (doc.get("url") or "").strip()
        src_id = doc.get("source_id") or ""
        proxy_url = source_proxy_map.get(src_id)
        if not url:
            failed += 1
            continue

        hydrated_text, og_image = fetch_fn(url, proxy_url=proxy_url)
        if not hydrated_text:
            failed += 1
            continue

        old_clean = doc.get("content_clean") or ""
        _, denoised = _denoise_text(doc.get("title") or "", hydrated_text, src_id)
        if len(denoised) <= len(old_clean):
            skipped += 1
            continue

        set_fields: dict[str, Any] = {
            "content_clean": denoised,
            "content_len": len(denoised),
        }
        old_summary = doc.get("summary") or ""
        if not old_summary or needs_full_article_hydration(old_summary):
            set_fields["summary"] = denoised[:240]
        if not doc.get("cover_image_url") and og_image:
            set_fields["cover_image_url"] = og_image

        if not dry_run:
            stores.raw_articles.update_one(
                {"article_id": doc["article_id"]},
                {"$set": set_fields},
            )
        updated += 1

    return {
        "command": "hydrate-short-articles",
        "scanned": len(selected),
        "updated": updated,
        "skipped": skipped,
        "failed": failed,
        "dry_run": bool(dry_run),
    }

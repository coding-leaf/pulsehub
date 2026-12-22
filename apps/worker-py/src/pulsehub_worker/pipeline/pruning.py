"""Cold data and Qdrant vector retention pruning service."""

from __future__ import annotations

import logging
from datetime import datetime, timedelta
from typing import Any

from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)


def _chunked(items: list[str], size: int = 500) -> list[list[str]]:
    return [items[i : i + size] for i in range(0, len(items), size)]


def prune_stale_data(
    stores: Any,
    *,
    days: int = 90,
    dry_run: bool = False,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Prune stale clusters, events, raw articles, and Qdrant vectors while protecting active radars."""
    eff_days = int(days)
    if eff_days < 7:
        raise ValueError("prune-stale requires days >= 7")

    ref_now = ensure_utc(now) or utc_now()
    cutoff = ref_now - timedelta(days=eff_days)

    protected_clusters: set[str] = set()
    for rule in stores.radar_rules.find({"enabled": True}, {"origin_cluster_id": 1}):
        origin = str(rule.get("origin_cluster_id") or "").strip()
        if origin:
            protected_clusters.add(origin)

    stale_cluster_ids = [
        str(doc["cluster_id"])
        for doc in stores.event_clusters.find({"last_active_at": {"$lt": cutoff}})
        if doc.get("cluster_id") and str(doc["cluster_id"]) not in protected_clusters
    ]
    stale_event_ids = [
        str(doc["event_id"])
        for doc in stores.events.find({"updated_at": {"$lt": cutoff}})
        if doc.get("event_id")
        and str(doc["event_id"]) not in protected_clusters
        and str(doc.get("cluster_id") or "") not in protected_clusters
    ]
    stale_articles = [
        doc
        for doc in stores.raw_articles.find({"fetched_at": {"$lt": cutoff}})
        if str(doc.get("cluster_id") or "") not in protected_clusters
    ]
    stale_article_ids = [
        str(doc["article_id"]) for doc in stale_articles if doc.get("article_id")
    ]
    qdrant_point_ids = sorted(
        {
            int(doc["qdrant_point_id"])
            for doc in stale_articles
            if doc.get("qdrant_point_id") is not None
        }
    )

    qdrant_points_pruned = len(qdrant_point_ids)
    if not dry_run:
        for batch in _chunked(stale_cluster_ids):
            stores.event_clusters.delete_many({"cluster_id": {"$in": batch}})
        for batch in _chunked(stale_event_ids):
            stores.events.delete_many({"event_id": {"$in": batch}})
        for batch in _chunked(stale_article_ids):
            stores.raw_articles.delete_many({"article_id": {"$in": batch}})
        qdrant_points_pruned = 0
        if qdrant_point_ids and getattr(stores, "qdrant", None) is not None:
            try:
                qdrant_points_pruned = stores.qdrant_store.delete_article_vectors(qdrant_point_ids)
            except Exception as exc:
                logger.warning("Failed pruning Qdrant article vectors: %s", exc)

    return {
        "command": "prune-stale",
        "days": eff_days,
        "dry_run": bool(dry_run),
        "protected_clusters": len(protected_clusters),
        "clusters_pruned": len(stale_cluster_ids),
        "events_pruned": len(stale_event_ids),
        "articles_pruned": len(stale_article_ids),
        "qdrant_points_pruned": qdrant_points_pruned,
    }

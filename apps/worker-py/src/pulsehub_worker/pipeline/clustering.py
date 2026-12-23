"""72-hour sliding-window incremental clustering and Qdrant vector indexing."""

from __future__ import annotations

import math
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, Sequence

from pydantic import BaseModel

from pulsehub_worker.ai.embedder import (
    Embedder,
    SiliconFlowEmbedder,  # noqa: F401 - re-exported for callers/tests
)
from pulsehub_worker.ai.sensitive_guard import find_hard_block_match
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.storage.seeds import CURRENT_MONGO_SCHEMA_VERSION
from pulsehub_worker.utils.time import ensure_utc


class ClusterRunStats(BaseModel):
    """Summary metrics returned by cluster_new_articles."""

    articles_processed: int = 0
    articles_indexed: int = 0
    clusters_created: int = 0
    clusters_updated: int = 0
    blocked_skipped: int = 0


def _l2_normalize(vec: Sequence[float]) -> list[float]:
    norm = math.sqrt(sum(float(x) * float(x) for x in vec))
    if norm <= 1e-12:
        return [float(x) for x in vec]
    return [float(x) / norm for x in vec]


def _cosine_similarity(a: Sequence[float], b: Sequence[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(float(x) * float(y) for x, y in zip(a, b, strict=False))
    na = math.sqrt(sum(float(x) * float(x) for x in a))
    nb = math.sqrt(sum(float(y) * float(y) for y in b))
    if na <= 1e-12 or nb <= 1e-12:
        return 0.0
    return dot / (na * nb)


def _compute_heat_score(distinct_sources: int, article_count: int) -> float:
    return round(min(100.0, distinct_sources * 22.0 + min(article_count, 20) * 2.5), 2)


def _ensure_utc(dt: datetime | None, fallback: datetime) -> datetime:
    return ensure_utc(dt, fallback) or fallback


def _upsert_qdrant_point(
    stores: Any,
    point_id: int,
    vector: list[float],
    payload: dict[str, Any],
) -> None:
    if getattr(stores, "qdrant", None) is None:
        return
    stores.qdrant_store.upsert_article_vector(point_id, vector, payload)


def cluster_new_articles(
    stores: Any,
    embedder: Embedder,
    settings: WorkerSettings | None = None,
    *,
    now: datetime | None = None,
) -> ClusterRunStats:
    """Vectorize pending articles, upsert to Qdrant, and incrementally cluster within 72h window."""
    cfg = settings or getattr(stores, "settings", None) or WorkerSettings()
    ref_now = _ensure_utc(now, datetime.now(timezone.utc))
    cutoff = ref_now - timedelta(hours=cfg.cluster_window_hours)

    candidates = list(
        stores.raw_articles.find(
            {
                "safety_status": {"$ne": "blocked"},
                "$or": [{"qdrant_indexed": False}, {"cluster_id": None}],
            }
        )
    )
    if not candidates:
        return ClusterRunStats()

    texts = [
        f"{doc.get('title', '')}\n{str(doc.get('summary') or doc.get('content_clean') or '')[:200]}"[
            :500
        ]
        for doc in candidates
    ]
    raw_vectors = embedder.embed_texts(texts)
    if len(raw_vectors) != len(candidates):
        raise ValueError(
            f"embedder returned {len(raw_vectors)} vectors for {len(candidates)} articles"
        )

    recent_clusters = list(stores.event_clusters.find({"last_active_at": {"$gte": cutoff}}))
    cluster_by_id: dict[str, dict[str, Any]] = {
        c["cluster_id"]: dict(c) for c in recent_clusters if c.get("cluster_id")
    }
    initial_heat_by_id: dict[str, float] = {
        cid: float(c.get("heat_score") or 0.0) for cid, c in cluster_by_id.items()
    }

    stats = ClusterRunStats(articles_processed=len(candidates))

    for article, raw_vec in zip(candidates, raw_vectors, strict=False):
        vec = _l2_normalize(raw_vec)
        article_id = article["article_id"]
        point_id = int(article["qdrant_point_id"])
        pub_dt = _ensure_utc(article.get("published_at"), ref_now)

        existing_cluster_id = article.get("cluster_id")
        if existing_cluster_id and existing_cluster_id in cluster_by_id:
            if cluster_by_id[existing_cluster_id].get("safety_status") == "blocked":
                stores.raw_articles.update_one(
                    {"article_id": article_id},
                    {
                        "$set": {
                            "safety_status": "blocked",
                            "safety_reason": "inherited_blocked_cluster",
                            "qdrant_indexed": True,
                        }
                    },
                )
                _upsert_qdrant_point(
                    stores,
                    point_id,
                    vec,
                    {
                        "article_id": article_id,
                        "source_id": article.get("source_id", ""),
                        "cluster_id": existing_cluster_id,
                        "channel_key": article.get("channel_key", "general_hot"),
                        "published_at_ts": int(pub_dt.timestamp()),
                        "safety_status": "blocked",
                    },
                )
                stats.blocked_skipped += 1
                stats.articles_indexed += 1
                continue

        best_cluster: dict[str, Any] | None = None
        best_score = -1.0
        for cluster in cluster_by_id.values():
            if len(cluster.get("article_ids") or []) >= cfg.cluster_max_articles:
                continue
            centroid = cluster.get("centroid_vector") or []
            score = _cosine_similarity(vec, centroid)
            if score >= cfg.cluster_similarity_threshold and score > best_score:
                best_score = score
                best_cluster = cluster

        if best_cluster is not None:
            target_cluster_id = best_cluster["cluster_id"]
            if best_cluster.get("safety_status") == "blocked":
                # Irreversible terminal state: never resurrect a blocked cluster.
                stores.raw_articles.update_one(
                    {"article_id": article_id},
                    {
                        "$set": {
                            "cluster_id": target_cluster_id,
                            "safety_status": "blocked",
                            "safety_reason": "matched_blocked_cluster",
                            "qdrant_indexed": True,
                        }
                    },
                )
                _upsert_qdrant_point(
                    stores,
                    point_id,
                    vec,
                    {
                        "article_id": article_id,
                        "source_id": article.get("source_id", ""),
                        "cluster_id": target_cluster_id,
                        "channel_key": best_cluster.get("channel_key", "general_hot"),
                        "published_at_ts": int(pub_dt.timestamp()),
                        "safety_status": "blocked",
                    },
                )
                stats.blocked_skipped += 1
                stats.articles_indexed += 1
                continue

            if best_cluster.get("safety_status") == "passed":
                # Fail-Closed: screen unscreened article before merging into an already-passed cluster.
                article_text = "\n".join(
                    [
                        str(article.get("title") or ""),
                        str(article.get("summary") or ""),
                        str(article.get("content_clean") or "")[:4000],
                    ]
                )
                hard_match = find_hard_block_match(article_text, db=getattr(stores, "mongo_db", None))
                if hard_match is not None:
                    stores.raw_articles.update_one(
                        {"article_id": article_id},
                        {
                            "$set": {
                                "safety_status": "blocked",
                                "safety_reason": (
                                    f"cluster_guard_hard_block:{hard_match.category}:{hard_match.term}"
                                ),
                                "qdrant_indexed": True,
                            }
                        },
                    )
                    _upsert_qdrant_point(
                        stores,
                        point_id,
                        vec,
                        {
                            "article_id": article_id,
                            "source_id": article.get("source_id", ""),
                            "cluster_id": None,
                            "channel_key": article.get("channel_key", "general_hot"),
                            "published_at_ts": int(pub_dt.timestamp()),
                            "safety_status": "blocked",
                        },
                    )
                    stats.blocked_skipped += 1
                    stats.articles_indexed += 1
                    continue

            article_ids = list(best_cluster.get("article_ids") or [])
            if article_id not in article_ids:
                article_ids.append(article_id)
            source_ids = list(best_cluster.get("source_ids") or [])
            if article.get("source_id") and article["source_id"] not in source_ids:
                source_ids.append(article["source_id"])
            source_names = list(best_cluster.get("source_names") or [])
            if article.get("source_name") and article["source_name"] not in source_names:
                source_names.append(article["source_name"])

            old_n = max(1, len(best_cluster.get("article_ids") or []))
            old_source_count = len(best_cluster.get("source_ids") or [])
            old_heat = float(best_cluster.get("heat_score") or 0.0)
            old_centroid = best_cluster.get("centroid_vector") or vec
            updated_centroid = _l2_normalize(
                [(c * old_n + v) / (old_n + 1) for c, v in zip(old_centroid, vec, strict=False)]
            )
            last_active = max(_ensure_utc(best_cluster.get("last_active_at"), ref_now), pub_dt)
            heat = _compute_heat_score(len(source_ids), len(article_ids))

            cluster_set: dict[str, Any] = {
                "article_ids": article_ids,
                "source_ids": source_ids,
                "source_names": source_names,
                "article_count": len(article_ids),
                "distinct_sources": len(source_ids),
                "centroid_vector": updated_centroid,
                "heat_score": heat,
                "cover_image_url": article.get("cover_image_url")
                or best_cluster.get("cover_image_url"),
                "last_active_at": last_active,
                "updated_at": ref_now,
            }

            if (
                best_cluster.get("safety_status") == "passed"
                and best_cluster.get("summary_status") == "ready"
            ):
                last_sum_articles = int(best_cluster.get("last_summarized_article_count") or old_n)
                last_sum_sources = int(
                    best_cluster.get("last_summarized_source_count") or old_source_count
                )
                if (len(article_ids) - last_sum_articles >= 3) or (
                    len(source_ids) - last_sum_sources >= 2
                ):
                    next_evo = max(1, int(best_cluster.get("evolution_version") or 1)) + 1
                    cluster_set["evolution_version"] = next_evo
                    cluster_set["summary_status"] = "pending"
                    best_cluster["evolution_version"] = next_evo
                    best_cluster["summary_status"] = "pending"

            base_heat = initial_heat_by_id.get(target_cluster_id, old_heat)
            heat_delta = round(heat - base_heat, 2)
            if heat_delta >= 25.0 and heat >= 70.0:
                cluster_set["prev_heat_score"] = base_heat
                cluster_set["heat_spike_delta"] = heat_delta
                best_cluster["prev_heat_score"] = base_heat
                best_cluster["heat_spike_delta"] = heat_delta

            stores.event_clusters.update_one(
                {"cluster_id": target_cluster_id},
                {
                    "$set": cluster_set,
                    "$setOnInsert": {
                        "cluster_id": target_cluster_id,
                        "channel_key": article.get("channel_key", "general_hot"),
                        "representative_title": article.get("title", ""),
                        "safety_status": "pending",
                        "safety_reason": "",
                        "summary_status": "pending",
                        "evolution_version": 1,
                        "first_seen_at": pub_dt,
                        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
                    },
                },
                upsert=True,
            )

            best_cluster["article_ids"] = article_ids
            best_cluster["source_ids"] = source_ids
            best_cluster["source_names"] = source_names
            best_cluster["heat_score"] = heat
            best_cluster["centroid_vector"] = updated_centroid
            best_cluster["cover_image_url"] = article.get("cover_image_url") or best_cluster.get(
                "cover_image_url"
            )
            best_cluster["last_active_at"] = last_active
            stats.clusters_updated += 1
            cluster_safety = best_cluster.get("safety_status", "pending")
            cluster_channel = best_cluster.get(
                "channel_key", article.get("channel_key", "general_hot")
            )
        else:
            target_cluster_id = existing_cluster_id or f"evt_{uuid.uuid4().hex[:12]}"
            source_ids = [article["source_id"]] if article.get("source_id") else []
            source_names = [article["source_name"]] if article.get("source_name") else []
            channel_key = article.get("channel_key", "general_hot")
            heat = _compute_heat_score(len(source_ids), 1)
            new_doc = {
                "cluster_id": target_cluster_id,
                "channel_key": channel_key,
                "representative_title": article.get("title", ""),
                "cover_image_url": article.get("cover_image_url"),
                "article_count": 1,
                "distinct_sources": len(source_ids),
                "source_ids": source_ids,
                "source_names": source_names,
                "article_ids": [article_id],
                "centroid_vector": vec,
                "heat_score": heat,
                "safety_status": "pending",
                "safety_reason": "",
                "summary_status": "pending",
                "evolution_version": 1,
                "first_seen_at": pub_dt,
                "last_active_at": max(pub_dt, ref_now),
                "updated_at": ref_now,
                "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
            }
            stores.event_clusters.update_one(
                {"cluster_id": target_cluster_id},
                {"$setOnInsert": new_doc},
                upsert=True,
            )
            cluster_by_id[target_cluster_id] = new_doc
            stats.clusters_created += 1
            cluster_safety = "pending"
            cluster_channel = channel_key

        stores.raw_articles.update_one(
            {"article_id": article_id},
            {
                "$set": {
                    "cluster_id": target_cluster_id,
                    "qdrant_indexed": True,
                }
            },
        )
        _upsert_qdrant_point(
            stores,
            point_id,
            vec,
            {
                "article_id": article_id,
                "source_id": article.get("source_id", ""),
                "cluster_id": target_cluster_id,
                "channel_key": cluster_channel,
                "published_at_ts": int(pub_dt.timestamp()),
                "safety_status": article.get("safety_status", cluster_safety),
            },
        )
        stats.articles_indexed += 1

    return stats

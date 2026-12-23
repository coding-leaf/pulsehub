"""Hybrid semantic search helper backed by Qdrant articles_vec with Fail-Closed Mongo verification."""

from __future__ import annotations

import logging
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.ai.sensitive_guard import (
    find_hard_block_match,
    has_user_input_blocked_signal,
)

logger = logging.getLogger(__name__)

DEFAULT_SEARCH_LIMIT = 20
MAX_SEARCH_LIMIT = 50
MIN_QDRANT_SEARCH_CANDIDATES = 40


class SemanticSearchRequest(BaseModel):
    """Typed RPC request payload for pulse:ai_requests event_type='search.semantic'."""

    query: str
    channel_key: str | None = None
    limit: int = Field(default=DEFAULT_SEARCH_LIMIT, ge=1, le=MAX_SEARCH_LIMIT)


def _fallback_result() -> dict[str, Any]:
    return {"status": "ok", "mode": "lexical_fallback", "hits": []}


def semantic_search_events(
    db: Any,
    qdrant_store: Any,
    embedder: Any,
    query: str,
    *,
    channel_key: str | None = None,
    limit: int = DEFAULT_SEARCH_LIMIT,
) -> dict[str, Any]:
    """Run moderated semantic vector search over passed articles and verify passed clusters/events."""
    cleaned_query = str(query or "").strip()
    if not cleaned_query:
        return _fallback_result()

    # Fail-Closed query moderation runs before any embedding or vector search.
    if has_user_input_blocked_signal(cleaned_query, db=db):
        return {"status": "blocked", "mode": "blocked", "hits": []}

    if (
        embedder is None
        or qdrant_store is None
        or getattr(qdrant_store, "client", None) is None
        or db is None
    ):
        return _fallback_result()

    eff_limit = max(1, min(int(limit or DEFAULT_SEARCH_LIMIT), MAX_SEARCH_LIMIT))
    eff_channel = str(channel_key).strip() if channel_key and str(channel_key).strip() else None

    try:
        vectors = embedder.embed_texts([cleaned_query])
        if not vectors or not vectors[0]:
            return _fallback_result()
        q_vec = list(vectors[0])
        raw_hits = qdrant_store.search_passed_articles(
            q_vec,
            limit=max(eff_limit * 3, MIN_QDRANT_SEARCH_CANDIDATES),
            channel_key=eff_channel,
        )
    except Exception as exc:
        logger.warning("semantic_search_events fallback to lexical: %s", exc)
        return _fallback_result()

    if not raw_hits:
        return _fallback_result()

    best_score_by_cluster: dict[str, float] = {}
    for hit in raw_hits:
        payload = hit.get("payload") or {}
        if payload.get("safety_status") != "passed":
            continue
        cid = str(payload.get("cluster_id") or "").strip()
        if not cid:
            continue
        score = float(hit.get("score") or 0.0)
        if score > best_score_by_cluster.get(cid, -1.0):
            best_score_by_cluster[cid] = score

    if not best_score_by_cluster:
        return _fallback_result()

    candidate_cids = list(best_score_by_cluster.keys())
    try:
        passed_clusters = {
            str(doc["cluster_id"]): doc
            for doc in db["event_clusters"].find(
                {"cluster_id": {"$in": candidate_cids}, "safety_status": "passed"}
            )
            if doc.get("cluster_id")
        }
        passed_events: dict[str, dict[str, Any]] = {}
        for doc in db["events"].find(
            {"cluster_id": {"$in": candidate_cids}, "safety_status": "passed"}
        ):
            cid = str(doc.get("cluster_id") or "")
            if cid:
                passed_events[cid] = doc
    except Exception as exc:
        logger.warning("semantic_search_events Mongo verification failed: %s", exc)
        return _fallback_result()

    verified_hits: list[dict[str, Any]] = []
    for cid, score in sorted(best_score_by_cluster.items(), key=lambda kv: kv[1], reverse=True):
        cluster_doc = passed_clusters.get(cid)
        event_doc = passed_events.get(cid)
        if cluster_doc is None or event_doc is None:
            continue
        if eff_channel and str(event_doc.get("channel_key") or "") != eff_channel:
            continue
        combined_text = "\n".join(
            [
                str(cluster_doc.get("representative_title") or ""),
                str(event_doc.get("title") or ""),
                str(event_doc.get("summary_lead") or ""),
            ]
        )
        if find_hard_block_match(combined_text, db=db) is not None:
            continue
        verified_hits.append(
            {
                "cluster_id": cid,
                "event_id": str(event_doc.get("event_id") or cid),
                "semantic_score": round(score, 4),
            }
        )
        if len(verified_hits) >= eff_limit:
            break

    return {"status": "ok", "mode": "hybrid_vector", "hits": verified_hits}

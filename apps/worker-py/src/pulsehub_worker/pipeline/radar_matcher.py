"""Slice 2 topic radar synchronization and hybrid (semantic + lexical) event matching."""

from __future__ import annotations

import hashlib
import logging
import uuid
from collections.abc import Mapping
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.bus.streams import (
    STREAM_RADAR_MATCHES,
    StreamEnvelope,
    publish_event,
)
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.clustering import (
    Embedder,
    SiliconFlowEmbedder,
    _cosine_similarity,
    _l2_normalize,
)
from pulsehub_worker.storage.stores import (
    QDRANT_ARTICLES_COLLECTION,
    QDRANT_RADARS_COLLECTION,
    MongoStore,
    QdrantStore,
)

logger = logging.getLogger(__name__)

DEFAULT_MIN_MATCH_SCORE = 0.62


class RadarMatchScore(BaseModel):
    """Result of hybrid scoring a single radar rule against one safe event."""

    matched: bool
    score: float
    matched_terms: list[str] = Field(default_factory=list)
    semantic_score: float = 0.0
    lexical_score: float = 0.0


class RadarSyncOutcome(BaseModel):
    """Execution outcome for sync_radar_rule."""

    radar_id: str
    action: str
    point_id: int | None = None
    matches_published: int = 0


class RadarMatchReport(BaseModel):
    """Execution outcome for match_event_against_radars."""

    cluster_id: str
    matched_count: int = 0
    skipped_safety: bool = False
    matches: list[dict[str, Any]] = Field(default_factory=list)


def radar_point_id(radar_id: str) -> int:
    """Compute deterministic Qdrant integer point ID for a radar_id."""
    return int(hashlib.md5(f"radar:{radar_id}".encode("utf-8")).hexdigest()[:15], 16)


def build_radar_text(radar: Mapping[str, Any]) -> str:
    """Build clean embedding text from radar name, semantic_query, keywords, and entities."""
    parts: list[str] = []
    name = str(radar.get("name") or "").strip()
    semantic_query = str(radar.get("semantic_query") or "").strip()
    if name:
        parts.append(name)
    if semantic_query:
        parts.append(semantic_query)
    keywords = [str(k).strip() for k in (radar.get("keywords") or []) if str(k).strip()]
    if keywords:
        parts.append(" ".join(keywords))
    entities = [str(e).strip() for e in (radar.get("entities") or []) if str(e).strip()]
    if entities:
        parts.append(" ".join(entities))
    return "\n".join(parts)[:500]


def build_event_text(event: Mapping[str, Any]) -> str:
    """Build concise event text from title and summary_lead."""
    title = str(event.get("title") or "").strip()
    lead = str(event.get("summary_lead") or "").strip()
    return f"{title}\n{lead}".strip()[:500]


def _stores_pair(stores: Any) -> tuple[MongoStore, QdrantStore]:
    mongo_store = getattr(stores, "mongo_store", None) or MongoStore(stores.mongo_db)
    qdrant_store = getattr(stores, "qdrant_store", None) or QdrantStore(
        stores.qdrant,
        articles_collection=getattr(stores, "qdrant_collection", QDRANT_ARTICLES_COLLECTION),
        radars_collection=getattr(stores, "radars_collection", QDRANT_RADARS_COLLECTION),
    )
    return mongo_store, qdrant_store


def _embed_single(
    text: str,
    settings: WorkerSettings,
    embedder: Embedder | None,
) -> list[float] | None:
    if not text.strip():
        return None
    active_embedder = embedder
    if active_embedder is None:
        if not (settings.siliconflow_api_key and settings.siliconflow_api_key.strip()):
            logger.warning("SiliconFlow API key missing; degrading radar matching to lexical-only")
            return None
        active_embedder = SiliconFlowEmbedder(settings)

    try:
        vectors = active_embedder.embed_texts([text])
    except Exception as exc:
        logger.warning("Radar embedding failed; degrading to lexical-only: %s", exc)
        return None

    if not vectors or not vectors[0]:
        return None
    return _l2_normalize(vectors[0])


def compute_hybrid_score(
    radar: Mapping[str, Any],
    event: Mapping[str, Any],
    semantic_score: float = 0.0,
) -> RadarMatchScore:
    """Compute Fail-Closed hybrid (semantic + lexical) score for a radar rule vs an event."""
    if event.get("safety_status") != "passed":
        return RadarMatchScore(matched=False, score=0.0)
    if radar.get("enabled") is False:
        return RadarMatchScore(matched=False, score=0.0)

    channel_keys = [str(c).strip() for c in (radar.get("channel_keys") or []) if str(c).strip()]
    event_channel = str(event.get("channel_key") or "").strip()
    if channel_keys and event_channel not in channel_keys:
        return RadarMatchScore(matched=False, score=0.0)

    seen_lower: set[str] = set()
    unique_terms: list[str] = []
    for raw_term in list(radar.get("keywords") or []) + list(radar.get("entities") or []):
        term = str(raw_term or "").strip()
        if not term:
            continue
        lowered = term.lower()
        if lowered not in seen_lower:
            seen_lower.add(lowered)
            unique_terms.append(term)

    haystack = f"{event.get('title') or ''}\n{event.get('summary_lead') or ''}".lower()
    matched_terms = [term for term in unique_terms if term.lower() in haystack]

    lexical_score = min(1.0, 0.55 + 0.15 * len(matched_terms)) if matched_terms else 0.0
    sem = max(0.0, min(1.0, float(semantic_score or 0.0)))

    final = max(sem, lexical_score)
    if matched_terms and sem > 0.0:
        final = max(final, min(1.0, 0.65 * sem + 0.35 * lexical_score + 0.12))

    final = round(final, 4)
    min_raw = radar.get("min_match_score")
    threshold = float(min_raw if min_raw is not None else DEFAULT_MIN_MATCH_SCORE)
    return RadarMatchScore(
        matched=final >= threshold,
        score=final,
        matched_terms=matched_terms,
        semantic_score=round(sem, 4),
        lexical_score=round(lexical_score, 4),
    )


def _publish_radar_match(
    stores: Any,
    *,
    radar: Mapping[str, Any],
    event: Mapping[str, Any],
    score_result: RadarMatchScore,
    trace_id: str,
) -> dict[str, Any]:
    user_id = str(radar["user_id"])
    radar_id = str(radar["radar_id"])
    event_id = str(event.get("event_id") or event.get("cluster_id"))
    payload: dict[str, Any] = {
        "radar_id": radar_id,
        "user_id": user_id,
        "event_id": event_id,
        "channel_key": str(event.get("channel_key") or "general_hot"),
        "match_score": round(score_result.score, 4),
        "matched_terms": list(score_result.matched_terms),
        "idempotency_key": f"rm:{user_id}:{radar_id}:{event_id}",
    }
    envelope = StreamEnvelope.create(
        event_type="radar.matched",
        payload=payload,
        producer="worker-py",
        trace_id=trace_id,
        schema_version="0.3",
    )
    publish_event(stores.redis, STREAM_RADAR_MATCHES, envelope)
    return payload


def sync_radar_rule(
    stores: Any,
    envelope: StreamEnvelope,
    *,
    embedder: Embedder | None = None,
    backfill_hours: int = 72,
    backfill_top_k: int = 5,
) -> RadarSyncOutcome:
    """Handle pulse:radar_sync events (radar.upserted / radar.deleted) + 72h safe backfill."""
    mongo_store, qdrant_store = _stores_pair(stores)
    settings = getattr(stores, "settings", None) or WorkerSettings()
    payload = envelope.payload_dict()
    radar_id = str(payload["radar_id"])
    point_id = radar_point_id(radar_id)

    if envelope.event_type == "radar.deleted":
        qdrant_store.delete_radar_vector(point_id)
        return RadarSyncOutcome(radar_id=radar_id, action="deleted", point_id=point_id)

    if envelope.event_type != "radar.upserted":
        raise ValueError(f"Unsupported radar_sync event_type: {envelope.event_type}")

    db_doc = mongo_store.get_radar(radar_id)
    radar = {**payload, **(db_doc or {})}
    enabled = bool(radar.get("enabled", True))

    if not enabled:
        qdrant_store.delete_radar_vector(point_id)
        mongo_store.set_radar_point_id(radar_id, None)
        return RadarSyncOutcome(radar_id=radar_id, action="disabled_deleted", point_id=None)

    radar_vec = _embed_single(build_radar_text(radar), settings, embedder)
    stored_point_id: int | None = None
    if radar_vec is not None:
        qdrant_store.upsert_radar_vector(
            point_id,
            radar_vec,
            {
                "radar_id": radar_id,
                "user_id": str(radar["user_id"]),
                "channel_keys": list(radar.get("channel_keys") or []),
                "enabled": True,
                "min_match_score": float(
                    radar.get("min_match_score")
                    if radar.get("min_match_score") is not None
                    else DEFAULT_MIN_MATCH_SCORE
                ),
            },
        )
        mongo_store.set_radar_point_id(radar_id, point_id)
        stored_point_id = point_id

    recent_events = mongo_store.list_recent_ready_safe_events(hours=backfill_hours, limit=40)
    scored_candidates: list[tuple[float, float, dict[str, Any], RadarMatchScore]] = []
    for ev in recent_events:
        sem_score = 0.0
        if radar_vec is not None:
            centroid = ev.get("centroid_vector")
            if isinstance(centroid, list) and len(centroid) == len(radar_vec):
                sem_score = _cosine_similarity(radar_vec, centroid)
            else:
                ev_vec = _embed_single(build_event_text(ev), settings, embedder)
                if ev_vec is not None and len(ev_vec) == len(radar_vec):
                    sem_score = _cosine_similarity(radar_vec, ev_vec)

        score_res = compute_hybrid_score(radar, ev, sem_score)
        if score_res.matched:
            scored_candidates.append(
                (score_res.score, float(ev.get("heat_score") or 0.0), ev, score_res)
            )

    scored_candidates.sort(key=lambda item: (item[0], item[1]), reverse=True)
    top_matches = scored_candidates[:backfill_top_k]
    for _score, _heat, ev, score_res in top_matches:
        _publish_radar_match(
            stores,
            radar=radar,
            event=ev,
            score_result=score_res,
            trace_id=envelope.trace_id,
        )

    return RadarSyncOutcome(
        radar_id=radar_id,
        action="upserted",
        point_id=stored_point_id,
        matches_published=len(top_matches),
    )


def match_event_against_radars(
    stores: Any,
    cluster_id: str,
    *,
    embedder: Embedder | None = None,
    trace_id: str | None = None,
) -> RadarMatchReport:
    """Match a passed Stage-2 event against enabled radars via Qdrant + MongoDB lexical fallback."""
    mongo_store, qdrant_store = _stores_pair(stores)
    settings = getattr(stores, "settings", None) or WorkerSettings()
    eff_trace = trace_id or f"tr_{uuid.uuid4().hex[:12]}"

    event = mongo_store.get_event_for_matching(cluster_id)
    if event is None or event.get("safety_status") != "passed":
        return RadarMatchReport(cluster_id=cluster_id, skipped_safety=True)

    channel_key = str(event.get("channel_key") or "general_hot")
    centroid = event.get("centroid_vector")
    if isinstance(centroid, list) and centroid:
        event_vec: list[float] | None = _l2_normalize(centroid)
    else:
        event_vec = _embed_single(build_event_text(event), settings, embedder)

    semantic_by_radar_id: dict[str, float] = {}
    if event_vec is not None:
        try:
            hits = qdrant_store.search_matching_radars(
                event_vec,
                channel_key=channel_key,
                limit=50,
            )
            for hit in hits:
                rid = str((hit.get("payload") or {}).get("radar_id") or "")
                if rid:
                    semantic_by_radar_id[rid] = max(
                        semantic_by_radar_id.get(rid, 0.0),
                        float(hit.get("score") or 0.0),
                    )
        except Exception as exc:
            logger.warning("Qdrant radar search failed; falling back to MongoDB lexical: %s", exc)

    radars_by_id: dict[str, dict[str, Any]] = {}
    for r in mongo_store.list_enabled_radars(channel_key=channel_key):
        rid = str(r.get("radar_id") or "")
        if rid:
            radars_by_id[rid] = r

    for rid in semantic_by_radar_id:
        if rid not in radars_by_id:
            doc = mongo_store.get_radar(rid)
            if doc is not None and doc.get("enabled") is True:
                radars_by_id[rid] = doc

    published: list[dict[str, Any]] = []
    for rid, radar in radars_by_id.items():
        score_res = compute_hybrid_score(
            radar,
            event,
            semantic_by_radar_id.get(rid, 0.0),
        )
        if score_res.matched:
            published.append(
                _publish_radar_match(
                    stores,
                    radar=radar,
                    event=event,
                    score_result=score_res,
                    trace_id=eff_trace,
                )
            )

    return RadarMatchReport(
        cluster_id=cluster_id,
        matched_count=len(published),
        matches=published,
    )

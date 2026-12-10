"""Slice 2 topic radar synchronization and hybrid (semantic + lexical) event matching."""

from __future__ import annotations

import hashlib
import logging
import re
import uuid
from collections.abc import Iterable, Mapping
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

_SINGLE_TERM_SEM_GATE = 0.45
_SINGLE_TERM_SEM_BOOST = 0.12
_SINGLE_TERM_CAP = 0.50
_MULTI_TERM_SEM_GATE = 0.35
_MULTI_TERM_LOW_SEM_CAP = 0.58

_ASCII_TERM_RE = re.compile(r"^[A-Za-z0-9.+-]+$")
_HAS_WORD_CHAR_RE = re.compile(r"[A-Za-z0-9\u4e00-\u9fff]")
_PURE_NUMERIC_DATE_RE = re.compile(
    r"^[+-]?\d+(?:[.,/:-]\d+)*(?:[%％+年月日季周天时分秒个元亿万倍]+\d*)*[%％+年月日季周天时分秒个元亿万倍]?$"
)
_DATE_FRAGMENT_RE = re.compile(r"^[年月日][\u4e00-\u9fff]{1,3}$")

_STANDALONE_STOPWORDS: frozenset[str] = frozenset(
    {
        "美国",
        "中国",
        "日本",
        "韩国",
        "欧洲",
        "英国",
        "德国",
        "法国",
        "全球",
        "国际",
        "国内",
        "我国",
        "市场",
        "公司",
        "企业",
        "行业",
        "政府",
        "部门",
        "平台",
        "产品",
        "系统",
        "服务",
        "技术",
        "项目",
        "发展",
        "增长",
        "下降",
        "上涨",
        "下跌",
        "同比",
        "环比",
        "新高",
        "新低",
        "最新",
        "近期",
        "今年",
        "去年",
        "明年",
        "目前",
        "消息",
        "报道",
        "数据",
        "报告",
        "数据发布时点",
        "发布",
        "发布时间",
        "统计周期",
        "时间",
        "日期",
        "来源",
        "主体",
        "合作主体",
        "施压主体",
    }
)


def _filter_match_keywords(keywords: Iterable[Any] | None) -> list[str]:
    """Filter out empty, short, pure numeric/date/percent, and broad standalone stopword terms."""
    seen_lower: set[str] = set()
    cleaned: list[str] = []
    for raw_term in keywords or []:
        term = str(raw_term or "").strip()
        if len(term) < 2:
            continue
        if not _HAS_WORD_CHAR_RE.search(term):
            continue
        if _PURE_NUMERIC_DATE_RE.fullmatch(term) or _DATE_FRAGMENT_RE.fullmatch(term):
            continue
        lowered = term.lower()
        if lowered in _STANDALONE_STOPWORDS:
            continue
        if lowered not in seen_lower:
            seen_lower.add(lowered)
            cleaned.append(term)
    return cleaned


def _keyword_matches_text(term: str, haystack: str) -> bool:
    """Match a keyword against text using ASCII word boundaries for pure ASCII terms."""
    if not term or not haystack:
        return False
    if _ASCII_TERM_RE.fullmatch(term):
        pattern = rf"(?<![A-Za-z0-9]){re.escape(term)}(?![A-Za-z0-9])"
        return re.search(pattern, haystack, re.IGNORECASE) is not None
    return term.lower() in haystack.lower()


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
    *,
    vector_available: bool = True,
) -> RadarMatchScore:
    """Compute Fail-Closed semantic-gated hybrid (semantic + lexical) score for a radar vs event."""
    if event.get("safety_status") != "passed":
        return RadarMatchScore(matched=False, score=0.0)
    if radar.get("enabled") is False:
        return RadarMatchScore(matched=False, score=0.0)

    channel_keys = [str(c).strip() for c in (radar.get("channel_keys") or []) if str(c).strip()]
    event_channel = str(event.get("channel_key") or "").strip()
    if channel_keys and event_channel not in channel_keys:
        return RadarMatchScore(matched=False, score=0.0)

    unique_terms = _filter_match_keywords(
        list(radar.get("keywords") or []) + list(radar.get("entities") or [])
    )

    haystack = f"{event.get('title') or ''}\n{event.get('summary_lead') or ''}"
    matched_terms = [term for term in unique_terms if _keyword_matches_text(term, haystack)]

    sem = max(0.0, min(1.0, float(semantic_score or 0.0)))
    hit_count = len(matched_terms)

    if hit_count == 0:
        lexical_score = 0.0
        final = sem
    elif hit_count == 1:
        lexical_score = _SINGLE_TERM_CAP
        if sem >= _SINGLE_TERM_SEM_GATE:
            final = min(1.0, sem + _SINGLE_TERM_SEM_BOOST)
        else:
            final = max(sem, _SINGLE_TERM_CAP)
    else:
        raw_lex = min(1.0, 0.55 + 0.15 * hit_count)
        if vector_available and sem < _MULTI_TERM_SEM_GATE:
            lexical_score = _MULTI_TERM_LOW_SEM_CAP
            final = max(sem, _MULTI_TERM_LOW_SEM_CAP)
        else:
            lexical_score = raw_lex
            final = max(sem, lexical_score)
            if sem >= _MULTI_TERM_SEM_GATE:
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
        ev_vector_available = False
        if radar_vec is not None:
            centroid = ev.get("centroid_vector")
            if isinstance(centroid, list) and len(centroid) == len(radar_vec):
                sem_score = _cosine_similarity(radar_vec, centroid)
                ev_vector_available = True
            else:
                ev_vec = _embed_single(build_event_text(ev), settings, embedder)
                if ev_vec is not None and len(ev_vec) == len(radar_vec):
                    sem_score = _cosine_similarity(radar_vec, ev_vec)
                    ev_vector_available = True

        score_res = compute_hybrid_score(
            radar,
            ev,
            sem_score,
            vector_available=ev_vector_available,
        )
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
    qdrant_search_succeeded = False
    if event_vec is not None and qdrant_store.client is not None:
        try:
            hits = qdrant_store.search_matching_radars(
                event_vec,
                channel_key=channel_key,
                limit=50,
            )
            qdrant_search_succeeded = True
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
        radar_vector_available = qdrant_search_succeeded and (
            radar.get("qdrant_point_id") is not None or rid in semantic_by_radar_id
        )
        score_res = compute_hybrid_score(
            radar,
            event,
            semantic_by_radar_id.get(rid, 0.0),
            vector_available=radar_vector_available,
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

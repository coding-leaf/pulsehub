"""Slice 2 topic radar synchronization and hybrid (semantic + lexical) event matching."""

from __future__ import annotations

import hashlib
import logging
import re
from collections.abc import Iterable, Mapping
from datetime import datetime, timedelta, timezone
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.ai.sensitive_guard import has_user_input_blocked_signal
from pulsehub_worker.bus.streams import (
    CURRENT_SCHEMA_VERSION,
    STREAM_RADAR_MATCHES,
    RadarSyncPayload,
    StreamEnvelope,
    generate_trace_id,
    publish_event,
)
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline import clustering as _clustering_mod
from pulsehub_worker.pipeline.clustering import (
    Embedder,
    _cosine_similarity,
    _l2_normalize,
)
from pulsehub_worker.utils.time import utc_now

logger = logging.getLogger(__name__)

DEFAULT_MIN_MATCH_SCORE = 0.62
RADAR_QDRANT_SEARCH_LIMIT = 200
RADAR_BACKFILL_EVENT_LIMIT = 150
RADAR_BACKFILL_TOP_K = 10

_ENTITY_DEGRADED_SCORE = 0.72
_KEYWORD_DEGRADED_SCORE = 0.64
_ENTITY_VECTOR_MIN_SEM = 0.30
_ENTITY_VECTOR_FLOOR = 0.68
_ENTITY_VECTOR_BOOST = 0.18
_ENTITY_VECTOR_LOW_CAP = 0.50
_KEYWORD_VECTOR_HIGH_SEM = 0.38
_KEYWORD_VECTOR_HIGH_FLOOR = 0.64
_KEYWORD_VECTOR_HIGH_BOOST = 0.14
_KEYWORD_VECTOR_MID_SEM = 0.30
_KEYWORD_VECTOR_MID_BOOST = 0.10
_KEYWORD_VECTOR_LOW_CAP = 0.48
_MULTI_VECTOR_MIN_SEM = 0.25
_MULTI_VECTOR_LOW_CAP = 0.56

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


def _resolve_db(stores: Any, mongo_store: Any) -> Any:
    db = getattr(stores, "mongo_db", None)
    if db is not None:
        return db
    return getattr(mongo_store, "db", None)


def _is_radar_rule_blocked(radar: Mapping[str, Any], db: Any = None) -> bool:
    """Return True if any radar rule text field hits Tier-1 or Tier-2 user-input guard."""
    candidates: list[str] = []
    for field in ("name", "semantic_query"):
        raw = radar.get(field)
        if raw is not None:
            candidates.append(str(raw))
    for list_field in ("keywords", "entities", "exclude_keywords"):
        values = radar.get(list_field) or []
        if isinstance(values, Iterable) and not isinstance(values, (str, bytes)):
            for item in values:
                if item is not None:
                    candidates.append(str(item))
    return any(has_user_input_blocked_signal(text, db=db) for text in candidates if text.strip())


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


def _hits_exclude_keywords(haystack: str, exclude_keywords: Iterable[Any] | None) -> bool:
    """Return True if haystack hits any exclude keyword (case-insensitive, ASCII word boundaries)."""
    if not haystack or not exclude_keywords or isinstance(exclude_keywords, (str, bytes)):
        return False
    for raw_term in exclude_keywords:
        term = str(raw_term or "").strip()
        if term and _keyword_matches_text(term, haystack):
            return True
    return False


def _normalize_filter_set(values: Iterable[Any] | None) -> frozenset[str]:
    if not values or isinstance(values, (str, bytes)):
        return frozenset()
    return frozenset(
        str(v).strip().lower() for v in values if v is not None and str(v).strip()
    )


def _extract_source_units(event: Mapping[str, Any]) -> list[set[str]]:
    """Group source_mosaic entries and source_ids/source_names into per-source identifier sets."""
    units: list[set[str]] = []
    for entry in event.get("source_mosaic") or []:
        if not isinstance(entry, Mapping):
            continue
        unit = {
            str(entry.get(field) or "").strip().lower()
            for field in ("source_id", "source_name")
            if entry.get(field) is not None and str(entry.get(field)).strip()
        }
        if unit:
            units.append(unit)

    raw_ids = event.get("source_ids")
    raw_names = event.get("source_names")
    norm_ids = (
        [str(v or "").strip().lower() for v in raw_ids]
        if isinstance(raw_ids, list)
        else []
    )
    norm_names = (
        [str(v or "").strip().lower() for v in raw_names]
        if isinstance(raw_names, list)
        else []
    )

    if norm_ids and norm_names and len(norm_ids) == len(norm_names):
        for sid, sname in zip(norm_ids, norm_names):
            pair = {tok for tok in (sid, sname) if tok}
            if not pair:
                continue
            merged = False
            for existing in units:
                if existing & pair:
                    existing.update(pair)
                    merged = True
                    break
            if not merged:
                units.append(pair)
    else:
        seen_tokens = {tok for unit in units for tok in unit}
        for tok in (*norm_names, *norm_ids):
            if tok and tok not in seen_tokens:
                units.append({tok})
                seen_tokens.add(tok)

    return units


def _matches_source_filters(
    event: Mapping[str, Any],
    include_sources: Iterable[Any] | None,
    exclude_sources: Iterable[Any] | None,
) -> bool:
    """Enforce source allowlist/denylist with multi-source anti-false-positive protection."""
    include_set = _normalize_filter_set(include_sources)
    exclude_set = _normalize_filter_set(exclude_sources)
    if not include_set and not exclude_set:
        return True

    units = _extract_source_units(event)
    if not units:
        return not include_set

    remaining = [u for u in units if not (u & exclude_set)] if exclude_set else units
    if not remaining:
        return False

    if include_set:
        return any(u & include_set for u in remaining)
    return True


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
    sync_status: str = "pending"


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
        active_embedder = _clustering_mod.SiliconFlowEmbedder(settings)

    try:
        vectors = active_embedder.embed_texts([text])
    except Exception as exc:
        logger.warning("Radar embedding failed; degrading to lexical-only: %s", exc)
        return None

    if not vectors or not vectors[0]:
        return None
    return _l2_normalize(vectors[0])


def _build_match_haystack(event: Mapping[str, Any]) -> str:
    """Build lexical match haystack from title, summary_lead, and structured key_metrics."""
    parts = [str(event.get("title") or ""), str(event.get("summary_lead") or "")]
    for metric in event.get("key_metrics") or []:
        if isinstance(metric, Mapping):
            for field in ("label", "value", "context"):
                val = str(metric.get(field) or "").strip()
                if val:
                    parts.append(val)
    return "\n".join(p for p in parts if p)


def compute_hybrid_score(
    radar: Mapping[str, Any],
    event: Mapping[str, Any],
    semantic_score: float = 0.0,
    *,
    vector_available: bool = True,
) -> RadarMatchScore:
    """Compute Fail-Closed entity-weighted hybrid (semantic + lexical) score for a radar vs event."""
    if event.get("safety_status") != "passed":
        return RadarMatchScore(matched=False, score=0.0)
    if radar.get("enabled") is False:
        return RadarMatchScore(matched=False, score=0.0)

    channel_keys = [str(c).strip() for c in (radar.get("channel_keys") or []) if str(c).strip()]
    event_channel = str(event.get("channel_key") or "").strip()
    if channel_keys and event_channel not in channel_keys:
        return RadarMatchScore(matched=False, score=0.0)

    if not _matches_source_filters(
        event,
        radar.get("include_sources"),
        radar.get("exclude_sources"),
    ):
        return RadarMatchScore(matched=False, score=0.0)

    haystack = _build_match_haystack(event)
    if _hits_exclude_keywords(haystack, radar.get("exclude_keywords")):
        return RadarMatchScore(matched=False, score=0.0)

    filtered_entities = _filter_match_keywords(radar.get("entities"))
    entity_lower_set = {e.lower() for e in filtered_entities}
    filtered_keywords = [
        k for k in _filter_match_keywords(radar.get("keywords")) if k.lower() not in entity_lower_set
    ]

    matched_entities = [t for t in filtered_entities if _keyword_matches_text(t, haystack)]
    matched_keywords = [t for t in filtered_keywords if _keyword_matches_text(t, haystack)]
    matched_terms = matched_entities + matched_keywords

    sem = max(0.0, min(1.0, float(semantic_score or 0.0)))
    hit_count = len(matched_terms)
    entity_hit = bool(matched_entities)

    if not vector_available:
        if hit_count == 0:
            lexical_score = 0.0
            final = 0.0
        elif hit_count == 1:
            lexical_score = _ENTITY_DEGRADED_SCORE if entity_hit else _KEYWORD_DEGRADED_SCORE
            final = lexical_score
        else:
            lexical_score = min(
                0.95, 0.72 + 0.10 * (hit_count - 1) + (0.06 if entity_hit else 0.0)
            )
            final = lexical_score
    else:
        if hit_count == 0:
            lexical_score = 0.0
            final = sem
        elif hit_count == 1 and entity_hit:
            if sem >= _ENTITY_VECTOR_MIN_SEM:
                lexical_score = _ENTITY_VECTOR_FLOOR
                final = min(1.0, max(sem + _ENTITY_VECTOR_BOOST, _ENTITY_VECTOR_FLOOR))
            else:
                lexical_score = _ENTITY_VECTOR_LOW_CAP
                final = _ENTITY_VECTOR_LOW_CAP
        elif hit_count == 1:
            if sem >= _KEYWORD_VECTOR_HIGH_SEM:
                lexical_score = _KEYWORD_VECTOR_HIGH_FLOOR
                final = min(
                    1.0, max(sem + _KEYWORD_VECTOR_HIGH_BOOST, _KEYWORD_VECTOR_HIGH_FLOOR)
                )
            elif sem >= _KEYWORD_VECTOR_MID_SEM:
                lexical_score = _ENTITY_VECTOR_LOW_CAP
                final = min(1.0, sem + _KEYWORD_VECTOR_MID_BOOST)
            else:
                lexical_score = _KEYWORD_VECTOR_LOW_CAP
                final = _KEYWORD_VECTOR_LOW_CAP
        else:
            raw_lex = min(1.0, 0.62 + 0.14 * (hit_count - 1) + (0.06 if entity_hit else 0.0))
            if sem < _MULTI_VECTOR_MIN_SEM:
                lexical_score = _MULTI_VECTOR_LOW_CAP
                final = _MULTI_VECTOR_LOW_CAP
            else:
                lexical_score = raw_lex
                final = min(1.0, max(sem, raw_lex, 0.60 * sem + 0.40 * raw_lex + 0.10))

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


_SHANGHAI_TZ = timezone(timedelta(hours=8))


def _build_match_idempotency_key(
    user_id: str,
    radar_id: str,
    event_id: str,
    *,
    alert_type: str = "new_match",
    evolution_version: int = 1,
    now: datetime | None = None,
) -> str:
    if alert_type == "evolution_update":
        return f"rm:{user_id}:{radar_id}:{event_id}:evo:{max(1, int(evolution_version))}"
    if alert_type == "heat_spike":
        ref_dt = now or datetime.now(timezone.utc)
        day_str = ref_dt.astimezone(_SHANGHAI_TZ).strftime("%Y%m%d")
        return f"rm:{user_id}:{radar_id}:{event_id}:spike:{day_str}"
    return f"rm:{user_id}:{radar_id}:{event_id}"


def _publish_radar_match(
    stores: Any,
    *,
    radar: Mapping[str, Any],
    event: Mapping[str, Any],
    score_result: RadarMatchScore,
    trace_id: str,
    alert_type: str = "new_match",
    evolution_version: int = 1,
    alert_reason: str | None = None,
    is_backfill: bool = False,
) -> dict[str, Any]:
    user_id = str(radar["user_id"])
    radar_id = str(radar["radar_id"])
    event_id = str(event.get("event_id") or event.get("cluster_id"))
    idempotency_key = _build_match_idempotency_key(
        user_id,
        radar_id,
        event_id,
        alert_type=alert_type,
        evolution_version=evolution_version,
    )
    payload: dict[str, Any] = {
        "radar_id": radar_id,
        "user_id": user_id,
        "event_id": event_id,
        "channel_key": str(event.get("channel_key") or "general_hot"),
        "match_score": round(score_result.score, 4),
        "matched_terms": list(score_result.matched_terms),
        "idempotency_key": idempotency_key,
        "alert_type": alert_type,
        "alert_reason": alert_reason,
        "is_backfill": bool(is_backfill),
    }
    envelope = StreamEnvelope.create(
        event_type="radar.matched",
        payload=payload,
        producer="worker-py",
        trace_id=trace_id,
        schema_version=CURRENT_SCHEMA_VERSION,
    )
    publish_event(stores.redis, STREAM_RADAR_MATCHES, envelope)
    return payload


def sync_radar_rule(
    stores: Any,
    envelope: StreamEnvelope,
    *,
    embedder: Embedder | None = None,
    backfill_hours: int = 72,
    backfill_top_k: int = RADAR_BACKFILL_TOP_K,
) -> RadarSyncOutcome:
    """Handle pulse:radar_sync events (radar.upserted / radar.deleted) + 72h safe backfill."""
    mongo_store, qdrant_store = stores.mongo_store, stores.qdrant_store
    settings = getattr(stores, "settings", None) or WorkerSettings()
    payload = envelope.payload_dict()
    validated = RadarSyncPayload.model_validate(payload)
    radar_id = validated.radar_id
    point_id = radar_point_id(radar_id)

    if envelope.event_type == "radar.deleted":
        qdrant_store.delete_radar_vector(point_id)
        return RadarSyncOutcome(radar_id=radar_id, action="deleted", point_id=point_id)

    if envelope.event_type != "radar.upserted":
        raise ValueError(f"Unsupported radar_sync event_type: {envelope.event_type}")

    db_doc = mongo_store.get_radar(radar_id)
    radar = {**payload, **(db_doc or {})}
    db = _resolve_db(stores, mongo_store)

    if _is_radar_rule_blocked(radar, db=db):
        logger.warning("Blocking radar sync due to compliance fence radar_id=%s", radar_id)
        qdrant_store.delete_radar_vector(point_id)
        mongo_store.set_radar_point_id(radar_id, None, sync_status="pending")
        if db is not None:
            db["radar_rules"].update_one(
                {"radar_id": radar_id},
                {
                    "$set": {
                        "enabled": False,
                        "qdrant_point_id": None,
                        "last_sync_status": "pending",
                        "updated_at": utc_now(),
                    }
                },
            )
        return RadarSyncOutcome(
            radar_id=radar_id,
            action="blocked",
            point_id=None,
            matches_published=0,
            sync_status="pending",
        )

    enabled = bool(radar.get("enabled", True))

    if not enabled:
        qdrant_store.delete_radar_vector(point_id)
        mongo_store.set_radar_point_id(radar_id, None, sync_status="pending")
        return RadarSyncOutcome(
            radar_id=radar_id,
            action="disabled_deleted",
            point_id=None,
            sync_status="pending",
        )

    radar_vec = _embed_single(build_radar_text(radar), settings, embedder)
    stored_point_id: int | None = None
    sync_status = "lexical_only"
    if radar_vec is not None and qdrant_store.client is not None:
        try:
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
            stored_point_id = point_id
            sync_status = "synced"
        except Exception as exc:
            logger.warning("Qdrant radar upsert failed; marking lexical_only: %s", exc)
            radar_vec = None

    mongo_store.set_radar_point_id(radar_id, stored_point_id, sync_status=sync_status)

    recent_events = mongo_store.list_recent_ready_safe_events(
        hours=backfill_hours, limit=RADAR_BACKFILL_EVENT_LIMIT
    )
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
            is_backfill=True,
        )

    return RadarSyncOutcome(
        radar_id=radar_id,
        action="upserted",
        point_id=stored_point_id,
        matches_published=len(top_matches),
        sync_status=sync_status,
    )


def match_event_against_radars(
    stores: Any,
    cluster_id: str,
    *,
    embedder: Embedder | None = None,
    trace_id: str | None = None,
    alert_type: str = "new_match",
    evolution_version: int = 1,
    alert_reason: str | None = None,
) -> RadarMatchReport:
    """Match a passed Stage-2 event against enabled radars via Qdrant + MongoDB lexical fallback."""
    mongo_store, qdrant_store = stores.mongo_store, stores.qdrant_store
    settings = getattr(stores, "settings", None) or WorkerSettings()
    eff_trace = trace_id or generate_trace_id()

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
    qdrant_overflow = False
    if event_vec is not None and qdrant_store.client is not None:
        try:
            hits = qdrant_store.search_matching_radars(
                event_vec,
                channel_key=channel_key,
                limit=RADAR_QDRANT_SEARCH_LIMIT,
            )
            qdrant_search_succeeded = True
            qdrant_overflow = len(hits) >= RADAR_QDRANT_SEARCH_LIMIT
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

    db = _resolve_db(stores, mongo_store)
    published: list[dict[str, Any]] = []
    for rid, radar in radars_by_id.items():
        if _is_radar_rule_blocked(radar, db=db):
            logger.warning("Skipping blocked legacy radar rule radar_id=%s", rid)
            continue
        in_hits = rid in semantic_by_radar_id
        has_point = radar.get("qdrant_point_id") is not None
        # Do not falsely gate with sem=0.0 when Qdrant hit the limit or radar has no vector.
        radar_vector_available = qdrant_search_succeeded and (
            in_hits or (has_point and not qdrant_overflow)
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
                    alert_type=alert_type,
                    evolution_version=evolution_version,
                    alert_reason=alert_reason,
                    is_backfill=False,
                )
            )

    return RadarMatchReport(
        cluster_id=cluster_id,
        matched_count=len(published),
        matches=published,
    )

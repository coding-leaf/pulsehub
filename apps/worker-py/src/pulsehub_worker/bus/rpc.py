"""Dedicated Redis Streams AI RPC dispatcher and consumer loop (pulse:ai_requests)."""

from __future__ import annotations

import json
import logging
import threading
import time
from typing import Any

from pulsehub_worker.bus.consumer import _ensure_consumer_group, _poll_stream_once
from pulsehub_worker.bus.envelope import ConsumeStats, StreamEnvelope
from pulsehub_worker.bus.keys import (
    AI_RPC_REPLY_KEY_PREFIX,
    AI_RPC_REPLY_TTL_SECONDS,
    CONSUMER_GROUP_AI,
    STREAM_AI_REQUESTS,
)

logger = logging.getLogger(__name__)


def handle_ai_request(
    stores: Any,
    envelope: StreamEnvelope,
    *,
    llm: Any = None,
    embedder: Any = None,
) -> dict[str, Any]:
    """Process a single pulse:ai_requests envelope and RPUSH+EXPIRE the JSON reply."""
    from pulsehub_worker.ai.compare_engine import EventsCompareRequest, compare_events
    from pulsehub_worker.ai.digest_engine import RadarDigestRequest, generate_radar_digest
    from pulsehub_worker.ai.embedder import build_embedder
    from pulsehub_worker.ai.qa_engine import QaRequest, answer_question
    from pulsehub_worker.ai.report_engine import IntelReportRequest, generate_intel_report
    from pulsehub_worker.ai.search_engine import SemanticSearchRequest, semantic_search_events
    from pulsehub_worker.config import WorkerSettings

    reply_key = ""
    payload_parsed = False
    try:
        payload = envelope.payload_dict()
        payload_parsed = True
        reply_key = str(payload.get("reply_key") or "").strip()
        if envelope.event_type == "qa.ask":
            req = QaRequest.model_validate(payload)
            result = answer_question(stores, req, llm=llm, embedder=embedder)
        elif envelope.event_type == "radar.digest":
            digest_req = RadarDigestRequest.model_validate(payload)
            result = generate_radar_digest(stores, digest_req, llm=llm)
        elif envelope.event_type == "events.compare":
            compare_req = EventsCompareRequest.model_validate(payload)
            result = compare_events(stores, compare_req, llm=llm)
        elif envelope.event_type == "report.generate":
            report_req = IntelReportRequest.model_validate(payload)
            result = generate_intel_report(stores, report_req, llm=llm)
        elif envelope.event_type == "search.semantic":
            search_req = SemanticSearchRequest.model_validate(payload)
            eff_embedder = embedder
            if eff_embedder is None:
                settings = getattr(stores, "settings", None) or WorkerSettings()
                try:
                    eff_embedder = build_embedder(settings)
                except Exception as exc:
                    logger.warning("search.semantic build_embedder failed; lexical fallback: %s", exc)
                    eff_embedder = None
            search_data = semantic_search_events(
                getattr(stores, "mongo_db", None),
                getattr(stores, "qdrant_store", None),
                eff_embedder,
                search_req.query,
                channel_key=search_req.channel_key,
                limit=search_req.limit,
            )
            result = {"ok": True, "data": search_data}
        else:
            result = {
                "ok": False,
                "error_code": "INTERNAL_ERROR",
                "message": f"Unsupported AI request event_type: {envelope.event_type}",
            }
    except Exception as exc:
        logger.exception(
            "AI RPC request failed event_type=%s trace_id=%s err=%s",
            envelope.event_type,
            envelope.trace_id,
            exc,
        )
        if not payload_parsed:
            raise
        result = {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "AI 响应暂时异常，请稍后重试",
        }

    if reply_key:
        if not reply_key.startswith(AI_RPC_REPLY_KEY_PREFIX):
            logger.warning(
                "Refusing to write AI RPC reply to disallowed key prefix reply_key=%s trace_id=%s",
                reply_key,
                envelope.trace_id,
            )
            return {
                "ok": False,
                "error_code": "INVALID_REPLY_KEY",
                "message": "Invalid AI RPC reply_key prefix",
            }
        encoded = json.dumps(result, ensure_ascii=False, separators=(",", ":"))
        stores.redis.rpush(reply_key, encoded)
        stores.redis.expire(reply_key, AI_RPC_REPLY_TTL_SECONDS)
    return result


def consume_ai_requests_once(
    stores: Any,
    llm: Any = None,
    *,
    embedder: Any = None,
    consumer_name: str = "worker-ai-1",
    count: int = 10,
    block_ms: int = 0,
    min_idle_ms: int = 60_000,
) -> ConsumeStats:
    """Poll pulse:ai_requests once via cg-worker-ai, RPUSH reply, and XACK."""
    return consume_ai_requests_forever(
        stores,
        llm,
        embedder=embedder,
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        max_iterations=1,
    )


def consume_ai_requests_forever(
    stores: Any,
    llm: Any = None,
    *,
    embedder: Any = None,
    stop_event: threading.Event | None = None,
    consumer_name: str = "worker-ai-1",
    count: int = 10,
    block_ms: int = 500,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Dedicated consumer loop for pulse:ai_requests (runs in its own daemon thread)."""
    stats = ConsumeStats()
    group_ready = False
    iteration = 0
    while (stop_event is None or not stop_event.is_set()) and (
        max_iterations is None or iteration < max_iterations
    ):
        iteration += 1
        try:
            if not group_ready:
                _ensure_consumer_group(stores.redis, STREAM_AI_REQUESTS, CONSUMER_GROUP_AI)
                group_ready = True
            _poll_stream_once(
                stores.redis,
                STREAM_AI_REQUESTS,
                CONSUMER_GROUP_AI,
                lambda env: handle_ai_request(stores, env, llm=llm, embedder=embedder),
                consumer_name=consumer_name,
                count=count,
                block_ms=block_ms,
                min_idle_ms=min_idle_ms,
                stats=stats,
                max_delivery_attempts=1,
            )
        except Exception as exc:
            if "NOGROUP" in str(exc) or not group_ready:
                group_ready = False
            logger.warning("AI requests consumer loop error: %s", exc)
            if stop_event is not None:
                stop_event.wait(timeout=0.5)
            else:
                time.sleep(0.5)
    return stats

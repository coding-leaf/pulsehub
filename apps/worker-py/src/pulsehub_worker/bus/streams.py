"""Redis Streams envelope, publishing, Consumer Group consumption, and DLQ routing."""

from __future__ import annotations

import json
import logging
import os
import threading
import time
import uuid
from collections.abc import Callable, Mapping
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, field_validator
from redis import exceptions as redis_exceptions

logger = logging.getLogger(__name__)

STREAM_SUMMARY_REQUESTS = "pulse:summary_requests"
STREAM_SUMMARY_COMPLETED = "pulse:summary_completed"
STREAM_RADAR_SYNC = "pulse:radar_sync"
STREAM_RADAR_MATCHES = "pulse:radar_matches"
STREAM_OPS_COMMANDS = "pulse:ops_commands"
STREAM_AI_REQUESTS = "pulse:ai_requests"
STREAM_DLQ = "pulse:dlq"

CONSUMER_GROUP_SYNTHESIS = "cg-worker-synthesis"
CONSUMER_GROUP_RADARS = "cg-worker-radars"
CONSUMER_GROUP_OPS = "cg-worker-ops"
GROUP_AI_REQUESTS = "cg-worker-ai"
CONSUMER_GROUP_AI = GROUP_AI_REQUESTS
AI_RPC_REPLY_TTL_SECONDS = 60
WORKER_HEARTBEAT_KEY_PREFIX = "pulse:heartbeat:worker:"
WORKER_HEARTBEAT_TTL_SECONDS = 90
MAX_STREAM_LEN = 10_000
MAX_DELIVERY_ATTEMPTS = 3


def write_worker_heartbeat(
    redis_client: Any,
    role: str,
    consumer_name: str | None = None,
    ttl_seconds: int = WORKER_HEARTBEAT_TTL_SECONDS,
) -> bool:
    """Write worker liveness heartbeat JSON to pulse:heartbeat:worker:{role} with TTL."""
    if redis_client is None:
        return False
    eff_role = str(role or "").strip()
    if not eff_role:
        return False
    from pulsehub_worker import __version__

    key = f"{WORKER_HEARTBEAT_KEY_PREFIX}{eff_role}"
    eff_consumer = str(consumer_name).strip() if consumer_name is not None else ""
    payload = {
        "role": eff_role,
        "consumer": eff_consumer or eff_role,
        "status": "UP",
        "pid": os.getpid(),
        "version": __version__,
        "updated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    try:
        eff_ttl = max(1, int(ttl_seconds))
        if hasattr(redis_client, "set"):
            redis_client.set(key, encoded, ex=eff_ttl)
        elif hasattr(redis_client, "setex"):
            redis_client.setex(key, eff_ttl, encoded)
        else:
            return False
        return True
    except Exception as exc:
        logger.warning("Failed writing worker heartbeat key=%s: %s", key, exc)
        return False


class StreamEnvelope(BaseModel):
    """Cross-language Redis Stream envelope aligned with contracts/redis-streams.md (v0.2/v0.3)."""

    event_id: str
    event_type: str
    schema_version: str = "0.3"
    occurred_at: str
    trace_id: str
    producer: str = "worker-py"
    payload: str

    @field_validator("payload", mode="before")
    @classmethod
    def _coerce_payload_json(cls, value: Any) -> str:
        if isinstance(value, Mapping):
            return json.dumps(dict(value), ensure_ascii=False, separators=(",", ":"))
        if isinstance(value, bytes):
            return value.decode("utf-8")
        return str(value)

    @classmethod
    def create(
        cls,
        event_type: str,
        payload: Mapping[str, Any] | str,
        *,
        producer: str = "worker-py",
        trace_id: str | None = None,
        event_id: str | None = None,
        schema_version: str = "0.3",
    ) -> StreamEnvelope:
        payload_str = (
            payload
            if isinstance(payload, str)
            else json.dumps(dict(payload), ensure_ascii=False, separators=(",", ":"))
        )
        return cls(
            event_id=event_id or f"evt_msg_{uuid.uuid4().hex[:14]}",
            event_type=event_type,
            schema_version=schema_version,
            occurred_at=datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            trace_id=trace_id or f"tr_{uuid.uuid4().hex[:12]}",
            producer=producer,
            payload=payload_str,
        )

    def payload_dict(self) -> dict[str, Any]:
        """Decode snake_case JSON payload string into a Python dict."""
        parsed = json.loads(self.payload)
        if not isinstance(parsed, dict):
            raise ValueError("StreamEnvelope payload must decode to a JSON object")
        return parsed

    def to_redis_fields(self) -> dict[str, str]:
        """Serialize envelope as flat string dictionary for Redis XADD."""
        return self.model_dump(mode="json")

    @classmethod
    def from_redis_fields(cls, fields: Mapping[Any, Any]) -> StreamEnvelope:
        """Decode raw Redis hash fields (str, bytes, or fixture dict) into a validated StreamEnvelope."""
        decoded: dict[str, Any] = {}
        for k, v in fields.items():
            key = k.decode("utf-8") if isinstance(k, bytes) else str(k)
            if isinstance(v, bytes):
                decoded[key] = v.decode("utf-8")
            elif isinstance(v, Mapping):
                decoded[key] = json.dumps(dict(v), ensure_ascii=False, separators=(",", ":"))
            else:
                decoded[key] = str(v)
        return cls.model_validate(decoded)


class ConsumeStats(BaseModel):
    """Execution stats for consume_summary_requests."""

    processed: int = 0
    acked: int = 0
    retried: int = 0
    dlq_routed: int = 0


def publish_event(
    redis_client: Any,
    topic: str,
    envelope: StreamEnvelope,
    *,
    maxlen: int = MAX_STREAM_LEN,
) -> str:
    """Publish a StreamEnvelope to a Redis Stream with approximate MAXLEN trimming."""
    entry_id = redis_client.xadd(
        topic,
        envelope.to_redis_fields(),
        maxlen=maxlen,
        approximate=True,
    )
    if isinstance(entry_id, bytes):
        return entry_id.decode("utf-8")
    return str(entry_id)


def _ensure_consumer_group(redis_client: Any, stream: str, group: str) -> None:
    try:
        redis_client.xgroup_create(stream, group, id="0", mkstream=True)
    except Exception as exc:
        if "BUSYGROUP" not in str(exc):
            raise


def _decode_entry_id(entry_id: Any) -> str:
    return entry_id.decode("utf-8") if isinstance(entry_id, bytes) else str(entry_id)


def _read_pending_and_new(
    redis_client: Any,
    *,
    stream: str,
    group: str,
    consumer_name: str,
    count: int,
    block_ms: int,
    min_idle_ms: int,
) -> list[tuple[str, dict[Any, Any]]]:
    entries: list[tuple[str, dict[Any, Any]]] = []
    if hasattr(redis_client, "xautoclaim"):
        try:
            claimed = redis_client.xautoclaim(
                stream,
                group,
                consumer_name,
                min_idle_time=min_idle_ms,
                start_id="0-0",
                count=count,
            )
            claimed_msgs = claimed[1] if isinstance(claimed, (list, tuple)) and len(claimed) > 1 else []
            for entry_id, fields in claimed_msgs:
                entries.append((_decode_entry_id(entry_id), fields))
        except (redis_exceptions.TimeoutError, redis_exceptions.ConnectionError) as exc:
            logger.warning(
                "Transient Redis error auto-claiming stream=%s group=%s: %s",
                stream,
                group,
                exc,
            )
            return entries
        except Exception as exc:
            if "NOGROUP" in str(exc):
                try:
                    _ensure_consumer_group(redis_client, stream, group)
                except (redis_exceptions.TimeoutError, redis_exceptions.ConnectionError) as ensure_exc:
                    logger.warning(
                        "Transient Redis error ensuring group during autoclaim stream=%s group=%s: %s",
                        stream,
                        group,
                        ensure_exc,
                    )
                    return entries

    if len(entries) < count:
        try:
            resp = redis_client.xreadgroup(
                group,
                consumer_name,
                {stream: ">"},
                count=count - len(entries),
                block=block_ms,
            )
        except (redis_exceptions.TimeoutError, redis_exceptions.ConnectionError) as exc:
            logger.warning(
                "Transient Redis error reading stream=%s group=%s: %s",
                stream,
                group,
                exc,
            )
            return entries
        except Exception as exc:
            if "NOGROUP" not in str(exc):
                raise
            try:
                _ensure_consumer_group(redis_client, stream, group)
                resp = redis_client.xreadgroup(
                    group,
                    consumer_name,
                    {stream: ">"},
                    count=count - len(entries),
                    block=block_ms,
                )
            except (redis_exceptions.TimeoutError, redis_exceptions.ConnectionError) as retry_exc:
                logger.warning(
                    "Transient Redis error after group ensure stream=%s group=%s: %s",
                    stream,
                    group,
                    retry_exc,
                )
                return entries
        for _stream_name, msgs in resp or []:
            for entry_id, fields in msgs:
                entries.append((_decode_entry_id(entry_id), fields))

    return entries


def _record_failure_attempts(
    redis_client: Any,
    stream: str,
    group: str,
    entry_id: str,
) -> int:
    retry_hash = f"pulse:retry:{stream}"
    attempts = int(redis_client.hincrby(retry_hash, entry_id, 1))
    if hasattr(redis_client, "xpending_range"):
        try:
            pending = redis_client.xpending_range(
                stream,
                group,
                min=entry_id,
                max=entry_id,
                count=1,
            )
            if pending:
                delivered = int(pending[0].get("times_delivered") or 0)
                attempts = max(attempts, delivered)
        except Exception:
            pass
    return attempts


def _poll_stream_once(
    redis_client: Any,
    stream: str,
    group: str,
    handler: Callable[[StreamEnvelope], Any],
    *,
    consumer_name: str,
    count: int,
    block_ms: int,
    min_idle_ms: int,
    stats: ConsumeStats,
    max_delivery_attempts: int = MAX_DELIVERY_ATTEMPTS,
) -> None:
    entries = _read_pending_and_new(
        redis_client,
        stream=stream,
        group=group,
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
    )
    if not entries:
        return

    retry_hash = f"pulse:retry:{stream}"
    for entry_id, raw_fields in entries:
        stats.processed += 1
        try:
            envelope = StreamEnvelope.from_redis_fields(raw_fields)
            handler(envelope)
            redis_client.xack(stream, group, entry_id)
            if hasattr(redis_client, "hdel"):
                redis_client.hdel(retry_hash, entry_id)
            stats.acked += 1
        except Exception as exc:
            attempts = _record_failure_attempts(redis_client, stream, group, entry_id)
            if attempts >= max_delivery_attempts:
                decoded_raw = {
                    (k.decode("utf-8") if isinstance(k, bytes) else str(k)): (
                        v.decode("utf-8") if isinstance(v, bytes) else str(v)
                    )
                    for k, v in raw_fields.items()
                }
                dlq_envelope = StreamEnvelope.create(
                    event_type="dlq.dead_letter",
                    payload={
                        "origin_stream": stream,
                        "origin_entry_id": entry_id,
                        "error": f"{type(exc).__name__}: {exc}",
                        "attempts": attempts,
                        "raw_envelope": decoded_raw,
                    },
                    producer="worker-py",
                    trace_id=decoded_raw.get("trace_id") or f"tr_{uuid.uuid4().hex[:12]}",
                )
                publish_event(redis_client, STREAM_DLQ, dlq_envelope)
                redis_client.xack(stream, group, entry_id)
                if hasattr(redis_client, "hdel"):
                    redis_client.hdel(retry_hash, entry_id)
                stats.dlq_routed += 1
            else:
                stats.retried += 1


def consume_stream(
    redis_client: Any,
    stream: str,
    group: str,
    handler: Callable[[StreamEnvelope], Any],
    *,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Generic Redis Stream consumer loop with XAUTOCLAIM, retry tracking, DLQ routing, and XACK."""
    _ensure_consumer_group(redis_client, stream, group)
    stats = ConsumeStats()
    iteration = 0
    while max_iterations is None or iteration < max_iterations:
        iteration += 1
        _poll_stream_once(
            redis_client,
            stream,
            group,
            handler,
            consumer_name=consumer_name,
            count=count,
            block_ms=block_ms,
            min_idle_ms=min_idle_ms,
            stats=stats,
        )
    return stats


def consume_summary_requests(
    stores: Any,
    llm: Any,
    *,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Consume pulse:summary_requests via Consumer Group, XACK on success, DLQ after 3 failures."""
    from pulsehub_worker.ai.summarizer import summarize_cluster

    def _handle(envelope: StreamEnvelope) -> None:
        payload = envelope.payload_dict()
        cluster_id = str(payload["cluster_id"])
        outcome = summarize_cluster(stores, llm, cluster_id, trace_id=envelope.trace_id)
        if outcome.status == "ready" and outcome.safety_status == "passed":
            try:
                from pulsehub_worker.pipeline.radar_matcher import match_event_against_radars

                match_event_against_radars(stores, cluster_id, trace_id=envelope.trace_id)
            except Exception as exc:
                logger.warning("radar matching failed after stream summary for %s: %s", cluster_id, exc)

    return consume_stream(
        stores.redis,
        STREAM_SUMMARY_REQUESTS,
        CONSUMER_GROUP_SYNTHESIS,
        _handle,
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        max_iterations=max_iterations,
    )


def consume_radar_sync(
    stores: Any,
    embedder: Any = None,
    *,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Consume pulse:radar_sync via Consumer Group, XACK on success, DLQ after 3 failures."""
    from pulsehub_worker.pipeline.radar_matcher import sync_radar_rule

    def _handle(envelope: StreamEnvelope) -> None:
        sync_radar_rule(stores, envelope, embedder=embedder)

    return consume_stream(
        stores.redis,
        STREAM_RADAR_SYNC,
        CONSUMER_GROUP_RADARS,
        _handle,
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        max_iterations=max_iterations,
    )


def consume_ops_commands(
    stores: Any,
    settings: Any = None,
    *,
    ops_handler: Callable[[StreamEnvelope], Any] | None = None,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Consume pulse:ops_commands via Consumer Group, XACK on success, DLQ after 3 failures."""
    if ops_handler is None:
        from pulsehub_worker.config import WorkerSettings
        from pulsehub_worker.pipeline.ops_handler import handle_ops_command

        eff_settings = settings or getattr(stores, "settings", None) or WorkerSettings()

        def _default_ops_handler(envelope: StreamEnvelope) -> Any:
            return handle_ops_command(stores, eff_settings, envelope)

        handler: Callable[[StreamEnvelope], Any] = _default_ops_handler
    else:
        handler = ops_handler

    return consume_stream(
        stores.redis,
        STREAM_OPS_COMMANDS,
        CONSUMER_GROUP_OPS,
        handler,
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        max_iterations=max_iterations,
    )


def consume_worker_streams(
    stores: Any,
    llm: Any,
    *,
    embedder: Any = None,
    ops_handler: Callable[[StreamEnvelope], Any] | None = None,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 500,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> dict[str, ConsumeStats]:
    """Single-process alternating poller for summary_requests, radar_sync, and optional ops_commands."""
    from pulsehub_worker.ai.summarizer import summarize_cluster
    from pulsehub_worker.pipeline.radar_matcher import (
        match_event_against_radars,
        sync_radar_rule,
    )

    redis_client = stores.redis
    _ensure_consumer_group(redis_client, STREAM_SUMMARY_REQUESTS, CONSUMER_GROUP_SYNTHESIS)
    _ensure_consumer_group(redis_client, STREAM_RADAR_SYNC, CONSUMER_GROUP_RADARS)
    if ops_handler is not None:
        _ensure_consumer_group(redis_client, STREAM_OPS_COMMANDS, CONSUMER_GROUP_OPS)

    def _handle_summary(envelope: StreamEnvelope) -> None:
        cluster_id = str(envelope.payload_dict()["cluster_id"])
        outcome = summarize_cluster(stores, llm, cluster_id, trace_id=envelope.trace_id)
        if outcome.status == "ready" and outcome.safety_status == "passed":
            try:
                match_event_against_radars(
                    stores,
                    cluster_id,
                    embedder=embedder,
                    trace_id=envelope.trace_id,
                )
            except Exception as exc:
                logger.warning("radar matching failed after stream summary for %s: %s", cluster_id, exc)

    def _handle_radar(envelope: StreamEnvelope) -> None:
        sync_radar_rule(stores, envelope, embedder=embedder)

    summary_stats = ConsumeStats()
    radar_stats = ConsumeStats()
    ops_stats = ConsumeStats()
    iteration = 0
    last_heartbeat_mono: float | None = None
    heartbeat_interval_seconds = 30.0
    while max_iterations is None or iteration < max_iterations:
        iteration += 1
        now_mono = time.monotonic()
        if (
            last_heartbeat_mono is None
            or (now_mono - last_heartbeat_mono) >= heartbeat_interval_seconds
        ):
            write_worker_heartbeat(redis_client, "consumer", consumer_name=consumer_name)
            last_heartbeat_mono = now_mono
        _poll_stream_once(
            redis_client,
            STREAM_SUMMARY_REQUESTS,
            CONSUMER_GROUP_SYNTHESIS,
            _handle_summary,
            consumer_name=consumer_name,
            count=count,
            block_ms=block_ms,
            min_idle_ms=min_idle_ms,
            stats=summary_stats,
        )
        _poll_stream_once(
            redis_client,
            STREAM_RADAR_SYNC,
            CONSUMER_GROUP_RADARS,
            _handle_radar,
            consumer_name=consumer_name,
            count=count,
            block_ms=block_ms,
            min_idle_ms=min_idle_ms,
            stats=radar_stats,
        )
        if ops_handler is not None:
            _poll_stream_once(
                redis_client,
                STREAM_OPS_COMMANDS,
                CONSUMER_GROUP_OPS,
                ops_handler,
                consumer_name=consumer_name,
                count=count,
                block_ms=block_ms,
                min_idle_ms=min_idle_ms,
                stats=ops_stats,
            )

    results = {"summary_requests": summary_stats, "radar_sync": radar_stats}
    if ops_handler is not None:
        results["ops_commands"] = ops_stats
    return results


def handle_ai_request(
    stores: Any,
    envelope: StreamEnvelope,
    *,
    llm: Any = None,
    embedder: Any = None,
) -> dict[str, Any]:
    """Process a single pulse:ai_requests envelope and RPUSH+EXPIRE the JSON reply."""
    from pulsehub_worker.ai.digest_engine import RadarDigestRequest, generate_radar_digest
    from pulsehub_worker.ai.qa_engine import QaRequest, answer_question

    payload = envelope.payload_dict()
    reply_key = str(payload.get("reply_key") or "").strip()

    try:
        if envelope.event_type == "qa.ask":
            req = QaRequest.model_validate(payload)
            result = answer_question(stores, req, llm=llm, embedder=embedder)
        elif envelope.event_type == "radar.digest":
            digest_req = RadarDigestRequest.model_validate(payload)
            result = generate_radar_digest(stores, digest_req, llm=llm)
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
        result = {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "AI 响应暂时异常，请稍后重试",
        }

    if reply_key:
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
    _ensure_consumer_group(stores.redis, STREAM_AI_REQUESTS, GROUP_AI_REQUESTS)
    stats = ConsumeStats()
    _poll_stream_once(
        stores.redis,
        STREAM_AI_REQUESTS,
        GROUP_AI_REQUESTS,
        lambda env: handle_ai_request(stores, env, llm=llm, embedder=embedder),
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        stats=stats,
        max_delivery_attempts=1,
    )
    return stats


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
                _ensure_consumer_group(stores.redis, STREAM_AI_REQUESTS, GROUP_AI_REQUESTS)
                group_ready = True
            _poll_stream_once(
                stores.redis,
                STREAM_AI_REQUESTS,
                GROUP_AI_REQUESTS,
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

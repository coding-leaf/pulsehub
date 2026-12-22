"""Low-level Redis Streams consumer group polling, retry/DLQ routing, and worker heartbeat."""

from __future__ import annotations

import json
import logging
import os
import time
from collections.abc import Callable
from datetime import datetime, timezone
from typing import Any

from redis import exceptions as redis_exceptions

from pulsehub_worker.bus.envelope import (
    MAX_DELIVERY_ATTEMPTS,
    ConsumeStats,
    StreamEnvelope,
    generate_trace_id,
    publish_event,
)
from pulsehub_worker.bus.keys import (
    RETRY_HASH_PREFIX,
    RETRY_HASH_TTL_SECONDS,
    STREAM_DLQ,
    WORKER_HEARTBEAT_KEY_PREFIX,
    WORKER_HEARTBEAT_TTL_SECONDS,
)

logger = logging.getLogger(__name__)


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
            claimed_msgs = (
                claimed[1] if isinstance(claimed, (list, tuple)) and len(claimed) > 1 else []
            )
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
                except (
                    redis_exceptions.TimeoutError,
                    redis_exceptions.ConnectionError,
                ) as ensure_exc:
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
    retry_hash = f"{RETRY_HASH_PREFIX}{stream}"
    attempts = int(redis_client.hincrby(retry_hash, entry_id, 1))
    if hasattr(redis_client, "expire"):
        try:
            redis_client.expire(retry_hash, RETRY_HASH_TTL_SECONDS)
        except Exception as exc:
            logger.warning("Failed setting TTL on retry hash=%s: %s", retry_hash, exc)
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
        except Exception as exc:
            logger.warning(
                "Failed querying xpending_range stream=%s group=%s entry=%s: %s",
                stream,
                group,
                entry_id,
                exc,
            )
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

    retry_hash = f"{RETRY_HASH_PREFIX}{stream}"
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
                    trace_id=decoded_raw.get("trace_id") or generate_trace_id(),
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
    stats = ConsumeStats()
    group_ready = False
    iteration = 0
    while max_iterations is None or iteration < max_iterations:
        iteration += 1
        try:
            if not group_ready:
                _ensure_consumer_group(redis_client, stream, group)
                group_ready = True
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
        except Exception as exc:
            if "NOGROUP" in str(exc) or not group_ready:
                group_ready = False
            logger.warning("Stream consumer loop error stream=%s group=%s: %s", stream, group, exc)
            if max_iterations is None or iteration < max_iterations:
                time.sleep(0.5)
    return stats

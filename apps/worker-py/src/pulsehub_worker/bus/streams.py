"""Redis Streams envelope, publishing, Consumer Group consumption, and DLQ routing."""

from __future__ import annotations

import json
import uuid
from collections.abc import Mapping
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel

STREAM_SUMMARY_REQUESTS = "pulse:summary_requests"
STREAM_SUMMARY_COMPLETED = "pulse:summary_completed"
STREAM_RADAR_SYNC = "pulse:radar_sync"
STREAM_RADAR_MATCHES = "pulse:radar_matches"
STREAM_OPS_COMMANDS = "pulse:ops_commands"
STREAM_DLQ = "pulse:dlq"

CONSUMER_GROUP_SYNTHESIS = "cg-worker-synthesis"
MAX_STREAM_LEN = 10_000
MAX_DELIVERY_ATTEMPTS = 3


class StreamEnvelope(BaseModel):
    """Cross-language Redis Stream envelope aligned with contracts/redis-streams.md (v0.2)."""

    event_id: str
    event_type: str
    schema_version: str = "0.2"
    occurred_at: str
    trace_id: str
    producer: str = "worker-py"
    payload: str

    @classmethod
    def create(
        cls,
        event_type: str,
        payload: Mapping[str, Any] | str,
        *,
        producer: str = "worker-py",
        trace_id: str | None = None,
        event_id: str | None = None,
    ) -> StreamEnvelope:
        payload_str = (
            payload
            if isinstance(payload, str)
            else json.dumps(dict(payload), ensure_ascii=False, separators=(",", ":"))
        )
        return cls(
            event_id=event_id or f"evt_msg_{uuid.uuid4().hex[:14]}",
            event_type=event_type,
            schema_version="0.2",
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
        """Decode raw Redis hash fields (str or bytes) into a validated StreamEnvelope."""
        decoded: dict[str, str] = {}
        for k, v in fields.items():
            key = k.decode("utf-8") if isinstance(k, bytes) else str(k)
            val = v.decode("utf-8") if isinstance(v, bytes) else str(v)
            decoded[key] = val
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
                STREAM_SUMMARY_REQUESTS,
                group,
                consumer_name,
                min_idle_time=min_idle_ms,
                start_id="0-0",
                count=count,
            )
            claimed_msgs = claimed[1] if isinstance(claimed, (list, tuple)) and len(claimed) > 1 else []
            for entry_id, fields in claimed_msgs:
                entries.append((_decode_entry_id(entry_id), fields))
        except Exception:
            pass

    if len(entries) < count:
        resp = redis_client.xreadgroup(
            group,
            consumer_name,
            {STREAM_SUMMARY_REQUESTS: ">"},
            count=count - len(entries),
            block=block_ms,
        )
        for _stream_name, msgs in resp or []:
            for entry_id, fields in msgs:
                entries.append((_decode_entry_id(entry_id), fields))

    return entries


def _record_failure_attempts(redis_client: Any, entry_id: str) -> int:
    retry_hash = f"pulse:retry:{STREAM_SUMMARY_REQUESTS}"
    attempts = int(redis_client.hincrby(retry_hash, entry_id, 1))
    if hasattr(redis_client, "xpending_range"):
        try:
            pending = redis_client.xpending_range(
                STREAM_SUMMARY_REQUESTS,
                CONSUMER_GROUP_SYNTHESIS,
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

    redis_client = stores.redis
    _ensure_consumer_group(redis_client, STREAM_SUMMARY_REQUESTS, CONSUMER_GROUP_SYNTHESIS)

    stats = ConsumeStats()
    iteration = 0
    while max_iterations is None or iteration < max_iterations:
        iteration += 1
        entries = _read_pending_and_new(
            redis_client,
            group=CONSUMER_GROUP_SYNTHESIS,
            consumer_name=consumer_name,
            count=count,
            block_ms=block_ms,
            min_idle_ms=min_idle_ms,
        )
        if not entries:
            continue

        for entry_id, raw_fields in entries:
            stats.processed += 1
            try:
                envelope = StreamEnvelope.from_redis_fields(raw_fields)
                payload = envelope.payload_dict()
                cluster_id = str(payload["cluster_id"])
                summarize_cluster(stores, llm, cluster_id, trace_id=envelope.trace_id)
                redis_client.xack(
                    STREAM_SUMMARY_REQUESTS,
                    CONSUMER_GROUP_SYNTHESIS,
                    entry_id,
                )
                if hasattr(redis_client, "hdel"):
                    redis_client.hdel(f"pulse:retry:{STREAM_SUMMARY_REQUESTS}", entry_id)
                stats.acked += 1
            except Exception as exc:
                attempts = _record_failure_attempts(redis_client, entry_id)
                if attempts >= MAX_DELIVERY_ATTEMPTS:
                    decoded_raw = {
                        (k.decode("utf-8") if isinstance(k, bytes) else str(k)): (
                            v.decode("utf-8") if isinstance(v, bytes) else str(v)
                        )
                        for k, v in raw_fields.items()
                    }
                    dlq_envelope = StreamEnvelope.create(
                        event_type="dlq.dead_letter",
                        payload={
                            "origin_stream": STREAM_SUMMARY_REQUESTS,
                            "origin_entry_id": entry_id,
                            "error": f"{type(exc).__name__}: {exc}",
                            "attempts": attempts,
                            "raw_envelope": decoded_raw,
                        },
                        producer="worker-py",
                        trace_id=decoded_raw.get("trace_id") or f"tr_{uuid.uuid4().hex[:12]}",
                    )
                    publish_event(redis_client, STREAM_DLQ, dlq_envelope)
                    redis_client.xack(
                        STREAM_SUMMARY_REQUESTS,
                        CONSUMER_GROUP_SYNTHESIS,
                        entry_id,
                    )
                    if hasattr(redis_client, "hdel"):
                        redis_client.hdel(f"pulse:retry:{STREAM_SUMMARY_REQUESTS}", entry_id)
                    stats.dlq_routed += 1
                else:
                    stats.retried += 1

    return stats

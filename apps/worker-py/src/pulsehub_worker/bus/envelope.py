"""Redis Streams envelope, payload models, constants, ID helpers, and XADD publisher."""

from __future__ import annotations

import json
import uuid
from collections.abc import Mapping
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, ConfigDict, Field, field_validator

CURRENT_SCHEMA_VERSION = "1.0"
ALLOWED_SCHEMA_VERSIONS: frozenset[str] = frozenset({"0.2", "0.3", "0.5", "1.0"})
MAX_STREAM_LEN = 10_000
MAX_DELIVERY_ATTEMPTS = 3


def generate_event_id() -> str:
    """Generate a unified stream message event_id (evt_msg_ + 16 hex chars)."""
    return f"evt_msg_{uuid.uuid4().hex[:16]}"


def generate_trace_id() -> str:
    """Generate a unified cross-language trace_id (tr_ + 16 hex chars)."""
    return f"tr_{uuid.uuid4().hex[:16]}"


def _serialize_payload_value(value: Any) -> str:
    if isinstance(value, Mapping):
        return json.dumps(dict(value), ensure_ascii=False, separators=(",", ":"))
    if isinstance(value, bytes):
        return value.decode("utf-8")
    return str(value)


class StreamEnvelope(BaseModel):
    """Cross-language Redis Stream envelope aligned with contracts/redis-streams.md (v1.0)."""

    event_id: str
    event_type: str
    schema_version: str = CURRENT_SCHEMA_VERSION
    occurred_at: str
    trace_id: str
    producer: str = "worker-py"
    payload: str

    @field_validator("schema_version", mode="before")
    @classmethod
    def _validate_schema_version(cls, value: Any) -> str:
        version = value.decode("utf-8") if isinstance(value, bytes) else str(value).strip()
        if version not in ALLOWED_SCHEMA_VERSIONS:
            raise ValueError(
                f"Unsupported schema_version '{version}'; expected one of {sorted(ALLOWED_SCHEMA_VERSIONS)}"
            )
        return version

    @field_validator("payload", mode="before")
    @classmethod
    def _coerce_payload_json(cls, value: Any) -> str:
        return _serialize_payload_value(value)

    @classmethod
    def create(
        cls,
        event_type: str,
        payload: Mapping[str, Any] | str,
        *,
        producer: str = "worker-py",
        trace_id: str | None = None,
        event_id: str | None = None,
        schema_version: str = CURRENT_SCHEMA_VERSION,
    ) -> StreamEnvelope:
        return cls(
            event_id=event_id or generate_event_id(),
            event_type=event_type,
            schema_version=schema_version,
            occurred_at=datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            trace_id=trace_id or generate_trace_id(),
            producer=producer,
            payload=payload,  # validated & serialized by _coerce_payload_json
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
            if key == "payload" and isinstance(v, Mapping):
                decoded[key] = v
            elif isinstance(v, bytes):
                decoded[key] = v.decode("utf-8")
            elif isinstance(v, Mapping):
                decoded[key] = _serialize_payload_value(v)
            else:
                decoded[key] = str(v)
        return cls.model_validate(decoded)


class SummaryRequestPayload(BaseModel):
    """Validated payload for pulse:summary_requests (summary.requested)."""

    model_config = ConfigDict(extra="ignore")

    cluster_id: str
    channel_key: str | None = None
    priority: str = "normal"
    trigger: str = "manual_request"

    @field_validator("cluster_id")
    @classmethod
    def _non_empty_cluster_id(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("summary.requested requires a non-empty cluster_id")
        return cleaned


class RadarSyncPayload(BaseModel):
    """Validated payload for pulse:radar_sync (radar.upserted / radar.deleted)."""

    model_config = ConfigDict(extra="ignore")

    radar_id: str
    user_id: str | None = None
    name: str | None = None
    semantic_query: str | None = None
    keywords: list[str] = Field(default_factory=list)
    entities: list[str] = Field(default_factory=list)
    exclude_keywords: list[str] = Field(default_factory=list)
    include_sources: list[str] = Field(default_factory=list)
    exclude_sources: list[str] = Field(default_factory=list)
    channel_keys: list[str] = Field(default_factory=list)
    min_match_score: float | None = None
    enabled: bool = True

    @field_validator("radar_id")
    @classmethod
    def _non_empty_radar_id(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("radar_sync requires a non-empty radar_id")
        return cleaned


class OpsCommandPayload(BaseModel):
    """Validated payload for pulse:ops_commands entries."""

    model_config = ConfigDict(extra="ignore")

    command_id: str | None = None
    source_id: str | None = None
    days: int | None = None
    limit: int | None = None
    cluster_id: str | None = None
    reason: str | None = None
    operator_id: str | None = None


class ConsumeStats(BaseModel):
    """Execution stats for stream consumer loops."""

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

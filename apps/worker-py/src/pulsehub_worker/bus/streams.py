"""Domain Redis Streams consumers and backward-compatible bus facade."""

from __future__ import annotations

import logging
import threading
import time
from collections.abc import Callable
from typing import Any

from pulsehub_worker.bus.consumer import (
    _decode_entry_id,
    _ensure_consumer_group,
    _poll_stream_once,
    _read_pending_and_new,
    _record_failure_attempts,
    consume_stream,
    write_worker_heartbeat,
)
from pulsehub_worker.bus.envelope import (
    ALLOWED_SCHEMA_VERSIONS,
    CURRENT_SCHEMA_VERSION,
    MAX_DELIVERY_ATTEMPTS,
    MAX_STREAM_LEN,
    ConsumeStats,
    OpsCommandPayload,
    RadarSyncPayload,
    StreamEnvelope,
    SummaryRequestPayload,
    _serialize_payload_value,
    generate_event_id,
    generate_trace_id,
    publish_event,
)
from pulsehub_worker.bus.keys import (
    AI_RPC_REPLY_KEY_PREFIX,
    AI_RPC_REPLY_TTL_SECONDS,
    CONSUMER_GROUP_AI,
    CONSUMER_GROUP_OPS,
    CONSUMER_GROUP_RADARS,
    CONSUMER_GROUP_REPORTS,
    CONSUMER_GROUP_SYNTHESIS,
    GROUP_AI_REQUESTS,
    RETRY_HASH_PREFIX,
    RETRY_HASH_TTL_SECONDS,
    STREAM_AI_REQUESTS,
    STREAM_DLQ,
    STREAM_OPS_COMMANDS,
    STREAM_RADAR_MATCHES,
    STREAM_RADAR_SYNC,
    STREAM_REPORT_REQUESTS,
    STREAM_SUMMARY_COMPLETED,
    STREAM_SUMMARY_REQUESTS,
    WORKER_HEARTBEAT_KEY_PREFIX,
    WORKER_HEARTBEAT_TTL_SECONDS,
)
from pulsehub_worker.bus.rpc import (
    consume_ai_requests_forever,
    consume_ai_requests_once,
    handle_ai_request,
)

logger = logging.getLogger(__name__)


def _make_summary_handler(
    stores: Any,
    llm: Any,
    *,
    embedder: Any = None,
) -> Callable[[StreamEnvelope], None]:
    from pulsehub_worker.ai.summarizer import summarize_cluster
    from pulsehub_worker.pipeline.radar_matcher import match_event_against_radars

    def _handle(envelope: StreamEnvelope) -> None:
        req = SummaryRequestPayload.model_validate(envelope.payload_dict())
        outcome = summarize_cluster(stores, llm, req.cluster_id, trace_id=envelope.trace_id)
        if outcome.status == "ready" and outcome.safety_status == "passed":
            try:
                match_event_against_radars(
                    stores,
                    req.cluster_id,
                    embedder=embedder,
                    trace_id=envelope.trace_id,
                )
            except Exception as exc:
                logger.warning(
                    "radar matching failed after stream summary for %s: %s",
                    req.cluster_id,
                    exc,
                )

    return _handle


def consume_summary_requests(
    stores: Any,
    llm: Any,
    *,
    embedder: Any = None,
    consumer_name: str = "worker-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = 60_000,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Consume pulse:summary_requests via Consumer Group, XACK on success, DLQ after 3 failures."""
    return consume_stream(
        stores.redis,
        STREAM_SUMMARY_REQUESTS,
        CONSUMER_GROUP_SYNTHESIS,
        _make_summary_handler(stores, llm, embedder=embedder),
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


def _make_report_handler(
    stores: Any,
    llm: Any,
) -> Callable[[StreamEnvelope], None]:
    from pulsehub_worker.ai.report_engine import IntelReportRequest, process_async_intel_report

    def _handle(envelope: StreamEnvelope) -> None:
        if envelope.event_type != "report.generate":
            logger.warning(
                "Ignoring unexpected event_type=%s on %s",
                envelope.event_type,
                STREAM_REPORT_REQUESTS,
            )
            return
        req = IntelReportRequest.model_validate(envelope.payload_dict())
        process_async_intel_report(stores, req, llm=llm)

    return _handle


REPORT_STREAM_MIN_IDLE_MS = 240_000


def consume_report_requests(
    stores: Any,
    llm: Any = None,
    *,
    consumer_name: str = "worker-reports-1",
    count: int = 10,
    block_ms: int = 1000,
    min_idle_ms: int = REPORT_STREAM_MIN_IDLE_MS,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Consume pulse:report_requests via Consumer Group, XACK on success, DLQ after 3 failures."""
    return consume_stream(
        stores.redis,
        STREAM_REPORT_REQUESTS,
        CONSUMER_GROUP_REPORTS,
        _make_report_handler(stores, llm),
        consumer_name=consumer_name,
        count=count,
        block_ms=block_ms,
        min_idle_ms=min_idle_ms,
        max_iterations=max_iterations,
    )


def consume_report_requests_forever(
    stores: Any,
    llm: Any = None,
    *,
    stop_event: threading.Event | None = None,
    consumer_name: str = "worker-reports-1",
    count: int = 10,
    block_ms: int = 500,
    min_idle_ms: int = REPORT_STREAM_MIN_IDLE_MS,
    max_iterations: int | None = None,
) -> ConsumeStats:
    """Dedicated consumer loop for pulse:report_requests (runs in its own daemon thread)."""
    handler = _make_report_handler(stores, llm)
    stats = ConsumeStats()
    group_ready = False
    iteration = 0
    last_heartbeat_mono: float | None = None
    heartbeat_interval_seconds = 30.0
    while (stop_event is None or not stop_event.is_set()) and (
        max_iterations is None or iteration < max_iterations
    ):
        iteration += 1
        try:
            if not group_ready:
                _ensure_consumer_group(stores.redis, STREAM_REPORT_REQUESTS, CONSUMER_GROUP_REPORTS)
                group_ready = True
            now_mono = time.monotonic()
            if (
                last_heartbeat_mono is None
                or (now_mono - last_heartbeat_mono) >= heartbeat_interval_seconds
            ):
                write_worker_heartbeat(stores.redis, "reports", consumer_name=consumer_name)
                last_heartbeat_mono = now_mono
            _poll_stream_once(
                stores.redis,
                STREAM_REPORT_REQUESTS,
                CONSUMER_GROUP_REPORTS,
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
            logger.warning("Report requests consumer loop error: %s", exc)
            if stop_event is not None:
                stop_event.wait(timeout=0.5)
            else:
                time.sleep(0.5)
    return stats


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
    """Single-process alternating poller for summary_requests, radar_sync, and optional ops_commands.

    Long-running pulse:report_requests is intentionally isolated in `consume_report_requests_forever`
    so report generation never blocks short streams or expires the 90s `consumer` heartbeat.
    """
    from pulsehub_worker.pipeline.radar_matcher import sync_radar_rule

    redis_client = stores.redis
    groups_ready = {
        STREAM_SUMMARY_REQUESTS: False,
        STREAM_RADAR_SYNC: False,
    }
    if ops_handler is not None:
        groups_ready[STREAM_OPS_COMMANDS] = False

    def _ensure_all_groups() -> None:
        if not groups_ready[STREAM_SUMMARY_REQUESTS]:
            _ensure_consumer_group(redis_client, STREAM_SUMMARY_REQUESTS, CONSUMER_GROUP_SYNTHESIS)
            groups_ready[STREAM_SUMMARY_REQUESTS] = True
        if not groups_ready[STREAM_RADAR_SYNC]:
            _ensure_consumer_group(redis_client, STREAM_RADAR_SYNC, CONSUMER_GROUP_RADARS)
            groups_ready[STREAM_RADAR_SYNC] = True
        if ops_handler is not None and not groups_ready[STREAM_OPS_COMMANDS]:
            _ensure_consumer_group(redis_client, STREAM_OPS_COMMANDS, CONSUMER_GROUP_OPS)
            groups_ready[STREAM_OPS_COMMANDS] = True

    handle_summary = _make_summary_handler(stores, llm, embedder=embedder)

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
        try:
            _ensure_all_groups()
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
                handle_summary,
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
        except Exception as exc:
            if "NOGROUP" in str(exc):
                for key in list(groups_ready.keys()):
                    groups_ready[key] = False
            logger.warning("Worker streams consumer loop error: %s", exc)
            if max_iterations is None or iteration < max_iterations:
                time.sleep(0.5)

    results = {
        "summary_requests": summary_stats,
        "radar_sync": radar_stats,
    }
    if ops_handler is not None:
        results["ops_commands"] = ops_stats
    return results


__all__ = [
    "AI_RPC_REPLY_KEY_PREFIX",
    "AI_RPC_REPLY_TTL_SECONDS",
    "ALLOWED_SCHEMA_VERSIONS",
    "CONSUMER_GROUP_AI",
    "CONSUMER_GROUP_OPS",
    "CONSUMER_GROUP_RADARS",
    "CONSUMER_GROUP_REPORTS",
    "CONSUMER_GROUP_SYNTHESIS",
    "CURRENT_SCHEMA_VERSION",
    "ConsumeStats",
    "GROUP_AI_REQUESTS",
    "MAX_DELIVERY_ATTEMPTS",
    "MAX_STREAM_LEN",
    "OpsCommandPayload",
    "RETRY_HASH_PREFIX",
    "RETRY_HASH_TTL_SECONDS",
    "RadarSyncPayload",
    "STREAM_AI_REQUESTS",
    "STREAM_DLQ",
    "STREAM_OPS_COMMANDS",
    "STREAM_RADAR_MATCHES",
    "STREAM_RADAR_SYNC",
    "STREAM_REPORT_REQUESTS",
    "STREAM_SUMMARY_COMPLETED",
    "STREAM_SUMMARY_REQUESTS",
    "StreamEnvelope",
    "SummaryRequestPayload",
    "WORKER_HEARTBEAT_KEY_PREFIX",
    "WORKER_HEARTBEAT_TTL_SECONDS",
    "_decode_entry_id",
    "_ensure_consumer_group",
    "_poll_stream_once",
    "_read_pending_and_new",
    "_record_failure_attempts",
    "_serialize_payload_value",
    "consume_ai_requests_forever",
    "consume_ai_requests_once",
    "consume_ops_commands",
    "consume_radar_sync",
    "consume_report_requests",
    "consume_report_requests_forever",
    "consume_stream",
    "consume_summary_requests",
    "consume_worker_streams",
    "REPORT_STREAM_MIN_IDLE_MS",
    "generate_event_id",
    "generate_trace_id",
    "handle_ai_request",
    "publish_event",
    "write_worker_heartbeat",
]

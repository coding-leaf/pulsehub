"""Deep module handling Redis Stream operational commands from pulse:ops_commands."""

from __future__ import annotations

import logging
from typing import Any, Callable

from pulsehub_worker.ai.embedder import Embedder, build_embedder
from pulsehub_worker.ai.safety import DeepSeekLlmClient, LlmClient, apply_blocked_sink
from pulsehub_worker.bus.streams import OpsCommandPayload, StreamEnvelope
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult
from pulsehub_worker.pipeline.runner import run_pipeline_once
from pulsehub_worker.pipeline.trends import compute_and_cache_trends

logger = logging.getLogger(__name__)


def _handle_crawl_trigger(
    stores: Any,
    settings: WorkerSettings,
    envelope: StreamEnvelope,
    payload: dict[str, Any],
    *,
    fetcher: Callable[..., FetchResult] | None = None,
    embedder: Embedder | None = None,
    llm: LlmClient | None = None,
) -> dict[str, Any]:
    raw_source_id = payload.get("source_id")
    source_id = str(raw_source_id).strip() if raw_source_id is not None else None
    if source_id == "":
        source_id = None

    eff_embedder = embedder if embedder is not None else build_embedder(settings)
    eff_llm = (
        llm
        if llm is not None
        else (DeepSeekLlmClient(settings) if settings.deepseek_api_key else None)
    )

    kwargs: dict[str, Any] = {
        "trigger": "manual",
        "trace_id": envelope.trace_id,
        "only_source_id": source_id,
    }
    if fetcher is not None:
        kwargs["fetcher"] = fetcher
    if eff_embedder is not None:
        kwargs["embedder"] = eff_embedder
    if eff_llm is not None:
        kwargs["llm"] = eff_llm

    report = run_pipeline_once(stores, settings, **kwargs)
    return {
        "handled": True,
        "event_type": envelope.event_type,
        "command_id": payload.get("command_id"),
        "only_source_id": source_id,
        "run_id": getattr(report, "run_id", None),
        "status": getattr(report, "status", None),
    }


def _handle_reset_circuit(
    stores: Any,
    envelope: StreamEnvelope,
    payload: dict[str, Any],
) -> dict[str, Any]:
    raw_source_id = payload.get("source_id")
    source_id = str(raw_source_id).strip() if raw_source_id is not None else ""
    if not source_id:
        raise ValueError("source.reset_circuit requires a non-empty source_id")

    result = stores.sources.update_one(
        {"source_id": source_id},
        {
            "$set": {
                "circuit_state": "closed",
                "failure_count": 0,
                "circuit_open_until": None,
                "last_error": None,
            }
        },
    )
    return {
        "handled": True,
        "event_type": envelope.event_type,
        "command_id": payload.get("command_id"),
        "source_id": source_id,
        "modified_count": getattr(result, "modified_count", 0),
    }


def _handle_trends_refresh(
    stores: Any,
    envelope: StreamEnvelope,
    payload: dict[str, Any],
) -> dict[str, Any]:
    raw_days = payload.get("days", 7)
    days = 7 if raw_days is None else int(raw_days)
    cached = compute_and_cache_trends(stores, days=days)
    return {
        "handled": True,
        "event_type": envelope.event_type,
        "command_id": payload.get("command_id"),
        "days": max(1, min(days, 30)),
        "channels_cached": sorted(cached.keys()),
    }


def _handle_content_block_sync(
    stores: Any,
    envelope: StreamEnvelope,
    payload: dict[str, Any],
) -> dict[str, Any]:
    raw_cluster_id = payload.get("cluster_id")
    cluster_id = str(raw_cluster_id).strip() if raw_cluster_id is not None else ""
    if not cluster_id:
        raise ValueError("content.block_sync requires a non-empty cluster_id")

    raw_reason = payload.get("reason")
    reason = str(raw_reason).strip() if raw_reason is not None else ""
    if not reason:
        reason = "manual_block"

    apply_blocked_sink(stores, cluster_id, reason)
    return {
        "handled": True,
        "event_type": envelope.event_type,
        "command_id": payload.get("command_id"),
        "cluster_id": cluster_id,
        "reason": reason,
        "safety_status": "blocked",
    }


def _handle_hydrate_short_articles(
    stores: Any,
    settings: WorkerSettings,
    envelope: StreamEnvelope,
    payload: dict[str, Any],
) -> dict[str, Any]:
    from pulsehub_worker import cli as worker_cli

    raw_limit = payload.get("limit", 50)
    limit = 50 if raw_limit is None else int(raw_limit)
    limit = max(1, min(limit, 200))

    raw_source_id = payload.get("source_id")
    source_id = str(raw_source_id).strip() if raw_source_id is not None else None
    if source_id == "":
        source_id = None

    summary = worker_cli.hydrate_short_articles(
        stores,
        settings,
        limit=limit,
        source_id=source_id,
        dry_run=False,
    )
    return {
        "handled": True,
        "event_type": envelope.event_type,
        "command_id": payload.get("command_id"),
        **summary,
    }


def handle_ops_command(
    stores: Any,
    settings: WorkerSettings,
    envelope: StreamEnvelope,
    *,
    fetcher: Callable[..., FetchResult] | None = None,
    embedder: Embedder | None = None,
    llm: LlmClient | None = None,
) -> dict[str, Any]:
    """Dispatch an operational StreamEnvelope from pulse:ops_commands idempotently."""
    event_type = (envelope.event_type or "").strip()
    if event_type not in {
        "crawl.trigger",
        "source.reset_circuit",
        "trends.refresh",
        "content.block_sync",
        "content.hydrate_short_articles",
    }:
        logger.warning(
            "Ignoring unknown ops command event_type=%s event_id=%s trace_id=%s",
            envelope.event_type,
            envelope.event_id,
            envelope.trace_id,
        )
        return {
            "handled": False,
            "ignored": True,
            "event_type": envelope.event_type,
        }

    payload = envelope.payload_dict()
    OpsCommandPayload.model_validate(payload)
    if event_type == "crawl.trigger":
        return _handle_crawl_trigger(
            stores,
            settings,
            envelope,
            payload,
            fetcher=fetcher,
            embedder=embedder,
            llm=llm,
        )
    if event_type == "source.reset_circuit":
        return _handle_reset_circuit(stores, envelope, payload)
    if event_type == "content.block_sync":
        return _handle_content_block_sync(stores, envelope, payload)
    if event_type == "content.hydrate_short_articles":
        return _handle_hydrate_short_articles(stores, settings, envelope, payload)
    return _handle_trends_refresh(stores, envelope, payload)

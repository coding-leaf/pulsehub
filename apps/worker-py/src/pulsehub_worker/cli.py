"""CLI entry point for PulseHub Worker."""

from __future__ import annotations

import argparse
import json
from typing import Any, Sequence

from pulsehub_worker import __version__
from pulsehub_worker.config import WorkerSettings


def build_health_payload(settings: WorkerSettings) -> dict[str, Any]:
    """Build snake_case health status payload aligned with shared contracts."""
    return {
        "service": "pulsehub-worker",
        "status": "UP",
        "version": __version__,
        "env": settings.pulsehub_env,
        "nosql_mode": "mongodb+redis+qdrant",
        "proxy_configured": bool(settings.resolved_proxy_for_source(use_proxy=True)),
        "ai_daily_budget_usd": settings.ai_daily_budget_usd,
        "ai_daily_token_limit": settings.ai_daily_token_limit,
        "subpackages": ["connectors", "pipeline", "ai", "storage", "bus"],
    }


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pulsehub-worker",
        description="PulseHub Data & AI Compute Worker CLI",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)
    subparsers.add_parser("health", help="Print worker health status as JSON")
    subparsers.add_parser("init-db", help="Idempotently initialize Mongo/Qdrant indexes and seeds")
    subparsers.add_parser("run-once", help="Run one full ingestion, clustering, and AI cycle")
    trends_parser = subparsers.add_parser(
        "refresh-trends",
        help="Record heat snapshots and recompute zero-LLM hot trends Redis cache",
    )
    trends_parser.add_argument("--days", type=int, default=7, help="Lookback window in days (1-30)")
    consume_parser = subparsers.add_parser(
        "consume",
        help="Consume pulse:summary_requests and pulse:radar_sync streams",
    )
    consume_parser.add_argument("--consumer", default="worker-1", help="Redis consumer name")
    consume_parser.add_argument(
        "--max-iterations",
        type=int,
        default=None,
        help="Optional iteration cap before exiting",
    )
    consume_parser.add_argument(
        "--once",
        action="store_true",
        help="Poll both streams once without blocking and exit",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    settings = WorkerSettings()

    if args.command == "health":
        print(json.dumps(build_health_payload(settings), ensure_ascii=False))
        return 0

    from pulsehub_worker.storage.stores import StorageContext

    stores = StorageContext.from_settings(settings)

    if args.command == "init-db":
        summary = stores.ensure_indexes_and_seeds()
        print(json.dumps(summary, ensure_ascii=False))
        return 0

    if args.command == "refresh-trends":
        from pulsehub_worker.pipeline.trends import (
            compute_and_cache_trends,
            record_heat_snapshots,
        )

        recorded = record_heat_snapshots(stores)
        cached = compute_and_cache_trends(stores, days=args.days)
        summary = {
            "snapshots_recorded": recorded,
            "channels_cached": sorted(cached.keys()),
            "days": max(1, min(int(args.days), 30)),
        }
        print(json.dumps(summary, ensure_ascii=False))
        return 0

    from pulsehub_worker.ai.safety import DeepSeekLlmClient
    from pulsehub_worker.bus.streams import consume_worker_streams
    from pulsehub_worker.pipeline.clustering import SiliconFlowEmbedder
    from pulsehub_worker.pipeline.runner import run_once

    if args.command == "run-once":
        embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        llm = DeepSeekLlmClient(settings) if settings.deepseek_api_key else None
        report = run_once(
            stores,
            settings,
            trigger="cli",
            embedder=embedder,
            llm=llm,
        )
        print(report.model_dump_json())
        return 0

    if args.command == "consume":
        embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        llm = DeepSeekLlmClient(settings)
        max_iter = 1 if args.once else args.max_iterations
        block_ms = 0 if args.once else 500
        stats = consume_worker_streams(
            stores,
            llm,
            embedder=embedder,
            consumer_name=args.consumer,
            block_ms=block_ms,
            max_iterations=max_iter,
        )
        payload = {k: v.model_dump() for k, v in stats.items()}
        print(json.dumps(payload, ensure_ascii=False))
        return 0

    return 1


if __name__ == "__main__":
    raise SystemExit(main())

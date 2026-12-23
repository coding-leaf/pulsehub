"""CLI entry point for PulseHub Worker."""

from __future__ import annotations

import argparse
import json
import logging
import signal
import sys
import threading
import time
from typing import Any, Sequence

from pulsehub_worker import __version__
from pulsehub_worker.bus.streams import write_worker_heartbeat
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.hydration import hydrate_short_articles
from pulsehub_worker.pipeline.pruning import prune_stale_data

logger = logging.getLogger(__name__)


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


def probe_dependencies(stores: Any) -> dict[str, str]:
    """Probe live MongoDB, Redis, and Qdrant connectivity for health --deep."""
    mongo_status = "DOWN"
    try:
        mongo_db = getattr(stores, "mongo_db", None)
        if mongo_db is not None:
            client = getattr(mongo_db, "client", None)
            if client is not None and hasattr(client, "admin"):
                client.admin.command("ping")
                mongo_status = "UP"
            elif hasattr(mongo_db, "admin"):
                mongo_db.admin.command("ping")
                mongo_status = "UP"
            elif hasattr(mongo_db, "command"):
                mongo_db.command("ping")
                mongo_status = "UP"
    except Exception as exc:
        logger.warning("Deep health MongoDB probe failed: %s", exc)

    redis_status = "DOWN"
    try:
        redis_client = getattr(stores, "redis", None)
        if redis_client is not None and hasattr(redis_client, "ping") and bool(redis_client.ping()):
            redis_status = "UP"
    except Exception as exc:
        logger.warning("Deep health Redis probe failed: %s", exc)

    qdrant_status = "DOWN"
    try:
        qdrant_client = getattr(stores, "qdrant", None)
        if qdrant_client is not None and hasattr(qdrant_client, "get_collections"):
            qdrant_client.get_collections()
            qdrant_status = "UP"
    except Exception as exc:
        logger.warning("Deep health Qdrant probe failed: %s", exc)

    return {
        "mongo": mongo_status,
        "redis": redis_status,
        "qdrant": qdrant_status,
    }


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pulsehub-worker",
        description="PulseHub Data & AI Compute Worker CLI",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)
    health_parser = subparsers.add_parser("health", help="Print worker health status as JSON")
    health_parser.add_argument(
        "--deep",
        action="store_true",
        help="Probe live MongoDB, Redis, and Qdrant dependencies",
    )
    subparsers.add_parser("init-db", help="Idempotently initialize Mongo/Qdrant indexes and seeds")
    subparsers.add_parser("run-once", help="Run one full ingestion, clustering, and AI cycle")
    trends_parser = subparsers.add_parser(
        "refresh-trends",
        help="Record heat snapshots and recompute zero-LLM hot trends Redis cache",
    )
    trends_parser.add_argument("--days", type=int, default=7, help="Lookback window in days (1-30)")
    consume_parser = subparsers.add_parser(
        "consume",
        help="Consume pulse:summary_requests, pulse:radar_sync, and pulse:ops_commands streams",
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
        help="Poll all worker streams once without blocking and exit",
    )
    scheduler_parser = subparsers.add_parser(
        "run-scheduler",
        help="Run periodic ingestion, clustering, AI screening, and trends refresh loop",
    )
    scheduler_parser.add_argument(
        "--interval",
        type=float,
        default=None,
        help="Polling interval in seconds (defaults to WORKER_POLL_INTERVAL_SECONDS)",
    )
    scheduler_parser.add_argument(
        "--max-runs",
        type=int,
        default=None,
        help="Optional run cap before exiting (useful for offline tests)",
    )
    hydrate_parser = subparsers.add_parser(
        "hydrate-short-articles",
        help="Backfill short-body raw_articles by safely hydrating full article HTML",
    )
    hydrate_parser.add_argument(
        "--limit",
        type=int,
        default=50,
        help="Maximum number of short-body articles to process (default: 50)",
    )
    hydrate_parser.add_argument(
        "--source-id",
        default=None,
        help="Optional source_id filter",
    )
    hydrate_parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Fetch and evaluate candidates without writing updates to MongoDB",
    )
    prune_parser = subparsers.add_parser(
        "prune-stale",
        help="Prune cold events, clusters, raw articles, and Qdrant vectors older than --days",
    )
    prune_parser.add_argument(
        "--days",
        type=int,
        default=90,
        help="Retention threshold in days (minimum: 7, default: 90)",
    )
    prune_parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Report prune counts without deleting from MongoDB or Qdrant",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    settings = WorkerSettings()

    if args.command == "health":
        payload = build_health_payload(settings)
        if not args.deep:
            print(json.dumps(payload, ensure_ascii=False))
            return 0
        from pulsehub_worker.storage.stores import StorageContext

        try:
            deep_stores = StorageContext.from_settings(settings)
            deps = probe_dependencies(deep_stores)
        except Exception as exc:
            logger.warning("Deep health StorageContext initialization failed: %s", exc)
            deps = {"mongo": "DOWN", "redis": "DOWN", "qdrant": "DOWN"}
        payload["dependencies"] = deps
        all_up = all(status == "UP" for status in deps.values())
        payload["status"] = "UP" if all_up else "DEGRADED"
        print(json.dumps(payload, ensure_ascii=False))
        return 0 if all_up else 1

    if args.command == "prune-stale" and int(args.days) < 7:
        print(
            json.dumps(
                {
                    "command": "prune-stale",
                    "error": "prune-stale requires --days >= 7",
                    "days": int(args.days),
                },
                ensure_ascii=False,
            ),
            file=sys.stderr,
        )
        return 2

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

    if args.command == "hydrate-short-articles":
        summary = hydrate_short_articles(
            stores,
            settings,
            limit=args.limit,
            source_id=args.source_id,
            dry_run=args.dry_run,
        )
        print(json.dumps(summary, ensure_ascii=False))
        return 0

    if args.command == "prune-stale":
        summary = prune_stale_data(
            stores,
            days=args.days,
            dry_run=args.dry_run,
        )
        print(json.dumps(summary, ensure_ascii=False))
        return 0

    from pulsehub_worker.ai import safety as safety_mod
    from pulsehub_worker.bus.streams import (
        consume_ai_requests_forever,
        consume_ai_requests_once,
        consume_report_requests_forever,
        consume_worker_streams,
    )
    from pulsehub_worker.pipeline import clustering as clustering_mod
    from pulsehub_worker.pipeline.ops_handler import handle_ops_command
    from pulsehub_worker.pipeline.runner import run_pipeline_once

    if args.command == "run-once":
        embedder = (
            clustering_mod.SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        )
        llm = safety_mod.DeepSeekLlmClient(settings) if settings.deepseek_api_key else None
        report = run_pipeline_once(
            stores,
            settings,
            trigger="cli",
            embedder=embedder,
            llm=llm,
        )
        print(report.model_dump_json())
        return 0

    if args.command == "consume":
        embedder = (
            clustering_mod.SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        )
        llm = safety_mod.DeepSeekLlmClient(settings)
        ops_llm = llm if settings.deepseek_api_key else None
        max_iter = 1 if args.once else args.max_iterations
        block_ms = 0 if args.once else 500

        ai_stores = StorageContext.from_settings(settings)
        ai_llm = safety_mod.DeepSeekLlmClient(settings)
        ai_embedder = (
            clustering_mod.SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        )
        report_stores = StorageContext.from_settings(settings)
        report_llm = safety_mod.DeepSeekLlmClient(settings)

        if args.once:
            consume_ai_requests_once(
                ai_stores,
                ai_llm,
                embedder=ai_embedder,
                consumer_name=f"{args.consumer}-ai",
                block_ms=0,
            )
            consume_report_requests_forever(
                report_stores,
                report_llm,
                consumer_name=f"{args.consumer}-reports",
                block_ms=0,
                max_iterations=1,
            )
            stats = consume_worker_streams(
                stores,
                llm,
                embedder=embedder,
                ops_handler=lambda envelope: handle_ops_command(
                    stores,
                    settings,
                    envelope,
                    embedder=embedder,
                    llm=ops_llm,
                ),
                consumer_name=args.consumer,
                block_ms=block_ms,
                max_iterations=max_iter,
            )
        else:
            stop_event = threading.Event()
            ai_thread = threading.Thread(
                target=consume_ai_requests_forever,
                args=(ai_stores, ai_llm),
                kwargs={
                    "embedder": ai_embedder,
                    "stop_event": stop_event,
                    "consumer_name": f"{args.consumer}-ai",
                    "block_ms": block_ms,
                    "max_iterations": max_iter,
                },
                name="pulse-ai-requests-consumer",
                daemon=True,
            )
            report_thread = threading.Thread(
                target=consume_report_requests_forever,
                args=(report_stores, report_llm),
                kwargs={
                    "stop_event": stop_event,
                    "consumer_name": f"{args.consumer}-reports",
                    "block_ms": block_ms,
                    "max_iterations": max_iter,
                },
                name="pulse-report-requests-consumer",
                daemon=True,
            )
            ai_thread.start()
            report_thread.start()
            try:
                stats = consume_worker_streams(
                    stores,
                    llm,
                    embedder=embedder,
                    ops_handler=lambda envelope: handle_ops_command(
                        stores,
                        settings,
                        envelope,
                        embedder=embedder,
                        llm=ops_llm,
                    ),
                    consumer_name=args.consumer,
                    block_ms=block_ms,
                    max_iterations=max_iter,
                )
            finally:
                if max_iter is None:
                    stop_event.set()
                ai_thread.join(timeout=5.0)
                report_thread.join(timeout=5.0)
                stop_event.set()

        payload = {k: v.model_dump() for k, v in stats.items()}
        print(json.dumps(payload, ensure_ascii=False))
        return 0

    if args.command == "run-scheduler":
        return _run_scheduler_loop(
            stores,
            settings,
            interval_seconds=args.interval,
            max_runs=args.max_runs,
        )

    return 1


def _run_scheduler_loop(
    stores: Any,
    settings: WorkerSettings,
    *,
    interval_seconds: float | None = None,
    max_runs: int | None = None,
) -> int:
    """Initialize indexes/seeds once, then run scheduled pipeline cycles until stopped."""
    from pulsehub_worker.ai import safety as safety_mod
    from pulsehub_worker.pipeline import clustering as clustering_mod
    from pulsehub_worker.pipeline.runner import run_pipeline_once

    stores.ensure_indexes_and_seeds()
    eff_interval = (
        max(0.0, float(interval_seconds))
        if interval_seconds is not None
        else max(0.0, float(settings.worker_poll_interval_seconds))
    )
    embedder = (
        clustering_mod.SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
    )
    llm = safety_mod.DeepSeekLlmClient(settings) if settings.deepseek_api_key else None

    stop_event = threading.Event()
    previous_handlers: dict[int, Any] = {}
    if threading.current_thread() is threading.main_thread():

        def _request_stop(_signum: int, _frame: Any) -> None:
            stop_event.set()

        for sig_name in ("SIGINT", "SIGTERM"):
            sig = getattr(signal, sig_name, None)
            if sig is not None:
                previous_handlers[sig] = signal.signal(sig, _request_stop)

    runs = 0
    failures = 0
    write_worker_heartbeat(stores.redis, "scheduler", consumer_name="scheduler")
    try:
        while not stop_event.is_set():
            if max_runs is not None and runs >= max_runs:
                break
            runs += 1
            write_worker_heartbeat(stores.redis, "scheduler", consumer_name="scheduler")
            try:
                report = run_pipeline_once(
                    stores,
                    settings,
                    trigger="scheduled",
                    embedder=embedder,
                    llm=llm,
                )
                logger.info(
                    "scheduled run completed run_id=%s status=%s fetched=%s new=%s",
                    report.run_id,
                    report.status,
                    report.articles_fetched,
                    report.articles_new,
                )
            except Exception as exc:
                failures += 1
                logger.exception("scheduled run failed on iteration %s: %s", runs, exc)

            write_worker_heartbeat(stores.redis, "scheduler", consumer_name="scheduler")
            if max_runs is not None and runs >= max_runs:
                break
            if eff_interval > 0:
                deadline = time.monotonic() + eff_interval
                while not stop_event.is_set():
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        break
                    if stop_event.wait(timeout=min(remaining, 30.0)):
                        break
                    write_worker_heartbeat(stores.redis, "scheduler", consumer_name="scheduler")
    finally:
        for sig, prev in previous_handlers.items():
            signal.signal(sig, prev)

    print(
        json.dumps(
            {
                "command": "run-scheduler",
                "runs": runs,
                "failures": failures,
                "interval_seconds": eff_interval,
            },
            ensure_ascii=False,
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

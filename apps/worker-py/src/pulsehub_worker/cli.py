"""CLI entry point for PulseHub Worker."""

from __future__ import annotations

import argparse
import json
import logging
import signal
import threading
from typing import Any, Sequence

from pulsehub_worker import __version__
from pulsehub_worker.config import WorkerSettings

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

    from pulsehub_worker.ai.safety import DeepSeekLlmClient
    from pulsehub_worker.bus.streams import (
        consume_ai_requests_forever,
        consume_ai_requests_once,
        consume_worker_streams,
    )
    from pulsehub_worker.pipeline.clustering import SiliconFlowEmbedder
    from pulsehub_worker.pipeline.ops_handler import handle_ops_command
    from pulsehub_worker.pipeline.runner import run_pipeline_once

    if args.command == "run-once":
        embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        llm = DeepSeekLlmClient(settings) if settings.deepseek_api_key else None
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
        embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
        llm = DeepSeekLlmClient(settings)
        ops_llm = llm if settings.deepseek_api_key else None
        max_iter = 1 if args.once else args.max_iterations
        block_ms = 0 if args.once else 500

        ai_stores = StorageContext.from_settings(settings)
        ai_llm = DeepSeekLlmClient(settings)
        ai_embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None

        if args.once:
            consume_ai_requests_once(
                ai_stores,
                ai_llm,
                embedder=ai_embedder,
                consumer_name=f"{args.consumer}-ai",
                block_ms=0,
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
            ai_thread.start()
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
    from pulsehub_worker.ai.safety import DeepSeekLlmClient
    from pulsehub_worker.pipeline.clustering import SiliconFlowEmbedder
    from pulsehub_worker.pipeline.runner import run_pipeline_once

    stores.ensure_indexes_and_seeds()
    eff_interval = (
        max(0.0, float(interval_seconds))
        if interval_seconds is not None
        else max(0.0, float(settings.worker_poll_interval_seconds))
    )
    embedder = SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
    llm = DeepSeekLlmClient(settings) if settings.deepseek_api_key else None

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
    try:
        while not stop_event.is_set():
            if max_runs is not None and runs >= max_runs:
                break
            runs += 1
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

            if max_runs is not None and runs >= max_runs:
                break
            if eff_interval > 0:
                stop_event.wait(timeout=eff_interval)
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


def _sort_key_published_at(doc: dict[str, Any]) -> float:
    from datetime import datetime, timezone

    dt = doc.get("published_at") or doc.get("fetched_at")
    if isinstance(dt, datetime):
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.timestamp()
    return 0.0


def hydrate_short_articles(
    stores: Any,
    settings: WorkerSettings,
    *,
    limit: int = 50,
    source_id: str | None = None,
    dry_run: bool = False,
    fetcher: Any | None = None,
) -> dict[str, Any]:
    """Scan short-body raw_articles and backfill longer text via fetch_article_html_safe."""
    from pulsehub_worker.pipeline.cleaner import (
        _denoise_text,
        fetch_article_html_safe,
        needs_full_article_hydration,
    )

    fetch_fn = fetcher or fetch_article_html_safe
    source_proxy_map: dict[str, str | None] = {}
    for src in stores.sources.find({}):
        src_id = src.get("source_id")
        if src_id:
            use_proxy = bool(src.get("use_proxy", False))
            source_proxy_map[src_id] = settings.resolved_proxy_for_source(use_proxy)

    query: dict[str, Any] = {}
    eff_source_id = (source_id or "").strip() or None
    if eff_source_id is not None:
        query["source_id"] = eff_source_id

    all_docs = list(stores.raw_articles.find(query))
    candidates: list[dict[str, Any]] = []
    for doc in all_docs:
        content_clean = doc.get("content_clean") or ""
        content_len = int(doc.get("content_len") or 0)
        if (
            content_len < 100
            or "点击查看原文" in content_clean
            or "阅读原文" in content_clean
            or needs_full_article_hydration(content_clean)
        ):
            candidates.append(doc)

    candidates.sort(key=_sort_key_published_at, reverse=True)
    eff_limit = max(0, int(limit))
    selected = candidates[:eff_limit]

    updated = 0
    skipped = 0
    failed = 0
    for doc in selected:
        url = (doc.get("url") or "").strip()
        src_id = doc.get("source_id") or ""
        proxy_url = source_proxy_map.get(src_id)
        if not url:
            failed += 1
            continue

        hydrated_text, og_image = fetch_fn(url, proxy_url=proxy_url)
        if not hydrated_text:
            failed += 1
            continue

        old_clean = doc.get("content_clean") or ""
        _, denoised = _denoise_text(doc.get("title") or "", hydrated_text, src_id)
        if len(denoised) <= len(old_clean):
            skipped += 1
            continue

        set_fields: dict[str, Any] = {
            "content_clean": denoised,
            "content_len": len(denoised),
        }
        old_summary = doc.get("summary") or ""
        if not old_summary or needs_full_article_hydration(old_summary):
            set_fields["summary"] = denoised[:240]
        if not doc.get("cover_image_url") and og_image:
            set_fields["cover_image_url"] = og_image

        if not dry_run:
            stores.raw_articles.update_one(
                {"article_id": doc["article_id"]},
                {"$set": set_fields},
            )
        updated += 1

    return {
        "command": "hydrate-short-articles",
        "scanned": len(selected),
        "updated": updated,
        "skipped": skipped,
        "failed": failed,
        "dry_run": bool(dry_run),
    }


if __name__ == "__main__":
    raise SystemExit(main())

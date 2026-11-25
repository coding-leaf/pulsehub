"""Single-run pipeline orchestration writing audit records to pipeline_runs."""

from __future__ import annotations

import logging
import uuid
from datetime import datetime, timezone
from typing import Any, Callable

from pydantic import BaseModel, Field

from pulsehub_worker.ai.safety import LlmClient, screen_clusters
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, SourceConfig, fetch_source
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.pipeline.clustering import Embedder, cluster_new_articles
from pulsehub_worker.pipeline.radar_matcher import match_event_against_radars

logger = logging.getLogger(__name__)


class SourceRunStat(BaseModel):
    """Per-source execution summary recorded inside pipeline_runs."""

    source_id: str
    fetched: int = 0
    inserted: int = 0
    status: str = "succeeded"
    error: str | None = None
    duration_ms: int = 0


class PipelineRunReport(BaseModel):
    """Audit document matching contracts/mongodb-schema.md pipeline_runs."""

    run_id: str
    trigger: str
    trace_id: str
    started_at: datetime
    finished_at: datetime
    status: str
    sources_stats: list[SourceRunStat] = Field(default_factory=list)
    articles_fetched: int = 0
    articles_new: int = 0
    clusters_updated: int = 0
    stage1_passed: int = 0
    stage1_blocked: int = 0
    stage2_ready: int = 0
    error_summary: str = ""
    schema_version: str = "0.2"


def run_once(
    stores: Any,
    settings: WorkerSettings,
    *,
    trigger: str = "cli",
    fetcher: Callable[..., FetchResult] = fetch_source,
    embedder: Embedder | None = None,
    llm: LlmClient | None = None,
) -> PipelineRunReport:
    """Execute one ingestion -> clustering -> Stage-1 -> Top-N Stage-2 pipeline cycle."""
    started_at = datetime.now(timezone.utc)
    run_id = f"run_{uuid.uuid4().hex[:12]}"
    trace_id = f"tr_{uuid.uuid4().hex[:12]}"

    sources_docs = list(stores.sources.find({"enabled": True}))
    source_stats: list[SourceRunStat] = []
    total_fetched = 0
    total_new = 0
    errors: list[str] = []

    for src_doc in sources_docs:
        cfg = SourceConfig.model_validate(src_doc)
        proxy_url = settings.resolved_proxy_for_source(cfg.use_proxy)
        result = fetcher(cfg, proxy_url=proxy_url)
        fetched_count = len(result.items)
        inserted_count = 0

        if result.ok:
            for raw_item in result.items:
                cleaned = clean_article(raw_item)
                outcome = upsert_article_mongo_first(stores, cleaned)
                if outcome.inserted:
                    inserted_count += 1
            stores.sources.update_one(
                {"source_id": cfg.source_id},
                {
                    "$set": {
                        "last_fetched_at": datetime.now(timezone.utc),
                        "last_error": None,
                        "failure_count": 0,
                        "circuit_state": "closed",
                    }
                },
            )
            source_stats.append(
                SourceRunStat(
                    source_id=cfg.source_id,
                    fetched=fetched_count,
                    inserted=inserted_count,
                    status="succeeded",
                    duration_ms=result.duration_ms,
                )
            )
        else:
            errors.append(f"{cfg.source_id}: {result.error or result.skipped_reason}")
            stores.sources.update_one(
                {"source_id": cfg.source_id},
                {
                    "$set": {
                        "last_fetched_at": datetime.now(timezone.utc),
                        "last_error": result.error or result.skipped_reason,
                    },
                    "$inc": {"failure_count": 1},
                },
            )
            source_stats.append(
                SourceRunStat(
                    source_id=cfg.source_id,
                    fetched=0,
                    inserted=0,
                    status="failed",
                    error=result.error or result.skipped_reason,
                    duration_ms=result.duration_ms,
                )
            )

        total_fetched += fetched_count
        total_new += inserted_count

    clusters_updated = 0
    if embedder is not None:
        cluster_stats = cluster_new_articles(stores, embedder, settings)
        clusters_updated = cluster_stats.clusters_created + cluster_stats.clusters_updated

    stage1_passed = 0
    stage1_blocked = 0
    stage2_ready = 0
    if llm is not None:
        s1_stats = screen_clusters(stores, llm, limit=25)
        stage1_passed = s1_stats.passed
        stage1_blocked = s1_stats.blocked

        if settings.auto_summarize_top_n > 0:
            passed_clusters = list(
                stores.event_clusters.find(
                    {"safety_status": "passed", "summary_status": "pending"}
                )
            )
            passed_clusters.sort(
                key=lambda c: float(c.get("heat_score") or 0.0),
                reverse=True,
            )
            for cluster in passed_clusters[: settings.auto_summarize_top_n]:
                outcome = summarize_cluster(
                    stores,
                    llm,
                    cluster["cluster_id"],
                    trace_id=trace_id,
                )
                if outcome.status == "ready":
                    stage2_ready += 1
                    if outcome.safety_status == "passed":
                        try:
                            match_event_against_radars(
                                stores,
                                cluster["cluster_id"],
                                embedder=embedder,
                                trace_id=trace_id,
                            )
                        except Exception as exc:
                            logger.warning(
                                "radar matching failed after stage2 summary for %s: %s",
                                cluster["cluster_id"],
                                exc,
                            )

    ok_sources = sum(1 for s in source_stats if s.status == "succeeded")
    if not source_stats or ok_sources == len(source_stats):
        run_status = "succeeded"
    elif ok_sources > 0:
        run_status = "partial"
    else:
        run_status = "failed"

    finished_at = datetime.now(timezone.utc)
    report = PipelineRunReport(
        run_id=run_id,
        trigger=trigger,
        trace_id=trace_id,
        started_at=started_at,
        finished_at=finished_at,
        status=run_status,
        sources_stats=source_stats,
        articles_fetched=total_fetched,
        articles_new=total_new,
        clusters_updated=clusters_updated,
        stage1_passed=stage1_passed,
        stage1_blocked=stage1_blocked,
        stage2_ready=stage2_ready,
        error_summary="; ".join(errors)[:500],
    )
    stores.pipeline_runs.update_one(
        {"run_id": report.run_id},
        {"$set": report.model_dump(mode="python")},
        upsert=True,
    )
    return report

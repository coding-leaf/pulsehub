"""Single-run pipeline orchestration writing audit records to pipeline_runs."""

from __future__ import annotations

import logging
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, Callable

from pydantic import BaseModel, Field

from pulsehub_worker.ai.budget import check_budget_allowed
from pulsehub_worker.ai.safety import LlmClient, screen_clusters
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.bus.streams import generate_trace_id
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, SourceConfig, fetch_source
from pulsehub_worker.pipeline.cleaner import (
    _denoise_text,
    canonicalize_url,
    clean_article,
    compute_fingerprint,
    fetch_article_html_safe,
    needs_full_article_hydration,
    upsert_article_mongo_first,
)
from pulsehub_worker.pipeline.clustering import Embedder, cluster_new_articles
from pulsehub_worker.pipeline.radar_matcher import match_event_against_radars
from pulsehub_worker.pipeline.trends import compute_and_cache_trends, record_heat_snapshots
from pulsehub_worker.storage.seeds import CURRENT_MONGO_SCHEMA_VERSION
from pulsehub_worker.utils.time import ensure_utc as _ensure_utc_dt

logger = logging.getLogger(__name__)

SOURCE_CIRCUIT_FAILURE_THRESHOLD = 3
SOURCE_CIRCUIT_COOLDOWN = timedelta(minutes=30)
MAX_HYDRATIONS_PER_SOURCE = 10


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
    schema_version: str = CURRENT_MONGO_SCHEMA_VERSION


def run_once(
    stores: Any,
    settings: WorkerSettings,
    *,
    trigger: str = "cli",
    trace_id: str | None = None,
    only_source_id: str | None = None,
    fetcher: Callable[..., FetchResult] = fetch_source,
    embedder: Embedder | None = None,
    llm: LlmClient | None = None,
) -> PipelineRunReport:
    """Execute one ingestion -> clustering -> Stage-1 -> Top-N Stage-2 pipeline cycle."""
    started_at = datetime.now(timezone.utc)
    run_id = f"run_{uuid.uuid4().hex[:12]}"
    eff_trace_id = (trace_id or "").strip() or generate_trace_id()
    target_source_id = (only_source_id or "").strip() or None

    source_query: dict[str, Any] = {"enabled": True}
    if target_source_id is not None:
        source_query["source_id"] = target_source_id
    sources_docs = list(stores.sources.find(source_query))
    source_stats: list[SourceRunStat] = []
    total_fetched = 0
    total_new = 0
    errors: list[str] = []
    if target_source_id is not None and not sources_docs:
        errors.append(f"{target_source_id}: source_not_found_or_disabled")

    for src_doc in sources_docs:
        cfg = SourceConfig.model_validate(src_doc)
        now = datetime.now(timezone.utc)
        open_until = _ensure_utc_dt(src_doc.get("circuit_open_until"))
        if src_doc.get("circuit_state") == "open" and open_until is not None and open_until > now:
            errors.append(f"{cfg.source_id}: circuit_open")
            source_stats.append(
                SourceRunStat(
                    source_id=cfg.source_id,
                    fetched=0,
                    inserted=0,
                    status="circuit_open",
                    error="circuit_open",
                    duration_ms=0,
                )
            )
            continue

        proxy_url = settings.resolved_proxy_for_source(cfg.use_proxy)
        result = fetcher(cfg, proxy_url=proxy_url)
        capped_items = result.items[: cfg.effective_max_items()] if result.ok else []
        fetched_count = len(capped_items)
        inserted_count = 0

        if result.ok:
            hydrated_count = 0
            for raw_item in capped_items:
                fingerprint = compute_fingerprint(canonicalize_url(raw_item.url))
                if stores.raw_articles.find_one({"fingerprint": fingerprint}) is not None:
                    continue

                cleaned = clean_article(raw_item)
                if (
                    needs_full_article_hydration(cleaned.content_clean)
                    and hydrated_count < MAX_HYDRATIONS_PER_SOURCE
                ):
                    hydrated_count += 1
                    hydrated_text, og_image = fetch_article_html_safe(
                        raw_item.url,
                        proxy_url=proxy_url,
                    )
                    update_fields: dict[str, Any] = {}
                    if hydrated_text:
                        _, denoised_hydrated = _denoise_text(
                            cleaned.title,
                            hydrated_text,
                            cleaned.source_id,
                        )
                        if len(denoised_hydrated) > len(cleaned.content_clean):
                            update_fields["content_clean"] = denoised_hydrated
                            update_fields["content_len"] = len(denoised_hydrated)
                            if not cleaned.summary or needs_full_article_hydration(cleaned.summary):
                                update_fields["summary"] = denoised_hydrated[:240]
                    if not cleaned.cover_image_url and og_image:
                        update_fields["cover_image_url"] = og_image
                    if update_fields:
                        cleaned = cleaned.model_copy(update=update_fields)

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
                        "circuit_open_until": None,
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
            err_msg = result.error or result.skipped_reason or "fetch_failed"
            errors.append(f"{cfg.source_id}: {err_msg}")
            prev_failures = int(src_doc.get("failure_count") or 0)
            new_failures = prev_failures + 1
            fail_now = datetime.now(timezone.utc)
            fail_set: dict[str, Any] = {
                "last_fetched_at": fail_now,
                "last_error": err_msg,
                "failure_count": new_failures,
            }
            if new_failures >= SOURCE_CIRCUIT_FAILURE_THRESHOLD:
                fail_set["circuit_state"] = "open"
                fail_set["circuit_open_until"] = fail_now + SOURCE_CIRCUIT_COOLDOWN
            stores.sources.update_one(
                {"source_id": cfg.source_id},
                {"$set": fail_set},
            )
            source_stats.append(
                SourceRunStat(
                    source_id=cfg.source_id,
                    fetched=0,
                    inserted=0,
                    status="failed",
                    error=err_msg,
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

        if settings.auto_summarize_top_n > 0 and check_budget_allowed(stores, settings):
            passed_clusters = list(
                stores.event_clusters.find({"safety_status": "passed", "summary_status": "pending"})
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
                    trace_id=eff_trace_id,
                )
                if outcome.status == "ready":
                    stage2_ready += 1
                    if outcome.safety_status == "passed":
                        try:
                            if outcome.evolution_version > 1:
                                match_event_against_radars(
                                    stores,
                                    cluster["cluster_id"],
                                    embedder=embedder,
                                    trace_id=eff_trace_id,
                                    alert_type="evolution_update",
                                    evolution_version=outcome.evolution_version,
                                    alert_reason=(
                                        f"新增多源进展，事件更新至第 {outcome.evolution_version} 版"
                                    ),
                                )
                            else:
                                match_event_against_radars(
                                    stores,
                                    cluster["cluster_id"],
                                    embedder=embedder,
                                    trace_id=eff_trace_id,
                                )
                        except Exception as exc:
                            logger.warning(
                                "radar matching failed after stage2 summary for %s: %s",
                                cluster["cluster_id"],
                                exc,
                            )

        # Trigger heat_spike alerts for already-ready passed clusters jumping >= 25 and reaching >= 70.
        spike_clusters = list(
            stores.event_clusters.find(
                {
                    "safety_status": "passed",
                    "summary_status": "ready",
                    "heat_spike_delta": {"$gte": 25.0},
                    "heat_score": {"$gte": 70.0},
                }
            )
        )
        for spike in spike_clusters:
            spike_cid = spike["cluster_id"]
            spike_heat = int(float(spike.get("heat_score") or 0.0))
            try:
                match_event_against_radars(
                    stores,
                    spike_cid,
                    embedder=embedder,
                    trace_id=eff_trace_id,
                    alert_type="heat_spike",
                    alert_reason=f"热度骤升至 {spike_heat}，多源密集关注",
                )
                stores.event_clusters.update_one(
                    {"cluster_id": spike_cid},
                    {"$set": {"heat_spike_delta": 0.0}},
                )
            except Exception as exc:
                logger.warning("heat_spike alert failed for %s: %s", spike_cid, exc)

    ok_sources = sum(1 for s in source_stats if s.status == "succeeded")
    if target_source_id is not None and not source_stats:
        run_status = "failed"
    elif not source_stats or ok_sources == len(source_stats):
        run_status = "succeeded"
    elif ok_sources > 0:
        run_status = "partial"
    else:
        run_status = "failed"

    finished_at = datetime.now(timezone.utc)
    try:
        record_heat_snapshots(stores, now=finished_at)
        compute_and_cache_trends(stores, days=7, now=finished_at)
    except Exception as exc:
        logger.warning("zero-LLM trends refresh failed during run_once: %s", exc)
    report = PipelineRunReport(
        run_id=run_id,
        trigger=trigger,
        trace_id=eff_trace_id,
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


run_pipeline_once = run_once

"""Stage-2 distributed-locked objective multi-source summarizer with citation audit."""

from __future__ import annotations

import logging
import uuid
from datetime import datetime
from typing import Any, Callable

from pydantic import BaseModel

from pulsehub_worker.ai.budget import check_budget_allowed, record_budget_blocked
from pulsehub_worker.ai.citations import (
    audit_summary_items,
    build_numbered_corpus,
    extract_article_published_at,
    strip_inline_citations,
)
from pulsehub_worker.ai.llm_client import LlmClient, complete_json_and_record_usage
from pulsehub_worker.ai.safety import apply_blocked_sink, has_investment_advice_signal
from pulsehub_worker.ai.sensitive_guard import (
    find_hard_block_match,
    has_hard_block_signal,
    sanitize_citations,
    sanitize_leader_names,
)
from pulsehub_worker.bus.keys import SUMMARY_LOCK_KEY_PREFIX
from pulsehub_worker.bus.streams import (
    CURRENT_SCHEMA_VERSION,
    STREAM_SUMMARY_COMPLETED,
    StreamEnvelope,
    generate_trace_id,
    publish_event,
)
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.cover_image import fetch_og_image_safe, sanitize_image_url
from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)

LOCK_TTL_MS = 120_000
MAX_ARTICLES_FOR_SUMMARY = 8

_STAGE2_SYSTEM_PROMPT = """你是 PulseHub 的资深新闻编辑与合规复核助手，负责将多源报道整理为准确、克制、可读性强的中文事件脉络。
你必须严格遵守以下规则：
1. 先执行全文合规复核：严禁辟谣或真伪裁定，严禁任何证券投顾、个股推荐、买卖评级或目标价预测；若存在政治红线、分裂、邪教、暴恐、黄赌毒等合规风险，将 safety_status 设为 "blocked"。
   - 涉及党和国家领导人正式政务、外事活动时，严禁在标题或正文中直呼领导人姓名，请统一使用中性正式称谓（如“国家领导人”“中方领导人”“国务院领导人”“有关部门”）。
2. 写作克制精炼、按信息密度自然成文（80–260 字）：
   - 素材充实时用 2–4 句讲清核心事实、背景进展、关键数据与各方表态；若素材仅为简讯，如实精炼写 1–3 句即可，绝不为了凑字数注水。
   - 严禁“凸显了”“折射出”“标志着”“体现出”“对……而言”“现实意义”“行业意义”“具有重要意义”“值得注意的是”“综上所述”等空泛评论文风。
   - 标题与正文统一使用自然流畅的简体中文（专有名词、产品/模型型号与通用缩写可保留英文，严禁在中文句子中夹杂未翻译的英文普通词汇）。
   - 禁止出现“语料”“信源”“首篇报道”“第二篇报道”“该报道”或“A1”等内部元话语；正文字段（title、summary_lead、angle、fact）不要夹杂 `[A1-S1]` 括号，引用编号仅填写在对应字段的 `cite_id` 中。
3. 结构化字段宁缺毋滥：
   - `key_metrics`：提取 0–4 项素材中明确出现的量化数据、时间节点、规模比例或官方明确结论；若无具体量化信息可直接返回空数组 `[]`，严禁编造“合作主体”“施压主体”“表态主体”等充数卡片。
   - `source_mosaic`：按媒体去重（同一媒体只保留 1 条），直接说明该媒体提供的事实增量或报道侧重。
   - `timeline`：仅输出真实推进节点（单条快讯输出 1 条即可，不要拆分凑数）；`ts` 必须使用报道中明确提及的时间或素材头部的 `published_at`（ISO-8601 UTC 格式），严禁自行编造日期。
   - 所有 `cite_id` 必须严格来自输入素材中的 `[A{i}-S{j}]` 编号，禁止编造不存在的编号。
4. 仅输出严格 JSON 对象：
{
  "safety_status": "passed|blocked",
  "safety_reason": "",
  "contains_investment_advice": false,
  "contains_stock_recommendation": false,
  "title": "清晰、客观、自然的中文事件标题",
  "summary_lead": "80-260字克制凝练的事件摘要，按素材信息量自然成文，不含空泛评论",
  "key_metrics": [{"label": "指标名", "value": "精准数值/日期/官方结论", "context": "简明背景", "cite_id": "A1-S1"}],
  "source_mosaic": [{"source_id": "...", "source_name": "...", "angle": "1句具体说明该媒体补充的事实细节或报道侧重", "cite_id": "A1-S1"}],
  "timeline": [{"ts": "ISO-8601 UTC时间（取自报道提及时间或素材头部 published_at，严禁编造）", "node_type": "首发|权威发布|跟进|补充细节", "fact": "具体进展事实描述", "cite_id": "A1-S1"}]
}"""


class SummaryOutcome(BaseModel):
    """Result of running summarize_cluster."""

    cluster_id: str
    status: str  # ready | failed | blocked | skipped_locked
    safety_status: str
    reason: str = ""
    citations_kept: int = 0
    citations_stripped: int = 0
    evolution_version: int = 1


def _select_diverse_articles(
    articles: list[dict[str, Any]],
    limit: int = MAX_ARTICLES_FOR_SUMMARY,
) -> list[dict[str, Any]]:
    """Select up to `limit` non-blocked articles maximizing source diversity first."""
    eligible = [a for a in articles if a.get("safety_status") != "blocked"]
    by_source: dict[str, list[dict[str, Any]]] = {}
    for art in eligible:
        sid = str(art.get("source_id") or "unknown")
        by_source.setdefault(sid, []).append(art)

    for bucket in by_source.values():
        bucket.sort(key=lambda a: int(a.get("content_len") or 0), reverse=True)

    selected: list[dict[str, Any]] = []
    source_keys = sorted(by_source.keys())
    while len(selected) < limit and any(by_source.values()):
        for sid in source_keys:
            bucket = by_source[sid]
            if bucket:
                selected.append(bucket.pop(0))
                if len(selected) >= limit:
                    break
    return selected


def _release_lock(redis_client: Any, lock_key: str, token: str) -> None:
    try:
        current = redis_client.get(lock_key)
        if isinstance(current, bytes):
            current = current.decode("utf-8", errors="ignore")
        if current == token:
            redis_client.delete(lock_key)
    except Exception as exc:
        logger.debug("Failed releasing summary lock key=%s: %s", lock_key, exc)


def _publish_completion(
    stores: Any,
    *,
    cluster_id: str,
    channel_key: str,
    status: str,
    safety_status: str,
    reason: str,
    trace_id: str,
) -> None:
    if getattr(stores, "redis", None) is None:
        return
    event_type = {"ready": "summary.completed", "blocked": "summary.blocked"}.get(
        status, "summary.failed"
    )
    envelope = StreamEnvelope.create(
        event_type=event_type,
        payload={
            "cluster_id": cluster_id,
            "event_id": cluster_id,
            "channel_key": channel_key,
            "status": status,
            "safety_status": safety_status,
            "reason": reason,
        },
        producer="worker-py",
        trace_id=trace_id,
        schema_version=CURRENT_SCHEMA_VERSION,
    )
    publish_event(stores.redis, STREAM_SUMMARY_COMPLETED, envelope)


def _block_and_publish(
    stores: Any,
    *,
    cluster_id: str,
    channel_key: str,
    article_ids: list[str],
    reason: str,
    trace_id: str,
    ref_now: datetime,
) -> SummaryOutcome:
    apply_blocked_sink(stores, cluster_id, reason, article_ids=article_ids, now=ref_now)
    _publish_completion(
        stores,
        cluster_id=cluster_id,
        channel_key=channel_key,
        status="blocked",
        safety_status="blocked",
        reason=reason,
        trace_id=trace_id,
    )
    return SummaryOutcome(
        cluster_id=cluster_id,
        status="blocked",
        safety_status="blocked",
        reason=reason,
    )


def _fail_and_publish(
    stores: Any,
    *,
    cluster_id: str,
    channel_key: str,
    reason: str,
    trace_id: str,
    ref_now: datetime,
) -> SummaryOutcome:
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id, "safety_status": "passed"},
        {"$set": {"summary_status": "failed", "updated_at": ref_now}},
    )
    _publish_completion(
        stores,
        cluster_id=cluster_id,
        channel_key=channel_key,
        status="failed",
        safety_status="passed",
        reason=reason,
        trace_id=trace_id,
    )
    return SummaryOutcome(
        cluster_id=cluster_id,
        status="failed",
        safety_status="passed",
        reason=reason,
    )


def _resolve_cover_image(
    cluster: dict[str, Any],
    selected: list[dict[str, Any]],
    settings: WorkerSettings,
    og_fetcher: Callable[[str], str | None] | None,
) -> str | None:
    cover = sanitize_image_url(cluster.get("cover_image_url"))
    if not cover:
        for art in selected:
            cover = sanitize_image_url(
                art.get("cover_image_url"),
                base_url=str(art.get("canonical_url") or art.get("url") or ""),
            )
            if cover:
                break
    if not cover and (og_fetcher is not None or settings.og_fallback_enabled):
        first_url = str(selected[0].get("canonical_url") or selected[0].get("url") or "").strip()
        if first_url:
            try:
                cover = sanitize_image_url(
                    (og_fetcher or fetch_og_image_safe)(first_url),
                    base_url=first_url,
                )
            except Exception as exc:
                logger.debug("Stage-2 og:image fallback failed url=%s: %s", first_url, exc)
                cover = None
    return cover


def _sanitize_summary_payload(
    title: str,
    summary_lead: str,
    metrics: list[dict[str, Any]],
    mosaic: list[dict[str, Any]],
    timeline: list[dict[str, Any]],
    citations: list[dict[str, Any]],
) -> tuple[str, str]:
    clean_title = sanitize_leader_names(title)
    clean_lead = sanitize_leader_names(summary_lead)
    for m in metrics:
        m["label"] = sanitize_leader_names(str(m.get("label") or ""))
        m["value"] = sanitize_leader_names(str(m.get("value") or ""))
        m["context"] = sanitize_leader_names(str(m.get("context") or ""))
    for s in mosaic:
        s["angle"] = sanitize_leader_names(str(s.get("angle") or ""))
    for t in timeline:
        t["fact"] = sanitize_leader_names(str(t.get("fact") or ""))
    sanitize_citations(citations)
    return clean_title, clean_lead


def _persist_ready_event(
    stores: Any,
    *,
    cluster_id: str,
    cluster: dict[str, Any],
    articles: list[dict[str, Any]],
    channel_key: str,
    title: str,
    summary_lead: str,
    cover_image_url: str | None,
    metrics: list[dict[str, Any]],
    mosaic: list[dict[str, Any]],
    timeline: list[dict[str, Any]],
    citations: list[dict[str, Any]],
    ref_now: datetime,
    trace_id: str,
) -> None:
    article_count = int(cluster.get("article_count") or len(articles))
    distinct_sources = int(
        cluster.get("distinct_sources")
        or len({a.get("source_id") for a in articles if a.get("source_id")})
    )
    evolution_version = max(1, int(cluster.get("evolution_version") or 1))
    event_doc = {
        "event_id": cluster_id,
        "cluster_id": cluster_id,
        "channel_key": channel_key,
        "title": title,
        "summary_lead": summary_lead,
        "cover_image_url": cover_image_url,
        "summary_status": "ready",
        "key_metrics": metrics,
        "source_mosaic": mosaic,
        "timeline": timeline,
        "citations": citations,
        "source_names": list(cluster.get("source_names") or []),
        "article_count": article_count,
        "distinct_sources": distinct_sources,
        "evolution_version": evolution_version,
        "last_summarized_article_count": article_count,
        "last_summarized_source_count": distinct_sources,
        "safety_status": "passed",
        "no_investment_advice_checked": True,
        "heat_score": float(cluster.get("heat_score") or 0.0),
        "published_at": cluster.get("first_seen_at") or ref_now,
        "updated_at": ref_now,
        "schema_version": CURRENT_SCHEMA_VERSION,
    }
    stores.events.update_one({"event_id": cluster_id}, {"$set": event_doc}, upsert=True)
    cluster_update: dict[str, Any] = {
        "summary_status": "ready",
        "evolution_version": evolution_version,
        "last_summarized_article_count": article_count,
        "last_summarized_source_count": distinct_sources,
        "updated_at": ref_now,
    }
    if cover_image_url:
        cluster_update["cover_image_url"] = cover_image_url
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id, "safety_status": "passed"},
        {"$set": cluster_update},
    )
    _publish_completion(
        stores,
        cluster_id=cluster_id,
        channel_key=channel_key,
        status="ready",
        safety_status="passed",
        reason="",
        trace_id=trace_id,
    )


def summarize_cluster(
    stores: Any,
    llm: LlmClient,
    cluster_id: str,
    *,
    trace_id: str | None = None,
    og_fetcher: Callable[[str], str | None] | None = None,
    now: datetime | None = None,
) -> SummaryOutcome:
    """Acquire distributed lock, run Stage-2 safety + summary + cite_id audit, and persist."""
    ref_now = ensure_utc(now) or utc_now()
    eff_trace = trace_id or generate_trace_id()

    cluster = stores.event_clusters.find_one({"cluster_id": cluster_id})
    if not cluster:
        return SummaryOutcome(
            cluster_id=cluster_id,
            status="failed",
            safety_status="blocked",
            reason="cluster_not_found",
        )

    channel_key = str(cluster.get("channel_key") or "general_hot")
    if cluster.get("safety_status") != "passed":
        return SummaryOutcome(
            cluster_id=cluster_id,
            status="blocked",
            safety_status="blocked",
            reason="cluster_not_passed",
        )

    lock_key = f"{SUMMARY_LOCK_KEY_PREFIX}{cluster_id}"
    lock_token = uuid.uuid4().hex
    if not stores.redis.set(lock_key, lock_token, nx=True, px=LOCK_TTL_MS):
        return SummaryOutcome(
            cluster_id=cluster_id,
            status="skipped_locked",
            safety_status="passed",
            reason="lock_held",
        )

    try:
        stores.event_clusters.update_one(
            {"cluster_id": cluster_id, "safety_status": "passed"},
            {"$set": {"summary_status": "generating", "updated_at": ref_now}},
        )
        article_ids = list(cluster.get("article_ids") or [])

        def _block(reason: str) -> SummaryOutcome:
            return _block_and_publish(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                article_ids=article_ids,
                reason=reason,
                trace_id=eff_trace,
                ref_now=ref_now,
            )

        def _fail(reason: str) -> SummaryOutcome:
            return _fail_and_publish(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                reason=reason,
                trace_id=eff_trace,
                ref_now=ref_now,
            )

        articles = list(stores.raw_articles.find({"article_id": {"$in": article_ids}}))
        selected = _select_diverse_articles(articles)
        if not selected:
            return _fail("no_eligible_articles")

        db = getattr(stores, "mongo_db", None)
        corpus, lookup, source_ids_by_cite = build_numbered_corpus(selected)
        corpus_hard_match = find_hard_block_match(corpus, db=db)
        if corpus_hard_match is not None:
            return _block(
                f"stage2_hard_block:{corpus_hard_match.category}:{corpus_hard_match.term}"
            )
        if has_investment_advice_signal(corpus, db=db):
            return _block("stage2_local_investment_advice_blocked")

        settings = getattr(stores, "settings", None) or WorkerSettings()
        if not check_budget_allowed(stores, settings, now=ref_now):
            record_budget_blocked(stores, settings, now=ref_now)
            logger.warning("Stage-2 skipped for %s due to ai_budget_circuit_open", cluster_id)
            return _fail("ai_budget_circuit_open")

        user_prompt = (
            f"cluster_id={cluster_id} | channel_key={channel_key} | "
            f"representative_title={cluster.get('representative_title', '')}\n\n"
            f"参考报道素材：\n{corpus}"
        )
        try:
            _raw_resp, parsed = complete_json_and_record_usage(
                stores,
                settings,
                llm,
                system_prompt=_STAGE2_SYSTEM_PROMPT,
                user_prompt=user_prompt,
                model=settings.stage2_model,
                operation="stage2_summary",
                temperature=0.1,
                max_tokens=settings.stage2_max_tokens,
                now=ref_now,
            )
        except (ValueError, TypeError) as exc:
            reason = f"stage2_transient_malformed_response:{type(exc).__name__}"
            logger.warning(
                "Stage-2 received non-JSON LLM outage response for cluster=%s; marking failed (not blocked): %s",
                cluster_id,
                exc,
            )
            return _fail(reason)
        except Exception as exc:
            reason = f"stage2_transient_error:{type(exc).__name__}"
            logger.warning(
                "Stage-2 transient infra error for cluster=%s; marking failed (not blocked): %s",
                cluster_id,
                exc,
            )
            return _fail(reason)

        if (
            parsed.get("safety_status") != "passed"
            or parsed.get("contains_investment_advice")
            or parsed.get("contains_stock_recommendation")
        ):
            return _block(str(parsed.get("safety_reason") or "stage2_fail_closed_safety_rejected"))

        raw_title = strip_inline_citations(
            str(parsed.get("title") or cluster.get("representative_title") or "")
        )
        raw_summary_lead = strip_inline_citations(str(parsed.get("summary_lead") or ""))
        out_hard_match = find_hard_block_match(f"{raw_title}\n{raw_summary_lead}", db=db)
        if out_hard_match is not None:
            return _block(
                f"stage2_output_hard_block:{out_hard_match.category}:{out_hard_match.term}"
            )
        if has_investment_advice_signal(f"{raw_title}\n{raw_summary_lead}", db=db):
            return _block("stage2_output_investment_advice_blocked")

        metrics, mosaic, timeline, citations, stripped = audit_summary_items(
            parsed,
            lookup,
            source_ids_by_cite,
            ref_now,
            article_published_at=extract_article_published_at(selected),
        )
        items_text = "\n".join(
            [
                *(
                    f"{m.get('label', '')} {m.get('value', '')} {m.get('context', '')}"
                    for m in metrics
                ),
                *(f"{s.get('source_name', '')} {s.get('angle', '')}" for s in mosaic),
                *(str(t.get("fact") or "") for t in timeline),
            ]
        )
        citations_text = "\n".join(
            f"{c.get('source_name', '')} {c.get('title', '')} {c.get('verbatim_quote', '')}"
            for c in citations
        )
        if has_hard_block_signal(f"{items_text}\n{citations_text}", db=db):
            return _block("stage2_items_hard_block_blocked")
        if has_investment_advice_signal(items_text, db=db):
            return _block("stage2_items_investment_advice_blocked")

        title, summary_lead = _sanitize_summary_payload(
            raw_title, raw_summary_lead, metrics, mosaic, timeline, citations
        )
        cover_image_url = _resolve_cover_image(cluster, selected, settings, og_fetcher)
        _persist_ready_event(
            stores,
            cluster_id=cluster_id,
            cluster=cluster,
            articles=articles,
            channel_key=channel_key,
            title=title,
            summary_lead=summary_lead,
            cover_image_url=cover_image_url,
            metrics=metrics,
            mosaic=mosaic,
            timeline=timeline,
            citations=citations,
            ref_now=ref_now,
            trace_id=eff_trace,
        )
        return SummaryOutcome(
            cluster_id=cluster_id,
            status="ready",
            safety_status="passed",
            citations_kept=len(citations),
            citations_stripped=stripped,
            evolution_version=max(1, int(cluster.get("evolution_version") or 1)),
        )
    finally:
        _release_lock(stores.redis, lock_key, lock_token)

"""Stage-2 distributed-locked objective multi-source summarizer with citation audit."""

from __future__ import annotations

import logging
import re
import uuid
from datetime import datetime, timezone
from typing import Any, Callable

from pydantic import BaseModel

from pulsehub_worker.ai.budget import (
    check_budget_allowed,
    estimate_usage_tokens,
    record_ai_usage,
    record_budget_blocked,
)
from pulsehub_worker.ai.safety import (
    LlmClient,
    apply_blocked_sink,
    has_investment_advice_signal,
    parse_json_object,
)
from pulsehub_worker.bus.streams import STREAM_SUMMARY_COMPLETED, StreamEnvelope, publish_event
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.cleaner import normalize_utc_timestamp
from pulsehub_worker.pipeline.cover_image import fetch_og_image_safe, sanitize_image_url

logger = logging.getLogger(__name__)

LOCK_TTL_MS = 120_000
MAX_ARTICLES_FOR_SUMMARY = 8
MAX_SENTENCES_PER_ARTICLE = 24
ALLOWED_NODE_TYPES = {"首发", "权威发布", "跟进", "补充细节"}

_SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？!?\.])\s+|\n+")

_STAGE2_SYSTEM_PROMPT = """你是 PulseHub Stage-2 深度客观报道整理与全文安全复核引擎。
你必须严格遵守：
1. 先执行全文合规复核：严禁辟谣/真伪裁定，严禁任何证券投顾、个股推荐、买卖评级或目标价预测。若存在合规风险，将 safety_status 设为 "blocked"。
2. 信息必须充实、具体、有深度，充分提炼素材中的背景起因、核心事实、量化参数、各方表态与实际影响，严禁敷衍一两句草草带过。
3. 仅输出严格 JSON 对象：
{
  "safety_status": "passed|blocked",
  "safety_reason": "",
  "contains_investment_advice": false,
  "contains_stock_recommendation": false,
  "title": "清晰、客观、信息完整的事件标题",
  "summary_lead": "4-6句充实的深度核心摘要（约220-380字），完整交代事件背景、核心事实、关键进展、重要数据与行业/现实意义",
  "key_metrics": [{"label": "指标名", "value": "精准数值/时间/核心结论", "context": "补充背景说明", "cite_id": "A1-S1"}],
  "source_mosaic": [{"source_id": "...", "source_name": "...", "angle": "1-2句具体说明该媒体补充的独特信息、细节或侧重角度", "cite_id": "A1-S1"}],
  "timeline": [{"ts": "2026-11-25T08:00:00Z", "node_type": "首发|权威发布|跟进|补充细节", "fact": "具体进展事实描述", "cite_id": "A1-S1"}]
}
4. 尽量提取 3-6 项高价值 key_metrics、覆盖所有输入媒体的 source_mosaic 以及 2-6 个按时间排序的 timeline 节点；所有 cite_id 必须严格来自输入提供的 [A{i}-S{j}] 编号，禁止编造不存在的编号。"""


class SummaryOutcome(BaseModel):
    """Result of running summarize_cluster."""

    cluster_id: str
    status: str  # ready | failed | blocked | skipped_locked
    safety_status: str
    reason: str = ""
    citations_kept: int = 0
    citations_stripped: int = 0


def _select_diverse_articles(articles: list[dict[str, Any]], limit: int = MAX_ARTICLES_FOR_SUMMARY) -> list[dict[str, Any]]:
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


def _split_sentences(article: dict[str, Any]) -> list[str]:
    raw_text = str(
        article.get("content_clean")
        or article.get("summary")
        or article.get("title")
        or ""
    ).strip()
    parts = [s.strip() for s in _SENTENCE_SPLIT_RE.split(raw_text) if len(s.strip()) >= 4]
    if not parts and article.get("title"):
        parts = [str(article["title"]).strip()]
    return parts[:MAX_SENTENCES_PER_ARTICLE]


def _build_numbered_corpus(
    articles: list[dict[str, Any]],
) -> tuple[str, dict[str, dict[str, str]], dict[str, str]]:
    """Number article sentences as [A{i}-S{j}] and build authoritative citation lookup."""
    lines: list[str] = []
    lookup: dict[str, dict[str, str]] = {}
    source_ids_by_cite: dict[str, str] = {}
    for a_idx, art in enumerate(articles, start=1):
        source_id = str(art.get("source_id") or "").strip()
        lines.append(
            f"### A{a_idx} | source_id={source_id} | source_name={art.get('source_name', '')} | title={art.get('title', '')}"
        )
        for s_idx, sentence in enumerate(_split_sentences(art), start=1):
            cite_id = f"A{a_idx}-S{s_idx}"
            lines.append(f"[{cite_id}] {sentence}")
            source_ids_by_cite[cite_id] = source_id
            lookup[cite_id] = {
                "cite_id": cite_id,
                "article_id": str(art.get("article_id") or ""),
                "url": str(art.get("canonical_url") or art.get("url") or ""),
                "source_name": str(art.get("source_name") or ""),
                "title": str(art.get("title") or ""),
                "verbatim_quote": sentence,
            }
    return "\n".join(lines), lookup, source_ids_by_cite


def _release_lock(redis_client: Any, lock_key: str, token: str) -> None:
    try:
        current = redis_client.get(lock_key)
        if isinstance(current, bytes):
            current = current.decode("utf-8", errors="ignore")
        if current == token:
            redis_client.delete(lock_key)
    except Exception:
        pass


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
    event_type = {
        "ready": "summary.completed",
        "blocked": "summary.blocked",
    }.get(status, "summary.failed")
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
    )
    publish_event(stores.redis, STREAM_SUMMARY_COMPLETED, envelope)


def _audit_items_and_build_citations(
    parsed: dict[str, Any],
    lookup: dict[str, dict[str, str]],
    source_ids_by_cite: dict[str, str],
    ref_now: datetime,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]], list[dict[str, str]], int]:
    """Strip hallucinated cite_ids and back-hydrate authoritative verbatim_quote & url."""
    stripped = 0
    seen_cite_ids: list[str] = []

    def _register(cid: str) -> bool:
        nonlocal stripped
        if cid not in lookup:
            stripped += 1
            return False
        if cid not in seen_cite_ids:
            seen_cite_ids.append(cid)
        return True

    audited_metrics: list[dict[str, Any]] = []
    for item in parsed.get("key_metrics") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        audited_metrics.append(
            {
                "label": str(item.get("label") or "").strip(),
                "value": str(item.get("value") or "").strip(),
                "context": str(item.get("context") or "").strip(),
                "cite_id": cid,
            }
        )

    audited_mosaic: list[dict[str, Any]] = []
    for item in parsed.get("source_mosaic") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        audited_mosaic.append(
            {
                "source_id": str(item.get("source_id") or "").strip() or source_ids_by_cite.get(cid, ""),
                "source_name": str(item.get("source_name") or "").strip() or lookup[cid]["source_name"],
                "angle": str(item.get("angle") or "").strip(),
                "cite_id": cid,
            }
        )

    audited_timeline: list[dict[str, Any]] = []
    for item in parsed.get("timeline") or []:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("cite_id") or "").strip()
        if not _register(cid):
            continue
        node_type = str(item.get("node_type") or "补充细节").strip()
        if node_type not in ALLOWED_NODE_TYPES:
            node_type = "补充细节"
        ts_dt = normalize_utc_timestamp(item.get("ts"), now=ref_now)
        audited_timeline.append(
            {
                "ts": ts_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
                "node_type": node_type,
                "fact": str(item.get("fact") or "").strip(),
                "cite_id": cid,
            }
        )

    citations = [dict(lookup[cid]) for cid in seen_cite_ids]
    return audited_metrics, audited_mosaic, audited_timeline, citations, stripped


def summarize_cluster(
    stores: Any,
    llm: LlmClient,
    cluster_id: str,
    *,
    trace_id: str | None = None,
    og_fetcher: Callable[[str], str | None] | None = None,
) -> SummaryOutcome:
    """Acquire distributed lock, run Stage-2 safety + summary + cite_id audit, and persist."""
    ref_now = datetime.now(timezone.utc)
    eff_trace = trace_id or f"tr_{uuid.uuid4().hex[:12]}"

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

    lock_key = f"pulse:lock:summary:{cluster_id}"
    lock_token = uuid.uuid4().hex
    acquired = stores.redis.set(lock_key, lock_token, nx=True, px=LOCK_TTL_MS)
    if not acquired:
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
        articles = list(
            stores.raw_articles.find({"article_id": {"$in": article_ids}})
        )
        selected = _select_diverse_articles(articles)
        if not selected:
            stores.event_clusters.update_one(
                {"cluster_id": cluster_id},
                {"$set": {"summary_status": "failed", "updated_at": ref_now}},
            )
            _publish_completion(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                status="failed",
                safety_status="passed",
                reason="no_eligible_articles",
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="failed",
                safety_status="passed",
                reason="no_eligible_articles",
            )

        corpus, lookup, source_ids_by_cite = _build_numbered_corpus(selected)
        if has_investment_advice_signal(corpus):
            reason = "stage2_local_investment_advice_blocked"
            apply_blocked_sink(
                stores,
                cluster_id,
                reason,
                article_ids=article_ids,
                now=ref_now,
            )
            _publish_completion(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                status="blocked",
                safety_status="blocked",
                reason=reason,
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="blocked",
                safety_status="blocked",
                reason=reason,
            )

        settings = getattr(stores, "settings", None) or WorkerSettings()
        if not check_budget_allowed(stores, settings, now=ref_now):
            record_budget_blocked(stores, settings, now=ref_now)
            logger.warning(
                "Stage-2 skipped for %s due to ai_budget_circuit_open",
                cluster_id,
            )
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
                reason="ai_budget_circuit_open",
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="failed",
                safety_status="passed",
                reason="ai_budget_circuit_open",
            )

        user_prompt = (
            f"cluster_id={cluster_id} | channel_key={channel_key} | "
            f"representative_title={cluster.get('representative_title', '')}\n\n"
            f"编号原句素材：\n{corpus}"
        )

        try:
            raw_resp = llm.complete_json(
                _STAGE2_SYSTEM_PROMPT,
                user_prompt,
                model=settings.stage2_model,
                temperature=0.1,
            )
            p_tok, c_tok = estimate_usage_tokens(
                llm, f"{_STAGE2_SYSTEM_PROMPT}\n{user_prompt}", raw_resp
            )
            record_ai_usage(
                stores,
                settings,
                prompt_tokens=p_tok,
                completion_tokens=c_tok,
                now=ref_now,
            )
            parsed = parse_json_object(raw_resp)
        except Exception as exc:
            reason = f"stage2_fail_closed:{type(exc).__name__}"
            apply_blocked_sink(
                stores,
                cluster_id,
                reason,
                article_ids=article_ids,
                now=ref_now,
            )
            _publish_completion(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                status="blocked",
                safety_status="blocked",
                reason=reason,
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="blocked",
                safety_status="blocked",
                reason=reason,
            )

        stage2_safety = parsed.get("safety_status")
        if stage2_safety != "passed" or parsed.get("contains_investment_advice") or parsed.get("contains_stock_recommendation"):
            reason = str(
                parsed.get("safety_reason") or "stage2_fail_closed_safety_rejected"
            )
            apply_blocked_sink(
                stores,
                cluster_id,
                reason,
                article_ids=article_ids,
                now=ref_now,
            )
            _publish_completion(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                status="blocked",
                safety_status="blocked",
                reason=reason,
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="blocked",
                safety_status="blocked",
                reason=reason,
            )

        title = str(parsed.get("title") or cluster.get("representative_title") or "").strip()
        summary_lead = str(parsed.get("summary_lead") or "").strip()
        if has_investment_advice_signal(f"{title}\n{summary_lead}"):
            reason = "stage2_output_investment_advice_blocked"
            apply_blocked_sink(
                stores,
                cluster_id,
                reason,
                article_ids=article_ids,
                now=ref_now,
            )
            _publish_completion(
                stores,
                cluster_id=cluster_id,
                channel_key=channel_key,
                status="blocked",
                safety_status="blocked",
                reason=reason,
                trace_id=eff_trace,
            )
            return SummaryOutcome(
                cluster_id=cluster_id,
                status="blocked",
                safety_status="blocked",
                reason=reason,
            )

        metrics, mosaic, timeline, citations, stripped = _audit_items_and_build_citations(
            parsed,
            lookup,
            source_ids_by_cite,
            ref_now,
        )

        cover_image_url = sanitize_image_url(cluster.get("cover_image_url"))
        if not cover_image_url:
            for art in selected:
                cover_image_url = sanitize_image_url(
                    art.get("cover_image_url"),
                    base_url=str(art.get("canonical_url") or art.get("url") or ""),
                )
                if cover_image_url:
                    break
        if not cover_image_url and (og_fetcher is not None or settings.og_fallback_enabled):
            first_url = str(selected[0].get("canonical_url") or selected[0].get("url") or "").strip()
            if first_url:
                try:
                    fetched_og = (og_fetcher or fetch_og_image_safe)(first_url)
                    cover_image_url = sanitize_image_url(fetched_og, base_url=first_url)
                except Exception:
                    cover_image_url = None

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
            "article_count": int(cluster.get("article_count") or len(articles)),
            "distinct_sources": int(
                cluster.get("distinct_sources")
                or len({a.get("source_id") for a in articles if a.get("source_id")})
            ),
            "safety_status": "passed",
            "no_investment_advice_checked": True,
            "heat_score": float(cluster.get("heat_score") or 0.0),
            "published_at": cluster.get("first_seen_at") or ref_now,
            "updated_at": ref_now,
            "schema_version": "0.2",
        }
        stores.events.update_one(
            {"event_id": cluster_id},
            {"$set": event_doc},
            upsert=True,
        )
        cluster_update: dict[str, Any] = {
            "summary_status": "ready",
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
            trace_id=eff_trace,
        )
        return SummaryOutcome(
            cluster_id=cluster_id,
            status="ready",
            safety_status="passed",
            citations_kept=len(citations),
            citations_stripped=stripped,
        )
    finally:
        _release_lock(stores.redis, lock_key, lock_token)

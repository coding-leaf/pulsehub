"""Stage-2 distributed-locked objective multi-source summarizer with citation audit."""

from __future__ import annotations

import logging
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
from pulsehub_worker.ai.citations import (
    ALLOWED_NODE_TYPES,
    MAX_SENTENCES_PER_ARTICLE,
    audit_summary_items as _audit_items_and_build_citations,
    build_numbered_corpus as _build_numbered_corpus,
    extract_article_published_at as _extract_article_published_at,
    split_sentences as _split_sentences,
    strip_inline_citations as _strip_inline_citations,
)
from pulsehub_worker.ai.safety import (
    LlmClient,
    apply_blocked_sink,
    has_investment_advice_signal,
    parse_json_object,
)
from pulsehub_worker.ai.sensitive_guard import (
    find_hard_block_match,
    has_hard_block_signal,
    sanitize_leader_names,
)
from pulsehub_worker.bus.streams import STREAM_SUMMARY_COMPLETED, StreamEnvelope, publish_event
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.cover_image import fetch_og_image_safe, sanitize_image_url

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
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=timezone.utc)
    else:
        ref_now = ref_now.astimezone(timezone.utc)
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
        corpus_hard_match = find_hard_block_match(corpus)
        if corpus_hard_match is not None:
            reason = f"stage2_hard_block:{corpus_hard_match.category}:{corpus_hard_match.term}"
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
            f"参考报道素材：\n{corpus}"
        )

        try:
            raw_resp = llm.complete_json(
                _STAGE2_SYSTEM_PROMPT,
                user_prompt,
                model=settings.stage2_model,
                temperature=0.1,
                max_tokens=settings.stage2_max_tokens,
            )
            p_tok, c_tok = estimate_usage_tokens(
                llm, f"{_STAGE2_SYSTEM_PROMPT}\n{user_prompt}", raw_resp
            )
            record_ai_usage(
                stores,
                settings,
                prompt_tokens=p_tok,
                completion_tokens=c_tok,
                operation="stage2_summary",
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

        raw_title = _strip_inline_citations(
            str(parsed.get("title") or cluster.get("representative_title") or "")
        )
        raw_summary_lead = _strip_inline_citations(str(parsed.get("summary_lead") or ""))
        out_hard_match = find_hard_block_match(f"{raw_title}\n{raw_summary_lead}")
        if out_hard_match is not None:
            reason = f"stage2_output_hard_block:{out_hard_match.category}:{out_hard_match.term}"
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
        if has_investment_advice_signal(f"{raw_title}\n{raw_summary_lead}"):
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

        article_published_at = _extract_article_published_at(selected)
        metrics, mosaic, timeline, citations, stripped = _audit_items_and_build_citations(
            parsed,
            lookup,
            source_ids_by_cite,
            ref_now,
            article_published_at=article_published_at,
        )

        # Fail-Closed Tier-1 scan over structured items before display sanitization.
        items_text = "\n".join(
            [
                *(f"{m.get('label', '')} {m.get('value', '')} {m.get('context', '')}" for m in metrics),
                *(str(s.get("angle") or "") for s in mosaic),
                *(str(t.get("fact") or "") for t in timeline),
            ]
        )
        if has_hard_block_signal(items_text):
            reason = "stage2_items_hard_block_blocked"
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

        # Tier-2 deterministic post-processing: replace direct state leader names cleanly.
        title = sanitize_leader_names(raw_title)
        summary_lead = sanitize_leader_names(raw_summary_lead)
        for m in metrics:
            m["label"] = sanitize_leader_names(str(m.get("label") or ""))
            m["value"] = sanitize_leader_names(str(m.get("value") or ""))
            m["context"] = sanitize_leader_names(str(m.get("context") or ""))
        for s in mosaic:
            s["angle"] = sanitize_leader_names(str(s.get("angle") or ""))
        for t in timeline:
            t["fact"] = sanitize_leader_names(str(t.get("fact") or ""))
        for c in citations:
            c["title"] = sanitize_leader_names(str(c.get("title") or ""))
            c["verbatim_quote"] = sanitize_leader_names(str(c.get("verbatim_quote") or ""))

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

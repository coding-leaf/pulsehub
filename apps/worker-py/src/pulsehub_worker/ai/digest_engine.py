"""Radar stage digest synthesizer over strictly passed events and articles."""

from __future__ import annotations

import logging
import re
import uuid
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.ai.budget import BudgetGuard, estimate_usage_tokens
from pulsehub_worker.ai.citations import (
    audit_cited_text_and_items,
    build_numbered_corpus,
    sync_used_citations,
)
from pulsehub_worker.ai.safety import (
    DeepSeekLlmClient,
    LlmClient,
    has_investment_advice_signal,
    parse_json_object,
)
from pulsehub_worker.ai.sensitive_guard import (
    has_hard_block_signal,
    sanitize_leader_names,
)
from pulsehub_worker.config import WorkerSettings

logger = logging.getLogger(__name__)

MAX_DIGEST_EVENTS = 12
MAX_DIGEST_ARTICLES = 16
MAX_KEY_CHANGES_PER_EVENT = 2

NO_PASSED_EVENTS_MESSAGE = "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来生成主题简报。"
BUDGET_EXCEEDED_MESSAGE = "今日 AI 解读额度已用完，明天将自动恢复，欢迎届时再试。"
SAFETY_REFUSED_MESSAGE = "本次主题简报涉及投顾或敏感内容限制，暂无法展示，请直接查看下方原报道进展。"

_DIGEST_SYSTEM_PROMPT = """你是 PulseHub 的专题主编，负责基于追踪事件的参考素材撰写简明、清晰的阶段主题简报。
你必须严格遵守以下规则：
1. 仅基于提供的【追踪事件参考素材】客观梳理最新变化与演进脉络，严禁主观推测或编造数据。
2. 严禁任何证券投顾、个股推荐、买卖建议、目标价预测或真伪裁定；若触发投顾或政治红线、分裂、邪教、暴恐、黄赌毒等合规风险，将 contains_investment_advice 设为 true。
   - 涉及党和国家领导人正式政务、外事活动时，严禁在简报和要点中直呼领导人姓名，请统一使用中性正式称谓（如“国家领导人”“中方领导人”“国务院领导人”“有关部门”）。
3. 写作风格要求像资深新闻主编的简报：
   - 直接交代最新核心变化，再串联关键前因与背景；严禁以“根据已审核语料”“从已审核语料看”“该追踪主题近期围绕……持续演进”“综上所述”“总体而言”“值得注意的是”等套话开头或收尾。
   - 严禁出现“语料”“系统编号”“首篇报道”或裸露编号（如“（A1、A2）”）。
4. 引用与去重规范：
   - 正文引用标记 `[A{i}-S{j}]` 仅放在句末标点前（如 `……[A1-S1]。`），每句最多 1–2 个最核心引用，禁止在句中频繁打断或连续堆叠 3 个以上标记。
   - `key_changes` 精选最具增量的变化要点，同一 `event_id` 最多提炼 1–2 条独立进展，避免围绕同一事件反复拆句或逐字复述 `summary`。
   - 所有 `cite_id` 与 `event_id` 必须严格来自输入素材，严禁编造。
5. 仅输出严格 JSON 对象：
{
  "contains_investment_advice": false,
  "contains_stock_recommendation": false,
  "summary": "2-4句凝练的专题进展简报（约100-240字），关键事实句末附带 [A1-S1] 引用。",
  "key_changes": [
    {"fact": "简洁独立的关键变化描述", "event_id": "evt_...", "cite_id": "A1-S1"}
  ]
}"""


class RadarDigestRequest(BaseModel):
    """Typed stage digest request payload aligned with contracts/redis-streams.md (v1.1)."""

    user_id: str
    radar_id: str
    radar_name: str = ""
    semantic_query: str = ""
    event_ids: list[str] = Field(default_factory=list)
    force: bool = False


def _ensure_utc_dt(value: Any) -> datetime:
    if isinstance(value, datetime):
        return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)
    return datetime.min.replace(tzinfo=timezone.utc)


def _select_passed_events_and_articles(
    stores: Any,
    event_ids: list[str],
) -> tuple[list[str], list[dict[str, Any]]]:
    dedup_ids: list[str] = []
    seen_eids: set[str] = set()
    for eid in event_ids:
        clean = str(eid or "").strip()
        if clean and clean not in seen_eids:
            seen_eids.add(clean)
            dedup_ids.append(clean)
    if not dedup_ids:
        return [], []

    clusters_by_id = {
        str(c.get("cluster_id")): c
        for c in stores.event_clusters.find({"cluster_id": {"$in": dedup_ids}})
        if c.get("cluster_id")
    }
    events_by_id: dict[str, dict[str, Any]] = {}
    for ev in stores.events.find({"event_id": {"$in": dedup_ids}}):
        if ev.get("event_id"):
            events_by_id[str(ev["event_id"])] = ev

    eligible: list[tuple[datetime, str]] = []
    for eid in dedup_ids:
        cluster = clusters_by_id.get(eid)
        ev = events_by_id.get(eid)
        if cluster is None and ev is None:
            continue
        if cluster is not None and cluster.get("safety_status") != "passed":
            continue
        if ev is not None and ev.get("safety_status") != "passed":
            continue
        ref_dt = _ensure_utc_dt(
            (ev or {}).get("published_at")
            or (ev or {}).get("updated_at")
            or (cluster or {}).get("last_active_at")
            or (cluster or {}).get("updated_at")
        )
        eligible.append((ref_dt, eid))

    eligible.sort(key=lambda pair: pair[0], reverse=True)
    selected_event_ids = [eid for _dt, eid in eligible[:MAX_DIGEST_EVENTS]]
    if not selected_event_ids:
        return [], []

    raw_articles = [
        art
        for art in stores.raw_articles.find(
            {"cluster_id": {"$in": selected_event_ids}, "safety_status": "passed"}
        )
        if not has_hard_block_signal(
            f"{art.get('title') or ''}\n{art.get('content_clean') or art.get('summary') or ''}"
        )
    ]
    if not raw_articles:
        return [], []

    # Prioritize at least 1 article per selected event before filling up to MAX_DIGEST_ARTICLES.
    by_cluster: dict[str, list[dict[str, Any]]] = {}
    for art in raw_articles:
        cid = str(art.get("cluster_id") or "")
        by_cluster.setdefault(cid, []).append(art)
    for bucket in by_cluster.values():
        bucket.sort(
            key=lambda a: (
                _ensure_utc_dt(a.get("published_at") or a.get("fetched_at")),
                int(a.get("content_len") or 0),
            ),
            reverse=True,
        )

    selected_articles: list[dict[str, Any]] = []
    while len(selected_articles) < MAX_DIGEST_ARTICLES and any(by_cluster.values()):
        for cid in selected_event_ids:
            bucket = by_cluster.get(cid)
            if bucket:
                selected_articles.append(bucket.pop(0))
                if len(selected_articles) >= MAX_DIGEST_ARTICLES:
                    break

    covered_ids = {str(a.get("cluster_id")) for a in selected_articles if a.get("cluster_id")}
    final_event_ids = [eid for eid in selected_event_ids if eid in covered_ids]
    return final_event_ids, selected_articles


def generate_radar_digest(
    stores: Any,
    request: RadarDigestRequest,
    *,
    llm: LlmClient | None = None,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Synthesize a cited multi-event stage digest for a radar, updating radar_rules.latest_digest."""
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=timezone.utc)
    else:
        ref_now = ref_now.astimezone(timezone.utc)

    settings = getattr(stores, "settings", None) or WorkerSettings()
    selected_event_ids, selected_articles = _select_passed_events_and_articles(
        stores, request.event_ids
    )
    if not selected_event_ids or not selected_articles:
        return {
            "ok": False,
            "error_code": "NO_PASSED_EVENTS",
            "message": NO_PASSED_EVENTS_MESSAGE,
        }

    if not BudgetGuard.check_and_allow(stores, settings, now=ref_now):
        BudgetGuard.record_usage(stores, settings, blocked=True, now=ref_now)
        return {
            "ok": False,
            "error_code": "AI_BUDGET_EXCEEDED",
            "message": BUDGET_EXCEEDED_MESSAGE,
        }

    corpus, lookup, _source_ids_by_cite = build_numbered_corpus(
        selected_articles, include_cluster_header=True
    )
    article_cluster_map = {
        str(art.get("article_id") or ""): str(art.get("cluster_id") or "")
        for art in selected_articles
        if art.get("article_id")
    }
    eff_llm = llm or DeepSeekLlmClient(settings)
    user_prompt = (
        f"radar_id={request.radar_id} | radar_name={request.radar_name} "
        f"| semantic_query={request.semantic_query}\n"
        f"覆盖事件 ID 列表：{', '.join(selected_event_ids)}\n\n"
        f"追踪事件参考素材：\n{corpus}"
    )

    try:
        raw_resp = eff_llm.complete_json(
            _DIGEST_SYSTEM_PROMPT,
            user_prompt,
            model=settings.stage2_model,
            temperature=0.1,
            max_tokens=settings.stage2_max_tokens,
        )
        p_tok, c_tok = estimate_usage_tokens(
            eff_llm, f"{_DIGEST_SYSTEM_PROMPT}\n{user_prompt}", raw_resp
        )
        BudgetGuard.record_usage(
            stores,
            settings,
            prompt_tokens=p_tok,
            completion_tokens=c_tok,
            operation="radar_digest",
            now=ref_now,
        )
        parsed = parse_json_object(raw_resp)
    except Exception as exc:
        logger.warning("Radar digest LLM failed radar_id=%s err=%s", request.radar_id, exc)
        return {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "主题简报暂时生成失败，请稍后重试",
        }

    if (
        parsed.get("contains_investment_advice")
        or parsed.get("contains_stock_recommendation")
    ):
        return {
            "ok": False,
            "error_code": "SAFETY_REFUSED",
            "message": SAFETY_REFUSED_MESSAGE,
        }

    audited_summary, audited_changes, citations, _stripped = audit_cited_text_and_items(
        text=str(parsed.get("summary") or ""),
        raw_items=parsed.get("key_changes") or [],
        lookup=lookup,
        item_text_key="fact",
        allowed_event_ids=set(selected_event_ids),
        article_cluster_map=article_cluster_map,
    )

    capped_changes: list[dict[str, Any]] = []
    counts_by_event: dict[str, int] = {}
    seen_facts: set[str] = set()
    for kc in audited_changes:
        norm_fact = re.sub(r"\s+", " ", str(kc.get("fact") or "")).strip()
        if not norm_fact or norm_fact in seen_facts:
            continue
        eid_key = str(kc.get("event_id") or "")
        if counts_by_event.get(eid_key, 0) >= MAX_KEY_CHANGES_PER_EVENT:
            continue
        seen_facts.add(norm_fact)
        counts_by_event[eid_key] = counts_by_event.get(eid_key, 0) + 1
        capped_changes.append(kc)
    audited_changes = capped_changes
    citations = sync_used_citations(audited_summary, audited_changes, citations)

    combined_text = f"{audited_summary}\n" + "\n".join(kc["fact"] for kc in audited_changes)
    if (
        has_hard_block_signal(combined_text)
        or has_investment_advice_signal(combined_text)
        or not audited_summary
    ):
        return {
            "ok": False,
            "error_code": "SAFETY_REFUSED",
            "message": SAFETY_REFUSED_MESSAGE,
        }

    # Tier-2 deterministic post-processing: sanitize direct state leader names.
    audited_summary = sanitize_leader_names(audited_summary)
    for kc in audited_changes:
        kc["fact"] = sanitize_leader_names(str(kc.get("fact") or ""))
    for cite in citations:
        cite["title"] = sanitize_leader_names(str(cite.get("title") or ""))
        cite["verbatim_quote"] = sanitize_leader_names(str(cite.get("verbatim_quote") or ""))

    digest_id = f"dg_{uuid.uuid4().hex[:12]}"
    covered_event_count = len(selected_event_ids)
    generated_at_iso = ref_now.strftime("%Y-%m-%dT%H:%M:%SZ")

    stores.mongo_store.insert_radar_digest(
        {
            "digest_id": digest_id,
            "radar_id": request.radar_id,
            "user_id": request.user_id,
            "summary": audited_summary,
            "key_changes": audited_changes,
            "citations": citations,
            "covered_event_count": covered_event_count,
            "source_event_ids": selected_event_ids,
            "model": settings.stage2_model,
            "created_at": ref_now,
            "schema_version": "0.5",
        }
    )
    stores.mongo_store.update_radar_latest_digest(
        request.radar_id,
        {
            "digest_id": digest_id,
            "summary": audited_summary,
            "key_changes": audited_changes,
            "citations": citations,
            "covered_event_count": covered_event_count,
            "source_event_ids": selected_event_ids,
            "generated_at": ref_now,
        },
    )

    return {
        "ok": True,
        "data": {
            "digest_id": digest_id,
            "summary": audited_summary,
            "key_changes": audited_changes,
            "citations": citations,
            "covered_event_count": covered_event_count,
            "source_event_ids": selected_event_ids,
            "cached": False,
            "generated_at": generated_at_iso,
        },
    }

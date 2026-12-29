"""Radar stage digest synthesizer over strictly passed events and articles."""

from __future__ import annotations

import logging
import re
import uuid
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.ai import safety as _safety_mod
from pulsehub_worker.ai.budget import check_budget_allowed, record_budget_blocked
from pulsehub_worker.ai.citations import (
    audit_cited_text_and_items,
    build_numbered_corpus,
    sync_used_citations,
)
from pulsehub_worker.ai.llm_client import LlmClient, complete_json_and_record_usage
from pulsehub_worker.ai.prompt_standards import (
    SHARED_EVIDENCE_PRINCIPLES,
    SHARED_OBSERVER_STANCE,
    SHARED_UNTRUSTED_BOUNDARY_RULE,
    resolve_mongo_db,
    sanitize_untrusted_text,
)
from pulsehub_worker.ai.sensitive_guard import (
    has_hard_block_signal,
    has_user_input_blocked_signal,
    sanitize_citations,
    sanitize_leader_names,
)
from pulsehub_worker.bus.streams import CURRENT_SCHEMA_VERSION
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)

MAX_DIGEST_EVENTS = 12
MAX_DIGEST_ARTICLES = 16
MAX_KEY_CHANGES_PER_EVENT = 2

NO_PASSED_EVENTS_MESSAGE = "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来生成主题简报。"
BUDGET_EXCEEDED_MESSAGE = "今日 AI 解读额度已用完，明天将自动恢复，欢迎届时再试。"
SAFETY_REFUSED_MESSAGE = (
    "本次主题简报涉及投顾或敏感内容限制，暂无法展示，请直接查看下方原报道进展。"
)

_DIGEST_SYSTEM_PROMPT = (
    f"{SHARED_OBSERVER_STANCE}\n"
    "请基于【追踪事件参考素材】撰写结构清晰、高信息密度的中文主题阶段简报，遵循以下原则：\n"
    f"{SHARED_EVIDENCE_PRINCIPLES}\n"
    f"{SHARED_UNTRUSTED_BOUNDARY_RULE}\n"
    "- 合规与边界：涉及证券、资本市场或金融议题时仅客观陈述公开披露事实与产业影响；"
    "若素材或主题要求触发投顾建议、个股推荐、买卖建议、目标价预测或合规红线，"
    "将 contains_investment_advice 设为 true。\n"
    "- 增量写作（结论先行）：`summary` 首句直接给出本阶段最核心的最新变化，再串联关键前因与背景，"
    "保持自然凝练的中文新闻简报语感（约 100-240 字，证据有限时自然缩短），直接点名具体媒体原名。\n"
    "- 多子议题与低相关性退路：若命中事件涵盖多个无直接因果关联的独立子议题，"
    "`summary` 与 `key_changes` 应按子议题分点如实呈现各自核心进展，禁止强行串联成单一因果故事。\n"
    "- 引用与去重：\n"
    "  * `summary` 中可核查陈述在句末标点前附 `[A{i}-S{j}]` 引用（如 `……[A1-S1]。`），每句精选 1–2 个最核心引用。\n"
    "  * `key_changes` 精选最具增量的变化要点，同一 `event_id` 提炼 1–2 条独立进展，"
    "通过 `cite_id` 与 `event_id` 关联输入编号，`fact` 本身保持纯净陈述且不重复 `summary` 原话。\n"
    "  * 所有 `cite_id` 与 `event_id` 必须严格来自输入素材。\n"
    "- 仅输出严格 JSON 对象：\n"
    "{\n"
    '  "contains_investment_advice": false,\n'
    '  "contains_stock_recommendation": false,\n'
    '  "summary": "结论先行、凝练自然的专题进展简报，关键事实句末附带 [A1-S1] 引用。",\n'
    '  "key_changes": [\n'
    '    {"fact": "简洁独立的关键变化描述", "event_id": "evt_...", "cite_id": "A1-S1"}\n'
    "  ]\n"
    "}"
)


class RadarDigestRequest(BaseModel):
    """Typed stage digest request payload aligned with contracts/redis-streams.md (v1.1)."""

    user_id: str
    radar_id: str
    radar_name: str = ""
    semantic_query: str = ""
    event_ids: list[str] = Field(default_factory=list)
    force: bool = False


def _select_passed_events_and_articles(
    stores: Any,
    event_ids: list[str],
    *,
    db: Any | None = None,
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
        ref_dt = ensure_utc(
            (ev or {}).get("published_at")
            or (ev or {}).get("updated_at")
            or (cluster or {}).get("last_active_at")
            or (cluster or {}).get("updated_at"),
            datetime.min.replace(tzinfo=timezone.utc),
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
            f"{art.get('title') or ''}\n{art.get('content_clean') or art.get('summary') or ''}",
            db=db,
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
                ensure_utc(
                    a.get("published_at") or a.get("fetched_at"),
                    datetime.min.replace(tzinfo=timezone.utc),
                ),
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
    ref_now = ensure_utc(now) or utc_now()

    settings = getattr(stores, "settings", None) or WorkerSettings()
    db = resolve_mongo_db(stores)

    if (
        has_user_input_blocked_signal(request.radar_name, db=db)
        or has_user_input_blocked_signal(request.semantic_query, db=db)
        or _safety_mod.has_investment_advice_signal(request.radar_name, db=db)
        or _safety_mod.has_investment_advice_signal(request.semantic_query, db=db)
    ):
        return {
            "ok": False,
            "error_code": "SAFETY_REFUSED",
            "message": SAFETY_REFUSED_MESSAGE,
        }

    selected_event_ids, selected_articles = _select_passed_events_and_articles(
        stores, request.event_ids, db=db
    )
    if not selected_event_ids or not selected_articles:
        return {
            "ok": False,
            "error_code": "NO_PASSED_EVENTS",
            "message": NO_PASSED_EVENTS_MESSAGE,
        }

    if not check_budget_allowed(stores, settings, now=ref_now):
        record_budget_blocked(stores, settings, now=ref_now)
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
    eff_llm = llm or _safety_mod.DeepSeekLlmClient(settings)
    safe_radar_name = sanitize_leader_names(sanitize_untrusted_text(request.radar_name, 120))
    safe_semantic_query = sanitize_leader_names(
        sanitize_untrusted_text(request.semantic_query, 300)
    )
    user_prompt = (
        "<radar_context>\n"
        f"radar_id={request.radar_id} | radar_name={safe_radar_name} "
        f"| semantic_query={safe_semantic_query}\n"
        "</radar_context>\n"
        f"覆盖事件 ID 列表：{', '.join(selected_event_ids)}\n\n"
        f"追踪事件参考素材：\n{corpus}"
    )

    try:
        _raw_resp, parsed = complete_json_and_record_usage(
            stores,
            settings,
            eff_llm,
            system_prompt=_DIGEST_SYSTEM_PROMPT,
            user_prompt=user_prompt,
            model=settings.stage2_model,
            operation="radar_digest",
            temperature=0.1,
            max_tokens=settings.stage2_max_tokens,
            now=ref_now,
        )
    except Exception as exc:
        logger.warning("Radar digest LLM failed radar_id=%s err=%s", request.radar_id, exc)
        return {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "主题简报暂时生成失败，请稍后重试",
        }

    if parsed.get("contains_investment_advice") or parsed.get("contains_stock_recommendation"):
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
        has_hard_block_signal(combined_text, db=db)
        or _safety_mod.has_investment_advice_signal(combined_text, db=db)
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
    sanitize_citations(citations)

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
            "schema_version": CURRENT_SCHEMA_VERSION,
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

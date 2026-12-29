"""Multi-event objective comparison engine enforcing Fail-Closed compliance & citation audit."""

from __future__ import annotations

import logging
import re
from datetime import datetime
from typing import Any

from pydantic import BaseModel, Field

from pulsehub_worker.ai import safety as _safety_mod
from pulsehub_worker.ai.budget import check_budget_allowed, record_budget_blocked
from pulsehub_worker.ai.citations import build_numbered_corpus, strip_inline_citations
from pulsehub_worker.ai.llm_client import LlmClient, complete_json_and_record_usage
from pulsehub_worker.ai.prompt_standards import (
    SHARED_EVIDENCE_PRINCIPLES,
    SHARED_OBSERVER_STANCE,
    SHARED_UNTRUSTED_BOUNDARY_RULE,
    resolve_mongo_db,
    sanitize_untrusted_text,
)
from pulsehub_worker.ai.sensitive_guard import (
    find_hard_block_match,
    has_hard_block_signal,
    has_user_input_blocked_signal,
    sanitize_citations,
    sanitize_leader_names,
)
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)

MIN_COMPARE_EVENTS = 2
MAX_COMPARE_EVENTS = 5
MAX_COMPARE_ARTICLES = 15
MAX_KEY_DIFFERENCES = 8

_CITE_SPLIT_RE = re.compile(r"[,，、;；/\s]+")

_COMPARE_SYSTEM_PROMPT = (
    f"{SHARED_OBSERVER_STANCE}\n"
    "请基于【参考报道素材】对多条事件进行客观、结构化的中文横向对比，遵循以下原则：\n"
    f"{SHARED_EVIDENCE_PRINCIPLES}\n"
    f"{SHARED_UNTRUSTED_BOUNDARY_RULE}\n"
    "- 合规与边界：涉及证券、资本市场或金融议题时仅客观陈述公开披露事实与产业影响；"
    '若素材或对比重点触发投顾建议、个股推荐、买卖评级、目标价预测或合规红线，将 safety_status 设为 "refused"。\n'
    "- 低相关性退路：若所选事件分属不同领域或议题、缺乏实质性共性，`common_threads` 必须输出 `[]`（严禁强行编造共同脉络或因果关联），"
    "并在 `executive_summary` 中如实说明各事件为分属不同领域的独立议题；仅在确有可靠证据支撑时再提炼共性。\n"
    "- 表达与引用：先呈现整体关系（有共性则概括共性，无共性则说明独立）与核心差异，正文字段保持纯净陈述，引用编号仅填写在 `key_differences[].cite_ids` 中"
    "（每个编号须严格来自输入素材，如 `A1-S1`）。\n"
    "- 仅输出合法 JSON 对象：\n"
    "{\n"
    '  "safety_status": "passed|refused",\n'
    '  "contains_investment_advice": false,\n'
    '  "contains_stock_recommendation": false,\n'
    '  "title": "简明客观的多事件对比标题",\n'
    '  "executive_summary": "100-220字总体对比综述，讲清真实关联与核心差异；无实质共性时如实说明分属不同领域的独立议题",\n'
    '  "common_threads": [],\n'
    '  "key_differences": [{"dimension": "对比维度", "summary": "差异事实描述", "cite_ids": ["A1-S1"]}],\n'
    '  "event_matrix": [{"event_id": "...", "title": "...", "channel_key": "...", "heat_score": 80.0, "core_takeaway": "1句核心进展"}]\n'
    "}"
)


def _parse_cite_id_tokens(raw_value: Any) -> list[str]:
    """Split grouped or full-width citation strings into normalized Ai-Sj tokens."""
    text = str(raw_value or "").strip()
    if not text:
        return []
    tokens: list[str] = []
    for part in _CITE_SPLIT_RE.split(text):
        cleaned = part.strip().strip("[]【】")
        if cleaned:
            tokens.append(cleaned)
    return tokens


class EventsCompareRequest(BaseModel):
    """Typed RPC payload for pulse:ai_requests event_type='events.compare'."""

    user_id: str
    event_ids: list[str] = Field(default_factory=list)
    focus: str | None = None


def _refused_response(message: str = "当前请求包含受限敏感或投顾内容，无法生成对比分析。") -> dict[str, Any]:
    return {
        "ok": True,
        "data": {
            "status": "refused",
            "safety_status": "refused",
            "title": "",
            "executive_summary": message,
            "common_threads": [],
            "key_differences": [],
            "event_matrix": [],
            "citations": [],
            "model": "",
        },
    }


def _select_balanced_articles(
    stores: Any,
    event_ids: list[str],
    limit: int = MAX_COMPARE_ARTICLES,
) -> list[dict[str, Any]]:
    buckets: list[list[dict[str, Any]]] = []
    seen_ids: set[str] = set()
    for eid in event_ids:
        arts = list(stores.raw_articles.find({"cluster_id": eid, "safety_status": "passed"}))
        arts.sort(key=lambda a: int(a.get("content_len") or 0), reverse=True)
        bucket = []
        for art in arts:
            aid = str(art.get("article_id") or "")
            if aid and aid not in seen_ids:
                seen_ids.add(aid)
                bucket.append(art)
        if bucket:
            buckets.append(bucket)

    selected: list[dict[str, Any]] = []
    while len(selected) < limit and any(buckets):
        for bucket in buckets:
            if bucket and len(selected) < limit:
                selected.append(bucket.pop(0))
    return selected


def compare_events(
    stores: Any,
    request: EventsCompareRequest,
    *,
    llm: LlmClient | None = None,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Run Fail-Closed multi-event cited comparison with leader sanitization & budget guard."""
    ref_now = ensure_utc(now) or utc_now()
    settings = getattr(stores, "settings", None) or WorkerSettings()
    db = resolve_mongo_db(stores)

    dedup_ids: list[str] = []
    seen: set[str] = set()
    for raw_id in request.event_ids:
        eid = str(raw_id or "").strip()
        if eid and eid not in seen:
            seen.add(eid)
            dedup_ids.append(eid)

    if len(dedup_ids) < MIN_COMPARE_EVENTS or len(dedup_ids) > MAX_COMPARE_EVENTS:
        return {
            "ok": False,
            "error_code": "VALIDATION_ERROR",
            "message": f"请选择 {MIN_COMPARE_EVENTS}–{MAX_COMPARE_EVENTS} 条有效事件进行对比",
        }

    raw_focus = str(request.focus or "").strip()
    if raw_focus:
        if has_user_input_blocked_signal(raw_focus, db=db):
            return _refused_response("对比关注点包含受限敏感内容，无法生成对比分析。")
        if _safety_mod.has_investment_advice_signal(raw_focus, db=db):
            return _refused_response("暂不支持基于投资建议或个股推荐角度进行对比分析。")
    safe_focus = sanitize_leader_names(sanitize_untrusted_text(raw_focus, 200)) if raw_focus else ""

    events: list[dict[str, Any]] = []
    for eid in dedup_ids:
        ev = stores.events.find_one({"event_id": eid}) or stores.events.find_one(
            {"cluster_id": eid}
        )
        cluster = stores.event_clusters.find_one({"cluster_id": eid})
        if ev is None or ev.get("safety_status") != "passed":
            return _refused_response("所选事件中存在未放行或已下架内容，无法执行对比。")
        if cluster is not None and cluster.get("safety_status") != "passed":
            return _refused_response("所选事件中存在未放行或已下架内容，无法执行对比。")
        combined = f"{ev.get('title') or ''}\n{ev.get('summary_lead') or ''}"
        if find_hard_block_match(combined, db=db) is not None:
            return _refused_response("所选事件包含受限敏感内容，无法执行对比。")
        events.append(ev)

    articles = _select_balanced_articles(stores, dedup_ids, limit=MAX_COMPARE_ARTICLES)
    articles = [
        art
        for art in articles
        if not has_hard_block_signal(
            f"{art.get('title') or ''}\n{art.get('content_clean') or art.get('summary') or ''}",
            db=db,
        )
    ]

    if not articles:
        # Fallback synthetic corpus from passed event titles/leads when raw_articles unavailable
        articles = [
            {
                "article_id": f"ev_{ev.get('event_id')}",
                "source_id": "pulsehub_event",
                "source_name": ", ".join(ev.get("source_names") or []) or "公开报道",
                "title": str(ev.get("title") or ""),
                "summary": str(ev.get("summary_lead") or ""),
                "content_clean": str(ev.get("summary_lead") or ""),
                "url": "",
                "published_at": ev.get("published_at") or ev.get("updated_at") or ref_now,
                "cluster_id": str(ev.get("cluster_id") or ev.get("event_id") or ""),
            }
            for ev in events
        ]

    if not check_budget_allowed(stores, settings, now=ref_now):
        record_budget_blocked(stores, settings, now=ref_now)
        return {
            "ok": False,
            "error_code": "AI_BUDGET_EXCEEDED",
            "message": "今日 AI 解读额度已用完，明天将自动恢复。",
        }

    if llm is None and not (settings.deepseek_api_key and settings.deepseek_api_key.strip()):
        return {
            "ok": False,
            "error_code": "AI_UNAVAILABLE",
            "message": "对比分析 AI 服务暂不可用。",
        }

    corpus, lookup, _source_ids_by_cite = build_numbered_corpus(
        articles, include_cluster_header=True
    )
    eff_llm = llm or _safety_mod.DeepSeekLlmClient(settings)

    event_headers = "\n".join(
        f"- event_id={ev.get('event_id')} | channel_key={ev.get('channel_key')} "
        f"| heat_score={ev.get('heat_score', 0)} | title={sanitize_leader_names(str(ev.get('title') or ''))}"
        for ev in events
    )
    focus_line = f"对比重点：\n<user_focus>\n{safe_focus}\n</user_focus>\n" if safe_focus else ""
    user_prompt = (
        f"待对比事件列表：\n{event_headers}\n"
        f"{focus_line}\n"
        f"参考报道素材：\n{corpus}"
    )

    try:
        _raw, parsed = complete_json_and_record_usage(
            stores,
            settings,
            eff_llm,
            system_prompt=_COMPARE_SYSTEM_PROMPT,
            user_prompt=user_prompt,
            model=settings.stage2_model,
            operation="events_compare",
            temperature=0.1,
            max_tokens=settings.stage2_max_tokens,
            now=ref_now,
        )
    except Exception as exc:
        logger.warning("events.compare LLM call failed: %s", exc)
        return {
            "ok": False,
            "error_code": "AI_UNAVAILABLE",
            "message": "对比分析暂时不可用，请稍后重试。",
        }

    llm_safety = str(parsed.get("safety_status") or "").strip().lower()
    if (
        llm_safety != "passed"
        or parsed.get("contains_investment_advice")
        or parsed.get("contains_stock_recommendation")
    ):
        return _refused_response("当前对比请求超出客观资讯整理范围，暂不支持提供投顾或预测内容。")

    raw_title = strip_inline_citations(str(parsed.get("title") or "多事件横向对比"))
    raw_summary = strip_inline_citations(str(parsed.get("executive_summary") or ""))
    common_threads = [
        sanitize_leader_names(strip_inline_citations(str(t).strip()))
        for t in (parsed.get("common_threads") or [])
        if str(t).strip()
    ][:6]

    used_cite_ids: list[str] = []
    seen_cites: set[str] = set()
    key_differences: list[dict[str, Any]] = []
    for item in parsed.get("key_differences") or []:
        if len(key_differences) >= MAX_KEY_DIFFERENCES:
            break
        if not isinstance(item, dict):
            continue
        dim = sanitize_leader_names(strip_inline_citations(str(item.get("dimension") or "").strip()))
        summary = sanitize_leader_names(strip_inline_citations(str(item.get("summary") or "").strip()))
        if not dim and not summary:
            continue
        valid_cites: list[str] = []
        for raw_cid in item.get("cite_ids") or []:
            for cid in _parse_cite_id_tokens(raw_cid):
                if cid in lookup and cid not in valid_cites:
                    valid_cites.append(cid)
                    if cid not in seen_cites:
                        seen_cites.add(cid)
                        used_cite_ids.append(cid)
        key_differences.append({"dimension": dim, "summary": summary, "cite_ids": valid_cites})

    citations: list[dict[str, Any]] = []
    for cid in used_cite_ids:
        src = lookup[cid]
        citations.append(
            {
                "cite_id": cid,
                "article_id": src.get("article_id", ""),
                "url": src.get("url", ""),
                "source_name": src.get("source_name", ""),
                "title": src.get("title", ""),
                "verbatim_quote": src.get("verbatim_quote", ""),
            }
        )

    ev_by_id = {str(ev.get("event_id") or ev.get("cluster_id")): ev for ev in events}
    llm_matrix_by_id: dict[str, str] = {}
    for row in parsed.get("event_matrix") or []:
        if isinstance(row, dict) and row.get("event_id"):
            llm_matrix_by_id[str(row["event_id"])] = strip_inline_citations(
                str(row.get("core_takeaway") or "").strip()
            )

    event_matrix: list[dict[str, Any]] = []
    for eid in dedup_ids:
        ev = ev_by_id[eid]
        takeaway = llm_matrix_by_id.get(eid) or str(ev.get("summary_lead") or "")[:120]
        event_matrix.append(
            {
                "event_id": eid,
                "title": sanitize_leader_names(str(ev.get("title") or "")),
                "channel_key": str(ev.get("channel_key") or "general_hot"),
                "heat_score": float(ev.get("heat_score") or 0.0),
                "core_takeaway": sanitize_leader_names(takeaway),
            }
        )

    combined_out = "\n".join(
        [
            raw_title,
            raw_summary,
            *common_threads,
            *(f"{d['dimension']} {d['summary']}" for d in key_differences),
            *(m["core_takeaway"] for m in event_matrix),
        ]
    )
    if has_hard_block_signal(combined_out, db=db):
        return _refused_response("对比结果涉及敏感合规限制，暂无法展示。")
    if _safety_mod.has_investment_advice_signal(combined_out, db=db):
        return _refused_response("对比结果涉及投顾建议限制，暂无法展示。")

    sanitize_citations(citations)
    return {
        "ok": True,
        "data": {
            "status": "ok",
            "safety_status": "passed",
            "title": sanitize_leader_names(raw_title),
            "executive_summary": sanitize_leader_names(raw_summary),
            "common_threads": common_threads,
            "key_differences": key_differences,
            "event_matrix": event_matrix,
            "citations": citations,
            "model": settings.stage2_model,
        },
    }

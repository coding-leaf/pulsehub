"""In-corpus cited AI Q&A engine enforcing double Fail-Closed passed-corpus gating."""

from __future__ import annotations

import logging
import re
import time
import uuid
from datetime import datetime, timezone
from typing import Any, Literal

from pydantic import BaseModel, Field

from pulsehub_worker.ai import safety as _safety_mod
from pulsehub_worker.ai.budget import check_budget_allowed, record_budget_blocked
from pulsehub_worker.ai.citations import (
    audit_cited_text_and_items,
    build_numbered_corpus,
    sync_used_citations,
)
from pulsehub_worker.ai.embedder import Embedder, build_embedder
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
    redact_sensitive_text,
    sanitize_citations,
    sanitize_leader_names,
)
from pulsehub_worker.bus.streams import CURRENT_SCHEMA_VERSION
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)

MAX_QA_ARTICLES = 8
MAX_QA_KEY_POINTS = 5
QA_QDRANT_SCORE_THRESHOLD = 0.38
RADAR_QDRANT_SCORE_THRESHOLD = 0.35

INSUFFICIENT_EVIDENCE_ANSWER = (
    "目前收录的报道中暂时没有足够信息回答这个问题，可以换个关键词试试，或稍后再来看看最新进展。"
)
BUDGET_EXCEEDED_MESSAGE = "今日 AI 解读额度已用完，明天将自动恢复，欢迎届时再试。"
SAFETY_REFUSED_ANSWER = "当前问题超出资讯客观整理范围，暂不支持提供投资建议、个股推荐或价格预测。如需了解相关公司的公开财报、公告或行业动态，欢迎换个角度提问。"

_STOP_CHARS = set("的是在了和与及有为对把被让给向从到这那哪什么如何怎样为什么吗呢啊呀吧")
_ASCII_TOKEN_RE = re.compile(r"[a-zA-Z0-9_-]{2,}")
_CJK_SPAN_RE = re.compile(r"[\u4e00-\u9fff]{2,}")

_QA_SYSTEM_PROMPT = (
    f"{SHARED_OBSERVER_STANCE}\n"
    "请基于【参考报道素材】直接、客观地回答读者提问，遵循以下原则：\n"
    f"{SHARED_EVIDENCE_PRINCIPLES}\n"
    f"{SHARED_UNTRUSTED_BOUNDARY_RULE}\n"
    "- 合规与边界：涉及证券、资本市场或金融议题时仅客观陈述公开披露事实与产业影响；"
    '若问题涉及投顾建议、个股推荐、买卖评级、目标价预测或合规红线，将 safety_status 设为 "refused"；'
    "若素材不足以回答，将 insufficient_evidence 设为 true。\n"
    "- 回答结构（结论先行）：先直接给出明确回答与核心事实，再补充带溯源的支撑证据、数据口径与信息边界；"
    "语言自然简洁，需要点名媒体时直接使用媒体原名。\n"
    "- 引用规范：\n"
    "  * `answer` 中可核查陈述在句末标点前附 `[A{i}-S{j}]` 引用（如 `……[A1-S1]。`），每句精选 1–2 个最核心引用。\n"
    "  * `key_points` 提炼 2–5 条互不重复的高价值事实要点，每条简洁一句话并通过 `cite_id` 关联输入编号，`text` 本身保持纯净陈述。\n"
    "  * 所有引用编号必须严格来自输入素材。\n"
    "- 仅输出严格 JSON 对象：\n"
    "{\n"
    '  "insufficient_evidence": false,\n'
    '  "safety_status": "passed|refused",\n'
    '  "contains_investment_advice": false,\n'
    '  "answer": "结论先行、自然流畅的中文回答，关键事实句末附带 [A1-S1] 引用。",\n'
    '  "key_points": [\n'
    '    {"text": "提炼的关键事实要点", "cite_id": "A1-S1"}\n'
    "  ]\n"
    "}"
)


class QaTurn(BaseModel):
    """Single prior conversation turn for multi-turn Q&A grounding."""

    question: str = ""
    answer: str = ""


class QaRequest(BaseModel):
    """Typed Q&A request payload aligned with contracts/redis-streams.md (v1.1)."""

    user_id: str
    scope_type: Literal["global", "channel", "event", "radar", "library"]
    scope_id: str | None = None
    question: str
    channel_key: str | None = None
    radar_event_ids: list[str] = Field(default_factory=list)
    history: list[QaTurn] = Field(default_factory=list)


def _format_safe_history(history: list[QaTurn], db: Any | None = None) -> str:
    """Keep up to last 5 safe, sanitized conversation turns for multi-turn context."""
    if not history:
        return ""
    lines: list[str] = []
    for idx, turn in enumerate(history[-5:], start=1):
        raw_q = str(turn.question or "").strip()
        raw_a = str(turn.answer or "").strip()
        if not raw_q and not raw_a:
            continue
        combined = f"{raw_q}\n{raw_a}"
        if has_hard_block_signal(combined, db=db) or _safety_mod.has_investment_advice_signal(
            combined, db=db
        ):
            continue
        safe_q = sanitize_leader_names(sanitize_untrusted_text(raw_q, 300))
        safe_a = sanitize_leader_names(sanitize_untrusted_text(raw_a, 600))
        lines.append(f"[轮次{idx}] 问：{safe_q}\n[轮次{idx}] 答：{safe_a}")
    if not lines:
        return ""
    return (
        "历史对话上下文（仅用于指代消解，仍须严格以参考报道素材为准作答）：\n"
        "<conversation_history>\n"
        + "\n".join(lines)
        + "\n</conversation_history>\n\n"
    )


def _extract_search_terms(question: str) -> list[str]:
    terms: list[str] = []
    seen: set[str] = set()

    def _add(tok: str) -> None:
        t = tok.strip().lower()
        if len(t) >= 2 and t not in seen:
            seen.add(t)
            terms.append(t)

    for m in _ASCII_TOKEN_RE.finditer(question):
        _add(m.group(0))
    for m in _CJK_SPAN_RE.finditer(question):
        span = m.group(0)
        if len(span) <= 4:
            if not all(ch in _STOP_CHARS for ch in span):
                _add(span)
        for i in range(len(span) - 1):
            bg = span[i : i + 2]
            if not all(ch in _STOP_CHARS for ch in bg):
                _add(bg)
    return terms


def _load_event_scope_articles(stores: Any, cluster_id: str) -> list[dict[str, Any]]:
    cid = cluster_id.strip()
    if not cid:
        return []
    cluster = stores.event_clusters.find_one({"cluster_id": cid})
    if cluster is None or cluster.get("safety_status") != "passed":
        return []
    event_doc = stores.events.find_one({"cluster_id": cid}) or stores.events.find_one(
        {"event_id": cid}
    )
    if event_doc is not None and event_doc.get("safety_status") != "passed":
        return []

    by_id: dict[str, dict[str, Any]] = {}
    for art in stores.raw_articles.find({"cluster_id": cid, "safety_status": "passed"}):
        aid = str(art.get("article_id") or "")
        if aid:
            by_id[aid] = art
    art_ids = [str(aid) for aid in (cluster.get("article_ids") or []) if aid]
    if art_ids:
        for art in stores.raw_articles.find(
            {"article_id": {"$in": art_ids}, "safety_status": "passed"}
        ):
            aid = str(art.get("article_id") or "")
            if aid:
                by_id[aid] = art

    articles = list(by_id.values())
    articles.sort(
        key=lambda a: (
            ensure_utc(
                a.get("published_at") or a.get("fetched_at"),
                datetime.min.replace(tzinfo=timezone.utc),
            ),
            int(a.get("content_len") or 0),
        ),
        reverse=True,
    )
    return articles[:MAX_QA_ARTICLES]


def _article_search_haystack(art: dict[str, Any]) -> str:
    return " ".join(
        [
            str(art.get("title") or ""),
            str(art.get("summary") or ""),
            str(art.get("content_clean") or ""),
        ]
    ).lower()


def _filter_articles_lexically(
    articles: list[dict[str, Any]],
    question: str,
) -> list[dict[str, Any]]:
    terms = _extract_search_terms(question)
    if not terms:
        return []
    scored: list[tuple[int, dict[str, Any]]] = []
    for art in articles:
        haystack = _article_search_haystack(art)
        hits = sum(1 for t in terms if t in haystack)
        if hits > 0:
            scored.append((hits, art))
    scored.sort(key=lambda item: item[0], reverse=True)
    return [item[1] for item in scored[:MAX_QA_ARTICLES]]


def _load_radar_scope_articles(
    stores: Any,
    settings: WorkerSettings,
    request: QaRequest,
    embedder: Embedder | None,
) -> list[dict[str, Any]]:
    raw_ids = [str(eid).strip() for eid in request.radar_event_ids if str(eid).strip()]
    if not raw_ids:
        return []

    # Resolve event_id -> cluster_id (handles event_id != cluster_id) with Fail-Closed events check.
    cluster_ids: list[str] = []
    seen_cids: set[str] = set()
    event_cache: dict[str, str | None] = {}
    for eid in raw_ids:
        ev = stores.events.find_one({"event_id": eid}) or stores.events.find_one(
            {"cluster_id": eid}
        )
        if ev is not None and ev.get("safety_status") != "passed":
            continue
        cid = str((ev or {}).get("cluster_id") or eid).strip()
        if not cid:
            continue
        if cid not in event_cache:
            if ev is not None and str(ev.get("cluster_id") or "") == cid:
                event_cache[cid] = ev.get("safety_status")
            else:
                ev_by_cid = stores.events.find_one({"cluster_id": cid}) or stores.events.find_one(
                    {"event_id": cid}
                )
                event_cache[cid] = ev_by_cid.get("safety_status") if ev_by_cid is not None else "passed"
        if event_cache[cid] != "passed":
            continue
        if cid not in seen_cids:
            seen_cids.add(cid)
            cluster_ids.append(cid)

    if not cluster_ids:
        return []

    articles = stores.mongo_store.list_passed_articles_for_clusters(cluster_ids, limit=32)
    if not articles:
        return []

    # Double Fail-Closed: exclude articles whose parent events doc exists and is not passed.
    passed_articles = [
        art
        for art in articles
        if event_cache.get(str(art.get("cluster_id") or ""), "passed") == "passed"
    ]
    if not passed_articles:
        return []

    is_library = request.scope_type == "library"
    eff_embedder = embedder or build_embedder(settings)
    if eff_embedder is not None and getattr(stores, "qdrant", None) is not None:
        try:
            q_vec = eff_embedder.embed_texts([request.question])[0]
            passed_cids = sorted(
                {str(a.get("cluster_id")) for a in passed_articles if a.get("cluster_id")}
            )
            hits = stores.qdrant_store.search_passed_articles(
                q_vec,
                limit=16,
                cluster_ids=passed_cids,
                score_threshold=RADAR_QDRANT_SCORE_THRESHOLD,
            )
            if hits:
                by_id = {
                    str(a.get("article_id")): a for a in passed_articles if a.get("article_id")
                }
                ranked: list[dict[str, Any]] = []
                seen: set[str] = set()
                for hit in hits:
                    aid = str(hit["payload"].get("article_id") or "")
                    if aid in by_id and aid not in seen:
                        seen.add(aid)
                        ranked.append(by_id[aid])
                if is_library:
                    if ranked:
                        return ranked[:MAX_QA_ARTICLES]
                else:
                    for art in passed_articles:
                        aid = str(art.get("article_id") or "")
                        if aid and aid not in seen:
                            seen.add(aid)
                            ranked.append(art)
                    return ranked[:MAX_QA_ARTICLES]
        except Exception as exc:
            logger.warning(
                "%s QA semantic ranking fallback to %s: %s",
                request.scope_type,
                "lexical" if is_library else "recency",
                exc,
            )

    if is_library:
        return _filter_articles_lexically(passed_articles, request.question)
    return passed_articles[:MAX_QA_ARTICLES]


def _keyword_fallback_search(
    stores: Any,
    question: str,
    *,
    channel_key: str | None = None,
) -> list[dict[str, Any]]:
    terms = _extract_search_terms(question)
    if not terms:
        return []

    query: dict[str, Any] = {"safety_status": "passed"}
    if channel_key:
        query["channel_key"] = channel_key
    candidates = list(stores.raw_articles.find(query))
    if not candidates:
        return []

    cluster_ids = sorted({str(c.get("cluster_id")) for c in candidates if c.get("cluster_id")})
    passed_clusters = (
        {
            str(c.get("cluster_id"))
            for c in stores.event_clusters.find(
                {"cluster_id": {"$in": cluster_ids}, "safety_status": "passed"}
            )
            if c.get("cluster_id")
        }
        if cluster_ids
        else set()
    )

    scored: list[tuple[int, datetime, dict[str, Any]]] = []
    for art in candidates:
        cid = art.get("cluster_id")
        if not cid or str(cid) not in passed_clusters:
            continue
        haystack = _article_search_haystack(art)
        hits = sum(1 for t in terms if t in haystack)
        if hits > 0:
            scored.append(
                (
                    hits,
                    ensure_utc(
                        art.get("published_at") or art.get("fetched_at"),
                        datetime.min.replace(tzinfo=timezone.utc),
                    ),
                    art,
                )
            )
    scored.sort(key=lambda item: (item[0], item[1]), reverse=True)
    return [item[2] for item in scored[:MAX_QA_ARTICLES]]


def _load_global_or_channel_articles(
    stores: Any,
    settings: WorkerSettings,
    request: QaRequest,
    embedder: Embedder | None,
) -> list[dict[str, Any]]:
    eff_channel = request.channel_key or (
        request.scope_id if request.scope_type == "channel" else None
    )
    eff_embedder = embedder or build_embedder(settings)
    if eff_embedder is not None and getattr(stores, "qdrant", None) is not None:
        try:
            q_vec = eff_embedder.embed_texts([request.question])[0]
            hits = stores.qdrant_store.search_passed_articles(
                q_vec,
                limit=20,
                channel_key=eff_channel,
                score_threshold=QA_QDRANT_SCORE_THRESHOLD,
            )
            hit_ids = [
                str(h["payload"].get("article_id") or "")
                for h in hits
                if h["payload"].get("article_id")
            ]
            verified = stores.mongo_store.list_passed_articles_by_ids(
                hit_ids, channel_key=eff_channel
            )
            return verified[:MAX_QA_ARTICLES]
        except Exception as exc:
            logger.warning(
                "Qdrant/Embedder QA search failed, falling back to keyword search: %s", exc
            )

    return _keyword_fallback_search(stores, request.question, channel_key=eff_channel)


def _persist_and_build_reply(
    stores: Any,
    *,
    qa_id: str,
    request: QaRequest,
    question_to_store: str | None = None,
    answer: str,
    key_points: list[dict[str, Any]],
    citations: list[dict[str, Any]],
    insufficient_evidence: bool,
    safety_status: str,
    model: str | None,
    latency_ms: int,
    ref_now: datetime,
) -> dict[str, Any]:
    created_at_iso = ref_now.strftime("%Y-%m-%dT%H:%M:%SZ")
    safe_question = question_to_store if question_to_store is not None else request.question
    stores.mongo_store.insert_qa_log(
        {
            "qa_id": qa_id,
            "user_id": request.user_id,
            "scope_type": request.scope_type,
            "scope_id": request.scope_id,
            "question": safe_question,
            "answer": answer,
            "key_points": key_points,
            "citations": citations,
            "insufficient_evidence": insufficient_evidence,
            "safety_status": safety_status,
            "model": model,
            "latency_ms": latency_ms,
            "created_at": ref_now,
            "schema_version": CURRENT_SCHEMA_VERSION,
        }
    )
    return {
        "ok": True,
        "data": {
            "qa_id": qa_id,
            "scope_type": request.scope_type,
            "scope_id": request.scope_id,
            "question": safe_question,
            "answer": answer,
            "key_points": key_points,
            "citations": citations,
            "insufficient_evidence": insufficient_evidence,
            "safety_status": safety_status,
            "created_at": created_at_iso,
        },
    }


def answer_question(
    stores: Any,
    request: QaRequest,
    *,
    llm: LlmClient | None = None,
    embedder: Embedder | None = None,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Execute double Fail-Closed in-corpus cited Q&A with budget guard and citation audit."""
    started = time.perf_counter()
    ref_now = ensure_utc(now) or utc_now()

    settings = getattr(stores, "settings", None) or WorkerSettings()
    db = resolve_mongo_db(stores)
    qa_id = f"qa_{uuid.uuid4().hex[:12]}"

    # Mandatory built-in + dynamic user-input guard (Tier-1 + Tier-2): refuse and redact immediately.
    if has_user_input_blocked_signal(request.question, db=db):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            question_to_store=redact_sensitive_text("sensitive"),
            answer="当前提问包含受限敏感内容，无法生成回答。",
            key_points=[],
            citations=[],
            insufficient_evidence=False,
            safety_status="refused",
            model=None,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )

    # Fail-Closed investment advice pre-check: refuse and redact without calling LLM.
    if _safety_mod.has_investment_advice_signal(request.question, db=db):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            question_to_store=redact_sensitive_text("investment_advice"),
            answer=SAFETY_REFUSED_ANSWER,
            key_points=[],
            citations=[],
            insufficient_evidence=False,
            safety_status="refused",
            model=None,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )

    if request.scope_type == "event":
        articles = _load_event_scope_articles(stores, request.scope_id or "")
    elif request.scope_type in ("radar", "library"):
        articles = _load_radar_scope_articles(stores, settings, request, embedder)
    else:
        articles = _load_global_or_channel_articles(stores, settings, request, embedder)

    articles = [
        art
        for art in articles
        if not has_hard_block_signal(
            f"{art.get('title') or ''}\n{art.get('content_clean') or art.get('summary') or ''}",
            db=db,
        )
    ]

    if not articles:
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            answer=INSUFFICIENT_EVIDENCE_ANSWER,
            key_points=[],
            citations=[],
            insufficient_evidence=True,
            safety_status="passed",
            model=None,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )

    if not check_budget_allowed(stores, settings, now=ref_now):
        record_budget_blocked(stores, settings, now=ref_now)
        return {
            "ok": False,
            "error_code": "AI_BUDGET_EXCEEDED",
            "message": BUDGET_EXCEEDED_MESSAGE,
        }

    corpus, lookup, _source_ids_by_cite = build_numbered_corpus(articles)
    eff_llm = llm or _safety_mod.DeepSeekLlmClient(settings)
    history_block = _format_safe_history(request.history, db=db)
    safe_question = sanitize_leader_names(sanitize_untrusted_text(request.question, 500))
    user_prompt = (
        f"scope_type={request.scope_type} | scope_id={request.scope_id or ''}\n"
        f"{history_block}"
        f"读者提问：\n<user_question>\n{safe_question}\n</user_question>\n\n"
        f"参考报道素材：\n{corpus}"
    )

    try:
        _raw_resp, parsed = complete_json_and_record_usage(
            stores,
            settings,
            eff_llm,
            system_prompt=_QA_SYSTEM_PROMPT,
            user_prompt=user_prompt,
            model=settings.stage2_model,
            operation="ai_qa",
            temperature=0.1,
            max_tokens=settings.stage2_max_tokens,
            now=ref_now,
        )
    except Exception as exc:
        logger.warning("QA LLM completion/parse failed qa_id=%s err=%s", qa_id, exc)
        return {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "AI 问答暂时不可用，请稍后重试",
        }

    llm_safety = str(parsed.get("safety_status") or "").strip().lower()
    if (
        llm_safety != "passed"
        or parsed.get("contains_investment_advice")
        or parsed.get("contains_stock_recommendation")
    ):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            answer=SAFETY_REFUSED_ANSWER,
            key_points=[],
            citations=[],
            insufficient_evidence=False,
            safety_status="refused",
            model=settings.stage2_model,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )

    audited_answer, audited_kps, citations, _stripped = audit_cited_text_and_items(
        text=str(parsed.get("answer") or ""),
        raw_items=parsed.get("key_points") or [],
        lookup=lookup,
        item_text_key="text",
    )

    dedup_kps: list[dict[str, Any]] = []
    seen_kp_texts: set[str] = set()
    for kp in audited_kps:
        norm = re.sub(r"\s+", " ", str(kp.get("text") or "")).strip()
        if not norm or norm in seen_kp_texts:
            continue
        seen_kp_texts.add(norm)
        dedup_kps.append(kp)
        if len(dedup_kps) >= MAX_QA_KEY_POINTS:
            break
    audited_kps = dedup_kps
    citations = sync_used_citations(audited_answer, audited_kps, citations)
    if request.scope_type == "event" and request.scope_id:
        for cite in citations:
            if not cite.get("event_id"):
                cite["event_id"] = request.scope_id

    combined_output = f"{audited_answer}\n" + "\n".join(kp["text"] for kp in audited_kps)
    if has_hard_block_signal(combined_output, db=db):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            answer="当前内容涉及敏感合规限制，暂无法展示相关回答。",
            key_points=[],
            citations=[],
            insufficient_evidence=False,
            safety_status="refused",
            model=settings.stage2_model,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )
    if _safety_mod.has_investment_advice_signal(combined_output, db=db):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            answer=SAFETY_REFUSED_ANSWER,
            key_points=[],
            citations=[],
            insufficient_evidence=False,
            safety_status="refused",
            model=settings.stage2_model,
            latency_ms=latency_ms,
            ref_now=ref_now,
        )

    # Tier-2 deterministic post-processing: sanitize direct state leader names.
    audited_answer = sanitize_leader_names(audited_answer)
    for kp in audited_kps:
        kp["text"] = sanitize_leader_names(str(kp.get("text") or ""))
    sanitize_citations(citations)

    insufficient = bool(parsed.get("insufficient_evidence")) or (
        not audited_answer and not citations
    )
    if insufficient and not citations:
        audited_answer = INSUFFICIENT_EVIDENCE_ANSWER
        audited_kps = []

    latency_ms = int((time.perf_counter() - started) * 1000)
    return _persist_and_build_reply(
        stores,
        qa_id=qa_id,
        request=request,
        answer=audited_answer or INSUFFICIENT_EVIDENCE_ANSWER,
        key_points=audited_kps,
        citations=citations,
        insufficient_evidence=insufficient,
        safety_status="passed",
        model=settings.stage2_model,
        latency_ms=latency_ms,
        ref_now=ref_now,
    )

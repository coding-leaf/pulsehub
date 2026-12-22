"""In-corpus cited AI Q&A engine enforcing double Fail-Closed passed-corpus gating."""

from __future__ import annotations

import logging
import re
import time
import uuid
from datetime import datetime, timezone
from typing import Any, Literal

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
from pulsehub_worker.pipeline.clustering import Embedder, SiliconFlowEmbedder

logger = logging.getLogger(__name__)

MAX_QA_ARTICLES = 8
MAX_QA_KEY_POINTS = 5
QA_QDRANT_SCORE_THRESHOLD = 0.38
RADAR_QDRANT_SCORE_THRESHOLD = 0.35

INSUFFICIENT_EVIDENCE_ANSWER = (
    "目前收录的报道中暂时没有足够信息回答这个问题，可以换个关键词试试，或稍后再来看看最新进展。"
)
BUDGET_EXCEEDED_MESSAGE = "今日 AI 解读额度已用完，明天将自动恢复，欢迎届时再试。"
SAFETY_REFUSED_ANSWER = (
    "当前问题超出资讯客观整理范围，暂不支持提供投资建议、个股推荐或价格预测。如需了解相关公司的公开财报、公告或行业动态，欢迎换个角度提问。"
)

_STOP_CHARS = set("的是在了和与及有为对把被让给向从到这那哪什么如何怎样为什么吗呢啊呀吧")
_ASCII_TOKEN_RE = re.compile(r"[a-zA-Z0-9_-]{2,}")
_CJK_SPAN_RE = re.compile(r"[\u4e00-\u9fff]{2,}")

_QA_SYSTEM_PROMPT = """你是 PulseHub 的资深新闻编辑助手，负责基于参考报道素材直接、客观地回答读者提问。
你必须严格遵守以下规则：
1. 严格基于用户提供的【参考报道素材】作答，不引入外部知识、不主观臆测、不编造数据。
2. 严禁提供任何证券投顾、个股推荐、买卖评级、目标价预测或真伪裁定；若问题涉及政治红线、分裂、邪教、暴恐、黄赌毒或诱导投顾内容，将 safety_status 设为 "refused"；若素材不足以回答，将 insufficient_evidence 设为 true。
   - 涉及党和国家领导人正式政务、外事活动时，严禁在回答和要点中直呼领导人姓名，请统一使用中性正式称谓（如“国家领导人”“中方领导人”“国务院领导人”“有关部门”）。
3. 写作风格要求自然、克制、开门见山：
   - 直接给出结论和核心事实，严禁以“根据已审核语料”“从已审核语料看”“站内已审核信源”“综上所述”“总体而言”“值得注意的是”等套话开头或收尾。
   - 正文和要点中严禁出现“语料”“系统编号”“首篇报道”“第二篇报道”或裸露编号（如“（A1、A2）”“与A1一致”）；需要点名媒体时直接使用媒体原名。
   - 使用自然流畅的简体中文，避免机械复读。
4. 引用规范：
   - 仅使用 `[A{i}-S{j}]` 作为句末引用标记，放在句末标点前（例如 `……[A1-S1]。`），每句最多 1–2 个最核心引用，避免在句中打断阅读或堆叠 3 个以上标记。
   - `key_points` 提炼 2–5 条互不重复的高价值事实要点，每条简洁一句话并填写准确的 `cite_id`，不要逐字复述 `answer`。
   - 所有引用编号必须严格来自输入素材，严禁编造。
5. 仅输出严格 JSON 对象：
{
  "insufficient_evidence": false,
  "safety_status": "passed|refused",
  "contains_investment_advice": false,
  "answer": "开门见山、自然流畅的中文新闻回答，关键事实句末附带 [A1-S1] 引用。",
  "key_points": [
    {"text": "提炼的关键事实要点", "cite_id": "A1-S1"}
  ]
}"""


class QaRequest(BaseModel):
    """Typed Q&A request payload aligned with contracts/redis-streams.md (v1.1)."""

    user_id: str
    scope_type: Literal["global", "channel", "event", "radar"]
    scope_id: str | None = None
    question: str
    channel_key: str | None = None
    radar_event_ids: list[str] = Field(default_factory=list)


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


def _ensure_utc_dt(value: Any) -> datetime:
    if isinstance(value, datetime):
        return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)
    return datetime.min.replace(tzinfo=timezone.utc)


def _load_event_scope_articles(stores: Any, cluster_id: str) -> list[dict[str, Any]]:
    cid = cluster_id.strip()
    if not cid:
        return []
    cluster = stores.event_clusters.find_one({"cluster_id": cid})
    if cluster is None or cluster.get("safety_status") != "passed":
        return []
    event_doc = stores.events.find_one({"cluster_id": cid}) or stores.events.find_one({"event_id": cid})
    if event_doc is not None and event_doc.get("safety_status") != "passed":
        return []

    by_id: dict[str, dict[str, Any]] = {}
    for art in stores.raw_articles.find({"cluster_id": cid, "safety_status": "passed"}):
        aid = str(art.get("article_id") or "")
        if aid:
            by_id[aid] = art
    art_ids = [str(aid) for aid in (cluster.get("article_ids") or []) if aid]
    if art_ids:
        for art in stores.raw_articles.find({"article_id": {"$in": art_ids}, "safety_status": "passed"}):
            aid = str(art.get("article_id") or "")
            if aid:
                by_id[aid] = art

    articles = list(by_id.values())
    articles.sort(
        key=lambda a: (
            _ensure_utc_dt(a.get("published_at") or a.get("fetched_at")),
            int(a.get("content_len") or 0),
        ),
        reverse=True,
    )
    return articles[:MAX_QA_ARTICLES]


def _load_radar_scope_articles(
    stores: Any,
    settings: WorkerSettings,
    request: QaRequest,
    embedder: Embedder | None,
) -> list[dict[str, Any]]:
    event_ids = [str(eid).strip() for eid in request.radar_event_ids if str(eid).strip()]
    if not event_ids:
        return []
    articles = stores.mongo_store.list_passed_articles_for_clusters(event_ids, limit=32)
    if not articles:
        return []

    # Exclude articles whose events doc exists and is not passed (double Fail-Closed).
    passed_articles: list[dict[str, Any]] = []
    event_cache: dict[str, str | None] = {}
    for art in articles:
        cid = str(art.get("cluster_id") or "")
        if cid not in event_cache:
            ev = stores.events.find_one({"cluster_id": cid}) or stores.events.find_one({"event_id": cid})
            event_cache[cid] = ev.get("safety_status") if ev is not None else "passed"
        if event_cache[cid] == "passed":
            passed_articles.append(art)

    if not passed_articles:
        return []

    eff_embedder = embedder or (
        SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
    )
    if eff_embedder is not None and getattr(stores, "qdrant", None) is not None:
        try:
            q_vec = eff_embedder.embed_texts([request.question])[0]
            passed_cids = sorted({str(a.get("cluster_id")) for a in passed_articles if a.get("cluster_id")})
            hits = stores.qdrant_store.search_passed_articles(
                q_vec,
                limit=16,
                cluster_ids=passed_cids,
                score_threshold=RADAR_QDRANT_SCORE_THRESHOLD,
            )
            if hits:
                by_id = {str(a.get("article_id")): a for a in passed_articles if a.get("article_id")}
                ranked: list[dict[str, Any]] = []
                seen: set[str] = set()
                for hit in hits:
                    aid = str(hit["payload"].get("article_id") or "")
                    if aid in by_id and aid not in seen:
                        seen.add(aid)
                        ranked.append(by_id[aid])
                for art in passed_articles:
                    aid = str(art.get("article_id") or "")
                    if aid and aid not in seen:
                        seen.add(aid)
                        ranked.append(art)
                return ranked[:MAX_QA_ARTICLES]
        except Exception as exc:
            logger.warning("radar QA semantic ranking fallback to recency: %s", exc)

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
        haystack = " ".join(
            [
                str(art.get("title") or ""),
                str(art.get("summary") or ""),
                str(art.get("content_clean") or ""),
            ]
        ).lower()
        hits = sum(1 for t in terms if t in haystack)
        if hits > 0:
            scored.append(
                (hits, _ensure_utc_dt(art.get("published_at") or art.get("fetched_at")), art)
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
    eff_embedder = embedder or (
        SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None
    )
    if eff_embedder is not None and getattr(stores, "qdrant", None) is not None:
        try:
            q_vec = eff_embedder.embed_texts([request.question])[0]
            hits = stores.qdrant_store.search_passed_articles(
                q_vec,
                limit=20,
                channel_key=eff_channel,
                score_threshold=QA_QDRANT_SCORE_THRESHOLD,
            )
            hit_ids = [str(h["payload"].get("article_id") or "") for h in hits if h["payload"].get("article_id")]
            verified = stores.mongo_store.list_passed_articles_by_ids(
                hit_ids, channel_key=eff_channel
            )
            return verified[:MAX_QA_ARTICLES]
        except Exception as exc:
            logger.warning("Qdrant/Embedder QA search failed, falling back to keyword search: %s", exc)

    return _keyword_fallback_search(stores, request.question, channel_key=eff_channel)


def _persist_and_build_reply(
    stores: Any,
    *,
    qa_id: str,
    request: QaRequest,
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
    stores.mongo_store.insert_qa_log(
        {
            "qa_id": qa_id,
            "user_id": request.user_id,
            "scope_type": request.scope_type,
            "scope_id": request.scope_id,
            "question": request.question,
            "answer": answer,
            "key_points": key_points,
            "citations": citations,
            "insufficient_evidence": insufficient_evidence,
            "safety_status": safety_status,
            "model": model,
            "latency_ms": latency_ms,
            "created_at": ref_now,
            "schema_version": "0.5",
        }
    )
    return {
        "ok": True,
        "data": {
            "qa_id": qa_id,
            "scope_type": request.scope_type,
            "scope_id": request.scope_id,
            "question": request.question,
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
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=timezone.utc)
    else:
        ref_now = ref_now.astimezone(timezone.utc)

    settings = getattr(stores, "settings", None) or WorkerSettings()
    qa_id = f"qa_{uuid.uuid4().hex[:12]}"

    # Mandatory built-in Tier-1 guard: refuse immediately without calling LLM.
    if has_hard_block_signal(request.question):
        latency_ms = int((time.perf_counter() - started) * 1000)
        return _persist_and_build_reply(
            stores,
            qa_id=qa_id,
            request=request,
            answer="当前提问包含受限敏感内容，无法生成回答。",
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
    elif request.scope_type == "radar":
        articles = _load_radar_scope_articles(stores, settings, request, embedder)
    else:
        articles = _load_global_or_channel_articles(stores, settings, request, embedder)

    articles = [
        art
        for art in articles
        if not has_hard_block_signal(f"{art.get('title') or ''}\n{art.get('content_clean') or art.get('summary') or ''}")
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

    if not BudgetGuard.check_and_allow(stores, settings, now=ref_now):
        BudgetGuard.record_usage(stores, settings, blocked=True, now=ref_now)
        return {
            "ok": False,
            "error_code": "AI_BUDGET_EXCEEDED",
            "message": BUDGET_EXCEEDED_MESSAGE,
        }

    corpus, lookup, _source_ids_by_cite = build_numbered_corpus(articles)
    eff_llm = llm or DeepSeekLlmClient(settings)
    user_prompt = (
        f"scope_type={request.scope_type} | scope_id={request.scope_id or ''}\n"
        f"读者提问：{request.question}\n\n"
        f"参考报道素材：\n{corpus}"
    )

    try:
        raw_resp = eff_llm.complete_json(
            _QA_SYSTEM_PROMPT,
            user_prompt,
            model=settings.stage2_model,
            temperature=0.1,
            max_tokens=settings.stage2_max_tokens,
        )
        p_tok, c_tok = estimate_usage_tokens(
            eff_llm, f"{_QA_SYSTEM_PROMPT}\n{user_prompt}", raw_resp
        )
        BudgetGuard.record_usage(
            stores,
            settings,
            prompt_tokens=p_tok,
            completion_tokens=c_tok,
            operation="ai_qa",
            now=ref_now,
        )
        parsed = parse_json_object(raw_resp)
    except Exception as exc:
        logger.warning("QA LLM completion/parse failed qa_id=%s err=%s", qa_id, exc)
        return {
            "ok": False,
            "error_code": "INTERNAL_ERROR",
            "message": "AI 问答暂时不可用，请稍后重试",
        }

    llm_safety = str(parsed.get("safety_status") or "passed").strip().lower()
    if (
        llm_safety == "refused"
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
    if has_hard_block_signal(combined_output):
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
    if has_investment_advice_signal(combined_output):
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
    for cite in citations:
        cite["title"] = sanitize_leader_names(str(cite.get("title") or ""))
        cite["verbatim_quote"] = sanitize_leader_names(str(cite.get("verbatim_quote") or ""))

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

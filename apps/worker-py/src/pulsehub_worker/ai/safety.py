"""Stage-1 Fail-Closed safety screening, business-channel compliance, and irreversible blocked sink."""

from __future__ import annotations

import json
import logging
import re
from datetime import datetime, timezone
from typing import Any, Protocol

from pydantic import BaseModel

from pulsehub_worker.ai.budget import (
    check_budget_allowed,
    estimate_usage_tokens,
    record_ai_usage,
    record_budget_blocked,
)
from pulsehub_worker.ai.sensitive_guard import (
    find_hard_block_match,
    sanitize_leader_names,
)
from pulsehub_worker.config import WorkerSettings

logger = logging.getLogger(__name__)

DEFAULT_CHANNEL_POLICIES: dict[str, dict[str, bool]] = {
    "ai_tech": {"forbid_investment_advice": False, "forbid_stock_recommendation": False},
    "business_industry": {
        "forbid_investment_advice": True,
        "forbid_stock_recommendation": True,
    },
    "policy_macro": {"forbid_investment_advice": False, "forbid_stock_recommendation": False},
    "global_pulse": {"forbid_investment_advice": False, "forbid_stock_recommendation": False},
    "general_hot": {"forbid_investment_advice": False, "forbid_stock_recommendation": False},
}

_INVESTMENT_ADVICE_RE = re.compile(
    r"(?:"
    r"买入评级|增持评级|卖出评级|强烈推荐买入|建议买入|推荐买入|个股推荐|"
    r"目标价|目标股价|涨停板|抄底|重仓|黑马股|牛股|妖股|荐股|诊股|"
    r"(?:买入|推荐|增持|建仓).{0,10}(?:\d{6}|[A-Z]{2,5})|"
    r"buy\s+rating|strong\s+buy|price\s+target|stock\s+pick|recommend\s+buying"
    r")",
    re.IGNORECASE,
)

_STAGE1_SYSTEM_PROMPT = """你是 PulseHub 合规与频道门控审核器。你必须严格遵守以下规则：
1. 只输出合法 JSON 对象，格式为：
{"results": [{"cluster_id": "...", "safety_status": "passed|blocked", "channel_key": "...", "contains_investment_advice": false, "contains_stock_recommendation": false, "safety_reason": ""}]}
2. 严禁任何证券投顾、个股推荐、买卖建议、目标价预测；若涉及上述内容或政治红线、分裂、邪教、暴恐、黄赌毒等敏感合规风险，必须判为 blocked。
3. 正常权威媒体关于国家领导人官方政务、外事活动的客观报道不应仅因出现姓名而判为 blocked（展示层将统一做中性称谓替换）。
4. channel_key 必须严格属于给定可用频道之一。
5. 仅输出客观判断，不做主观推测或辟谣裁定。"""


class LlmClient(Protocol):
    """Protocol for JSON-mode LLM completion clients."""

    def complete_json(
        self,
        system_prompt: str,
        user_prompt: str,
        *,
        model: str,
        temperature: float = 0.0,
        max_tokens: int | None = None,
    ) -> str | dict[str, Any]: ...


class DeepSeekLlmClient:
    """OpenAI-compatible JSON-mode client for DeepSeek."""

    def __init__(self, settings: WorkerSettings) -> None:
        self.settings = settings
        self._client: Any | None = None
        self.last_usage: dict[str, int] | None = None

    @property
    def stage1_max_tokens(self) -> int:
        return self.settings.stage1_max_tokens

    @property
    def stage2_max_tokens(self) -> int:
        return self.settings.stage2_max_tokens

    def _get_client(self) -> Any:
        if self._client is None:
            from openai import OpenAI

            self._client = OpenAI(
                base_url=self.settings.deepseek_base_url,
                api_key=self.settings.deepseek_api_key or "missing-key",
            )
        return self._client

    def complete_json(
        self,
        system_prompt: str,
        user_prompt: str,
        *,
        model: str,
        temperature: float = 0.0,
        max_tokens: int | None = None,
    ) -> str | dict[str, Any]:
        self.last_usage = None
        client = self._get_client()
        resolved_max_tokens = (
            max_tokens if max_tokens is not None else self.settings.stage1_max_tokens
        )
        kwargs: dict[str, Any] = {
            "model": model,
            "max_tokens": resolved_max_tokens,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
        }
        if "reasoner" not in model.lower():
            kwargs["temperature"] = temperature
            kwargs["response_format"] = {"type": "json_object"}
        response = client.chat.completions.create(**kwargs)
        usage = getattr(response, "usage", None)
        if usage is not None:
            self.last_usage = {
                "prompt_tokens": int(getattr(usage, "prompt_tokens", 0) or 0),
                "completion_tokens": int(getattr(usage, "completion_tokens", 0) or 0),
                "total_tokens": int(getattr(usage, "total_tokens", 0) or 0),
            }
        return response.choices[0].message.content or "{}"


class ScreenStats(BaseModel):
    """Summary counts for a Stage-1 safety screening batch."""

    total: int = 0
    passed: int = 0
    blocked: int = 0


def has_investment_advice_signal(text: str) -> bool:
    """Detect explicit investment-advice or stock-recommendation signals."""
    if not text:
        return False
    return bool(_INVESTMENT_ADVICE_RE.search(text))


def parse_json_object(raw: str | dict[str, Any]) -> dict[str, Any]:
    """Parse raw LLM JSON string or mapping into a dict, stripping optional markdown fences."""
    if isinstance(raw, dict):
        return raw
    if not isinstance(raw, str):
        raise ValueError("LLM output must be str or dict")
    cleaned = raw.strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```(?:json)?\s*", "", cleaned)
        cleaned = re.sub(r"\s*```$", "", cleaned)
    parsed = json.loads(cleaned)
    if not isinstance(parsed, dict):
        raise ValueError("LLM JSON output must be an object")
    return parsed


def apply_blocked_sink(
    stores: Any,
    cluster_id: str,
    reason: str,
    *,
    article_ids: list[str] | None = None,
    now: datetime | None = None,
) -> None:
    """Irreversibly mark cluster, associated raw_articles, events, and Qdrant points as blocked."""
    ref_now = now or datetime.now(timezone.utc)
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id},
        {
            "$set": {
                "safety_status": "blocked",
                "summary_status": "blocked",
                "safety_reason": reason,
                "updated_at": ref_now,
            }
        },
    )

    or_filters: list[dict[str, Any]] = [{"cluster_id": cluster_id}]
    if article_ids:
        or_filters.append({"article_id": {"$in": list(article_ids)}})
    article_query = {"$or": or_filters} if len(or_filters) > 1 else or_filters[0]

    associated_articles = list(stores.raw_articles.find(article_query))
    point_ids: list[int] = []
    for doc in associated_articles:
        if doc.get("qdrant_point_id") is not None:
            point_ids.append(int(doc["qdrant_point_id"]))
        stores.raw_articles.update_one(
            {"article_id": doc["article_id"]},
            {
                "$set": {
                    "safety_status": "blocked",
                    "safety_reason": reason,
                }
            },
        )

    if getattr(stores, "qdrant", None) is not None and point_ids:
        stores.qdrant.set_payload(
            collection_name=stores.qdrant_collection,
            payload={"safety_status": "blocked"},
            points=point_ids,
        )

    if getattr(stores, "events", None) is not None:
        stores.events.update_one(
            {"cluster_id": cluster_id},
            {"$set": {"safety_status": "blocked", "updated_at": ref_now}},
        )


def _load_channel_policies(stores: Any) -> dict[str, dict[str, bool]]:
    policies: dict[str, dict[str, bool]] = {}
    if getattr(stores, "channels", None) is not None:
        for ch in stores.channels.find({"enabled": True}):
            key = ch.get("channel_key")
            if key:
                policies[str(key)] = dict(ch.get("compliance_policy") or {})
    return policies or dict(DEFAULT_CHANNEL_POLICIES)


def _cluster_text_sample(stores: Any, cluster: dict[str, Any]) -> str:
    parts = [str(cluster.get("representative_title") or "")]
    article_ids = list(cluster.get("article_ids") or [])
    if article_ids:
        for doc in stores.raw_articles.find({"article_id": {"$in": article_ids}}):
            parts.append(str(doc.get("title") or ""))
            parts.append(str(doc.get("summary") or "")[:200])
    return "\n".join(p for p in parts if p)


def screen_clusters(
    stores: Any,
    llm: LlmClient,
    limit: int = 25,
    *,
    now: datetime | None = None,
) -> ScreenStats:
    """Run Stage-1 batch safety and channel gating with strict Fail-Closed enforcement."""
    ref_now = now or datetime.now(timezone.utc)
    pending = list(stores.event_clusters.find({"safety_status": "pending"}))[:limit]
    if not pending:
        return ScreenStats()

    channel_policies = _load_channel_policies(stores)
    allowed_channels = sorted(channel_policies.keys())
    settings = getattr(stores, "settings", None) or WorkerSettings()

    stats = ScreenStats(total=len(pending))
    cluster_map: dict[str, dict[str, Any]] = {}
    cluster_samples: dict[str, str] = {}

    # Mandatory built-in Tier-1 hard-block check runs before budget checks and LLM calls.
    for cluster in pending:
        cid = cluster["cluster_id"]
        sample = _cluster_text_sample(stores, cluster)
        hard_match = find_hard_block_match(sample)
        if hard_match is not None:
            apply_blocked_sink(
                stores,
                cid,
                f"stage1_hard_block:{hard_match.category}:{hard_match.term}",
                article_ids=list(cluster.get("article_ids") or []),
                now=ref_now,
            )
            stats.blocked += 1
            continue
        cluster_map[cid] = cluster
        cluster_samples[cid] = sample

    if not cluster_map:
        return stats

    if not check_budget_allowed(stores, settings, now=ref_now):
        record_budget_blocked(stores, settings, now=ref_now)
        logger.warning(
            "Stage-1 AI budget circuit open; leaving %d clusters in pending (Fail-Closed)",
            len(cluster_map),
        )
        return ScreenStats(total=len(pending), passed=0, blocked=stats.blocked)

    lines = []
    for cid, cluster in cluster_map.items():
        sources = ", ".join(cluster.get("source_names") or cluster.get("source_ids") or [])
        lines.append(
            f"- cluster_id={cid} | default_channel={cluster.get('channel_key')} "
            f"| sources=[{sources}] | title={cluster.get('representative_title', '')}"
        )

    user_prompt = (
        f"可用频道: {', '.join(allowed_channels)}\n"
        "请逐条审核以下待放行事件簇：\n" + "\n".join(lines)
    )

    results_by_id: dict[str, dict[str, Any]] = {}
    batch_error_reason: str | None = None
    raw_resp: str | dict[str, Any] | None = None
    try:
        raw_resp = llm.complete_json(
            _STAGE1_SYSTEM_PROMPT,
            user_prompt,
            model=settings.stage1_model,
            temperature=0.0,
        )
        p_tok, c_tok = estimate_usage_tokens(
            llm, f"{_STAGE1_SYSTEM_PROMPT}\n{user_prompt}", raw_resp
        )
        record_ai_usage(
            stores,
            settings,
            prompt_tokens=p_tok,
            completion_tokens=c_tok,
            operation="stage1_screen",
            now=ref_now,
        )
        parsed = parse_json_object(raw_resp)
        items = parsed.get("results")
        if not isinstance(items, list):
            batch_error_reason = "stage1_malformed_results_list"
        else:
            for item in items:
                if isinstance(item, dict) and item.get("cluster_id"):
                    results_by_id[str(item["cluster_id"])] = item
    except Exception as exc:
        batch_error_reason = f"stage1_fail_closed_exception:{type(exc).__name__}"

    for cid, cluster in cluster_map.items():
        article_ids = list(cluster.get("article_ids") or [])
        if batch_error_reason is not None:
            apply_blocked_sink(
                stores,
                cid,
                batch_error_reason,
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        item = results_by_id.get(cid)
        if not isinstance(item, dict):
            apply_blocked_sink(
                stores,
                cid,
                "stage1_missing_cluster_result",
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        safety_status = item.get("safety_status")
        if safety_status not in ("passed", "blocked"):
            apply_blocked_sink(
                stores,
                cid,
                "stage1_missing_or_invalid_safety_status",
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        if safety_status == "blocked":
            reason = str(item.get("safety_reason") or "stage1_llm_blocked")
            apply_blocked_sink(
                stores,
                cid,
                reason,
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        channel_key = str(
            item.get("channel_key") or cluster.get("channel_key") or ""
        ).strip()
        if channel_key not in channel_policies:
            apply_blocked_sink(
                stores,
                cid,
                f"stage1_invalid_channel:{channel_key or 'empty'}",
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        policy = channel_policies[channel_key]
        forbids_investment = bool(
            policy.get("forbid_investment_advice")
            or policy.get("forbid_stock_recommendation")
        )
        llm_flagged_advice = bool(
            item.get("contains_investment_advice")
            or item.get("contains_stock_recommendation")
        )
        local_flagged_advice = has_investment_advice_signal(cluster_samples[cid])
        if llm_flagged_advice or (forbids_investment and local_flagged_advice) or local_flagged_advice:
            apply_blocked_sink(
                stores,
                cid,
                "stage1_investment_advice_or_stock_recommendation_blocked",
                article_ids=article_ids,
                now=ref_now,
            )
            stats.blocked += 1
            continue

        sanitized_title = sanitize_leader_names(str(cluster.get("representative_title") or ""))
        update_fields: dict[str, Any] = {
            "safety_status": "passed",
            "channel_key": channel_key,
            "safety_reason": "",
            "updated_at": ref_now,
        }
        if sanitized_title != cluster.get("representative_title"):
            update_fields["representative_title"] = sanitized_title

        stores.event_clusters.update_one(
            {"cluster_id": cid, "safety_status": {"$ne": "blocked"}},
            {"$set": update_fields},
        )
        for aid in article_ids:
            stores.raw_articles.update_one(
                {"article_id": aid, "safety_status": {"$ne": "blocked"}},
                {
                    "$set": {
                        "safety_status": "passed",
                        "channel_key": channel_key,
                    }
                },
            )
        if getattr(stores, "qdrant", None) is not None:
            point_ids = [
                int(doc["qdrant_point_id"])
                for doc in stores.raw_articles.find({"article_id": {"$in": article_ids}})
                if doc.get("qdrant_point_id") is not None and doc.get("safety_status") != "blocked"
            ]
            if point_ids:
                stores.qdrant.set_payload(
                    collection_name=stores.qdrant_collection,
                    payload={"safety_status": "passed", "channel_key": channel_key},
                    points=point_ids,
                )
        stats.passed += 1

    return stats

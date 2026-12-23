"""Global daily AI token and USD budget circuit breaker (Fail-Closed)."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import datetime
from typing import Any

from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.utils.time import ensure_utc, utc_day_str, utc_now

logger = logging.getLogger(__name__)

PROMPT_USD_PER_1M = 0.27
COMPLETION_USD_PER_1M = 1.10
DEFAULT_USD_TO_CNY_RATE = 7.20
SCHEMA_VERSION = "1.0"

ALLOWED_OPERATIONS = (
    "stage1_screen",
    "stage2_summary",
    "ai_qa",
    "radar_digest",
    "intel_report",
    "other",
)


@dataclass(frozen=True)
class EffectiveBudgetConfig:
    """Resolved runtime AI budget caps, unit prices, and emergency stop state."""

    daily_budget_usd: float
    daily_token_limit: int
    prompt_usd_per_1m: float
    completion_usd_per_1m: float
    usd_to_cny_rate: float
    emergency_stop: bool
    emergency_stop_reason: str | None


def normalize_operation(op: str | None) -> str:
    """Normalize an AI operation tag to the allowed breakdown key whitelist."""
    if op is None:
        return "other"
    cleaned = str(op).strip().lower()
    if cleaned in ALLOWED_OPERATIONS:
        return cleaned
    return "other"


def get_effective_budget_config(
    stores: Any,
    settings: WorkerSettings | None = None,
) -> EffectiveBudgetConfig:
    """Read global runtime config from MongoDB `ai_budget_config`, falling back to WorkerSettings."""
    cfg = settings or getattr(stores, "settings", None) or WorkerSettings()
    default_budget = float(cfg.ai_daily_budget_usd)
    default_tokens = int(cfg.ai_daily_token_limit)

    doc: dict[str, Any] | None = None
    coll = getattr(stores, "ai_budget_config", None)
    if coll is not None:
        try:
            found = coll.find_one({"_id": "global"})
            if isinstance(found, dict):
                doc = found
        except Exception as exc:
            logger.error(
                "Failed reading ai_budget_config; failing closed (emergency_stop=True): %s",
                exc,
            )
            return EffectiveBudgetConfig(
                daily_budget_usd=0.0,
                daily_token_limit=0,
                prompt_usd_per_1m=PROMPT_USD_PER_1M,
                completion_usd_per_1m=COMPLETION_USD_PER_1M,
                usd_to_cny_rate=DEFAULT_USD_TO_CNY_RATE,
                emergency_stop=True,
                emergency_stop_reason="ai_budget_config_read_error",
            )

    if doc is None:
        return EffectiveBudgetConfig(
            daily_budget_usd=default_budget,
            daily_token_limit=default_tokens,
            prompt_usd_per_1m=PROMPT_USD_PER_1M,
            completion_usd_per_1m=COMPLETION_USD_PER_1M,
            usd_to_cny_rate=DEFAULT_USD_TO_CNY_RATE,
            emergency_stop=False,
            emergency_stop_reason=None,
        )

    raw_budget = doc.get("daily_budget_usd")
    raw_tokens = doc.get("daily_token_limit")
    raw_prompt_price = doc.get("prompt_usd_per_1m")
    raw_completion_price = doc.get("completion_usd_per_1m")
    raw_cny_rate = doc.get("usd_to_cny_rate")
    raw_reason = doc.get("emergency_stop_reason")

    return EffectiveBudgetConfig(
        daily_budget_usd=float(raw_budget) if raw_budget is not None else default_budget,
        daily_token_limit=int(raw_tokens) if raw_tokens is not None else default_tokens,
        prompt_usd_per_1m=(
            max(0.0, float(raw_prompt_price)) if raw_prompt_price is not None else PROMPT_USD_PER_1M
        ),
        completion_usd_per_1m=(
            max(0.0, float(raw_completion_price))
            if raw_completion_price is not None
            else COMPLETION_USD_PER_1M
        ),
        usd_to_cny_rate=(
            float(raw_cny_rate) if raw_cny_rate is not None else DEFAULT_USD_TO_CNY_RATE
        ),
        emergency_stop=bool(doc.get("emergency_stop", False)),
        emergency_stop_reason=str(raw_reason) if raw_reason is not None else None,
    )


def compute_usage_cost(
    eff: EffectiveBudgetConfig,
    prompt_tokens: int,
    completion_tokens: int,
) -> tuple[float, float]:
    """Compute deterministic (cost_usd, cost_cny) for a single LLM call using effective pricing."""
    p_tok = max(0, int(prompt_tokens))
    c_tok = max(0, int(completion_tokens))
    cost_usd = round(
        p_tok * (eff.prompt_usd_per_1m / 1_000_000.0)
        + c_tok * (eff.completion_usd_per_1m / 1_000_000.0),
        8,
    )
    cost_cny = round(cost_usd * eff.usd_to_cny_rate, 6)
    return cost_usd, cost_cny


def estimate_usage_tokens(
    llm: Any,
    prompt_text: str,
    response_raw: str | dict[str, Any] | None = None,
) -> tuple[int, int]:
    """Read token counts from llm.last_usage if present, otherwise estimate by chars / 3."""
    last_usage = getattr(llm, "last_usage", None)
    if isinstance(last_usage, dict):
        p_tok = int(last_usage.get("prompt_tokens") or 0)
        c_tok = int(last_usage.get("completion_tokens") or 0)
        if p_tok > 0 or c_tok > 0:
            return p_tok, c_tok

    p_est = max(1, len(prompt_text) // 3)
    if response_raw is None:
        c_est = 0
    elif isinstance(response_raw, str):
        c_est = max(1, len(response_raw) // 3)
    else:
        c_est = max(1, len(str(response_raw)) // 3)
    return p_est, c_est


def check_budget_allowed(
    stores: Any,
    settings: WorkerSettings | None = None,
    *,
    now: datetime | None = None,
) -> bool:
    """Return True only when emergency_stop is off and today's ledger is under limits and closed."""
    eff = get_effective_budget_config(stores, settings)
    if eff.emergency_stop is True or eff.daily_budget_usd <= 0 or eff.daily_token_limit <= 0:
        return False

    ref_now = ensure_utc(now) or utc_now()
    day_str = utc_day_str(ref_now)
    doc = stores.ai_budget_daily.find_one({"day": day_str})
    if doc is None:
        return True

    if doc.get("circuit_open") is True:
        return False

    used_usd = float(doc.get("total_cost_usd") or 0.0)
    used_tokens = int(doc.get("total_tokens") or 0)
    if used_usd >= eff.daily_budget_usd or used_tokens >= eff.daily_token_limit:
        stores.ai_budget_daily.update_one(
            {"day": day_str},
            {
                "$set": {
                    "circuit_open": True,
                    "budget_limit_usd": eff.daily_budget_usd,
                    "token_limit": eff.daily_token_limit,
                    "updated_at": ref_now,
                }
            },
        )
        return False

    return True


def record_budget_blocked(
    stores: Any,
    settings: WorkerSettings | None = None,
    *,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Atomically increment blocked_count while keeping circuit_open accurate under emergency_stop."""
    eff = get_effective_budget_config(stores, settings)
    ref_now = ensure_utc(now) or utc_now()
    day_str = utc_day_str(ref_now)

    existing = stores.ai_budget_daily.find_one({"day": day_str}) or {}
    used_usd = float(existing.get("total_cost_usd") or 0.0)
    used_tokens = int(existing.get("total_tokens") or 0)
    auto_tripped = (
        existing.get("circuit_open") is True
        or eff.daily_budget_usd <= 0
        or eff.daily_token_limit <= 0
        or used_usd >= eff.daily_budget_usd
        or used_tokens >= eff.daily_token_limit
    )
    circuit_open = auto_tripped if eff.emergency_stop else True

    stores.ai_budget_daily.update_one(
        {"day": day_str},
        {
            "$inc": {"blocked_count": 1},
            "$set": {
                "circuit_open": circuit_open,
                "budget_limit_usd": eff.daily_budget_usd,
                "token_limit": eff.daily_token_limit,
                "updated_at": ref_now,
                "schema_version": SCHEMA_VERSION,
            },
            "$setOnInsert": {
                "day": day_str,
                "prompt_tokens": 0,
                "completion_tokens": 0,
                "total_tokens": 0,
                "total_cost_usd": 0.0,
                "call_count": 0,
            },
        },
        upsert=True,
    )
    return stores.ai_budget_daily.find_one({"day": day_str}) or {}


def record_ai_usage(
    stores: Any,
    settings: WorkerSettings | None = None,
    *,
    prompt_tokens: int = 0,
    completion_tokens: int = 0,
    operation: str = "other",
    now: datetime | None = None,
) -> dict[str, Any]:
    """Atomically record token usage, USD cost, and per-operation breakdown, tripping circuit at limit."""
    eff = get_effective_budget_config(stores, settings)
    op = normalize_operation(operation)
    ref_now = ensure_utc(now) or utc_now()
    day_str = utc_day_str(ref_now)

    p_tok = max(0, int(prompt_tokens))
    c_tok = max(0, int(completion_tokens))
    t_tok = p_tok + c_tok
    cost_delta, _cost_cny = compute_usage_cost(eff, p_tok, c_tok)

    stores.ai_budget_daily.update_one(
        {"day": day_str},
        {
            "$inc": {
                "prompt_tokens": p_tok,
                "completion_tokens": c_tok,
                "total_tokens": t_tok,
                "total_cost_usd": cost_delta,
                "call_count": 1,
                f"breakdown.{op}.calls": 1,
                f"breakdown.{op}.prompt_tokens": p_tok,
                f"breakdown.{op}.completion_tokens": c_tok,
                f"breakdown.{op}.total_tokens": t_tok,
                f"breakdown.{op}.cost_usd": cost_delta,
            },
            "$set": {
                "budget_limit_usd": eff.daily_budget_usd,
                "token_limit": eff.daily_token_limit,
                "updated_at": ref_now,
                "schema_version": SCHEMA_VERSION,
            },
            "$setOnInsert": {
                "day": day_str,
                "circuit_open": False,
                "blocked_count": 0,
            },
        },
        upsert=True,
    )

    doc = stores.ai_budget_daily.find_one({"day": day_str}) or {}
    used_usd = float(doc.get("total_cost_usd") or 0.0)
    used_tokens = int(doc.get("total_tokens") or 0)
    if used_usd >= eff.daily_budget_usd or used_tokens >= eff.daily_token_limit:
        stores.ai_budget_daily.update_one(
            {"day": day_str},
            {"$set": {"circuit_open": True, "updated_at": ref_now}},
        )
        doc = stores.ai_budget_daily.find_one({"day": day_str}) or doc
    return doc


class BudgetGuard:
    """Thin object-oriented wrapper over daily AI budget circuit-breaker operations."""

    @staticmethod
    def check_and_allow(
        stores: Any,
        settings: WorkerSettings | None = None,
        *,
        now: datetime | None = None,
    ) -> bool:
        return check_budget_allowed(stores, settings, now=now)

    @staticmethod
    def record_usage(
        stores: Any,
        settings: WorkerSettings | None = None,
        *,
        prompt_tokens: int = 0,
        completion_tokens: int = 0,
        operation: str = "other",
        blocked: bool = False,
        now: datetime | None = None,
    ) -> dict[str, Any]:
        if blocked:
            return record_budget_blocked(stores, settings, now=now)
        return record_ai_usage(
            stores,
            settings,
            prompt_tokens=prompt_tokens,
            completion_tokens=completion_tokens,
            operation=operation,
            now=now,
        )

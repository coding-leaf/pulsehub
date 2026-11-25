"""Global daily AI token and USD budget circuit breaker (Fail-Closed)."""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any

from pulsehub_worker.config import WorkerSettings

PROMPT_USD_PER_1M = 0.27
COMPLETION_USD_PER_1M = 1.10
SCHEMA_VERSION = "0.4"


class BudgetCircuitOpenError(RuntimeError):
    """Raised or signaled when ai_budget_daily has tripped its circuit breaker."""


def _utc_day_str(now: datetime | None = None) -> str:
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=timezone.utc)
    else:
        ref_now = ref_now.astimezone(timezone.utc)
    return ref_now.strftime("%Y-%m-%d")


def _ref_utc(now: datetime | None = None) -> datetime:
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        return ref_now.replace(tzinfo=timezone.utc)
    return ref_now.astimezone(timezone.utc)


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
    """Return True only when today's ai_budget_daily ledger is under limits and closed."""
    cfg = settings or getattr(stores, "settings", None) or WorkerSettings()
    if cfg.ai_daily_budget_usd <= 0 or cfg.ai_daily_token_limit <= 0:
        return False

    ref_now = _ref_utc(now)
    day_str = _utc_day_str(ref_now)
    doc = stores.ai_budget_daily.find_one({"day": day_str})
    if doc is None:
        return True

    if doc.get("circuit_open") is True:
        return False

    used_usd = float(doc.get("total_cost_usd") or 0.0)
    used_tokens = int(doc.get("total_tokens") or 0)
    if used_usd >= float(cfg.ai_daily_budget_usd) or used_tokens >= int(cfg.ai_daily_token_limit):
        stores.ai_budget_daily.update_one(
            {"day": day_str},
            {"$set": {"circuit_open": True, "updated_at": ref_now}},
        )
        return False

    return True


def record_budget_blocked(
    stores: Any,
    settings: WorkerSettings | None = None,
    *,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Atomically increment blocked_count and ensure circuit_open=True on today's ledger."""
    cfg = settings or getattr(stores, "settings", None) or WorkerSettings()
    ref_now = _ref_utc(now)
    day_str = _utc_day_str(ref_now)
    stores.ai_budget_daily.update_one(
        {"day": day_str},
        {
            "$inc": {"blocked_count": 1},
            "$set": {
                "circuit_open": True,
                "budget_limit_usd": float(cfg.ai_daily_budget_usd),
                "token_limit": int(cfg.ai_daily_token_limit),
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
    now: datetime | None = None,
) -> dict[str, Any]:
    """Atomically record token usage & estimated USD cost, tripping circuit_open at limit."""
    cfg = settings or getattr(stores, "settings", None) or WorkerSettings()
    ref_now = _ref_utc(now)
    day_str = _utc_day_str(ref_now)

    p_tok = max(0, int(prompt_tokens))
    c_tok = max(0, int(completion_tokens))
    t_tok = p_tok + c_tok
    cost_delta = round(
        p_tok * (PROMPT_USD_PER_1M / 1_000_000.0)
        + c_tok * (COMPLETION_USD_PER_1M / 1_000_000.0),
        8,
    )

    stores.ai_budget_daily.update_one(
        {"day": day_str},
        {
            "$inc": {
                "prompt_tokens": p_tok,
                "completion_tokens": c_tok,
                "total_tokens": t_tok,
                "total_cost_usd": cost_delta,
                "call_count": 1,
            },
            "$set": {
                "budget_limit_usd": float(cfg.ai_daily_budget_usd),
                "token_limit": int(cfg.ai_daily_token_limit),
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
    if used_usd >= float(cfg.ai_daily_budget_usd) or used_tokens >= int(cfg.ai_daily_token_limit):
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
            now=now,
        )

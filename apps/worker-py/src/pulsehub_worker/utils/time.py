"""Shared UTC datetime normalization and formatting helpers."""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any


def utc_now() -> datetime:
    """Return the current timezone-aware UTC datetime."""
    return datetime.now(timezone.utc)


def ensure_utc(value: Any, fallback: datetime | None = None) -> datetime | None:
    """Normalize a datetime or ISO-8601 string to timezone-aware UTC, returning fallback otherwise."""
    if isinstance(value, datetime):
        return (
            value.replace(tzinfo=timezone.utc)
            if value.tzinfo is None
            else value.astimezone(timezone.utc)
        )
    if isinstance(value, str):
        cleaned = value.strip()
        if cleaned:
            try:
                parsed = datetime.fromisoformat(cleaned.replace("Z", "+00:00"))
                return (
                    parsed.replace(tzinfo=timezone.utc)
                    if parsed.tzinfo is None
                    else parsed.astimezone(timezone.utc)
                )
            except ValueError:
                return fallback
    return fallback


def utc_day_str(now: datetime | None = None) -> str:
    """Format a UTC datetime (or current time) as YYYY-MM-DD."""
    ref = ensure_utc(now) or utc_now()
    return ref.strftime("%Y-%m-%d")

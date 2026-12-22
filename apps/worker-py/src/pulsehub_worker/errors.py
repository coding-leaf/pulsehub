"""Shared exception hierarchy for PulseHub Python worker tasks."""

from __future__ import annotations


class WorkerError(RuntimeError):
    """Base exception for worker processing failures."""


class RetryableInfraError(WorkerError):
    """Transient infrastructure error (timeout, network, DB, or LLM gateway outage)."""


class PermanentPayloadError(WorkerError):
    """Non-retryable malformed or invalid message payload error."""


class BudgetBlockedError(WorkerError):
    """Raised when AI operations are blocked by budget circuit breaker or emergency stop."""

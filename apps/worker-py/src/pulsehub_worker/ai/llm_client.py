"""Shared JSON-mode LLM client, response parser, and budgeted completion helper."""

from __future__ import annotations

import json
import logging
import re
from datetime import datetime
from typing import Any, Protocol

from pulsehub_worker.ai.budget import estimate_usage_tokens, record_ai_usage
from pulsehub_worker.config import WorkerSettings

logger = logging.getLogger(__name__)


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
        timeout: float | None = None,
    ) -> str | dict[str, Any]: ...


class DeepSeekLlmClient:
    """OpenAI-compatible JSON-mode client for DeepSeek."""

    def __init__(self, settings: WorkerSettings) -> None:
        self.settings = settings
        self._client: Any | None = None
        self.last_usage: dict[str, int] | None = None
        self.last_finish_reason: str | None = None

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
                timeout=90.0,
                max_retries=1,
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
        timeout: float | None = None,
    ) -> str | dict[str, Any]:
        self.last_usage = None
        self.last_finish_reason = None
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
        if timeout is not None:
            kwargs["timeout"] = float(timeout)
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
        choices = getattr(response, "choices", None) or []
        if not choices:
            return "{}"
        self.last_finish_reason = getattr(choices[0], "finish_reason", None)
        return choices[0].message.content or "{}"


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


def complete_json_and_record_usage(
    stores: Any,
    settings: WorkerSettings,
    llm: LlmClient,
    *,
    system_prompt: str,
    user_prompt: str,
    model: str,
    operation: str,
    temperature: float = 0.1,
    max_tokens: int | None = None,
    now: datetime | None = None,
) -> tuple[str | dict[str, Any], dict[str, Any]]:
    """Invoke LLM JSON completion, record token usage even if parsing fails, then parse JSON object.

    Raises:
        Any exception thrown by `llm.complete_json` directly (caller treats as transient infra error).
        ValueError / json.JSONDecodeError if the response cannot be parsed into a JSON dict.
    """
    call_kwargs: dict[str, Any] = {
        "model": model,
        "temperature": temperature,
    }
    if max_tokens is not None:
        call_kwargs["max_tokens"] = max_tokens

    raw_resp = llm.complete_json(system_prompt, user_prompt, **call_kwargs)
    try:
        p_tok, c_tok = estimate_usage_tokens(llm, f"{system_prompt}\n{user_prompt}", raw_resp)
        record_ai_usage(
            stores,
            settings,
            prompt_tokens=p_tok,
            completion_tokens=c_tok,
            operation=operation,
            now=now,
        )
    except Exception as exc:
        logger.warning(
            "Failed recording AI usage for operation=%s (continuing parse): %s", operation, exc
        )

    parsed = parse_json_object(raw_resp)
    return raw_resp, parsed

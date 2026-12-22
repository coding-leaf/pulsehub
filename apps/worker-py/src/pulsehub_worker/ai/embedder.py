"""Shared text embedding client protocol, SiliconFlow implementation, and factory."""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol

from pulsehub_worker.config import WorkerSettings


class Embedder(Protocol):
    """Protocol for text embedding providers."""

    def embed_texts(self, texts: Sequence[str]) -> list[list[float]]: ...


class SiliconFlowEmbedder:
    """OpenAI-compatible BAAI/bge-m3 batch embedder via SiliconFlow."""

    def __init__(self, settings: WorkerSettings, *, batch_size: int = 16) -> None:
        self.settings = settings
        self.batch_size = batch_size
        self._client: Any | None = None

    def _get_client(self) -> Any:
        if self._client is None:
            from openai import OpenAI

            self._client = OpenAI(
                base_url=self.settings.siliconflow_base_url,
                api_key=self.settings.siliconflow_api_key or "missing-key",
            )
        return self._client

    def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
        if not texts:
            return []
        client = self._get_client()
        vectors: list[list[float]] = []
        for idx in range(0, len(texts), self.batch_size):
            batch = [t[:500] for t in texts[idx : idx + self.batch_size]]
            response = client.embeddings.create(
                model=self.settings.embedding_model,
                input=batch,
            )
            vectors.extend([list(item.embedding) for item in response.data])
        return vectors


def build_embedder(settings: WorkerSettings) -> SiliconFlowEmbedder | None:
    """Construct a SiliconFlowEmbedder when an API key is configured, else None."""
    return SiliconFlowEmbedder(settings) if settings.siliconflow_api_key else None

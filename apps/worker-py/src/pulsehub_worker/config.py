"""Environment configuration for PulseHub Worker."""

from __future__ import annotations

from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class WorkerSettings(BaseSettings):
    """Worker configuration loaded from environment variables or .env."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    pulsehub_env: str = Field(default="dev", alias="PULSEHUB_ENV")
    worker_log_level: str = Field(
        default="INFO",
        validation_alias=AliasChoices("WORKER_LOG_LEVEL", "PULSEHUB_LOG_LEVEL"),
    )

    mongodb_uri: str = Field(
        default="mongodb://127.0.0.1:27019/pulsehub",
        alias="MONGODB_URI",
    )
    mongo_database: str = Field(default="pulsehub", alias="MONGO_DATABASE")
    redis_url: str = Field(default="redis://127.0.0.1:6381/0", alias="REDIS_URL")
    qdrant_url: str = Field(default="http://127.0.0.1:6335", alias="QDRANT_URL")
    qdrant_api_key: str | None = Field(default=None, alias="QDRANT_API_KEY")

    outbound_proxy_url: str | None = Field(default=None, alias="OUTBOUND_PROXY_URL")
    worker_poll_interval_seconds: int = Field(
        default=300,
        alias="WORKER_POLL_INTERVAL_SECONDS",
    )

    cluster_window_hours: int = Field(default=72, alias="CLUSTER_WINDOW_HOURS")
    cluster_similarity_threshold: float = Field(
        default=0.76,
        alias="CLUSTER_SIMILARITY_THRESHOLD",
    )
    cluster_max_articles: int = Field(default=32, alias="CLUSTER_MAX_ARTICLES")
    auto_summarize_top_n: int = Field(default=15, alias="AUTO_SUMMARIZE_TOP_N")

    siliconflow_base_url: str = Field(
        default="https://api.siliconflow.cn/v1",
        alias="SILICONFLOW_BASE_URL",
    )
    siliconflow_api_key: str | None = Field(default=None, alias="SILICONFLOW_API_KEY")
    embedding_model: str = Field(default="BAAI/bge-m3", alias="EMBEDDING_MODEL")

    deepseek_base_url: str = Field(
        default="https://api.deepseek.com/v1",
        alias="DEEPSEEK_BASE_URL",
    )
    deepseek_api_key: str | None = Field(default=None, alias="DEEPSEEK_API_KEY")
    stage1_model: str = Field(default="deepseek-chat", alias="STAGE1_MODEL")
    stage2_model: str = Field(default="deepseek-chat", alias="STAGE2_MODEL")
    stage1_max_tokens: int = Field(default=2048, alias="STAGE1_MAX_TOKENS")
    stage2_max_tokens: int = Field(default=8192, alias="STAGE2_MAX_TOKENS")
    report_max_tokens: int = Field(default=32768, alias="REPORT_MAX_TOKENS")

    ai_daily_budget_usd: float = Field(default=5.0, alias="AI_DAILY_BUDGET_USD")
    ai_daily_token_limit: int = Field(
        default=2_000_000,
        alias="AI_DAILY_TOKEN_LIMIT",
    )
    og_fallback_enabled: bool = Field(default=True, alias="OG_FALLBACK_ENABLED")

    def resolved_proxy_for_source(self, use_proxy: bool) -> str | None:
        """Return the outbound proxy URL only when a source explicitly opts in."""
        if not use_proxy or not self.outbound_proxy_url:
            return None
        cleaned = self.outbound_proxy_url.strip()
        return cleaned or None

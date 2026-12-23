"""Storage context encapsulating MongoDB, Redis, and Qdrant adapters with re-exports."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any

from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.storage.mongo_store import (
    ADMIN_AUDIT_LOGS_TTL_SECONDS,
    DELIVERY_LOGS_TTL_SECONDS,
    HEAT_TIMESERIES_TTL_SECONDS,
    PIPELINE_RUNS_TTL_SECONDS,
    QA_LOGS_TTL_SECONDS,
    QUOTA_USAGE_TTL_SECONDS,
    RADAR_DIGESTS_TTL_SECONDS,
    MongoStore,
)
from pulsehub_worker.storage.qdrant_store import (
    QDRANT_ARTICLES_COLLECTION,
    QDRANT_RADARS_COLLECTION,
    QDRANT_VECTOR_DIM,
    QdrantStore,
)
from pulsehub_worker.storage.seeds import (
    CURRENT_MONGO_SCHEMA_VERSION,
    DEFAULT_CHANNEL_KEYS,
    DEFAULT_CHANNEL_POLICIES,
    STARTER_CHANNELS,
    STARTER_SOURCES,
)
from pulsehub_worker.utils.time import utc_now


@dataclass
class StorageContext:
    """Unified NoSQL client context encapsulating MongoDB, Redis, and Qdrant."""

    mongo_db: Any
    redis: Any
    qdrant: Any
    settings: WorkerSettings = field(default_factory=WorkerSettings)
    qdrant_collection: str = QDRANT_ARTICLES_COLLECTION
    radars_collection: str = QDRANT_RADARS_COLLECTION
    mongo_store: MongoStore = field(init=False, repr=False)
    qdrant_store: QdrantStore = field(init=False, repr=False)

    def __post_init__(self) -> None:
        self.mongo_store = MongoStore(self.mongo_db)
        self.qdrant_store = QdrantStore(
            self.qdrant,
            articles_collection=self.qdrant_collection,
            radars_collection=self.radars_collection,
        )

    @classmethod
    def from_settings(cls, settings: WorkerSettings) -> StorageContext:
        """Create live MongoDB, Redis, and Qdrant clients from WorkerSettings."""
        import pymongo
        import redis
        from qdrant_client import QdrantClient

        mongo_client = pymongo.MongoClient(settings.mongodb_uri, tz_aware=True)
        mongo_db = mongo_client[settings.mongo_database]
        redis_client = redis.Redis.from_url(settings.redis_url, decode_responses=True)
        qdrant_client = QdrantClient(
            url=settings.qdrant_url,
            api_key=settings.qdrant_api_key or None,
            check_compatibility=False,
        )
        return cls(
            mongo_db=mongo_db,
            redis=redis_client,
            qdrant=qdrant_client,
            settings=settings,
        )

    @property
    def channels(self) -> Any:
        return self.mongo_db["channels"]

    @property
    def sources(self) -> Any:
        return self.mongo_db["sources"]

    @property
    def raw_articles(self) -> Any:
        return self.mongo_db["raw_articles"]

    @property
    def event_clusters(self) -> Any:
        return self.mongo_db["event_clusters"]

    @property
    def events(self) -> Any:
        return self.mongo_db["events"]

    @property
    def pipeline_runs(self) -> Any:
        return self.mongo_db["pipeline_runs"]

    @property
    def users(self) -> Any:
        return self.mongo_db["users"]

    @property
    def radar_rules(self) -> Any:
        return self.mongo_db["radar_rules"]

    @property
    def notification_channels(self) -> Any:
        return self.mongo_db["notification_channels"]

    @property
    def delivery_logs(self) -> Any:
        return self.mongo_db["delivery_logs"]

    @property
    def quota_usage(self) -> Any:
        return self.mongo_db["quota_usage"]

    @property
    def heat_timeseries(self) -> Any:
        return self.mongo_db["heat_timeseries"]

    @property
    def ai_budget_daily(self) -> Any:
        return self.mongo_db["ai_budget_daily"]

    @property
    def ai_budget_config(self) -> Any:
        return self.mongo_db["ai_budget_config"]

    @property
    def radar_digests(self) -> Any:
        return self.mongo_db["radar_digests"]

    @property
    def qa_logs(self) -> Any:
        return self.mongo_db["qa_logs"]

    @property
    def admin_audit_logs(self) -> Any:
        return self.mongo_db["admin_audit_logs"]

    @property
    def sensitive_word_rules(self) -> Any:
        return self.mongo_db["sensitive_word_rules"]

    @property
    def saved_events(self) -> Any:
        return self.mongo_db["saved_events"]

    @property
    def intel_reports(self) -> Any:
        return self.mongo_db["intel_reports"]

    def ensure_indexes_and_seeds(self) -> dict[str, Any]:
        """Idempotently create MongoDB indexes, Qdrant collections/indexes, and starter seeds."""
        self.mongo_store.ensure_indexes()
        self.qdrant_store.ensure_articles_collection()
        self.qdrant_store.ensure_radars_collection()
        now = utc_now()
        seeded_channels = self._seed_channels(now)
        seeded_sources = self._seed_sources()
        return {
            "channels_seeded": seeded_channels,
            "sources_seeded": seeded_sources,
            "qdrant_collection": self.qdrant_collection,
            "radars_collection": self.radars_collection,
        }

    def _seed_channels(self, now: datetime) -> int:
        count = 0
        for channel in STARTER_CHANNELS:
            doc = {**channel, "updated_at": now}
            self.channels.update_one(
                {"channel_key": channel["channel_key"]},
                {"$setOnInsert": doc},
                upsert=True,
            )
            count += 1
        return count

    def _seed_sources(self) -> int:
        count = 0
        for source in STARTER_SOURCES:
            self.sources.update_one(
                {"source_id": source["source_id"]},
                {"$setOnInsert": dict(source)},
                upsert=True,
            )
            count += 1
        return count


__all__ = [
    "ADMIN_AUDIT_LOGS_TTL_SECONDS",
    "CURRENT_MONGO_SCHEMA_VERSION",
    "DEFAULT_CHANNEL_KEYS",
    "DEFAULT_CHANNEL_POLICIES",
    "DELIVERY_LOGS_TTL_SECONDS",
    "HEAT_TIMESERIES_TTL_SECONDS",
    "MongoStore",
    "PIPELINE_RUNS_TTL_SECONDS",
    "QA_LOGS_TTL_SECONDS",
    "QDRANT_ARTICLES_COLLECTION",
    "QDRANT_RADARS_COLLECTION",
    "QDRANT_VECTOR_DIM",
    "QUOTA_USAGE_TTL_SECONDS",
    "QdrantStore",
    "RADAR_DIGESTS_TTL_SECONDS",
    "STARTER_CHANNELS",
    "STARTER_SOURCES",
    "StorageContext",
]

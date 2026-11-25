"""Storage context and idempotent index/seed initialization for MongoDB, Redis, and Qdrant."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

from pulsehub_worker.config import WorkerSettings

QDRANT_ARTICLES_COLLECTION = "articles_vec"
QDRANT_VECTOR_DIM = 1024
PIPELINE_RUNS_TTL_SECONDS = 90 * 86400  # 90 days

STARTER_CHANNELS: tuple[dict[str, Any], ...] = (
    {
        "channel_key": "ai_tech",
        "display_name": "AI 与科技",
        "description": "人工智能、基础模型、算力芯片、开源生态与前沿技术发布",
        "sort_order": 1,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": "0.2",
    },
    {
        "channel_key": "business_industry",
        "display_name": "商业与产业",
        "description": "企业财报、产业链供应链、商业并购与行业数据披露（严禁投顾与个股推荐）",
        "sort_order": 2,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": True,
            "forbid_stock_recommendation": True,
        },
        "schema_version": "0.2",
    },
    {
        "channel_key": "policy_macro",
        "display_name": "政策与宏观",
        "description": "权威政策发布、监管条例、宏观经济与行业标准动态",
        "sort_order": 3,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": "0.2",
    },
    {
        "channel_key": "global_pulse",
        "display_name": "全球动态",
        "description": "海外一手科技与商业媒体动态、开源社区与全球产业观察",
        "sort_order": 4,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": "0.2",
    },
    {
        "channel_key": "general_hot",
        "display_name": "综合热点",
        "description": "跨领域公共关注焦点、数字生活与社会科技进展",
        "sort_order": 5,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": "0.2",
    },
)

STARTER_SOURCES: tuple[dict[str, Any], ...] = (
    {
        "source_id": "ithome",
        "name": "IT之家",
        "region": "domestic",
        "connector_type": "rss",
        "base_url": "https://www.ithome.com/rss/",
        "use_proxy": False,
        "default_channel_key": "ai_tech",
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.2",
    },
    {
        "source_id": "qbitai",
        "name": "量子位",
        "region": "domestic",
        "connector_type": "rss",
        "base_url": "https://www.qbitai.com/feed",
        "use_proxy": False,
        "default_channel_key": "ai_tech",
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.2",
    },
    {
        "source_id": "eastmoney",
        "name": "东方财富网",
        "region": "domestic",
        "connector_type": "eastmoney_json",
        "base_url": (
            "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
            "?client=web&biz=web_news_col&column=350&order=1"
            "&needInteractData=0&page_index=1&page_size=25&req_trace=1"
        ),
        "use_proxy": False,
        "default_channel_key": "business_industry",
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.2",
    },
    {
        "source_id": "hackernews",
        "name": "Hacker News",
        "region": "overseas",
        "connector_type": "rss",
        "base_url": "https://hnrss.org/frontpage",
        "use_proxy": True,
        "default_channel_key": "global_pulse",
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.2",
    },
    {
        "source_id": "techcrunch",
        "name": "TechCrunch",
        "region": "overseas",
        "connector_type": "rss",
        "base_url": "https://techcrunch.com/feed/",
        "use_proxy": True,
        "default_channel_key": "global_pulse",
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.2",
    },
)


@dataclass
class StorageContext:
    """Unified NoSQL client context encapsulating MongoDB, Redis, and Qdrant."""

    mongo_db: Any
    redis: Any
    qdrant: Any
    settings: WorkerSettings = field(default_factory=WorkerSettings)
    qdrant_collection: str = QDRANT_ARTICLES_COLLECTION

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

    def ensure_indexes_and_seeds(self) -> dict[str, Any]:
        """Idempotently create MongoDB indexes, Qdrant collection/payload indexes, and starter seeds."""
        self._ensure_mongo_indexes()
        self._ensure_qdrant_collection()
        now = datetime.now(timezone.utc)
        seeded_channels = self._seed_channels(now)
        seeded_sources = self._seed_sources()
        return {
            "channels_seeded": seeded_channels,
            "sources_seeded": seeded_sources,
            "qdrant_collection": self.qdrant_collection,
        }

    def _ensure_mongo_indexes(self) -> None:
        self.channels.create_index([("channel_key", 1)], name="uk_channel_key", unique=True)
        self.channels.create_index(
            [("enabled", 1), ("sort_order", 1)],
            name="idx_enabled_sort",
        )

        self.sources.create_index([("source_id", 1)], name="uk_source_id", unique=True)
        self.sources.create_index(
            [("enabled", 1), ("region", 1)],
            name="idx_enabled_region",
        )

        self.raw_articles.create_index(
            [("fingerprint", 1)],
            name="uk_fingerprint",
            unique=True,
        )
        self.raw_articles.create_index(
            [("article_id", 1)],
            name="uk_article_id",
            unique=True,
        )
        self.raw_articles.create_index(
            [("cluster_id", 1), ("safety_status", 1)],
            name="idx_cluster_safety",
        )
        self.raw_articles.create_index(
            [("qdrant_indexed", 1), ("published_at", -1)],
            name="idx_qdrant_pub",
        )

        self.event_clusters.create_index(
            [("cluster_id", 1)],
            name="uk_cluster_id",
            unique=True,
        )
        self.event_clusters.create_index(
            [("safety_status", 1), ("channel_key", 1), ("last_active_at", -1)],
            name="idx_channel_active",
        )
        self.event_clusters.create_index(
            [("safety_status", 1), ("heat_score", -1)],
            name="idx_safety_heat",
        )

        self.events.create_index([("event_id", 1)], name="uk_event_id", unique=True)
        self.events.create_index([("cluster_id", 1)], name="uk_cluster_id", unique=True)
        self.events.create_index(
            [("safety_status", 1), ("channel_key", 1), ("heat_score", -1)],
            name="idx_channel_heat",
        )

        self.pipeline_runs.create_index([("run_id", 1)], name="uk_run_id", unique=True)
        self.pipeline_runs.create_index(
            [("started_at", 1)],
            name="ttl_started_at",
            expireAfterSeconds=PIPELINE_RUNS_TTL_SECONDS,
        )

    def _ensure_qdrant_collection(self) -> None:
        if self.qdrant is None:
            return
        from qdrant_client.models import Distance, PayloadSchemaType, VectorParams

        exists = False
        if hasattr(self.qdrant, "collection_exists"):
            exists = bool(self.qdrant.collection_exists(self.qdrant_collection))
        elif hasattr(self.qdrant, "get_collections"):
            collections = self.qdrant.get_collections().collections
            exists = any(c.name == self.qdrant_collection for c in collections)

        if not exists:
            self.qdrant.create_collection(
                collection_name=self.qdrant_collection,
                vectors_config=VectorParams(
                    size=QDRANT_VECTOR_DIM,
                    distance=Distance.COSINE,
                ),
            )

        payload_indexes = (
            ("safety_status", PayloadSchemaType.KEYWORD),
            ("channel_key", PayloadSchemaType.KEYWORD),
            ("published_at_ts", PayloadSchemaType.INTEGER),
        )
        for field_name, schema_type in payload_indexes:
            self.qdrant.create_payload_index(
                collection_name=self.qdrant_collection,
                field_name=field_name,
                field_schema=schema_type,
            )

    def _seed_channels(self, now: datetime) -> int:
        count = 0
        for channel in STARTER_CHANNELS:
            doc = {**channel, "updated_at": now}
            self.channels.update_one(
                {"channel_key": channel["channel_key"]},
                {"$set": doc},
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

"""Storage context and idempotent index/seed initialization for MongoDB, Redis, and Qdrant."""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Any

from pulsehub_worker.config import WorkerSettings

logger = logging.getLogger(__name__)

QDRANT_ARTICLES_COLLECTION = "articles_vec"
QDRANT_RADARS_COLLECTION = "radars_vec"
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


def _ensure_utc_dt(value: Any) -> datetime | None:
    if not isinstance(value, datetime):
        return None
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


def _safe_create_index(
    collection: Any,
    keys: list[tuple[str, int]],
    *,
    name: str,
    **kwargs: Any,
) -> None:
    """Create a MongoDB index idempotently, tolerating pre-existing equivalent indexes."""
    if hasattr(collection, "index_information"):
        try:
            existing = collection.index_information()
            if name in existing:
                return
            key_spec = list(keys)
            for info in existing.values():
                if list(info.get("key") or []) == key_spec:
                    return
        except Exception as exc:
            logger.debug("index_information lookup failed for %s: %s", name, exc)

    try:
        collection.create_index(keys, name=name, **kwargs)
    except Exception as exc:
        msg = str(exc)
        code = getattr(exc, "code", None)
        if code in (85, 86) or any(
            token in msg for token in ("IndexOptionsConflict", "IndexKeySpecsConflict", "already exists")
        ):
            logger.warning("Skipping conflicting pre-existing index %s: %s", name, exc)
            return
        raise


@dataclass
class QdrantStore:
    """Qdrant vector adapter for articles_vec and Slice 2 radars_vec."""

    client: Any
    articles_collection: str = QDRANT_ARTICLES_COLLECTION
    radars_collection: str = QDRANT_RADARS_COLLECTION

    def _collection_exists(self, collection_name: str) -> bool:
        if hasattr(self.client, "collection_exists"):
            return bool(self.client.collection_exists(collection_name))
        if hasattr(self.client, "get_collections"):
            collections = self.client.get_collections().collections
            return any(c.name == collection_name for c in collections)
        return False

    def ensure_articles_collection(self) -> None:
        if self.client is None:
            return
        from qdrant_client.models import Distance, PayloadSchemaType, VectorParams

        if not self._collection_exists(self.articles_collection):
            self.client.create_collection(
                collection_name=self.articles_collection,
                vectors_config=VectorParams(
                    size=QDRANT_VECTOR_DIM,
                    distance=Distance.COSINE,
                ),
            )
        for field_name, schema_type in (
            ("safety_status", PayloadSchemaType.KEYWORD),
            ("channel_key", PayloadSchemaType.KEYWORD),
            ("published_at_ts", PayloadSchemaType.INTEGER),
        ):
            self.client.create_payload_index(
                collection_name=self.articles_collection,
                field_name=field_name,
                field_schema=schema_type,
            )

    def ensure_radars_collection(self) -> None:
        """Create radars_vec (1024-dim Cosine) and payload indexes for enabled/user_id/channel_keys."""
        if self.client is None:
            return
        from qdrant_client.models import Distance, PayloadSchemaType, VectorParams

        if not self._collection_exists(self.radars_collection):
            self.client.create_collection(
                collection_name=self.radars_collection,
                vectors_config=VectorParams(
                    size=QDRANT_VECTOR_DIM,
                    distance=Distance.COSINE,
                ),
            )
        for field_name, schema_type in (
            ("enabled", PayloadSchemaType.BOOL),
            ("user_id", PayloadSchemaType.KEYWORD),
            ("channel_keys", PayloadSchemaType.KEYWORD),
        ):
            self.client.create_payload_index(
                collection_name=self.radars_collection,
                field_name=field_name,
                field_schema=schema_type,
            )

    def upsert_radar_vector(
        self,
        point_id: int,
        vector: list[float],
        payload: dict[str, Any],
    ) -> None:
        """Upsert a radar embedding point into radars_vec."""
        if self.client is None:
            return
        try:
            from qdrant_client.models import PointStruct

            point: Any = PointStruct(id=point_id, vector=vector, payload=payload)
        except Exception:
            point = {"id": point_id, "vector": vector, "payload": payload}
        self.client.upsert(collection_name=self.radars_collection, points=[point])

    def delete_radar_vector(self, point_id: int) -> None:
        """Delete a radar embedding point from radars_vec."""
        if self.client is None:
            return
        try:
            from qdrant_client.models import PointIdsList

            selector: Any = PointIdsList(points=[point_id])
        except Exception:
            selector = [point_id]
        self.client.delete(collection_name=self.radars_collection, points_selector=selector)

    def search_matching_radars(
        self,
        vector: list[float],
        channel_key: str | None = None,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        """Search enabled radars in radars_vec, hard-filtering enabled=True and optional channel_key."""
        if self.client is None or not vector:
            return []
        from qdrant_client.models import (
            FieldCondition,
            Filter,
            IsEmptyCondition,
            MatchValue,
            PayloadField,
        )

        must = [FieldCondition(key="enabled", match=MatchValue(value=True))]
        should = None
        if channel_key:
            should = [
                FieldCondition(key="channel_keys", match=MatchValue(value=channel_key)),
                IsEmptyCondition(is_empty=PayloadField(key="channel_keys")),
            ]
        q_filter = Filter(must=must, should=should)

        if hasattr(self.client, "query_points"):
            resp = self.client.query_points(
                collection_name=self.radars_collection,
                query=vector,
                query_filter=q_filter,
                limit=limit,
                with_payload=True,
            )
            raw_points = getattr(resp, "points", resp) or []
        else:
            raw_points = (
                self.client.search(
                    collection_name=self.radars_collection,
                    query_vector=vector,
                    query_filter=q_filter,
                    limit=limit,
                    with_payload=True,
                )
                or []
            )

        hits: list[dict[str, Any]] = []
        for pt in raw_points:
            if isinstance(pt, dict):
                pid = pt.get("id")
                score = float(pt.get("score") or 0.0)
                payload = dict(pt.get("payload") or {})
            else:
                pid = getattr(pt, "id", None)
                score = float(getattr(pt, "score", 0.0) or 0.0)
                payload = dict(getattr(pt, "payload", None) or {})
            if payload.get("enabled") is False:
                continue
            ch_keys = payload.get("channel_keys") or []
            if channel_key and ch_keys and channel_key not in ch_keys:
                continue
            hits.append({"point_id": pid, "score": score, "payload": payload})
        return hits


@dataclass
class MongoStore:
    """MongoDB adapter for Slice 2 indexes, radar rules, and safe ready event queries."""

    db: Any

    def ensure_slice2_indexes(self) -> None:
        """Idempotently create Slice 2 indexes aligned with contracts/mongodb-schema.md v0.3."""
        users = self.db["users"]
        _safe_create_index(users, [("user_id", 1)], name="uk_user_id", unique=True)
        _safe_create_index(users, [("email", 1)], name="uk_email", unique=True)
        _safe_create_index(users, [("rss_token", 1)], name="uk_rss_token", unique=True, sparse=True)

        radar_rules = self.db["radar_rules"]
        _safe_create_index(radar_rules, [("radar_id", 1)], name="uk_radar_id", unique=True)
        _safe_create_index(radar_rules, [("user_id", 1), ("enabled", 1)], name="idx_user_enabled")

        notification_channels = self.db["notification_channels"]
        _safe_create_index(
            notification_channels,
            [("channel_config_id", 1)],
            name="uk_channel_config_id",
            unique=True,
        )
        _safe_create_index(
            notification_channels,
            [("user_id", 1), ("channel_type", 1)],
            name="idx_user_type",
        )

        delivery_logs = self.db["delivery_logs"]
        _safe_create_index(
            delivery_logs,
            [("idempotency_key", 1)],
            name="uk_idempotency_key",
            unique=True,
        )
        _safe_create_index(
            delivery_logs,
            [("user_id", 1), ("created_at", -1)],
            name="idx_user_created",
        )
        _safe_create_index(
            delivery_logs,
            [("user_id", 1), ("channel_type", 1), ("read_at", 1), ("created_at", -1)],
            name="idx_user_inapp_read",
        )

        quota_usage = self.db["quota_usage"]
        _safe_create_index(
            quota_usage,
            [("user_id", 1), ("day", 1), ("metric", 1)],
            name="uk_user_day_metric",
            unique=True,
        )

    def get_radar(self, radar_id: str) -> dict[str, Any] | None:
        return self.db["radar_rules"].find_one({"radar_id": radar_id})

    def set_radar_point_id(self, radar_id: str, point_id: int | None) -> None:
        self.db["radar_rules"].update_one(
            {"radar_id": radar_id},
            {
                "$set": {
                    "qdrant_point_id": point_id,
                    "updated_at": datetime.now(timezone.utc),
                }
            },
        )

    def list_enabled_radars(self, channel_key: str | None = None) -> list[dict[str, Any]]:
        radars = list(self.db["radar_rules"].find({"enabled": True}))
        if not channel_key:
            return radars
        return [
            r
            for r in radars
            if not (r.get("channel_keys") or []) or channel_key in (r.get("channel_keys") or [])
        ]

    def get_cluster_centroid(self, cluster_id: str) -> list[float] | None:
        cluster = self.db["event_clusters"].find_one({"cluster_id": cluster_id})
        if not cluster:
            return None
        centroid = cluster.get("centroid_vector")
        return list(centroid) if isinstance(centroid, list) and centroid else None

    def get_event_for_matching(self, cluster_id: str) -> dict[str, Any] | None:
        """Fetch event + cluster centroid, enforcing Fail-Closed safety_status == 'passed'."""
        event = self.db["events"].find_one({"cluster_id": cluster_id})
        if event is None:
            event = self.db["events"].find_one({"event_id": cluster_id})
        if event is None or event.get("safety_status") != "passed":
            return None

        cluster = self.db["event_clusters"].find_one({"cluster_id": cluster_id})
        if cluster is not None and cluster.get("safety_status") != "passed":
            return None

        merged = dict(event)
        if cluster is not None:
            if not merged.get("summary_status") and cluster.get("summary_status"):
                merged["summary_status"] = cluster.get("summary_status")
            if isinstance(cluster.get("centroid_vector"), list) and cluster.get("centroid_vector"):
                merged["centroid_vector"] = list(cluster["centroid_vector"])
        return merged

    def list_recent_ready_safe_events(
        self,
        hours: int = 72,
        limit: int = 40,
    ) -> list[dict[str, Any]]:
        """List recent (<= hours) events with safety_status == 'passed' and summary_status == 'ready'."""
        cutoff = datetime.now(timezone.utc) - timedelta(hours=hours)
        candidates = list(self.db["events"].find({"safety_status": "passed"}))
        cluster_by_id = {
            c.get("cluster_id"): c
            for c in self.db["event_clusters"].find({"safety_status": "passed"})
            if c.get("cluster_id")
        }

        eligible: list[tuple[datetime, float, dict[str, Any]]] = []
        for ev in candidates:
            cid = str(ev.get("cluster_id") or ev.get("event_id") or "")
            cluster = cluster_by_id.get(cid)
            if cluster is None:
                # Check if cluster exists in DB with non-passed status (fail closed).
                raw_cluster = self.db["event_clusters"].find_one({"cluster_id": cid})
                if raw_cluster is not None:
                    continue
                if ev.get("summary_status") != "ready":
                    continue
            else:
                if cluster.get("safety_status") != "passed":
                    continue
                ev_status = ev.get("summary_status") or cluster.get("summary_status")
                if ev_status != "ready":
                    continue

            ref_ts = _ensure_utc_dt(ev.get("updated_at")) or _ensure_utc_dt(ev.get("published_at"))
            if ref_ts is None and cluster is not None:
                ref_ts = _ensure_utc_dt(cluster.get("last_active_at")) or _ensure_utc_dt(
                    cluster.get("updated_at")
                )
            if ref_ts is None or ref_ts < cutoff:
                continue

            enriched = dict(ev)
            if cluster is not None and isinstance(cluster.get("centroid_vector"), list):
                enriched["centroid_vector"] = list(cluster["centroid_vector"])
            eligible.append((ref_ts, float(ev.get("heat_score") or 0.0), enriched))

        eligible.sort(key=lambda item: (item[0], item[1]), reverse=True)
        return [item[2] for item in eligible[:limit]]


@dataclass
class StorageContext:
    """Unified NoSQL client context encapsulating MongoDB, Redis, and Qdrant."""

    mongo_db: Any
    redis: Any
    qdrant: Any
    settings: WorkerSettings = field(default_factory=WorkerSettings)
    qdrant_collection: str = QDRANT_ARTICLES_COLLECTION
    radars_collection: str = QDRANT_RADARS_COLLECTION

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
    def mongo_store(self) -> MongoStore:
        return MongoStore(self.mongo_db)

    @property
    def qdrant_store(self) -> QdrantStore:
        return QdrantStore(
            self.qdrant,
            articles_collection=self.qdrant_collection,
            radars_collection=self.radars_collection,
        )

    def ensure_indexes_and_seeds(self) -> dict[str, Any]:
        """Idempotently create MongoDB indexes, Qdrant collection/payload indexes, and starter seeds."""
        self._ensure_mongo_indexes()
        self.mongo_store.ensure_slice2_indexes()
        self._ensure_qdrant_collection()
        self.qdrant_store.ensure_radars_collection()
        now = datetime.now(timezone.utc)
        seeded_channels = self._seed_channels(now)
        seeded_sources = self._seed_sources()
        return {
            "channels_seeded": seeded_channels,
            "sources_seeded": seeded_sources,
            "qdrant_collection": self.qdrant_collection,
            "radars_collection": self.radars_collection,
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
        self.qdrant_store.ensure_articles_collection()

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

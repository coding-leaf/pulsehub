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
HEAT_TIMESERIES_TTL_SECONDS = 30 * 86400  # 30 days
RADAR_DIGESTS_TTL_SECONDS = 90 * 86400  # 90 days
QA_LOGS_TTL_SECONDS = 30 * 86400  # 30 days
ADMIN_AUDIT_LOGS_TTL_SECONDS = 180 * 86400  # 180 days
DELIVERY_LOGS_TTL_SECONDS = 90 * 86400  # 90 days
QUOTA_USAGE_TTL_SECONDS = 180 * 86400  # 180 days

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
        "description": "企业财报、产业链供应链、商业并购与行业数据披露",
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

def _source(
    source_id: str,
    name: str,
    region: str,
    connector_type: str,
    base_url: str,
    default_channel_key: str,
    *,
    use_proxy: bool = False,
    max_items_per_run: int = 15,
) -> dict[str, Any]:
    return {
        "source_id": source_id,
        "name": name,
        "region": region,
        "connector_type": connector_type,
        "base_url": base_url,
        "use_proxy": use_proxy,
        "default_channel_key": default_channel_key,
        "max_items_per_run": max_items_per_run,
        "enabled": True,
        "circuit_state": "closed",
        "failure_count": 0,
        "circuit_open_until": None,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": "0.4",
    }


STARTER_SOURCES: tuple[dict[str, Any], ...] = (
    # ai_tech (8)
    _source("ithome", "IT之家", "domestic", "rss", "https://www.ithome.com/rss/", "ai_tech"),
    _source("qbitai", "量子位", "domestic", "rss", "https://www.qbitai.com/feed", "ai_tech"),
    _source("36kr", "36氪", "domestic", "rss", "https://36kr.com/feed", "ai_tech"),
    _source("infoq_cn", "InfoQ 中国", "domestic", "rss", "https://www.infoq.cn/feed", "ai_tech"),
    _source("solidot", "Solidot", "domestic", "rss", "https://www.solidot.org/index.rss", "ai_tech"),
    _source("people_tech", "人民网科技", "domestic", "rss", "http://www.people.com.cn/rss/it.xml", "ai_tech"),
    _source(
        "mit_tech_review",
        "MIT Technology Review",
        "overseas",
        "rss",
        "https://www.technologyreview.com/feed/",
        "ai_tech",
        use_proxy=True,
    ),
    _source(
        "huggingface_blog",
        "Hugging Face Blog",
        "overseas",
        "rss",
        "https://huggingface.co/blog/feed.xml",
        "ai_tech",
        use_proxy=True,
    ),
    # business_industry (5)
    _source(
        "eastmoney",
        "东方财富网",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=350&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "business_industry",
    ),
    _source(
        "eastmoney_industry",
        "东方财富产业",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=351&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "business_industry",
    ),
    _source(
        "chinanews_cj",
        "中新网财经",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/finance.xml",
        "business_industry",
    ),
    _source(
        "people_finance",
        "人民网财经",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/finance.xml",
        "business_industry",
    ),
    _source(
        "bbc_business",
        "BBC Business",
        "overseas",
        "rss",
        "https://feeds.bbci.co.uk/news/business/rss.xml",
        "business_industry",
        use_proxy=True,
    ),
    # policy_macro (4)
    _source(
        "eastmoney_policy",
        "东方财富政策",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=345&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "policy_macro",
    ),
    _source(
        "chinanews_gn",
        "中新网时政",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/china.xml",
        "policy_macro",
    ),
    _source(
        "people_politics",
        "人民网时政",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/politics.xml",
        "policy_macro",
    ),
    _source(
        "qstheory",
        "求是网",
        "domestic",
        "qstheory_html",
        "https://www.qstheory.cn/",
        "policy_macro",
        use_proxy=False,
        max_items_per_run=10,
    ),
    # global_pulse (8)
    _source(
        "chinanews_gj",
        "中新网国际",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/world.xml",
        "global_pulse",
    ),
    _source(
        "people_world",
        "人民网国际",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/world.xml",
        "global_pulse",
    ),
    _source(
        "hackernews",
        "Hacker News",
        "overseas",
        "rss",
        "https://hnrss.org/frontpage",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "techcrunch",
        "TechCrunch",
        "overseas",
        "rss",
        "https://techcrunch.com/feed/",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "theverge",
        "The Verge",
        "overseas",
        "rss",
        "https://www.theverge.com/rss/index.xml",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "arstechnica",
        "Ars Technica",
        "overseas",
        "rss",
        "https://feeds.arstechnica.com/arstechnica/index",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "wired",
        "Wired",
        "overseas",
        "rss",
        "https://www.wired.com/feed/rss",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "bbc_world",
        "BBC World",
        "overseas",
        "rss",
        "https://feeds.bbci.co.uk/news/world/rss.xml",
        "global_pulse",
        use_proxy=True,
    ),
    # general_hot (3)
    _source(
        "chinanews_sh",
        "中新网滚动",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/scroll-news.xml",
        "general_hot",
    ),
    _source(
        "cnbeta",
        "cnBeta",
        "domestic",
        "rss",
        "https://www.cnbeta.com.tw/backend.php",
        "general_hot",
    ),
    _source(
        "gcores",
        "机核网",
        "domestic",
        "rss",
        "https://www.gcores.com/rss",
        "general_hot",
    ),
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

    def delete_article_vectors(self, point_ids: list[int]) -> int:
        """Delete article embedding points from articles_vec in safe batches."""
        if self.client is None or not point_ids:
            return 0
        unique_ids = sorted({int(pid) for pid in point_ids})
        deleted = 0
        chunk_size = 500
        for idx in range(0, len(unique_ids), chunk_size):
            batch = unique_ids[idx : idx + chunk_size]
            try:
                from qdrant_client.models import PointIdsList

                selector: Any = PointIdsList(points=batch)
            except Exception:
                selector = batch
            self.client.delete(
                collection_name=self.articles_collection,
                points_selector=selector,
            )
            deleted += len(batch)
        return deleted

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

    def search_passed_articles(
        self,
        vector: list[float],
        limit: int = 12,
        channel_key: str | None = None,
        cluster_ids: list[str] | None = None,
        score_threshold: float = 0.35,
    ) -> list[dict[str, Any]]:
        """Search articles_vec with mandatory safety_status == 'passed' filter."""
        if self.client is None or not vector:
            return []
        if cluster_ids is not None and len(cluster_ids) == 0:
            return []

        from qdrant_client.models import FieldCondition, Filter, MatchValue

        must = [FieldCondition(key="safety_status", match=MatchValue(value="passed"))]
        if channel_key:
            must.append(FieldCondition(key="channel_key", match=MatchValue(value=channel_key)))
        cluster_set = {str(cid) for cid in cluster_ids if cid} if cluster_ids is not None else None
        should = (
            [FieldCondition(key="cluster_id", match=MatchValue(value=cid)) for cid in sorted(cluster_set)]
            if cluster_set
            else None
        )
        q_filter = Filter(must=must, should=should)

        if hasattr(self.client, "query_points"):
            resp = self.client.query_points(
                collection_name=self.articles_collection,
                query=vector,
                query_filter=q_filter,
                limit=limit,
                with_payload=True,
            )
            raw_points = getattr(resp, "points", resp) or []
        else:
            raw_points = (
                self.client.search(
                    collection_name=self.articles_collection,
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
            if payload.get("safety_status") != "passed":
                continue
            if channel_key and payload.get("channel_key") != channel_key:
                continue
            if cluster_set is not None and payload.get("cluster_id") not in cluster_set:
                continue
            if score < score_threshold:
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

    def ensure_slice5_indexes(self) -> None:
        """Idempotently create Slice 5 indexes aligned with contracts/mongodb-schema.md v0.5."""
        radar_rules = self.db["radar_rules"]
        _safe_create_index(
            radar_rules,
            [("user_id", 1), ("origin_cluster_id", 1)],
            name="idx_user_origin",
        )
        _safe_create_index(
            radar_rules,
            [("enabled", 1), ("digest_schedule_enabled", 1)],
            name="idx_schedule_enabled",
        )

        delivery_logs = self.db["delivery_logs"]
        _safe_create_index(
            delivery_logs,
            [("user_id", 1), ("radar_id", 1), ("channel_type", 1), ("created_at", -1)],
            name="idx_user_radar_inapp",
        )

        radar_digests = self.db["radar_digests"]
        _safe_create_index(radar_digests, [("digest_id", 1)], name="uk_digest_id", unique=True)
        _safe_create_index(
            radar_digests,
            [("radar_id", 1), ("created_at", -1)],
            name="idx_radar_created",
        )
        _safe_create_index(
            radar_digests,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=RADAR_DIGESTS_TTL_SECONDS,
        )

        qa_logs = self.db["qa_logs"]
        _safe_create_index(qa_logs, [("qa_id", 1)], name="uk_qa_id", unique=True)
        _safe_create_index(
            qa_logs,
            [("user_id", 1), ("created_at", -1)],
            name="idx_user_created",
        )
        _safe_create_index(
            qa_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=QA_LOGS_TTL_SECONDS,
        )

    def ensure_slice13_indexes(self) -> None:
        """Idempotently create Slice 13 admin_audit_logs indexes aligned with contracts/mongodb-schema.md."""
        admin_audit_logs = self.db["admin_audit_logs"]
        _safe_create_index(admin_audit_logs, [("audit_id", 1)], name="uk_audit_id", unique=True)
        _safe_create_index(admin_audit_logs, [("created_at", -1)], name="idx_created_at")
        _safe_create_index(
            admin_audit_logs,
            [("action", 1), ("created_at", -1)],
            name="idx_action_created",
        )
        _safe_create_index(
            admin_audit_logs,
            [("actor_user_id", 1), ("created_at", -1)],
            name="idx_actor_created",
        )
        _safe_create_index(
            admin_audit_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=ADMIN_AUDIT_LOGS_TTL_SECONDS,
        )

    def ensure_slice14_indexes(self) -> None:
        """Idempotently create Slice 14 TTL indexes aligned with contracts/mongodb-schema.md."""
        delivery_logs = self.db["delivery_logs"]
        _safe_create_index(
            delivery_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=DELIVERY_LOGS_TTL_SECONDS,
        )

        quota_usage = self.db["quota_usage"]
        _safe_create_index(
            quota_usage,
            [("updated_at", 1)],
            name="ttl_updated_at",
            expireAfterSeconds=QUOTA_USAGE_TTL_SECONDS,
        )

    def insert_radar_digest(self, doc: dict[str, Any]) -> None:
        """Persist a Radar AI stage digest audit record."""
        self.db["radar_digests"].insert_one(dict(doc))

    def update_radar_latest_digest(self, radar_id: str, latest_digest: dict[str, Any]) -> None:
        """Atomically mirror the latest stage digest snapshot onto radar_rules."""
        self.db["radar_rules"].update_one(
            {"radar_id": radar_id},
            {
                "$set": {
                    "latest_digest": dict(latest_digest),
                    "updated_at": datetime.now(timezone.utc),
                }
            },
        )

    def insert_qa_log(self, doc: dict[str, Any]) -> None:
        """Persist an in-corpus cited Q&A audit record."""
        self.db["qa_logs"].insert_one(dict(doc))

    def list_passed_articles_for_clusters(
        self,
        cluster_ids: list[str],
        *,
        limit: int = 24,
    ) -> list[dict[str, Any]]:
        """Load raw_articles with safety_status=='passed' whose parent cluster is also passed."""
        clean_ids = [str(cid).strip() for cid in cluster_ids if str(cid).strip()]
        if not clean_ids:
            return []
        passed_clusters = {
            str(c.get("cluster_id"))
            for c in self.db["event_clusters"].find(
                {"cluster_id": {"$in": clean_ids}, "safety_status": "passed"}
            )
            if c.get("cluster_id")
        }
        if not passed_clusters:
            return []
        articles = list(
            self.db["raw_articles"].find(
                {"cluster_id": {"$in": sorted(passed_clusters)}, "safety_status": "passed"}
            )
        )
        articles.sort(
            key=lambda a: (
                _ensure_utc_dt(a.get("published_at"))
                or _ensure_utc_dt(a.get("fetched_at"))
                or datetime.min.replace(tzinfo=timezone.utc),
                int(a.get("content_len") or 0),
            ),
            reverse=True,
        )
        return articles[:limit]

    def list_passed_articles_by_ids(
        self,
        article_ids: list[str],
        *,
        channel_key: str | None = None,
    ) -> list[dict[str, Any]]:
        """Load raw_articles by IDs enforcing both article and parent cluster safety_status=='passed'."""
        clean_ids = [str(aid).strip() for aid in article_ids if str(aid).strip()]
        if not clean_ids:
            return []
        query: dict[str, Any] = {
            "article_id": {"$in": clean_ids},
            "safety_status": "passed",
        }
        if channel_key:
            query["channel_key"] = channel_key
        raw_docs = list(self.db["raw_articles"].find(query))
        if not raw_docs:
            return []
        cluster_ids = sorted(
            {str(doc.get("cluster_id")) for doc in raw_docs if doc.get("cluster_id")}
        )
        passed_clusters = (
            {
                str(c.get("cluster_id"))
                for c in self.db["event_clusters"].find(
                    {"cluster_id": {"$in": cluster_ids}, "safety_status": "passed"}
                )
                if c.get("cluster_id")
            }
            if cluster_ids
            else set()
        )
        by_id: dict[str, dict[str, Any]] = {}
        for doc in raw_docs:
            cid = doc.get("cluster_id")
            if not cid or str(cid) not in passed_clusters:
                continue
            by_id[str(doc["article_id"])] = doc
        return [by_id[aid] for aid in clean_ids if aid in by_id]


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
        self.mongo_store.ensure_slice5_indexes()
        self.mongo_store.ensure_slice13_indexes()
        self.mongo_store.ensure_slice14_indexes()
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

        _safe_create_index(self.ai_budget_daily, [("day", 1)], name="uk_day", unique=True)
        self._ensure_heat_timeseries_collection()

    def _ensure_heat_timeseries_collection(self) -> None:
        try:
            if hasattr(self.mongo_db, "list_collection_names"):
                existing = set(self.mongo_db.list_collection_names())
                if "heat_timeseries" in existing:
                    return
            if hasattr(self.mongo_db, "create_collection"):
                self.mongo_db.create_collection(
                    "heat_timeseries",
                    timeseries={
                        "timeField": "ts",
                        "metaField": "meta",
                        "granularity": "hours",
                    },
                    expireAfterSeconds=HEAT_TIMESERIES_TTL_SECONDS,
                )
        except Exception as exc:
            msg = str(exc)
            code = getattr(exc, "code", None)
            if code == 48 or "already exists" in msg or "NamespaceExists" in msg:
                logger.debug("heat_timeseries collection already exists: %s", exc)
                return
            raise

    def _ensure_qdrant_collection(self) -> None:
        self.qdrant_store.ensure_articles_collection()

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

"""Qdrant vector store adapter for articles_vec and radars_vec collections."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

QDRANT_ARTICLES_COLLECTION = "articles_vec"
QDRANT_RADARS_COLLECTION = "radars_vec"
QDRANT_VECTOR_DIM = 1024


def _build_point_struct(point_id: int, vector: list[float], payload: dict[str, Any]) -> Any:
    try:
        from qdrant_client.models import PointStruct

        return PointStruct(id=point_id, vector=vector, payload=payload)
    except ImportError:
        return {"id": point_id, "vector": vector, "payload": payload}


def _build_point_ids_selector(point_ids: list[int]) -> Any:
    try:
        from qdrant_client.models import PointIdsList

        return PointIdsList(points=point_ids)
    except ImportError:
        return point_ids


def _extract_hit(pt: Any) -> tuple[Any, float, dict[str, Any]]:
    if isinstance(pt, dict):
        return pt.get("id"), float(pt.get("score") or 0.0), dict(pt.get("payload") or {})
    return (
        getattr(pt, "id", None),
        float(getattr(pt, "score", 0.0) or 0.0),
        dict(getattr(pt, "payload", None) or {}),
    )


@dataclass
class QdrantStore:
    """Qdrant vector adapter owning articles_vec and radars_vec reads/writes."""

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

    def _ensure_collection(
        self,
        collection_name: str,
        payload_indexes: tuple[tuple[str, str], ...],
    ) -> None:
        if self.client is None:
            return
        from qdrant_client.models import Distance, PayloadSchemaType, VectorParams

        if not self._collection_exists(collection_name):
            self.client.create_collection(
                collection_name=collection_name,
                vectors_config=VectorParams(
                    size=QDRANT_VECTOR_DIM,
                    distance=Distance.COSINE,
                ),
            )
        schema_map = {
            "keyword": PayloadSchemaType.KEYWORD,
            "integer": PayloadSchemaType.INTEGER,
            "bool": PayloadSchemaType.BOOL,
        }
        for field_name, schema_key in payload_indexes:
            self.client.create_payload_index(
                collection_name=collection_name,
                field_name=field_name,
                field_schema=schema_map[schema_key],
            )

    def ensure_articles_collection(self) -> None:
        self._ensure_collection(
            self.articles_collection,
            (
                ("safety_status", "keyword"),
                ("channel_key", "keyword"),
                ("published_at_ts", "integer"),
            ),
        )

    def ensure_radars_collection(self) -> None:
        """Create radars_vec (1024-dim Cosine) and payload indexes for enabled/user_id/channel_keys."""
        self._ensure_collection(
            self.radars_collection,
            (
                ("enabled", "bool"),
                ("user_id", "keyword"),
                ("channel_keys", "keyword"),
            ),
        )

    def _query_points(
        self,
        collection_name: str,
        vector: list[float],
        query_filter: Any,
        limit: int,
    ) -> list[Any]:
        if hasattr(self.client, "query_points"):
            resp = self.client.query_points(
                collection_name=collection_name,
                query=vector,
                query_filter=query_filter,
                limit=limit,
                with_payload=True,
            )
            return list(getattr(resp, "points", resp) or [])
        return list(
            self.client.search(
                collection_name=collection_name,
                query_vector=vector,
                query_filter=query_filter,
                limit=limit,
                with_payload=True,
            )
            or []
        )

    def upsert_article_vector(
        self,
        point_id: int,
        vector: list[float],
        payload: dict[str, Any],
    ) -> None:
        """Upsert an article embedding point into articles_vec."""
        if self.client is None:
            return
        self.client.upsert(
            collection_name=self.articles_collection,
            points=[_build_point_struct(point_id, vector, payload)],
        )

    def set_article_payload(
        self,
        point_ids: list[int],
        payload: dict[str, Any],
    ) -> None:
        """Update payload fields on articles_vec points."""
        if self.client is None or not point_ids:
            return
        self.client.set_payload(
            collection_name=self.articles_collection,
            payload=payload,
            points=point_ids,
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
        self.client.upsert(
            collection_name=self.radars_collection,
            points=[_build_point_struct(point_id, vector, payload)],
        )

    def delete_radar_vector(self, point_id: int) -> None:
        """Delete a radar embedding point from radars_vec."""
        if self.client is None:
            return
        self.client.delete(
            collection_name=self.radars_collection,
            points_selector=_build_point_ids_selector([point_id]),
        )

    def delete_article_vectors(self, point_ids: list[int]) -> int:
        """Delete article embedding points from articles_vec in safe batches."""
        if self.client is None or not point_ids:
            return 0
        unique_ids = sorted({int(pid) for pid in point_ids})
        deleted = 0
        chunk_size = 500
        for idx in range(0, len(unique_ids), chunk_size):
            batch = unique_ids[idx : idx + chunk_size]
            self.client.delete(
                collection_name=self.articles_collection,
                points_selector=_build_point_ids_selector(batch),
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

        hits: list[dict[str, Any]] = []
        for pt in self._query_points(self.radars_collection, vector, q_filter, limit):
            pid, score, payload = _extract_hit(pt)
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
            [
                FieldCondition(key="cluster_id", match=MatchValue(value=cid))
                for cid in sorted(cluster_set)
            ]
            if cluster_set
            else None
        )
        q_filter = Filter(must=must, should=should)

        hits: list[dict[str, Any]] = []
        for pt in self._query_points(self.articles_collection, vector, q_filter, limit):
            pid, score, payload = _extract_hit(pt)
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

"""Offline tests for Slice 3 search.semantic RPC, Fail-Closed filtering, and saved_events indexes."""

from __future__ import annotations

import json
import math

from fakes import make_fake_stores
from pulsehub_worker.ai.search_engine import semantic_search_events
from pulsehub_worker.bus.keys import STREAM_AI_REQUESTS
from pulsehub_worker.bus.rpc import consume_ai_requests_once
from pulsehub_worker.bus.streams import StreamEnvelope, publish_event


def _unit_vec(angle_deg: float, dim: int = 8) -> list[float]:
    rad = math.radians(angle_deg)
    return [math.cos(rad), math.sin(rad)] + [0.0] * (dim - 2)


class _SpyEmbedder:
    def __init__(self, vec: list[float] | None = None, exc: Exception | None = None) -> None:
        self.vec = vec or _unit_vec(0.0)
        self.exc = exc
        self.calls = 0

    def embed_texts(self, texts):
        self.calls += 1
        if self.exc is not None:
            raise self.exc
        return [list(self.vec) for _ in texts]


def _seed_article_cluster_event(
    stores,
    *,
    cluster_id: str,
    point_id: int,
    vec: list[float],
    channel_key: str = "ai_tech",
    title: str = "开源推理模型发布",
    summary_lead: str = "多卡推理延迟显著下降。",
    article_safety: str = "passed",
    cluster_safety: str = "passed",
    event_safety: str = "passed",
) -> None:
    stores.qdrant_store.upsert_article_vector(
        point_id,
        vec,
        {
            "article_id": f"art_{point_id}",
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "safety_status": article_safety,
        },
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "representative_title": title,
            "safety_status": cluster_safety,
        }
    )
    stores.events.insert_one(
        {
            "event_id": cluster_id,
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "title": title,
            "summary_lead": summary_lead,
            "safety_status": event_safety,
        }
    )


def test_semantic_search_blocks_sensitive_query_without_calling_embedder() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    spy = _SpyEmbedder()

    res = semantic_search_events(stores.mongo_db, stores.qdrant_store, spy, "幫我查臺獨和x.j.p")
    assert res == {"status": "blocked", "mode": "blocked", "hits": []}
    assert spy.calls == 0


def test_semantic_search_aggregates_max_score_and_enforces_double_passed_gate() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    # Cluster 1: two articles, max cosine score should be kept
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_pass_best",
        point_id=101,
        vec=_unit_vec(10.0),
        title="DeepSeek 开源推理模型",
    )
    stores.qdrant_store.upsert_article_vector(
        102,
        _unit_vec(35.0),
        {
            "article_id": "art_102",
            "cluster_id": "evt_pass_best",
            "channel_key": "ai_tech",
            "safety_status": "passed",
        },
    )
    # Cluster 2: lower score but passed
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_pass_second",
        point_id=103,
        vec=_unit_vec(40.0),
        title="芯片算力集群扩容",
    )
    # Cluster 3: article passed in Qdrant, but cluster blocked in Mongo -> excluded
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_cluster_blocked",
        point_id=104,
        vec=_unit_vec(5.0),
        cluster_safety="blocked",
    )
    # Cluster 4: article & cluster passed, but event pending in Mongo -> excluded
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_event_pending",
        point_id=105,
        vec=_unit_vec(5.0),
        event_safety="pending",
    )
    # Cluster 5: wrong channel -> excluded when filtering ai_tech
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_other_channel",
        point_id=106,
        vec=_unit_vec(5.0),
        channel_key="business_industry",
    )
    # Cluster 6: passed in Mongo, but contains Tier-1 hard-block text -> excluded
    _seed_article_cluster_event(
        stores,
        cluster_id="evt_text_hardblock",
        point_id=107,
        vec=_unit_vec(5.0),
        title="看似正常",
        summary_lead="暗含 台.独 文本",
    )

    res = semantic_search_events(
        stores.mongo_db,
        stores.qdrant_store,
        _SpyEmbedder(_unit_vec(0.0)),
        "开源大模型推理",
        channel_key="ai_tech",
        limit=10,
    )
    assert res["status"] == "ok"
    assert res["mode"] == "hybrid_vector"
    ids = [h["cluster_id"] for h in res["hits"]]
    assert ids == ["evt_pass_best", "evt_pass_second"]
    assert res["hits"][0]["semantic_score"] > res["hits"][1]["semantic_score"]
    assert res["hits"][0]["semantic_score"] == round(math.cos(math.radians(10.0)), 4)


def test_semantic_search_graceful_lexical_fallback() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    assert semantic_search_events(stores.mongo_db, stores.qdrant_store, None, "算力") == {
        "status": "ok",
        "mode": "lexical_fallback",
        "hits": [],
    }
    assert semantic_search_events(
        stores.mongo_db,
        stores.qdrant_store,
        _SpyEmbedder(exc=RuntimeError("timeout")),
        "算力",
    ) == {"status": "ok", "mode": "lexical_fallback", "hits": []}
    assert semantic_search_events(stores.mongo_db, None, _SpyEmbedder(), "算力") == {
        "status": "ok",
        "mode": "lexical_fallback",
        "hits": [],
    }


def test_search_semantic_redis_rpc_roundtrip_and_saved_events_indexes() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    # Verify saved_events indexes
    idx_names = {idx["name"] for idx in stores.saved_events.indexes}
    assert {"uk_saved_id", "uk_user_event", "idx_user_folder_updated"}.issubset(idx_names)

    _seed_article_cluster_event(
        stores,
        cluster_id="evt_rpc_01",
        point_id=201,
        vec=_unit_vec(12.0),
        title="人工智能芯片架构升级",
    )

    reply_key = "pulse:rpc:reply:air_search_01"
    env = StreamEnvelope.create(
        "search.semantic",
        {
            "request_id": "air_search_01",
            "reply_key": reply_key,
            "query": "AI 芯片",
            "channel_key": "ai_tech",
            "limit": 5,
        },
        producer="api-java",
    )
    publish_event(stores.redis, STREAM_AI_REQUESTS, env)

    consume_ai_requests_once(stores, embedder=_SpyEmbedder(_unit_vec(0.0)))
    raw_list = stores.redis.lists.get(reply_key, [])
    assert len(raw_list) == 1
    reply = json.loads(raw_list[0])
    assert reply["ok"] is True
    assert reply["data"]["status"] == "ok"
    assert reply["data"]["mode"] == "hybrid_vector"
    assert reply["data"]["hits"][0]["cluster_id"] == "evt_rpc_01"

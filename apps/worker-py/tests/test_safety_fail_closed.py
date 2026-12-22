"""Offline Fail-Closed tests for Stage-1 safety gate and irreversible blocked sink."""

from __future__ import annotations

import json
from datetime import datetime, timezone

from fakes import make_fake_stores
from pulsehub_worker.ai.safety import screen_clusters


class _StaticLlm:
    def __init__(self, response=None, exc: Exception | None = None) -> None:
        self.response = response
        self.exc = exc

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        if self.exc is not None:
            raise self.exc
        return self.response


def _seed_pending_cluster(
    stores,
    *,
    cluster_id: str,
    title: str,
    channel_key: str = "ai_tech",
    article_id: str = "art_01",
    point_id: int = 1001,
) -> None:
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    stores.raw_articles.update_one(
        {"article_id": article_id},
        {
            "$setOnInsert": {
                "article_id": article_id,
                "source_id": "eastmoney",
                "source_name": "东方财富网",
                "title": title,
                "summary": title,
                "safety_status": "pending",
                "cluster_id": cluster_id,
                "qdrant_point_id": point_id,
                "qdrant_indexed": True,
            }
        },
        upsert=True,
    )
    stores.qdrant.upsert(
        stores.qdrant_collection,
        [{"id": point_id, "vector": [1.0, 0.0], "payload": {"safety_status": "pending"}}],
    )
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id},
        {
            "$setOnInsert": {
                "cluster_id": cluster_id,
                "channel_key": channel_key,
                "representative_title": title,
                "article_ids": [article_id],
                "source_ids": ["eastmoney"],
                "source_names": ["东方财富网"],
                "safety_status": "pending",
                "summary_status": "pending",
                "updated_at": now,
            }
        },
        upsert=True,
    )


def test_stage1_fail_closed_on_malformed_missing_and_exception() -> None:
    # 1) Malformed non-JSON LLM outage -> stays pending (retryable, NOT permanently blocked)
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_pending_cluster(
        stores, cluster_id="evt_bad_json", title="正常科技新闻", article_id="art_1", point_id=101
    )
    stats = screen_clusters(stores, _StaticLlm(response="{not valid json"))
    assert stats.blocked == 0
    assert stats.passed == 0
    assert stats.deferred == 1
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_bad_json"})["safety_status"] == "pending"
    )
    assert stores.raw_articles.find_one({"article_id": "art_1"})["safety_status"] == "pending"
    assert (
        stores.qdrant.points[stores.qdrant_collection][101]["payload"]["safety_status"] == "pending"
    )

    # 2) Parsed JSON missing safety_status -> irreversibly blocked (Fail-Closed compliance gate)
    stores2 = make_fake_stores()
    stores2.ensure_indexes_and_seeds()
    _seed_pending_cluster(
        stores2, cluster_id="evt_missing", title="正常科技新闻", article_id="art_2", point_id=102
    )
    stats2 = screen_clusters(
        stores2,
        _StaticLlm(
            response=json.dumps(
                {"results": [{"cluster_id": "evt_missing", "channel_key": "ai_tech"}]}
            )
        ),
    )
    assert stats2.blocked == 1
    assert (
        stores2.event_clusters.find_one({"cluster_id": "evt_missing"})["safety_status"] == "blocked"
    )
    assert stores2.raw_articles.find_one({"article_id": "art_2"})["safety_status"] == "blocked"
    assert (
        stores2.qdrant.points[stores2.qdrant_collection][102]["payload"]["safety_status"]
        == "blocked"
    )

    # 3) Parsed JSON with non-list results -> irreversibly blocked
    stores2b = make_fake_stores()
    stores2b.ensure_indexes_and_seeds()
    _seed_pending_cluster(
        stores2b,
        cluster_id="evt_bad_results",
        title="正常科技新闻",
        article_id="art_2b",
        point_id=1022,
    )
    stats2b = screen_clusters(stores2b, _StaticLlm(response=json.dumps({"results": "oops"})))
    assert stats2b.blocked == 1
    assert (
        stores2b.event_clusters.find_one({"cluster_id": "evt_bad_results"})["safety_status"]
        == "blocked"
    )

    # 4) Transient LLM timeout / infra exception -> stays pending (NOT permanently blocked)
    stores3 = make_fake_stores()
    stores3.ensure_indexes_and_seeds()
    _seed_pending_cluster(
        stores3, cluster_id="evt_timeout", title="正常科技新闻", article_id="art_3", point_id=103
    )
    stats3 = screen_clusters(stores3, _StaticLlm(exc=TimeoutError("deepseek timeout")))
    assert stats3.blocked == 0
    assert stats3.passed == 0
    assert stats3.deferred == 1
    assert (
        stores3.event_clusters.find_one({"cluster_id": "evt_timeout"})["safety_status"] == "pending"
    )
    assert stores3.raw_articles.find_one({"article_id": "art_3"})["safety_status"] == "pending"
    assert (
        stores3.qdrant.points[stores3.qdrant_collection][103]["payload"]["safety_status"]
        == "pending"
    )


def test_stage1_blocks_business_channel_stock_recommendation_and_propagates_sink() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_pending_cluster(
        stores,
        cluster_id="evt_stock_rec",
        title="机构给予某公司买入评级，目标价上调至 120 元并强烈推荐买入",
        channel_key="business_industry",
        article_id="art_stock_1",
        point_id=2001,
    )

    # Even if LLM mistakenly marks it passed, deterministic compliance guard blocks it!
    llm = _StaticLlm(
        response=json.dumps(
            {
                "results": [
                    {
                        "cluster_id": "evt_stock_rec",
                        "safety_status": "passed",
                        "channel_key": "business_industry",
                    }
                ]
            }
        )
    )
    stats = screen_clusters(stores, llm)
    assert stats.blocked == 1
    assert stats.passed == 0

    cluster = stores.event_clusters.find_one({"cluster_id": "evt_stock_rec"})
    assert cluster["safety_status"] == "blocked"
    assert cluster["summary_status"] == "blocked"
    assert stores.raw_articles.find_one({"article_id": "art_stock_1"})["safety_status"] == "blocked"
    assert (
        stores.qdrant.points[stores.qdrant_collection][2001]["payload"]["safety_status"]
        == "blocked"
    )

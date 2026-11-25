"""Offline tests for idempotent index/seed setup and Mongo-first deduplication ordering."""

from __future__ import annotations

from datetime import datetime, timezone

import pytest

from fakes import make_fake_stores
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.storage.stores import HEAT_TIMESERIES_TTL_SECONDS, PIPELINE_RUNS_TTL_SECONDS


def test_ensure_indexes_and_seeds_is_idempotent() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    stores.ensure_indexes_and_seeds()

    channels = stores.channels.find({})
    assert len(channels) == 5
    biz = stores.channels.find_one({"channel_key": "business_industry"})
    assert biz is not None
    assert biz["compliance_policy"]["forbid_investment_advice"] is True
    assert biz["compliance_policy"]["forbid_stock_recommendation"] is True

    sources = stores.sources.find({})
    assert len(sources) >= 28
    source_ids = {s["source_id"] for s in sources}
    assert {"ithome", "qbitai", "eastmoney", "hackernews", "techcrunch", "qstheory"}.issubset(
        source_ids
    )
    assert {s["default_channel_key"] for s in sources} == {
        "ai_tech",
        "business_industry",
        "policy_macro",
        "global_pulse",
        "general_hot",
    }
    overseas = [s for s in sources if s["region"] == "overseas"]
    assert {"hackernews", "techcrunch", "mit_tech_review", "bbc_world"}.issubset(
        {s["source_id"] for s in overseas}
    )
    assert all(s["use_proxy"] is True for s in overseas)
    assert all(
        s["max_items_per_run"] == (10 if s["source_id"] == "qstheory" else 15) for s in sources
    )
    assert all("circuit_open_until" in s for s in sources)

    # heat_timeseries native Time-Series collection & ai_budget_daily uk_day index
    assert "heat_timeseries" in stores.mongo_db.list_collection_names()
    ts_opts = stores.mongo_db.collection_options["heat_timeseries"]
    assert ts_opts["timeseries"] == {
        "timeField": "ts",
        "metaField": "meta",
        "granularity": "hours",
    }
    assert ts_opts["expireAfterSeconds"] == HEAT_TIMESERIES_TTL_SECONDS
    budget_idx = [i for i in stores.ai_budget_daily.indexes if i["name"] == "uk_day"]
    assert len(budget_idx) == 1
    assert budget_idx[0]["unique"] is True

    ttl_idx = [i for i in stores.pipeline_runs.indexes if i["name"] == "ttl_started_at"]
    assert len(ttl_idx) == 1
    assert ttl_idx[0]["expireAfterSeconds"] == PIPELINE_RUNS_TTL_SECONDS

    articles_fields = {
        f for col, f, _schema in stores.qdrant.payload_indexes if col == "articles_vec"
    }
    assert articles_fields == {"safety_status", "channel_key", "published_at_ts"}
    radars_fields = {
        f for col, f, _schema in stores.qdrant.payload_indexes if col == "radars_vec"
    }
    assert radars_fields == {"enabled", "user_id", "channel_keys"}


def test_mongo_first_dedup_does_not_touch_redis_when_mongo_fails() -> None:
    stores = make_fake_stores()
    article = clean_article(
        RawCandidate(
            source_id="ithome",
            source_name="IT之家",
            url="https://www.ithome.com/0/800/123.htm",
            title="Mongo-first 测试标题",
            summary="测试摘要",
        ),
        now=datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc),
    )

    stores.raw_articles.raise_on_update = RuntimeError("mongo write error")
    with pytest.raises(RuntimeError, match="mongo write error"):
        upsert_article_mongo_first(stores, article)

    assert stores.redis.sets == {}
    assert stores.redis.ttls == {}

    # Once Mongo recovers, upsert succeeds and writes Redis 14-day dedup bucket
    stores.raw_articles.raise_on_update = None
    first = upsert_article_mongo_first(stores, article)
    second = upsert_article_mongo_first(stores, article)

    assert first.inserted is True
    assert second.inserted is False
    assert first.dedup_key == "pulse:dedup:fp:20261125"
    assert stores.redis.sismember(first.dedup_key, article.fingerprint)
    assert stores.redis.ttls[first.dedup_key] == 14 * 86400

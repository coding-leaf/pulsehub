"""Offline tests for idempotent index/seed setup and Mongo-first deduplication ordering."""

from __future__ import annotations

from datetime import datetime, timezone

import pytest

from fakes import make_fake_stores
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.storage import ADMIN_AUDIT_LOGS_TTL_SECONDS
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
    assert len(sources) == 29
    enabled_sources = [s for s in sources if s["enabled"]]
    disabled_sources = [s for s in sources if not s["enabled"]]
    assert len(enabled_sources) == 24
    assert len(disabled_sources) == 5
    assert {s["source_id"] for s in disabled_sources} == {
        "people_politics",
        "people_tech",
        "people_finance",
        "people_world",
        "36kr",
    }
    source_ids = {s["source_id"] for s in sources}
    assert {
        "ithome",
        "qbitai",
        "eastmoney",
        "hackernews",
        "techcrunch",
        "qstheory",
        "xinhua_politics",
    }.issubset(source_ids)
    xinhua = stores.sources.find_one({"source_id": "xinhua_politics"})
    assert xinhua is not None
    assert xinhua["enabled"] is True
    assert xinhua["connector_type"] == "xinhua_html"
    assert xinhua["default_channel_key"] == "policy_macro"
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
        s["max_items_per_run"] == (10 if s["source_id"] in {"qstheory", "xinhua_politics"} else 15)
        for s in sources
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
    radars_fields = {f for col, f, _schema in stores.qdrant.payload_indexes if col == "radars_vec"}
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


def test_ensure_indexes_creates_admin_audit_logs_indexes_and_180d_ttl() -> None:
    assert ADMIN_AUDIT_LOGS_TTL_SECONDS == 180 * 86400 == 15_552_000

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    stores.ensure_indexes_and_seeds()

    by_name = {idx["name"]: idx for idx in stores.admin_audit_logs.indexes}
    assert set(by_name.keys()) == {
        "uk_audit_id",
        "idx_created_at",
        "idx_action_created",
        "idx_actor_created",
        "ttl_created_at",
    }
    assert by_name["uk_audit_id"]["keys"] == [("audit_id", 1)]
    assert by_name["uk_audit_id"]["unique"] is True

    assert by_name["idx_created_at"]["keys"] == [("created_at", -1)]
    assert by_name["idx_action_created"]["keys"] == [("action", 1), ("created_at", -1)]
    assert by_name["idx_actor_created"]["keys"] == [("actor_user_id", 1), ("created_at", -1)]

    assert by_name["ttl_created_at"]["keys"] == [("created_at", 1)]
    assert by_name["ttl_created_at"]["expireAfterSeconds"] == 15_552_000


def test_seed_channels_preserves_admin_edits_and_seeds_missing_defaults() -> None:
    stores = make_fake_stores()
    # Pre-seed an admin-customized ai_tech channel while leaving the other 4 missing
    custom_ts = datetime(2026, 12, 22, 9, 0, 0, tzinfo=timezone.utc)
    stores.channels.insert_one(
        {
            "channel_key": "ai_tech",
            "display_name": "人工智能前沿（自定义）",
            "description": "管理员自定义频道描述",
            "sort_order": 99,
            "enabled": False,
            "compliance_policy": {
                "forbid_investment_advice": True,
                "forbid_stock_recommendation": False,
            },
            "updated_at": custom_ts,
        }
    )

    stores.ensure_indexes_and_seeds()
    # Call _seed_channels directly a second time to verify idempotency
    stores._seed_channels(datetime(2026, 12, 22, 12, 0, 0, tzinfo=timezone.utc))

    channels = stores.channels.find({})
    assert len(channels) == 5

    ai_tech = stores.channels.find_one({"channel_key": "ai_tech"})
    assert ai_tech is not None
    assert ai_tech["display_name"] == "人工智能前沿（自定义）"
    assert ai_tech["description"] == "管理员自定义频道描述"
    assert ai_tech["sort_order"] == 99
    assert ai_tech["enabled"] is False
    assert ai_tech["compliance_policy"] == {
        "forbid_investment_advice": True,
        "forbid_stock_recommendation": False,
    }
    assert ai_tech["updated_at"] == custom_ts

    # Missing default channels are still inserted
    assert {c["channel_key"] for c in channels} == {
        "ai_tech",
        "business_industry",
        "policy_macro",
        "global_pulse",
        "general_hot",
    }
    biz = stores.channels.find_one({"channel_key": "business_industry"})
    assert biz is not None
    assert biz["display_name"] == "商业与产业"
    assert biz["enabled"] is True
    assert biz["compliance_policy"]["forbid_investment_advice"] is True
    assert biz["compliance_policy"]["forbid_stock_recommendation"] is True

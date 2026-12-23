"""Offline unit tests for Slice 6: dynamic AI budget config, emergency stop, op breakdown, and Redis resilience."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from typing import Any

import pytest
from redis import exceptions as redis_exceptions

from fakes import FakeRedis, make_fake_stores
from pulsehub_worker.ai.budget import (
    ALLOWED_OPERATIONS,
    BudgetGuard,
    EffectiveBudgetConfig,
    check_budget_allowed,
    get_effective_budget_config,
    normalize_operation,
    record_ai_usage,
    record_budget_blocked,
)
from pulsehub_worker.ai.digest_engine import RadarDigestRequest, generate_radar_digest
from pulsehub_worker.ai.qa_engine import QaRequest, answer_question
from pulsehub_worker.ai.safety import screen_clusters
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.bus.streams import _read_pending_and_new, consume_worker_streams
from pulsehub_worker.config import WorkerSettings


class _SpyLlm:
    def __init__(
        self, response: Any, *, prompt_tokens: int = 120, completion_tokens: int = 60
    ) -> None:
        self.response = response
        self.calls = 0
        self.last_usage = {
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
        }

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        self.calls += 1
        return self.response


class _FailingConfigColl:
    def find_one(self, query: dict[str, Any]) -> None:
        raise RuntimeError("transient mongo read error")


class _LegacyFakeStores:
    def __init__(self, settings: WorkerSettings) -> None:
        self.settings = settings
        self.ai_budget_config = _FailingConfigColl()


class _FlakyTimeoutRedis(FakeRedis):
    def __init__(self, failures: list[Exception]) -> None:
        super().__init__()
        self._failures = list(failures)
        self.xreadgroup_calls = 0

    def xreadgroup(self, group, consumer, streams, count=None, block=None):
        self.xreadgroup_calls += 1
        if self._failures:
            raise self._failures.pop(0)
        return super().xreadgroup(group, consumer, streams, count=count, block=block)


def test_effective_budget_config_defaults_fallback_and_mongo_override() -> None:
    stores = make_fake_stores()
    custom_settings = WorkerSettings(
        _env_file=None,
        AI_DAILY_BUDGET_USD=1.25,
        AI_DAILY_TOKEN_LIMIT=42_000,
    )

    # 1) No ai_budget_config document -> falls back to WorkerSettings
    eff_default = get_effective_budget_config(stores, custom_settings)
    assert eff_default == EffectiveBudgetConfig(
        daily_budget_usd=1.25,
        daily_token_limit=42_000,
        prompt_usd_per_1m=0.27,
        completion_usd_per_1m=1.10,
        usd_to_cny_rate=7.20,
        emergency_stop=False,
        emergency_stop_reason=None,
    )

    # 2) Missing collection -> falls back to WorkerSettings defaults
    assert get_effective_budget_config(object(), custom_settings) == eff_default
    # 3) Mongo read error on ai_budget_config -> Fail-Closed (emergency_stop=True, limits=0)
    eff_error = get_effective_budget_config(_LegacyFakeStores(custom_settings), custom_settings)
    assert eff_error.emergency_stop is True
    assert eff_error.daily_budget_usd == 0.0
    assert eff_error.daily_token_limit == 0
    assert eff_error.emergency_stop_reason == "ai_budget_config_read_error"

    # 3) Global config document present -> takes precedence over WorkerSettings
    stores.ai_budget_config.insert_one(
        {
            "_id": "global",
            "daily_budget_usd": 12.5,
            "daily_token_limit": 5_000_000,
            "prompt_usd_per_1m": 0.50,
            "completion_usd_per_1m": 2.00,
            "usd_to_cny_rate": 7.35,
            "emergency_stop": True,
            "emergency_stop_reason": "夜间维护暂停",
        }
    )
    eff_override = get_effective_budget_config(stores, custom_settings)
    assert eff_override == EffectiveBudgetConfig(
        daily_budget_usd=12.5,
        daily_token_limit=5_000_000,
        prompt_usd_per_1m=0.50,
        completion_usd_per_1m=2.00,
        usd_to_cny_rate=7.35,
        emergency_stop=True,
        emergency_stop_reason="夜间维护暂停",
    )


def test_dynamic_caps_and_custom_pricing_in_record_ai_usage() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(
        _env_file=None,
        AI_DAILY_BUDGET_USD=5.0,
        AI_DAILY_TOKEN_LIMIT=2_000_000,
    )
    stores.settings = settings
    now = datetime(2026, 11, 27, 8, 0, tzinfo=timezone.utc)

    stores.ai_budget_config.insert_one(
        {
            "_id": "global",
            "daily_budget_usd": 10.0,
            "daily_token_limit": 50_000,
            "prompt_usd_per_1m": 2.0,
            "completion_usd_per_1m": 5.0,
            "usd_to_cny_rate": 7.20,
            "emergency_stop": False,
            "emergency_stop_reason": None,
        }
    )

    doc = record_ai_usage(
        stores,
        settings,
        prompt_tokens=1000,
        completion_tokens=500,
        operation="ai_qa",
        now=now,
    )
    # cost = 1000 * 2.0 / 1e6 + 500 * 5.0 / 1e6 = 0.002 + 0.0025 = 0.0045
    assert doc["total_cost_usd"] == pytest.approx(0.0045)
    assert doc["total_tokens"] == 1500
    assert doc["budget_limit_usd"] == 10.0
    assert doc["token_limit"] == 50_000
    assert doc["schema_version"] == "1.0"
    assert doc["circuit_open"] is False

    # Lower cap dynamically -> check_budget_allowed trips circuit_open=True
    stores.ai_budget_config.update_one(
        {"_id": "global"},
        {"$set": {"daily_token_limit": 1000}},
    )
    assert check_budget_allowed(stores, settings, now=now) is False
    tripped = stores.ai_budget_daily.find_one({"day": "2026-11-27"})
    assert tripped is not None
    assert tripped["circuit_open"] is True
    assert tripped["token_limit"] == 1000


def test_emergency_stop_fail_closed_and_clean_resume() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, AI_DAILY_BUDGET_USD=5.0, AI_DAILY_TOKEN_LIMIT=100_000)
    stores.settings = settings
    now = datetime(2026, 11, 27, 9, 0, tzinfo=timezone.utc)

    # Record small usage well under limits
    record_ai_usage(
        stores, settings, prompt_tokens=100, completion_tokens=50, operation="ai_qa", now=now
    )
    assert check_budget_allowed(stores, settings, now=now) is True

    # Enable emergency_stop
    stores.ai_budget_config.update_one(
        {"_id": "global"},
        {"$set": {"emergency_stop": True, "emergency_stop_reason": "人工急停检查"}},
        upsert=True,
    )
    assert check_budget_allowed(stores, settings, now=now) is False

    # Blocking during emergency_stop must increment blocked_count WITHOUT corrupting circuit_open=True
    blocked_doc = record_budget_blocked(stores, settings, now=now)
    assert blocked_doc["blocked_count"] == 1
    assert blocked_doc["circuit_open"] is False

    blocked_doc_2 = BudgetGuard.record_usage(stores, settings, blocked=True, now=now)
    assert blocked_doc_2["blocked_count"] == 2
    assert blocked_doc_2["circuit_open"] is False

    # Resuming emergency_stop immediately restores service without reset-circuit
    stores.ai_budget_config.update_one(
        {"_id": "global"},
        {"$set": {"emergency_stop": False, "emergency_stop_reason": None}},
    )
    assert check_budget_allowed(stores, settings, now=now) is True

    # Also verify fresh day with no prior ai_budget_daily doc stays circuit_open=False when emergency_stop is active
    next_day = datetime(2026, 11, 28, 1, 0, tzinfo=timezone.utc)
    stores.ai_budget_config.update_one({"_id": "global"}, {"$set": {"emergency_stop": True}})
    assert check_budget_allowed(stores, settings, now=next_day) is False
    fresh_blocked = record_budget_blocked(stores, settings, now=next_day)
    assert fresh_blocked["blocked_count"] == 1
    assert fresh_blocked["circuit_open"] is False


def test_operation_normalization_legacy_doc_and_all_four_callers() -> None:
    assert ALLOWED_OPERATIONS == (
        "stage1_screen",
        "stage2_summary",
        "ai_qa",
        "radar_digest",
        "intel_report",
        "other",
    )
    assert normalize_operation(None) == "other"
    assert normalize_operation("") == "other"
    assert normalize_operation("weird.injected.key") == "other"
    assert normalize_operation("  AI_QA ") == "ai_qa"
    assert normalize_operation("stage1_screen") == "stage1_screen"

    stores = make_fake_stores()
    now = datetime(2026, 11, 27, 10, 0, tzinfo=timezone.utc)

    # Legacy ai_budget_daily doc missing `breakdown`
    stores.ai_budget_daily.insert_one(
        {
            "day": "2026-11-27",
            "prompt_tokens": 10,
            "completion_tokens": 5,
            "total_tokens": 15,
            "total_cost_usd": 0.00001,
            "call_count": 1,
            "circuit_open": False,
            "blocked_count": 0,
        }
    )
    doc = record_ai_usage(
        stores,
        prompt_tokens=20,
        completion_tokens=10,
        operation="unknown.op",
        now=now,
    )
    assert doc["breakdown"]["other"]["calls"] == 1
    assert doc["breakdown"]["other"]["total_tokens"] == 30

    # Seed channel, source, articles, clusters, radar for all 4 callers
    stores.channels.insert_one({"channel_key": "ai_tech", "name": "AI科技", "enabled": True})
    stores.raw_articles.insert_many(
        [
            {
                "article_id": "art_s1",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": "https://www.ithome.com/0/900/001.htm",
                "title": "国产大模型发布新版本",
                "content_clean": "国产大模型发布新版本，带来推理速度提升与成本优化。",
                "safety_status": "pending",
                "cluster_id": "evt_s1",
            },
            {
                "article_id": "art_s2",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": "https://www.ithome.com/0/900/002.htm",
                "title": "芯片工艺突破",
                "content_clean": "新一代芯片工艺量产良率提升至行业新高，带动下游算力建设。",
                "safety_status": "passed",
                "cluster_id": "evt_s2",
            },
        ]
    )
    stores.event_clusters.insert_many(
        [
            {
                "cluster_id": "evt_s1",
                "channel_key": "ai_tech",
                "representative_title": "国产大模型发布新版本",
                "article_ids": ["art_s1"],
                "source_ids": ["ithome"],
                "source_names": ["IT之家"],
                "safety_status": "pending",
                "summary_status": "pending",
                "updated_at": now,
            },
            {
                "cluster_id": "evt_s2",
                "channel_key": "ai_tech",
                "representative_title": "芯片工艺突破",
                "article_ids": ["art_s2"],
                "source_ids": ["ithome"],
                "source_names": ["IT之家"],
                "safety_status": "passed",
                "summary_status": "pending",
                "updated_at": now,
            },
        ]
    )
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_s6",
            "user_id": "usr_1",
            "name": "芯片追踪",
            "semantic_query": "芯片工艺突破",
            "enabled": True,
        }
    )

    # 1) Stage-1 screen -> stage1_screen
    s1_llm = _SpyLlm(
        json.dumps(
            {
                "results": [
                    {"cluster_id": "evt_s1", "safety_status": "passed", "channel_key": "ai_tech"}
                ]
            }
        ),
        prompt_tokens=100,
        completion_tokens=40,
    )
    assert screen_clusters(stores, s1_llm, now=now).passed == 1

    # 2) Stage-2 summary -> stage2_summary
    s2_llm = _SpyLlm(
        json.dumps(
            {
                "safety_status": "passed",
                "title": "芯片工艺实现量产突破",
                "summary_lead": "新一代芯片工艺量产良率提升至行业新高，带动下游算力建设。",
                "key_metrics": [
                    {"label": "良率", "value": "新高", "context": "量产", "cite_id": "A1-S1"}
                ],
                "source_mosaic": [
                    {
                        "source_id": "ithome",
                        "source_name": "IT之家",
                        "angle": "量产进展",
                        "cite_id": "A1-S1",
                    }
                ],
                "timeline": [
                    {
                        "ts": "2026-11-27T08:00:00Z",
                        "node_type": "首发",
                        "fact": "量产良率提升。",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        ),
        prompt_tokens=200,
        completion_tokens=80,
    )
    assert summarize_cluster(stores, s2_llm, "evt_s2", now=now).status == "ready"

    # 3) AI Q&A -> ai_qa
    qa_llm = _SpyLlm(
        json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "新一代芯片工艺量产良率提升 [A1-S1]。",
                "key_points": [{"text": "良率提升至行业新高。", "cite_id": "A1-S1"}],
            }
        ),
        prompt_tokens=150,
        completion_tokens=50,
    )
    qa_res = answer_question(
        stores,
        QaRequest(
            user_id="usr_1", scope_type="event", scope_id="evt_s2", question="芯片有何突破？"
        ),
        llm=qa_llm,
        now=now,
    )
    assert qa_res["ok"] is True

    # 4) Radar Digest -> radar_digest
    digest_llm = _SpyLlm(
        json.dumps(
            {
                "contains_investment_advice": False,
                "summary": "芯片工艺突破带动算力建设 [A1-S1]。",
                "key_changes": [
                    {
                        "fact": "量产良率创新高。",
                        "event_id": "evt_s2",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        ),
        prompt_tokens=180,
        completion_tokens=70,
    )
    digest_res = generate_radar_digest(
        stores,
        RadarDigestRequest(user_id="usr_1", radar_id="rad_s6", event_ids=["evt_s2"]),
        llm=digest_llm,
        now=now,
    )
    assert digest_res["ok"] is True

    ledger = stores.ai_budget_daily.find_one({"day": "2026-11-27"})
    assert ledger is not None
    breakdown = ledger["breakdown"]
    assert breakdown["stage1_screen"]["calls"] == 1
    assert breakdown["stage1_screen"]["total_tokens"] == 140
    assert breakdown["stage2_summary"]["calls"] == 1
    assert breakdown["stage2_summary"]["total_tokens"] == 280
    assert breakdown["ai_qa"]["calls"] == 1
    assert breakdown["ai_qa"]["total_tokens"] == 200
    assert breakdown["radar_digest"]["calls"] == 1
    assert breakdown["radar_digest"]["total_tokens"] == 250
    assert breakdown["other"]["calls"] == 1
    assert ledger["call_count"] == 6
    assert ledger["total_tokens"] == 15 + 30 + 140 + 280 + 200 + 250


def test_read_pending_and_new_redis_timeout_and_connection_resilience() -> None:
    stores = make_fake_stores()
    flaky_redis = _FlakyTimeoutRedis(
        [
            redis_exceptions.TimeoutError("sleep/wake read timeout"),
            redis_exceptions.ConnectionError("transient reset"),
        ]
    )
    stores.redis = flaky_redis

    # Direct _read_pending_and_new returns [] instead of crashing
    assert (
        _read_pending_and_new(
            flaky_redis,
            stream="pulse:summary_requests",
            group="cg-worker-synthesis",
            consumer_name="w1",
            count=10,
            block_ms=0,
            min_idle_ms=60_000,
        )
        == []
    )
    assert (
        _read_pending_and_new(
            flaky_redis,
            stream="pulse:summary_requests",
            group="cg-worker-synthesis",
            consumer_name="w1",
            count=10,
            block_ms=0,
            min_idle_ms=60_000,
        )
        == []
    )

    # consume_worker_streams also survives transient TimeoutError & ConnectionError across iterations
    flaky_redis._failures = [
        redis_exceptions.TimeoutError("wake timeout"),
        redis_exceptions.ConnectionError("socket reset"),
    ]
    stats = consume_worker_streams(stores, llm=_SpyLlm("{}"), max_iterations=2, block_ms=0)
    assert stats["summary_requests"].processed == 0
    assert stats["radar_sync"].processed == 0
    assert flaky_redis.xreadgroup_calls >= 4

    # NOGROUP followed by transient ConnectionError during xgroup_create must also return [] cleanly
    class _NoGroupThenConnDropRedis(FakeRedis):
        def xreadgroup(self, group, consumer, streams, count=None, block=None):
            raise RuntimeError("NOGROUP No such key or consumer group")

        def xgroup_create(self, name, groupname, id="0-0", mkstream=False):
            raise redis_exceptions.ConnectionError("connection dropped during xgroup_create")

    assert (
        _read_pending_and_new(
            _NoGroupThenConnDropRedis(),
            stream="pulse:summary_requests",
            group="cg-worker-synthesis",
            consumer_name="w1",
            count=10,
            block_ms=0,
            min_idle_ms=60_000,
        )
        == []
    )


def test_emergency_stop_blocks_qa_and_digest_even_after_circuit_reset_with_zero_tokens() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 27, 11, 0, tzinfo=timezone.utc)

    stores.channels.insert_one({"channel_key": "ai_tech", "name": "AI科技", "enabled": True})
    stores.raw_articles.insert_one(
        {
            "article_id": "art_es_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/0/900/999.htm",
            "title": "算力集群上线测试",
            "content_clean": "新一代算力集群正式投入测试运行。",
            "safety_status": "passed",
            "cluster_id": "evt_es_1",
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_es_1",
            "channel_key": "ai_tech",
            "representative_title": "算力集群上线测试",
            "article_ids": ["art_es_1"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "passed",
            "summary_status": "ready",
            "updated_at": now,
        }
    )
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_es_1",
            "user_id": "usr_1",
            "name": "算力追踪",
            "semantic_query": "算力集群",
            "enabled": True,
        }
    )
    # Simulate active manual emergency_stop + circuit_open explicitly reset to False (e.g. via reset-circuit)
    stores.ai_budget_config.insert_one(
        {
            "_id": "global",
            "daily_budget_usd": 10.0,
            "daily_token_limit": 2_000_000,
            "prompt_usd_per_1m": 0.27,
            "completion_usd_per_1m": 1.10,
            "usd_to_cny_rate": 7.20,
            "emergency_stop": True,
            "emergency_stop_reason": "紧急止损",
        }
    )
    stores.ai_budget_daily.insert_one(
        {
            "day": "2026-11-27",
            "prompt_tokens": 0,
            "completion_tokens": 0,
            "total_tokens": 0,
            "total_cost_usd": 0.0,
            "budget_limit_usd": 10.0,
            "token_limit": 2_000_000,
            "circuit_open": False,
            "blocked_count": 0,
            "call_count": 0,
        }
    )

    spy_llm = _SpyLlm("{}")
    qa_res = answer_question(
        stores,
        QaRequest(user_id="usr_1", scope_type="event", scope_id="evt_es_1", question="进展如何？"),
        llm=spy_llm,
        now=now,
    )
    digest_res = generate_radar_digest(
        stores,
        RadarDigestRequest(user_id="usr_1", radar_id="rad_es_1", event_ids=["evt_es_1"]),
        llm=spy_llm,
        now=now,
    )

    assert qa_res["ok"] is False
    assert qa_res["error_code"] == "AI_BUDGET_EXCEEDED"
    assert digest_res["ok"] is False
    assert digest_res["error_code"] == "AI_BUDGET_EXCEEDED"
    assert spy_llm.calls == 0

    ledger = stores.ai_budget_daily.find_one({"day": "2026-11-27"})
    assert ledger is not None
    assert ledger["total_tokens"] == 0
    assert ledger["total_cost_usd"] == 0.0
    assert ledger["circuit_open"] is False
    assert ledger["blocked_count"] == 2

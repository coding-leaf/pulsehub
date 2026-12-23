"""Offline unit tests for Slice 4 ops commands, single-source crawl, and scheduler CLI."""

from __future__ import annotations

import json
import os
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import pytest

from fakes import make_fake_stores
from pulsehub_worker.bus.streams import (
    CONSUMER_GROUP_OPS,
    STREAM_DLQ,
    STREAM_OPS_COMMANDS,
    STREAM_RADAR_SYNC,
    STREAM_SUMMARY_COMPLETED,
    STREAM_SUMMARY_REQUESTS,
    StreamEnvelope,
    consume_ops_commands,
    consume_worker_streams,
    publish_event,
)
from pulsehub_worker.cli import main
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, RawCandidate, SourceConfig
from pulsehub_worker.pipeline.ops_handler import handle_ops_command
from pulsehub_worker.pipeline.runner import run_once, run_pipeline_once
from pulsehub_worker.pipeline.trends import TREND_CACHE_KEY_PREFIX

FIXTURES_DIR = Path(__file__).resolve().parents[3] / "contracts" / "fixtures"


class _OkSummaryLlm:
    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        return json.dumps(
            {
                "safety_status": "passed",
                "title": "三流并发消费测试综述",
                "summary_lead": "验证 summary_requests 与 ops_commands 并发消费。",
                "key_metrics": [],
                "source_mosaic": [],
                "timeline": [
                    {
                        "ts": "2026-11-25T15:30:00Z",
                        "node_type": "首发",
                        "fact": "来自 IT之家的测试句。",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        )


def test_ops_command_fixture_roundtrip_contract() -> None:
    raw = json.loads((FIXTURES_DIR / "stream_ops_command.json").read_text(encoding="utf-8"))
    env = StreamEnvelope.from_redis_fields(raw)
    assert env.schema_version == "1.0"
    assert env.event_type == "crawl.trigger"
    assert env.trace_id == "tr_ops_cmd_001"
    assert env.producer == "api-java"

    payload = env.payload_dict()
    assert payload["command_id"] == "cmd_01j9xops001"
    assert payload["source_id"] == "ithome"
    assert payload["days"] == 7
    assert payload["operator_id"] == "usr_admin_01"

    redis_fields = env.to_redis_fields()
    assert StreamEnvelope.from_redis_fields(redis_fields).payload_dict() == json.loads(
        raw["payload"]
    )


def test_runner_only_source_id_fetches_single_source_and_writes_audit() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings(_env_file=None)
    fetched_sources: list[str] = []

    def _fake_fetcher(cfg: SourceConfig, proxy_url: str | None = None) -> FetchResult:
        fetched_sources.append(cfg.source_id)
        return FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=[
                RawCandidate(
                    source_id=cfg.source_id,
                    source_name=cfg.name,
                    url=f"https://example.com/{cfg.source_id}/1",
                    title=f"{cfg.name} 单源定向抓取测试新闻",
                    summary="用于验证定向单源抓取与流水线审计记录写入。",
                    channel_key=cfg.default_channel_key,
                )
            ],
        )

    report = run_pipeline_once(
        stores,
        settings,
        trigger="manual",
        trace_id="tr_single_ithome",
        only_source_id="ithome",
        fetcher=_fake_fetcher,
    )
    assert fetched_sources == ["ithome"]
    assert report.trigger == "manual"
    assert report.trace_id == "tr_single_ithome"
    assert report.status == "succeeded"
    assert len(report.sources_stats) == 1
    assert report.sources_stats[0].source_id == "ithome"
    assert report.articles_fetched == 1
    assert report.articles_new == 1
    assert len(stores.pipeline_runs.docs) == 1
    assert stores.pipeline_runs.docs[0]["trace_id"] == "tr_single_ithome"
    assert stores.redis.get(f"{TREND_CACHE_KEY_PREFIX}all") is not None

    # Full run_once without only_source_id still runs all seeded sources
    fetched_sources.clear()
    full_report = run_once(stores, settings, trigger="cli", fetcher=_fake_fetcher)
    assert len(fetched_sources) > 1
    assert len(full_report.sources_stats) == len(fetched_sources)

    # Non-existent only_source_id fails cleanly and records error_summary
    missing_report = run_pipeline_once(
        stores,
        settings,
        trigger="manual",
        trace_id="tr_missing_src",
        only_source_id="nonexistent_source",
        fetcher=_fake_fetcher,
    )
    assert missing_report.status == "failed"
    assert "nonexistent_source" in missing_report.error_summary


def test_handle_ops_command_crawl_reset_trends_and_unknown(caplog) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings(_env_file=None)

    # 1) crawl.trigger (full + single source)
    calls: list[dict[str, Any]] = []

    def _fake_run(s, st, *, trigger="cli", trace_id=None, only_source_id=None, **kwargs):
        calls.append({"trigger": trigger, "trace_id": trace_id, "only_source_id": only_source_id})
        return type("FakeReport", (), {"run_id": f"run_{len(calls)}", "status": "succeeded"})()

    import pulsehub_worker.pipeline.ops_handler as ops_mod

    orig_run = ops_mod.run_pipeline_once
    ops_mod.run_pipeline_once = _fake_run
    try:
        full_env = StreamEnvelope.create(
            "crawl.trigger",
            {"command_id": "cmd_full", "source_id": None, "operator_id": "usr_admin"},
            producer="api-java",
            trace_id="tr_crawl_full",
            schema_version="1.0",
        )
        res_full = handle_ops_command(stores, settings, full_env)
        assert res_full["handled"] is True
        assert res_full["only_source_id"] is None

        raw_fixture = json.loads(
            (FIXTURES_DIR / "stream_ops_command.json").read_text(encoding="utf-8")
        )
        single_env = StreamEnvelope.from_redis_fields(raw_fixture)
        res_single = handle_ops_command(stores, settings, single_env)
        assert res_single["handled"] is True
        assert res_single["only_source_id"] == "ithome"
    finally:
        ops_mod.run_pipeline_once = orig_run

    assert calls == [
        {"trigger": "manual", "trace_id": "tr_crawl_full", "only_source_id": None},
        {"trigger": "manual", "trace_id": "tr_ops_cmd_001", "only_source_id": "ithome"},
    ]

    # 2) source.reset_circuit (idempotent)
    stores.sources.update_one(
        {"source_id": "36kr"},
        {
            "$set": {
                "circuit_state": "open",
                "failure_count": 3,
                "circuit_open_until": datetime.now(timezone.utc) + timedelta(minutes=25),
                "last_error": "upstream 503",
            }
        },
    )
    reset_env = StreamEnvelope.create(
        "source.reset_circuit",
        {"command_id": "cmd_reset_1", "source_id": "36kr", "operator_id": "usr_admin"},
        producer="api-java",
        trace_id="tr_reset_36kr",
        schema_version="1.0",
    )
    res_reset_1 = handle_ops_command(stores, settings, reset_env)
    res_reset_2 = handle_ops_command(stores, settings, reset_env)
    assert res_reset_1["handled"] is True
    assert res_reset_2["handled"] is True
    src_36kr = stores.sources.find_one({"source_id": "36kr"})
    assert src_36kr is not None
    assert src_36kr["circuit_state"] == "closed"
    assert src_36kr["failure_count"] == 0
    assert src_36kr["circuit_open_until"] is None
    assert src_36kr["last_error"] is None

    # 3) trends.refresh
    now = datetime.now(timezone.utc)
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_trend_ops",
            "channel_key": "ai_tech",
            "representative_title": "开源大模型推理加速框架更新",
            "article_count": 4,
            "distinct_sources": 2,
            "heat_score": 78.0,
            "safety_status": "passed",
            "last_active_at": now - timedelta(hours=1),
        }
    )
    trends_env = StreamEnvelope.create(
        "trends.refresh",
        {"command_id": "cmd_trends_1", "days": 14, "operator_id": "usr_admin"},
        producer="api-java",
        trace_id="tr_trends_1",
        schema_version="1.0",
    )
    res_trends = handle_ops_command(stores, settings, trends_env)
    assert res_trends["handled"] is True
    assert res_trends["days"] == 14
    cached_all = json.loads(stores.redis.get(f"{TREND_CACHE_KEY_PREFIX}all"))
    assert cached_all["days"] == 14
    assert cached_all["total_passed_events"] == 1

    # 4) Unknown event_type -> logs warning, returns gracefully, no exception
    unknown_env = StreamEnvelope.create(
        "ops.unknown_future",
        {"foo": "bar"},
        producer="api-java",
        trace_id="tr_unknown_1",
        schema_version="1.0",
    )
    with caplog.at_level("WARNING"):
        res_unknown = handle_ops_command(stores, settings, unknown_env)
    assert res_unknown["handled"] is False
    assert res_unknown["ignored"] is True
    assert "ops.unknown_future" in caplog.text


def test_consume_ops_commands_acks_unknown_and_dlqs_malformed() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None)

    unknown_env = StreamEnvelope.create(
        "ops.future_noop",
        {"command_id": "cmd_noop"},
        producer="api-java",
        schema_version="1.0",
    )
    publish_event(stores.redis, STREAM_OPS_COMMANDS, unknown_env)
    stats_ok = consume_ops_commands(stores, settings, max_iterations=1, block_ms=0)
    assert stats_ok.acked == 1
    assert stats_ok.dlq_routed == 0
    assert len(stores.redis.streams.get(STREAM_DLQ, [])) == 0
    assert (STREAM_OPS_COMMANDS, CONSUMER_GROUP_OPS) in stores.redis.groups

    # Poison pill malformed JSON payload -> DLQ after 3 attempts
    stores.redis.xadd(
        STREAM_OPS_COMMANDS,
        {
            "event_id": "evt_ops_poison",
            "event_type": "crawl.trigger",
            "schema_version": "1.0",
            "occurred_at": "2026-11-25T15:30:00Z",
            "trace_id": "tr_ops_poison",
            "producer": "api-java",
            "payload": "{bad-json",
        },
    )
    stats_dlq = consume_ops_commands(stores, settings, max_iterations=3, block_ms=0)
    assert stats_dlq.retried == 2
    assert stats_dlq.dlq_routed == 1
    assert len(stores.redis.streams.get(STREAM_DLQ, [])) == 1


def test_cli_consume_once_polls_all_three_streams(monkeypatch, capsys) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 15, 0, 0, tzinfo=timezone.utc)

    # Seed summary request target
    stores.raw_articles.update_one(
        {"article_id": "art_three_1"},
        {
            "$setOnInsert": {
                "article_id": "art_three_1",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": "https://www.ithome.com/0/800/002.htm",
                "title": "三流消费测试文章",
                "content_clean": "来自 IT之家的测试句内容足够长。",
                "content_len": 16,
                "safety_status": "passed",
                "cluster_id": "evt_three_1",
                "qdrant_point_id": 901,
            }
        },
        upsert=True,
    )
    stores.event_clusters.update_one(
        {"cluster_id": "evt_three_1"},
        {
            "$setOnInsert": {
                "cluster_id": "evt_three_1",
                "channel_key": "ai_tech",
                "representative_title": "三流消费测试事件",
                "article_ids": ["art_three_1"],
                "source_ids": ["ithome"],
                "source_names": ["IT之家"],
                "safety_status": "passed",
                "summary_status": "pending",
                "first_seen_at": now,
                "updated_at": now,
            }
        },
        upsert=True,
    )
    stores.sources.update_one(
        {"source_id": "ithome"},
        {"$set": {"circuit_state": "open", "failure_count": 3, "last_error": "boom"}},
    )

    publish_event(
        stores.redis,
        STREAM_SUMMARY_REQUESTS,
        StreamEnvelope.create(
            "summary.requested",
            {"cluster_id": "evt_three_1", "channel_key": "ai_tech"},
            producer="api-java",
        ),
    )
    publish_event(
        stores.redis,
        STREAM_RADAR_SYNC,
        StreamEnvelope.create(
            "radar.upserted",
            {
                "radar_id": "rad_three_1",
                "user_id": "usr_1",
                "name": "AI Radar",
                "semantic_query": "大模型",
                "keywords": ["大模型"],
                "entities": [],
                "channel_keys": ["ai_tech"],
                "min_match_score": 0.6,
                "enabled": True,
            },
            producer="api-java",
        ),
    )
    publish_event(
        stores.redis,
        STREAM_OPS_COMMANDS,
        StreamEnvelope.create(
            "source.reset_circuit",
            {"command_id": "cmd_three_reset", "source_id": "ithome", "operator_id": "usr_admin"},
            producer="api-java",
            schema_version="1.0",
        ),
    )

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )
    monkeypatch.setattr(
        "pulsehub_worker.ai.safety.DeepSeekLlmClient",
        lambda _settings: _OkSummaryLlm(),
    )

    # Backward-compatible call without ops_handler polls summary_requests and radar_sync only
    # (long-running report_requests is isolated in consume_report_requests_forever)
    res_two = consume_worker_streams(stores, _OkSummaryLlm(), max_iterations=1, block_ms=0)
    assert set(res_two.keys()) == {"summary_requests", "radar_sync"}
    assert res_two["summary_requests"].acked == 1
    assert res_two["radar_sync"].acked == 1
    assert len(stores.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])) == 1

    # Re-publish summary & radar + test CLI consume --once across isolated workers
    publish_event(
        stores.redis,
        STREAM_RADAR_SYNC,
        StreamEnvelope.create(
            "radar.deleted",
            {"radar_id": "rad_three_1", "user_id": "usr_1"},
            producer="api-java",
        ),
    )
    exit_code = main(["consume", "--once", "--consumer", "worker-test"])
    assert exit_code == 0
    out = json.loads(capsys.readouterr().out)
    assert set(out.keys()) == {"summary_requests", "radar_sync", "ops_commands"}
    assert out["radar_sync"]["acked"] == 1
    assert out["ops_commands"]["acked"] == 1
    ithome = stores.sources.find_one({"source_id": "ithome"})
    assert ithome is not None
    assert ithome["circuit_state"] == "closed"
    assert ithome["failure_count"] == 0


def test_cli_run_scheduler_seeds_once_isolates_errors_and_respects_max_runs(
    monkeypatch,
    capsys,
) -> None:
    stores = make_fake_stores()
    seed_calls = 0
    orig_seed = stores.ensure_indexes_and_seeds

    def _counting_seed() -> dict[str, Any]:
        nonlocal seed_calls
        seed_calls += 1
        return orig_seed()

    stores.ensure_indexes_and_seeds = _counting_seed

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )

    run_calls: list[str] = []

    def _flaky_run_once(s, st, *, trigger="cli", **kwargs):
        run_calls.append(trigger)
        if len(run_calls) == 1:
            raise RuntimeError("transient round 1 failure")
        return type(
            "FakeReport",
            (),
            {
                "run_id": f"run_sched_{len(run_calls)}",
                "status": "succeeded",
                "articles_fetched": 0,
                "articles_new": 0,
            },
        )()

    monkeypatch.setattr("pulsehub_worker.pipeline.runner.run_pipeline_once", _flaky_run_once)

    exit_code = main(["run-scheduler", "--max-runs", "1", "--interval", "0"])
    assert exit_code == 0
    out1 = json.loads(capsys.readouterr().out)
    assert seed_calls == 1
    assert run_calls == ["scheduled"]
    assert out1["runs"] == 1
    assert out1["failures"] == 1

    # Second invocation with max_runs=2 succeeds on round 2 even though round 1 raises
    run_calls.clear()
    seed_calls = 0
    exit_code2 = main(["run-scheduler", "--max-runs", "2", "--interval", "0"])
    assert exit_code2 == 0
    out2 = json.loads(capsys.readouterr().out)
    assert seed_calls == 1
    assert run_calls == ["scheduled", "scheduled"]
    assert out2["runs"] == 2
    assert out2["failures"] == 1


def test_slice4_modules_import_without_circular_dependency() -> None:
    src_dir = str(Path(__file__).resolve().parents[1] / "src")
    env = {**os.environ, "PYTHONPATH": src_dir}
    for target in (
        "pulsehub_worker.pipeline.ops_handler",
        "pulsehub_worker.bus.streams",
        "pulsehub_worker.pipeline.runner",
        "pulsehub_worker.cli",
    ):
        proc = subprocess.run(
            [sys.executable, "-c", f"import {target}"],
            capture_output=True,
            text=True,
            env=env,
            check=False,
        )
        assert proc.returncode == 0, f"Failed importing {target}: {proc.stderr}"


def test_content_block_sync_idempotently_blocks_mongo_and_qdrant() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings(_env_file=None)
    now = datetime(2026, 12, 22, 12, 0, 0, tzinfo=timezone.utc)

    cluster_id = "evt_block_sync_01"
    stores.event_clusters.insert_one(
        {
            "cluster_id": cluster_id,
            "channel_key": "ai_tech",
            "representative_title": "待下架合规事件",
            "article_ids": ["art_blk_1", "art_blk_2"],
            "safety_status": "passed",
            "summary_status": "ready",
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": cluster_id,
            "cluster_id": cluster_id,
            "channel_key": "ai_tech",
            "safety_status": "passed",
            "summary_status": "ready",
            "updated_at": now,
        }
    )
    for aid, pid in (("art_blk_1", 7001), ("art_blk_2", 7002)):
        stores.raw_articles.insert_one(
            {
                "article_id": aid,
                "cluster_id": cluster_id,
                "channel_key": "ai_tech",
                "safety_status": "passed",
                "qdrant_point_id": pid,
            }
        )
        stores.qdrant.upsert(
            stores.qdrant_collection,
            [
                {
                    "id": pid,
                    "vector": [1.0, 0.0],
                    "payload": {
                        "article_id": aid,
                        "cluster_id": cluster_id,
                        "channel_key": "ai_tech",
                        "safety_status": "passed",
                    },
                }
            ],
        )

    assert len(stores.qdrant_store.search_passed_articles([1.0, 0.0], limit=10)) == 2

    env = StreamEnvelope.create(
        "content.block_sync",
        {
            "command_id": "cmd_blk_001",
            "cluster_id": cluster_id,
            "reason": "policy_restricted",
            "operator_id": "usr_admin_01",
        },
        producer="api-java",
        trace_id="tr_blk_001",
        schema_version="1.0",
    )

    first = handle_ops_command(stores, settings, env)
    second = handle_ops_command(stores, settings, env)

    expected = {
        "handled": True,
        "event_type": "content.block_sync",
        "command_id": "cmd_blk_001",
        "cluster_id": cluster_id,
        "reason": "policy_restricted",
        "safety_status": "blocked",
    }
    assert first == expected
    assert second == expected

    cluster_doc = stores.event_clusters.find_one({"cluster_id": cluster_id})
    assert cluster_doc is not None
    assert cluster_doc["safety_status"] == "blocked"
    assert cluster_doc["summary_status"] == "blocked"
    assert cluster_doc["safety_reason"] == "policy_restricted"

    event_doc = stores.events.find_one({"cluster_id": cluster_id})
    assert event_doc is not None
    assert event_doc["safety_status"] == "blocked"

    for aid, pid in (("art_blk_1", 7001), ("art_blk_2", 7002)):
        art_doc = stores.raw_articles.find_one({"article_id": aid})
        assert art_doc is not None
        assert art_doc["safety_status"] == "blocked"
        assert art_doc["safety_reason"] == "policy_restricted"
        q_point = stores.qdrant.points[stores.qdrant_collection][pid]
        assert q_point["payload"]["safety_status"] == "blocked"

    assert stores.qdrant_store.search_passed_articles([1.0, 0.0], limit=10) == []


def test_content_block_sync_defaults_blank_reason_and_rejects_empty_cluster_id(
    monkeypatch,
) -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None)

    sink_calls: list[tuple[str, str]] = []
    import pulsehub_worker.pipeline.ops_handler as ops_mod

    orig_sink = ops_mod.apply_blocked_sink

    def _spy_sink(s: Any, cid: str, reason: str, **kwargs: Any) -> None:
        sink_calls.append((cid, reason))
        orig_sink(s, cid, reason, **kwargs)

    monkeypatch.setattr(ops_mod, "apply_blocked_sink", _spy_sink)

    # Blank / missing reason defaults to "manual_block"
    for idx, raw_reason in enumerate(("", "   ", None)):
        payload: dict[str, Any] = {
            "command_id": f"cmd_default_{idx}",
            "cluster_id": f"evt_default_{idx}",
            "operator_id": "usr_admin",
        }
        if raw_reason is not None:
            payload["reason"] = raw_reason
        env = StreamEnvelope.create(
            "content.block_sync",
            payload,
            producer="api-java",
            schema_version="1.0",
        )
        res = handle_ops_command(stores, settings, env)
        assert res["handled"] is True
        assert res["reason"] == "manual_block"
        assert res["safety_status"] == "blocked"

    assert sink_calls == [
        ("evt_default_0", "manual_block"),
        ("evt_default_1", "manual_block"),
        ("evt_default_2", "manual_block"),
    ]

    # Empty / missing / whitespace cluster_id raises ValueError
    for bad_cluster_id in ("", "   ", None):
        bad_payload: dict[str, Any] = {
            "command_id": "cmd_bad_cid",
            "reason": "manual_block",
            "operator_id": "usr_admin",
        }
        if bad_cluster_id is not None:
            bad_payload["cluster_id"] = bad_cluster_id
        bad_env = StreamEnvelope.create(
            "content.block_sync",
            bad_payload,
            producer="api-java",
            schema_version="1.0",
        )
        with pytest.raises(ValueError, match="cluster_id"):
            handle_ops_command(stores, settings, bad_env)


def test_consume_ops_commands_acks_content_block_sync_stream_message() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    settings = WorkerSettings(_env_file=None)

    stores.raw_articles.insert_one(
        {
            "article_id": "art_stream_blk",
            "cluster_id": "evt_stream_blk",
            "safety_status": "passed",
            "qdrant_point_id": 8801,
        }
    )
    stores.qdrant.upsert(
        stores.qdrant_collection,
        [
            {
                "id": 8801,
                "vector": [0.5, 0.5],
                "payload": {"cluster_id": "evt_stream_blk", "safety_status": "passed"},
            }
        ],
    )

    publish_event(
        stores.redis,
        STREAM_OPS_COMMANDS,
        StreamEnvelope.create(
            "content.block_sync",
            {
                "command_id": "cmd_stream_blk",
                "cluster_id": "evt_stream_blk",
                "reason": "  ",
                "operator_id": "usr_admin",
            },
            producer="api-java",
            schema_version="1.0",
        ),
    )

    stats = consume_ops_commands(stores, settings, max_iterations=1, block_ms=0)
    assert stats.acked == 1
    assert stats.dlq_routed == 0
    assert (
        stores.qdrant.points[stores.qdrant_collection][8801]["payload"]["safety_status"]
        == "blocked"
    )
    art = stores.raw_articles.find_one({"article_id": "art_stream_blk"})
    assert art is not None
    assert art["safety_reason"] == "manual_block"

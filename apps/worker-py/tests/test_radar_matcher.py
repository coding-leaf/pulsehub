"""Offline unit & contract tests for Slice 2 radar sync, hybrid matching, DLQ, and CLI."""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Sequence

from fakes import make_fake_stores
from pulsehub_worker.bus.streams import (
    CONSUMER_GROUP_RADARS,
    STREAM_DLQ,
    STREAM_RADAR_MATCHES,
    STREAM_RADAR_SYNC,
    STREAM_SUMMARY_REQUESTS,
    StreamEnvelope,
    consume_radar_sync,
    publish_event,
)
from pulsehub_worker.cli import main as cli_main
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import FetchResult, RawCandidate
from pulsehub_worker.pipeline.radar_matcher import (
    compute_hybrid_score,
    match_event_against_radars,
    radar_point_id,
    sync_radar_rule,
)
from pulsehub_worker.pipeline.runner import run_once

FIXTURES_DIR = Path(__file__).resolve().parents[3] / "contracts" / "fixtures"


class _DeterministicEmbedder:
    """Offline embedder returning orthogonal unit vectors by topic keyword."""

    def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
        vectors: list[list[float]] = []
        for text in texts:
            vec = [0.0] * 1024
            low = text.lower()
            if any(tok in low for tok in ("核电", "中广核", "c919", "商飞", "nuclear", "aviation")):
                vec[0] = 0.8
                vec[1] = 0.6
            elif any(tok in low for tok in ("ai", "大模型", "chip", "gpu", "算力")):
                vec[2] = 1.0
            else:
                vec[3] = 1.0
            vectors.append(vec)
        return vectors


class _FailingEmbedder:
    def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
        raise RuntimeError("siliconflow timeout")


def _seed_safe_event(
    stores,
    *,
    cluster_id: str,
    title: str,
    summary_lead: str,
    channel_key: str = "business_industry",
    safety_status: str = "passed",
    summary_status: str = "ready",
    heat_score: float = 80.0,
    updated_at: datetime | None = None,
    centroid_vector: list[float] | None = None,
) -> None:
    ts = updated_at or datetime.now(timezone.utc)
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id},
        {
            "$set": {
                "cluster_id": cluster_id,
                "channel_key": channel_key,
                "representative_title": title,
                "safety_status": safety_status,
                "summary_status": summary_status,
                "heat_score": heat_score,
                "centroid_vector": centroid_vector or [],
                "last_active_at": ts,
                "updated_at": ts,
            }
        },
        upsert=True,
    )
    stores.events.update_one(
        {"event_id": cluster_id},
        {
            "$set": {
                "event_id": cluster_id,
                "cluster_id": cluster_id,
                "channel_key": channel_key,
                "title": title,
                "summary_lead": summary_lead,
                "safety_status": safety_status,
                "summary_status": summary_status,
                "heat_score": heat_score,
                "published_at": ts,
                "updated_at": ts,
            }
        },
        upsert=True,
    )


def test_slice2_stream_fixtures_and_schema_versions() -> None:
    sync_raw = json.loads((FIXTURES_DIR / "stream_radar_sync.json").read_text(encoding="utf-8"))
    sync_env = StreamEnvelope.from_redis_fields(sync_raw)
    assert sync_env.schema_version == "0.3"
    assert sync_env.event_type == "radar.upserted"
    sync_payload = sync_env.payload_dict()
    assert sync_payload["radar_id"] == "rad_01j9xradar01"
    assert sync_payload["keywords"] == ["核电", "C919"]

    match_raw = json.loads((FIXTURES_DIR / "stream_radar_match.json").read_text(encoding="utf-8"))
    match_env = StreamEnvelope.from_redis_fields(match_raw)
    assert match_env.schema_version == "0.3"
    assert match_env.event_type == "radar.matched"
    match_payload = match_env.payload_dict()
    assert (
        match_payload["idempotency_key"]
        == f"rm:{match_payload['user_id']}:{match_payload['radar_id']}:{match_payload['event_id']}"
    )

    default_env = StreamEnvelope.create("radar.matched", {"ok": True})
    assert default_env.schema_version == "0.3"
    v02_env = StreamEnvelope.create("summary.requested", {"cluster_id": "evt_1"}, schema_version="0.2")
    assert v02_env.schema_version == "0.2"


def test_compute_hybrid_score_gates_and_fusion() -> None:
    radar = {
        "radar_id": "rad_1",
        "user_id": "usr_1",
        "keywords": ["C919", "c919", "核电"],
        "entities": ["中广核"],
        "channel_keys": ["business_industry"],
        "min_match_score": 0.62,
        "enabled": True,
    }

    # Fail-Closed: blocked or pending events NEVER match even with high semantic score & exact terms.
    for bad_status in ("blocked", "pending", None):
        bad_res = compute_hybrid_score(
            radar,
            {
                "channel_key": "business_industry",
                "title": "C919 核电 中广核",
                "summary_lead": "测试",
                "safety_status": bad_status,
            },
            semantic_score=0.99,
        )
        assert bad_res.matched is False
        assert bad_res.score == 0.0

    # Channel filter gate
    wrong_channel = compute_hybrid_score(
        radar,
        {
            "channel_key": "ai_tech",
            "title": "C919 核电 中广核",
            "summary_lead": "测试",
            "safety_status": "passed",
        },
        semantic_score=0.95,
    )
    assert wrong_channel.matched is False

    # Case-insensitive dedup + hybrid boost (2 terms -> lex=0.85, sem=0.75 -> 0.905)
    hit = compute_hybrid_score(
        radar,
        {
            "channel_key": "business_industry",
            "title": "国产 c919 客机新交付",
            "summary_lead": "中广核同期推进项目建设",
            "safety_status": "passed",
        },
        semantic_score=0.75,
    )
    assert hit.matched is True
    assert hit.matched_terms == ["C919", "中广核"]
    assert hit.lexical_score == 0.85
    assert hit.score == 0.905

    # Pure cross-language semantic match with 0 lexical terms
    semantic_only = compute_hybrid_score(
        radar,
        {
            "channel_key": "business_industry",
            "title": "Commercial jetliner and nuclear power milestone",
            "summary_lead": "New clean energy reactors entered service.",
            "safety_status": "passed",
        },
        semantic_score=0.72,
    )
    assert semantic_only.matched is True
    assert semantic_only.matched_terms == []
    assert semantic_only.score == 0.72


def test_sync_radar_rule_upsert_backfill_top5_disable_and_delete() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime.now(timezone.utc)

    # 7 recent safe ready events + 1 blocked + 1 pending + 1 expired (>72h)
    for i in range(7):
        _seed_safe_event(
            stores,
            cluster_id=f"evt_safe_{i}",
            title=f"中广核核电新进展 {i}",
            summary_lead="C919 协同工业制造动态",
            channel_key="business_industry",
            heat_score=50.0 + i,
            updated_at=now - timedelta(hours=i + 1),
        )
    _seed_safe_event(
        stores,
        cluster_id="evt_blocked_1",
        title="核电 C919 中广核",
        summary_lead="blocked event",
        safety_status="blocked",
        updated_at=now - timedelta(hours=1),
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_pending_1",
        title="核电 C919 中广核",
        summary_lead="pending event",
        safety_status="pending",
        summary_status="pending",
        updated_at=now - timedelta(hours=1),
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_expired_1",
        title="核电 C919 中广核",
        summary_lead="old event",
        updated_at=now - timedelta(hours=80),
    )

    sync_raw = json.loads((FIXTURES_DIR / "stream_radar_sync.json").read_text(encoding="utf-8"))
    radar_payload = dict(sync_raw["payload"])
    stores.radar_rules.update_one(
        {"radar_id": radar_payload["radar_id"]},
        {"$set": radar_payload},
        upsert=True,
    )

    outcome = sync_radar_rule(
        stores,
        StreamEnvelope.from_redis_fields(sync_raw),
        embedder=_DeterministicEmbedder(),
    )
    expected_pid = radar_point_id(radar_payload["radar_id"])
    assert outcome.action == "upserted"
    assert outcome.point_id == expected_pid
    assert outcome.matches_published == 5

    # Qdrant point + Mongo qdrant_point_id updated
    assert expected_pid in stores.qdrant.points["radars_vec"]
    db_radar = stores.radar_rules.find_one({"radar_id": radar_payload["radar_id"]})
    assert db_radar is not None
    assert db_radar["qdrant_point_id"] == expected_pid

    # Top 5 backfill published, never blocked/pending/expired
    published = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(published) == 5
    matched_event_ids = set()
    for _eid, fields in published:
        env = StreamEnvelope.from_redis_fields(fields)
        assert env.event_type == "radar.matched"
        assert env.schema_version == "0.3"
        p = env.payload_dict()
        matched_event_ids.add(p["event_id"])
        assert p["idempotency_key"] == f"rm:{p['user_id']}:{p['radar_id']}:{p['event_id']}"
    assert "evt_blocked_1" not in matched_event_ids
    assert "evt_pending_1" not in matched_event_ids
    assert "evt_expired_1" not in matched_event_ids

    # Disable radar -> deletes vector and clears qdrant_point_id
    disabled_payload = {**radar_payload, "enabled": False}
    stores.radar_rules.update_one(
        {"radar_id": radar_payload["radar_id"]},
        {"$set": {"enabled": False}},
    )
    disabled_env = StreamEnvelope.create("radar.upserted", disabled_payload, producer="api-java")
    disabled_outcome = sync_radar_rule(stores, disabled_env, embedder=_DeterministicEmbedder())
    assert disabled_outcome.action == "disabled_deleted"
    assert expected_pid not in stores.qdrant.points["radars_vec"]
    assert stores.radar_rules.find_one({"radar_id": radar_payload["radar_id"]})["qdrant_point_id"] is None

    # Re-upsert and then radar.deleted
    stores.radar_rules.update_one(
        {"radar_id": radar_payload["radar_id"]},
        {"$set": {"enabled": True}},
    )
    sync_radar_rule(stores, StreamEnvelope.from_redis_fields(sync_raw), embedder=_DeterministicEmbedder())
    assert expected_pid in stores.qdrant.points["radars_vec"]

    del_env = StreamEnvelope.create("radar.deleted", {"radar_id": radar_payload["radar_id"]}, producer="api-java")
    del_outcome = sync_radar_rule(stores, del_env)
    assert del_outcome.action == "deleted"
    assert expected_pid not in stores.qdrant.points["radars_vec"]


def test_match_event_against_radars_graceful_degradation_and_fail_closed() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    stores.radar_rules.update_one(
        {"radar_id": "rad_lex_1"},
        {
            "$set": {
                "radar_id": "rad_lex_1",
                "user_id": "usr_lex",
                "name": "国产客机动态",
                "semantic_query": "商业客机交付",
                "keywords": ["C919"],
                "entities": ["中国商飞"],
                "channel_keys": [],
                "min_match_score": 0.62,
                "enabled": True,
            }
        },
        upsert=True,
    )
    stores.radar_rules.update_one(
        {"radar_id": "rad_disabled"},
        {
            "$set": {
                "radar_id": "rad_disabled",
                "user_id": "usr_lex",
                "name": "已停用雷达",
                "keywords": ["C919"],
                "entities": [],
                "channel_keys": [],
                "min_match_score": 0.62,
                "enabled": False,
            }
        },
        upsert=True,
    )

    _seed_safe_event(
        stores,
        cluster_id="evt_lex_ok",
        title="中国商飞交付新一批 C919 客机",
        summary_lead="航线运营平稳推进。",
        channel_key="ai_tech",
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_lex_blocked",
        title="中国商飞 C919 被拦截事件",
        summary_lead="不应匹配。",
        safety_status="blocked",
    )

    # Blocked event returns skipped_safety=True and publishes nothing
    blocked_report = match_event_against_radars(
        stores, "evt_lex_blocked", embedder=_FailingEmbedder()
    )
    assert blocked_report.skipped_safety is True
    assert blocked_report.matched_count == 0
    assert stores.redis.streams.get(STREAM_RADAR_MATCHES, []) == []

    # Even with failing embedder (no vectors), MongoDB lexical fallback still matches enabled radar
    ok_report = match_event_against_radars(
        stores, "evt_lex_ok", embedder=_FailingEmbedder(), trace_id="tr_lex_01"
    )
    assert ok_report.skipped_safety is False
    assert ok_report.matched_count == 1
    assert ok_report.matches[0]["radar_id"] == "rad_lex_1"
    assert ok_report.matches[0]["idempotency_key"] == "rm:usr_lex:rad_lex_1:evt_lex_ok"
    assert len(stores.redis.streams.get(STREAM_RADAR_MATCHES, [])) == 1


def test_consume_radar_sync_dlq_and_cli_consume_once(monkeypatch) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    # Poison pill in pulse:radar_sync -> DLQ after 3 attempts
    stores.redis.xadd(
        STREAM_RADAR_SYNC,
        {
            "event_id": "evt_radar_poison",
            "event_type": "radar.upserted",
            "schema_version": "0.3",
            "occurred_at": "2026-11-25T14:00:00Z",
            "trace_id": "tr_radar_poison",
            "producer": "api-java",
            "payload": "{bad-json",
        },
    )
    stats = consume_radar_sync(
        stores,
        _DeterministicEmbedder(),
        max_iterations=3,
        block_ms=0,
    )
    assert stats.retried == 2
    assert stats.dlq_routed == 1
    assert stats.acked == 0
    assert any(g == CONSUMER_GROUP_RADARS for _s, g in stores.redis.groups)

    dlq_entries = stores.redis.streams.get(STREAM_DLQ, [])
    assert len(dlq_entries) == 1
    dlq_payload = StreamEnvelope.from_redis_fields(dlq_entries[0][1]).payload_dict()
    assert dlq_payload["origin_stream"] == STREAM_RADAR_SYNC
    assert dlq_payload["attempts"] == 3

    # CLI `consume --once` polls both streams cleanly without blocking
    stores2 = make_fake_stores()
    stores2.ensure_indexes_and_seeds()
    sync_raw = json.loads((FIXTURES_DIR / "stream_radar_sync.json").read_text(encoding="utf-8"))
    publish_event(stores2.redis, STREAM_RADAR_SYNC, StreamEnvelope.from_redis_fields(sync_raw))

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores2),
    )
    exit_code = cli_main(["consume", "--once", "--consumer", "test-worker"])
    assert exit_code == 0
    assert (STREAM_SUMMARY_REQUESTS, "cg-worker-synthesis") in stores2.redis.groups
    assert (STREAM_RADAR_SYNC, CONSUMER_GROUP_RADARS) in stores2.redis.groups
    assert radar_point_id("rad_01j9xradar01") in stores2.qdrant.points["radars_vec"]


def test_runner_triggers_radar_matching_and_isolates_exceptions(monkeypatch) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    for sid in ("qbitai", "eastmoney", "hackernews", "techcrunch"):
        stores.sources.update_one(
            {"source_id": sid},
            {"$set": {"enabled": False}},
        )

    stores.radar_rules.update_one(
        {"radar_id": "rad_runner_1"},
        {
            "$set": {
                "radar_id": "rad_runner_1",
                "user_id": "usr_runner",
                "name": "开源芯片动态",
                "semantic_query": "RISC-V 与开源算力芯片",
                "keywords": ["RISC-V"],
                "entities": [],
                "channel_keys": ["ai_tech"],
                "min_match_score": 0.62,
                "enabled": True,
            }
        },
        upsert=True,
    )

    class _FakeRunnerLlm:
        def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
            if '"results"' in system_prompt:
                cids = re.findall(r"evt_[0-9a-f]+", user_prompt)
                return json.dumps(
                    {
                        "results": [
                            {
                                "cluster_id": cid,
                                "safety_status": "passed",
                                "safety_reason": "",
                                "channel_key": "ai_tech",
                                "contains_investment_advice": False,
                                "contains_stock_recommendation": False,
                            }
                            for cid in cids
                        ]
                    }
                )
            return json.dumps(
                {
                    "safety_status": "passed",
                    "title": "RISC-V 服务器芯片正式流片",
                    "summary_lead": "多家机构联合推进 RISC-V 开源架构研发。",
                    "key_metrics": [],
                    "source_mosaic": [],
                    "timeline": [
                        {
                            "ts": "2026-11-25T10:00:00Z",
                            "node_type": "首发",
                            "fact": "开源团队宣布芯片进入流片阶段。",
                            "cite_id": "A1-S1",
                        }
                    ],
                }
            )

    def _fake_fetch(cfg, proxy_url=None):
        return FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=[
                RawCandidate(
                    source_id=cfg.source_id,
                    source_name=cfg.name,
                    url="https://www.ithome.com/0/999/001.htm",
                    title="RISC-V GPU 算力芯片流片",
                    summary="开源团队宣布 GPU 芯片进入流片阶段，性能提升显著。",
                )
            ],
        )

    settings = WorkerSettings(_env_file=None)
    report = run_once(
        stores,
        settings,
        fetcher=_fake_fetch,
        embedder=_DeterministicEmbedder(),
        llm=_FakeRunnerLlm(),
    )
    assert report.stage2_ready == 1
    matches = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(matches) == 1
    assert StreamEnvelope.from_redis_fields(matches[0][1]).payload_dict()["radar_id"] == "rad_runner_1"

    # Exception in match_event_against_radars must NOT fail run_once
    def _boom(*_args, **_kwargs):
        raise RuntimeError("transient radar matcher failure")

    monkeypatch.setattr("pulsehub_worker.pipeline.runner.match_event_against_radars", _boom)
    stores.sources.update_one(
        {"source_id": "ithome"},
        {"$set": {"enabled": True}},
    )
    report2 = run_once(
        stores,
        settings,
        fetcher=lambda cfg, proxy_url=None: FetchResult(
            source_id=cfg.source_id,
            ok=True,
            items=[
                RawCandidate(
                    source_id=cfg.source_id,
                    source_name=cfg.name,
                    url="https://www.ithome.com/0/999/002.htm",
                    title="第二轮核电项目进展",
                    summary="中广核宣布新机组进入调试阶段，形成独立事件簇。",
                )
            ],
        ),
        embedder=_DeterministicEmbedder(),
        llm=_FakeRunnerLlm(),
    )
    assert report2.status == "succeeded"


def test_slice2_indexes_and_no_circular_imports() -> None:
    stores = make_fake_stores()
    summary = stores.ensure_indexes_and_seeds()
    assert summary["radars_collection"] == "radars_vec"

    assert {idx["name"] for idx in stores.users.indexes} == {
        "uk_user_id",
        "uk_email",
        "uk_rss_token",
    }
    assert {idx["name"] for idx in stores.radar_rules.indexes} == {
        "uk_radar_id",
        "idx_user_enabled",
        "idx_user_origin",
    }
    assert {idx["name"] for idx in stores.notification_channels.indexes} == {
        "uk_channel_config_id",
        "idx_user_type",
    }
    assert {idx["name"] for idx in stores.delivery_logs.indexes} == {
        "uk_idempotency_key",
        "idx_user_created",
        "idx_user_inapp_read",
        "idx_user_radar_inapp",
    }
    assert {idx["name"] for idx in stores.radar_digests.indexes} == {
        "uk_digest_id",
        "idx_radar_created",
        "ttl_created_at",
    }
    assert {idx["name"] for idx in stores.qa_logs.indexes} == {
        "uk_qa_id",
        "idx_user_created",
        "ttl_created_at",
    }
    assert {idx["name"] for idx in stores.quota_usage.indexes} == {"uk_user_day_metric"}

    src_dir = str(Path(__file__).resolve().parents[1] / "src")
    env = {**os.environ, "PYTHONPATH": src_dir}
    for target in (
        "pulsehub_worker.pipeline.radar_matcher",
        "pulsehub_worker.pipeline.runner",
        "pulsehub_worker.bus.streams",
        "pulsehub_worker.storage.stores",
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

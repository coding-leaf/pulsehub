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
from pulsehub_worker.ai.sensitive_guard import get_compiled_lexicon
from pulsehub_worker.pipeline.radar_matcher import (
    _filter_match_keywords,
    _hits_exclude_keywords,
    _is_radar_rule_blocked,
    _keyword_matches_text,
    _matches_source_filters,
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
    source_names: list[str] | None = None,
    source_ids: list[str] | None = None,
    source_mosaic: list[dict] | None = None,
    cluster_only_sources: bool = False,
) -> None:
    ts = updated_at or datetime.now(timezone.utc)
    cluster_doc: dict = {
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
    if source_names is not None:
        cluster_doc["source_names"] = list(source_names)
    if source_ids is not None:
        cluster_doc["source_ids"] = list(source_ids)
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id},
        {"$set": cluster_doc},
        upsert=True,
    )
    event_doc: dict = {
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
    if not cluster_only_sources:
        if source_names is not None:
            event_doc["source_names"] = list(source_names)
        if source_ids is not None:
            event_doc["source_ids"] = list(source_ids)
    if source_mosaic is not None:
        event_doc["source_mosaic"] = list(source_mosaic)
    stores.events.update_one(
        {"event_id": cluster_id},
        {"$set": event_doc},
        upsert=True,
    )


def test_slice2_stream_fixtures_and_schema_versions() -> None:
    sync_raw = json.loads((FIXTURES_DIR / "stream_radar_sync.json").read_text(encoding="utf-8"))
    sync_env = StreamEnvelope.from_redis_fields(sync_raw)
    assert sync_env.schema_version == "1.0"
    assert sync_env.event_type == "radar.upserted"
    sync_payload = sync_env.payload_dict()
    assert sync_payload["radar_id"] == "rad_01j9xradar01"
    assert sync_payload["keywords"] == ["核电", "C919"]

    match_raw = json.loads((FIXTURES_DIR / "stream_radar_match.json").read_text(encoding="utf-8"))
    match_env = StreamEnvelope.from_redis_fields(match_raw)
    assert match_env.schema_version == "1.0"
    assert match_env.event_type == "radar.matched"
    match_payload = match_env.payload_dict()
    assert (
        match_payload["idempotency_key"]
        == f"rm:{match_payload['user_id']}:{match_payload['radar_id']}:{match_payload['event_id']}"
    )

    default_env = StreamEnvelope.create("radar.matched", {"ok": True})
    assert default_env.schema_version == "1.0"
    v02_env = StreamEnvelope.create(
        "summary.requested", {"cluster_id": "evt_1"}, schema_version="0.2"
    )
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

    # Case-insensitive dedup + entity-first weighting (1 entity + 1 kw -> raw_lex=0.82, sem=0.75 -> 0.878)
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
    assert hit.matched_terms == ["中广核", "C919"]
    assert hit.lexical_score == 0.82
    assert hit.score == 0.878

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
    radar_payload = dict(json.loads(sync_raw["payload"]))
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
    assert outcome.matches_published == 7

    # Qdrant point + Mongo qdrant_point_id updated
    assert expected_pid in stores.qdrant.points["radars_vec"]
    db_radar = stores.radar_rules.find_one({"radar_id": radar_payload["radar_id"]})
    assert db_radar is not None
    assert db_radar["qdrant_point_id"] == expected_pid

    # All 7 safe ready events published (top-10 cap in Slice 2), never blocked/pending/expired
    published = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(published) == 7
    matched_event_ids = set()
    for _eid, fields in published:
        env = StreamEnvelope.from_redis_fields(fields)
        assert env.event_type == "radar.matched"
        assert env.schema_version == "1.0"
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
    assert (
        stores.radar_rules.find_one({"radar_id": radar_payload["radar_id"]})["qdrant_point_id"]
        is None
    )

    # Re-upsert and then radar.deleted
    stores.radar_rules.update_one(
        {"radar_id": radar_payload["radar_id"]},
        {"$set": {"enabled": True}},
    )
    sync_radar_rule(
        stores, StreamEnvelope.from_redis_fields(sync_raw), embedder=_DeterministicEmbedder()
    )
    assert expected_pid in stores.qdrant.points["radars_vec"]

    del_env = StreamEnvelope.create(
        "radar.deleted", {"radar_id": radar_payload["radar_id"]}, producer="api-java"
    )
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

    monkeypatch.setenv("SILICONFLOW_API_KEY", "test-offline-key")
    monkeypatch.setattr(
        "pulsehub_worker.pipeline.clustering.SiliconFlowEmbedder",
        lambda _settings: _DeterministicEmbedder(),
    )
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

    runner_radar_payload = {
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
    stores.radar_rules.update_one(
        {"radar_id": "rad_runner_1"},
        {"$set": runner_radar_payload},
        upsert=True,
    )
    sync_radar_rule(
        stores,
        StreamEnvelope.create("radar.upserted", runner_radar_payload, producer="api-java"),
        embedder=_DeterministicEmbedder(),
    )

    class _FakeRunnerLlm:
        def complete_json(
            self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None
        ):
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
    assert (
        StreamEnvelope.from_redis_fields(matches[0][1]).payload_dict()["radar_id"] == "rad_runner_1"
    )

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
        "idx_schedule_enabled",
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
        "ttl_created_at",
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
    assert {idx["name"] for idx in stores.quota_usage.indexes} == {
        "uk_user_day_metric",
        "ttl_updated_at",
    }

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


def test_filter_match_keywords_and_word_boundaries() -> None:
    filtered = _filter_match_keywords(
        [
            "",
            " ",
            "A",
            "美",
            "---",
            "10",
            "2023",
            "3.3%",
            "3.8％",
            "11月",
            "12月10日",
            "月核心",
            "年来",
            "美国",
            "中国",
            "市场",
            "同比",
            "环比",
            "新高",
            "数据发布时点",
            "PCE",
            "pce",
            "美联储",
            "核心PCE",
            "芯片出口",
            "AI",
            "5G",
        ]
    )
    assert filtered == ["PCE", "美联储", "核心PCE", "芯片出口", "AI", "5G"]

    # Pure ASCII word boundaries
    assert _keyword_matches_text("10", "1000万辆汽车") is False
    assert _keyword_matches_text("10", "2010年数据") is False
    assert _keyword_matches_text("AI", "daily market briefing") is False
    assert _keyword_matches_text("AI", "OpenAI 发布新模型") is False
    assert _keyword_matches_text("AI", "小米发布AI眼镜") is True
    assert _keyword_matches_text("AI", "New ai model launched") is True
    assert _keyword_matches_text("PCE", "核心PCE同比升至3.3%") is True
    assert _keyword_matches_text("PCE", "US core pce rises") is True
    assert _keyword_matches_text("PCE", "SPACE exploration") is False

    # CJK / mixed phrase substring match (case-insensitive)
    assert _keyword_matches_text("核心PCE", "美国10月核心pce同比升至3.3%") is True
    assert _keyword_matches_text("美联储", "美联储官员关注通胀") is True


def test_slice9_pce_anti_cases_and_semantic_gated_scoring() -> None:
    pce_radar = {
        "radar_id": "rad_pce_legacy",
        "user_id": "usr_1",
        "name": "美国10月核心PCE同比升至3.3%",
        "semantic_query": "美国核心PCE通胀与美联储利率政策",
        "keywords": ["10", "美国", "月核心", "PCE"],
        "entities": [],
        "channel_keys": [],
        "min_match_score": 0.62,
        "enabled": True,
    }

    # Exact legacy noisy PCE radar vs Dec-10 DJI & Xiaomi news -> rejected (0 matched terms)
    for title, lead in (
        ("12月10日大疆农业发布无人机", "大疆在12月10日推出新一代农业植保无人机，售价10000元起。"),
        ("12月10日小米净水器正式开售", "小米12月10日上架新款净水器，美国市场暂无计划。"),
    ):
        for vec_avail in (True, False):
            res = compute_hybrid_score(
                pce_radar,
                {
                    "channel_key": "general_hot",
                    "title": title,
                    "summary_lead": lead,
                    "safety_status": "passed",
                },
                semantic_score=0.0,
                vector_available=vec_avail,
            )
            assert res.matched is False
            assert res.matched_terms == []
            assert res.score == 0.0

    # Single keyword with low semantic score (< 0.30) -> capped at 0.48 -> rejected
    pce_event = {
        "channel_key": "business_industry",
        "title": "最新报告提及PCE指标",
        "summary_lead": "短期数据波动。",
        "safety_status": "passed",
    }
    for low_sem in (0.0, 0.1, 0.29):
        low_res = compute_hybrid_score(pce_radar, pce_event, semantic_score=low_sem)
        assert low_res.matched_terms == ["PCE"]
        assert low_res.score == 0.48
        assert low_res.matched is False

    # Single keyword with mid semantic score [0.30, 0.38) -> sem + 0.10 (still below 0.62)
    mid_res = compute_hybrid_score(pce_radar, pce_event, semantic_score=0.35)
    assert mid_res.score == 0.45
    assert mid_res.matched is False

    # Single keyword with sem >= 0.38 -> max(sem + 0.14, 0.64) matches!
    edge_res = compute_hybrid_score(pce_radar, pce_event, semantic_score=0.38)
    assert edge_res.score == 0.64
    assert edge_res.matched is True

    boosted_res = compute_hybrid_score(pce_radar, pce_event, semantic_score=0.55)
    assert boosted_res.matched_terms == ["PCE"]
    assert boosted_res.score == 0.69
    assert boosted_res.matched is True

    # 2+ keywords with vector_available=True and sem=0.1 (< 0.25) -> capped at 0.56 -> rejected
    multi_radar = {
        "radar_id": "rad_multi",
        "user_id": "usr_1",
        "keywords": ["PCE", "美联储"],
        "entities": [],
        "channel_keys": [],
        "min_match_score": 0.62,
        "enabled": True,
    }
    two_kw_event = {
        "channel_key": "business_industry",
        "title": "美联储关注核心PCE同比变化",
        "summary_lead": "市场等待通胀路径明确。",
        "safety_status": "passed",
    }
    gated_multi = compute_hybrid_score(
        multi_radar, two_kw_event, semantic_score=0.1, vector_available=True
    )
    assert gated_multi.matched_terms == ["PCE", "美联储"]
    assert gated_multi.score == 0.56
    assert gated_multi.matched is False

    # Same 2+ keywords under vector_available=False fallback -> allowed (0.82)
    fallback_multi = compute_hybrid_score(
        multi_radar, two_kw_event, semantic_score=0.0, vector_available=False
    )
    assert fallback_multi.score == 0.82
    assert fallback_multi.matched is True

    # Same 2+ keywords with vector_available=True and sem >= 0.25 -> matches (0.76)
    confirmed_multi = compute_hybrid_score(
        multi_radar, two_kw_event, semantic_score=0.35, vector_available=True
    )
    assert confirmed_multi.score == 0.76
    assert confirmed_multi.matched is True


def test_match_event_against_radars_end_to_end_pce_and_vector_gating() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    class _MacroEmbedder:
        def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
            vecs: list[list[float]] = []
            for text in texts:
                v = [0.0] * 1024
                if any(tok in text for tok in ("PCE", "美联储", "通胀")):
                    v[0] = 1.0
                elif any(tok in text for tok in ("无人机", "净水器", "家电")):
                    v[1] = 1.0
                else:
                    v[2] = 1.0
                vecs.append(v)
            return vecs

    # 1. Legacy PCE radar missing qdrant_point_id (simulating polluted rad_089a301d5acf4a89)
    stores.radar_rules.update_one(
        {"radar_id": "rad_pce_unindexed"},
        {
            "$set": {
                "radar_id": "rad_pce_unindexed",
                "user_id": "usr_macro",
                "name": "美国10月核心PCE同比升至3.3%",
                "semantic_query": "核心PCE通胀",
                "keywords": ["10", "美国", "月核心", "PCE"],
                "entities": [],
                "channel_keys": [],
                "min_match_score": 0.62,
                "enabled": True,
            }
        },
        upsert=True,
    )

    # 2. Synced radar with 2 valid domain keywords + real Qdrant vector
    synced_payload = {
        "radar_id": "rad_pce_synced",
        "user_id": "usr_macro",
        "name": "美国核心PCE与美联储通胀追踪",
        "semantic_query": "美联储关注核心PCE通胀走势",
        "keywords": ["PCE", "美联储"],
        "entities": [],
        "channel_keys": [],
        "min_match_score": 0.62,
        "enabled": True,
    }
    stores.radar_rules.update_one(
        {"radar_id": "rad_pce_synced"},
        {"$set": synced_payload},
        upsert=True,
    )
    sync_radar_rule(
        stores,
        StreamEnvelope.create("radar.upserted", synced_payload, producer="api-java"),
        embedder=_MacroEmbedder(),
    )

    _seed_safe_event(
        stores,
        cluster_id="evt_dji_1210",
        title="12月10日大疆农业发布无人机",
        summary_lead="12月10日发布会推出新款农业无人机。",
        channel_key="ai_tech",
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_xiaomi_1210",
        title="12月10日小米净水器发布",
        summary_lead="新款净水器12月10日正式开售，美国地区暂未上架。",
        channel_key="general_hot",
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_unrelated_2kw_orthogonal",
        title="家电评测提及美联储与PCE概念",
        summary_lead="净水器消费趋势报告。",
        channel_key="general_hot",
        centroid_vector=[0.0, 1.0] + [0.0] * 1022,  # orthogonal to radar vector [1.0, 0.0, ...]
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_pce_real",
        title="美联储官员点评最新核心PCE通胀数据",
        summary_lead="通胀粘性引发利率路径讨论。",
        channel_key="business_industry",
    )

    dji_report = match_event_against_radars(stores, "evt_dji_1210", embedder=_MacroEmbedder())
    assert dji_report.matched_count == 0

    xiaomi_report = match_event_against_radars(stores, "evt_xiaomi_1210", embedder=_MacroEmbedder())
    assert xiaomi_report.matched_count == 0

    # Orthogonal event with 2 coincidental keywords:
    # rad_pce_synced HAS qdrant_point_id -> vector_available=True & sem=0.0 < 0.25 -> blocked (0.56)!
    # rad_pce_unindexed has NO qdrant_point_id -> degraded lexical-only mode, valid keyword "PCE" -> 0.64 matches!
    orth_report = match_event_against_radars(
        stores, "evt_unrelated_2kw_orthogonal", embedder=_MacroEmbedder()
    )
    orth_ids = {m["radar_id"] for m in orth_report.matches}
    assert "rad_pce_synced" not in orth_ids
    assert orth_ids == {"rad_pce_unindexed"}

    # Genuine Fed/PCE event matches synced radar cleanly (plus unindexed degraded lexical match on PCE)
    real_report = match_event_against_radars(stores, "evt_pce_real", embedder=_MacroEmbedder())
    real_by_id = {m["radar_id"]: m for m in real_report.matches}
    assert "rad_pce_synced" in real_by_id
    assert real_by_id["rad_pce_synced"]["matched_terms"] == ["PCE", "美联储"]


def test_exclude_keywords_and_sensitive_guard() -> None:
    assert _hits_exclude_keywords("小米发布AI眼镜", ["AI"]) is True
    assert _hits_exclude_keywords("New ai model released", ["AI"]) is True
    assert _hits_exclude_keywords("RAIL transit expansion", ["AI"]) is False
    assert _hits_exclude_keywords("OpenAI launches API", ["AI"]) is False
    assert _hits_exclude_keywords("限时广告软文推广", ["广告"]) is True
    assert _hits_exclude_keywords("常规产业新闻", ["广告"]) is False

    radar = {
        "radar_id": "rad_excl",
        "user_id": "usr_1",
        "keywords": ["核电", "C919"],
        "entities": ["中广核"],
        "exclude_keywords": ["AI", "推广"],
        "channel_keys": ["business_industry"],
        "min_match_score": 0.62,
        "enabled": True,
    }
    # Excluded by ASCII word-boundary keyword even with high semantic score
    dropped_ai = compute_hybrid_score(
        radar,
        {
            "channel_key": "business_industry",
            "title": "中广核核电引入 AI 巡检",
            "summary_lead": "C919 协同工业制造动态",
            "safety_status": "passed",
        },
        semantic_score=0.95,
    )
    assert dropped_ai.matched is False
    assert dropped_ai.score == 0.0

    # "RAIL" does NOT hit exclude keyword "AI"
    kept_rail = compute_hybrid_score(
        radar,
        {
            "channel_key": "business_industry",
            "title": "中广核核电助力 RAIL 能源项目",
            "summary_lead": "C919 协同工业制造动态",
            "safety_status": "passed",
        },
        semantic_score=0.80,
    )
    assert kept_rail.matched is True

    # Excluded by Chinese term inside key_metrics
    dropped_metric = compute_hybrid_score(
        radar,
        {
            "channel_key": "business_industry",
            "title": "中广核核电动态",
            "summary_lead": "常规报道",
            "key_metrics": [{"label": "类型", "value": "商业推广"}],
            "safety_status": "passed",
        },
        semantic_score=0.95,
    )
    assert dropped_metric.matched is False

    # Sensitive word guard also inspects exclude_keywords
    lex = get_compiled_lexicon()
    blocked_term = next(iter(sorted(lex.trend_blocked_fragments)))
    assert _is_radar_rule_blocked({"name": "正常雷达", "exclude_keywords": [blocked_term]}) is True
    assert _is_radar_rule_blocked({"name": "正常雷达", "exclude_keywords": ["广告", "AI"]}) is False

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    stores.radar_rules.update_one(
        {"radar_id": "rad_excl_blocked"},
        {
            "$set": {
                "radar_id": "rad_excl_blocked",
                "user_id": "usr_1",
                "name": "正常名称",
                "keywords": ["核电"],
                "exclude_keywords": [blocked_term],
                "enabled": True,
            }
        },
        upsert=True,
    )
    outcome = sync_radar_rule(
        stores,
        StreamEnvelope.create(
            "radar.upserted",
            {"radar_id": "rad_excl_blocked", "user_id": "usr_1"},
            producer="api-java",
        ),
        embedder=_DeterministicEmbedder(),
    )
    assert outcome.action == "blocked"
    assert stores.radar_rules.find_one({"radar_id": "rad_excl_blocked"})["enabled"] is False


def test_source_filters_allowlist_denylist_and_multi_source_protection() -> None:
    single_mosaic = {"source_mosaic": [{"source_id": "ithome", "source_name": "IT之家"}]}
    multi_mosaic = {
        "source_mosaic": [
            {"source_id": "bad_src", "source_name": "垃圾源"},
            {"source_id": "xinhua", "source_name": "新华社"},
        ]
    }
    aligned_no_mosaic = {"source_ids": ["ithome"], "source_names": ["IT之家"]}
    aligned_multi_no_mosaic = {
        "source_ids": ["bad_src", "reuters"],
        "source_names": ["垃圾源", "路透社"],
    }

    # Allowlist: match by source_name (case-insensitive / trimmed) or source_id
    assert _matches_source_filters(single_mosaic, [" IT之家 "], []) is True
    assert _matches_source_filters(single_mosaic, ["ITHOME"], []) is True
    assert _matches_source_filters(single_mosaic, ["reuters"], []) is False
    # Missing source metadata fails closed when include_sources is set
    assert _matches_source_filters({}, ["ithome"], []) is False
    # Missing source metadata passes when only exclude_sources is set
    assert _matches_source_filters({}, [], ["bad_src"]) is True

    # Denylist: single-source blocked -> False (both mosaic and aligned source_ids/source_names)
    assert _matches_source_filters(single_mosaic, [], ["ithome"]) is False
    assert _matches_source_filters(single_mosaic, [], ["it之家"]) is False
    assert _matches_source_filters(aligned_no_mosaic, [], ["ithome"]) is False

    # Multi-source anti-false-positive: 1 blocked + 1 reputable remaining -> PASS
    assert _matches_source_filters(multi_mosaic, [], ["bad_src"]) is True
    assert _matches_source_filters(aligned_multi_no_mosaic, [], ["垃圾源"]) is True

    # Multi-source where ALL sources are blocked -> EXCLUDE
    assert _matches_source_filters(multi_mosaic, [], ["bad_src", "新华社"]) is False
    assert _matches_source_filters(aligned_multi_no_mosaic, [], ["bad_src", "reuters"]) is False

    # Exclude runs before include: if only allowlisted source is also excluded -> False
    assert _matches_source_filters(multi_mosaic, ["bad_src"], ["bad_src"]) is False
    assert _matches_source_filters(multi_mosaic, ["xinhua"], ["bad_src"]) is True

    # Verify integration inside compute_hybrid_score
    radar = {
        "radar_id": "rad_src",
        "user_id": "usr_1",
        "keywords": ["核电"],
        "entities": ["中广核"],
        "include_sources": ["新华社"],
        "exclude_sources": ["bad_src"],
        "channel_keys": ["business_industry"],
        "min_match_score": 0.62,
        "enabled": True,
    }
    base_event = {
        "channel_key": "business_industry",
        "title": "中广核核电新进展",
        "summary_lead": "项目推进顺利",
        "safety_status": "passed",
    }
    assert (
        compute_hybrid_score(radar, {**base_event, **multi_mosaic}, semantic_score=0.85).matched
        is True
    )
    assert (
        compute_hybrid_score(radar, {**base_event, **single_mosaic}, semantic_score=0.95).matched
        is False
    )


def test_backfill_sets_is_backfill_true_and_realtime_sets_false_with_cluster_source_fallback() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime.now(timezone.utc)

    # Event with sources stored ONLY on event_clusters (tests mongo_store fallback)
    _seed_safe_event(
        stores,
        cluster_id="evt_src_ok",
        title="中广核核电重大进展",
        summary_lead="C919 协同工业制造动态",
        channel_key="business_industry",
        source_ids=["xinhua", "bad_src"],
        source_names=["新华社", "垃圾源"],
        cluster_only_sources=True,
        updated_at=now - timedelta(hours=1),
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_src_blocked",
        title="中广核核电垃圾稿",
        summary_lead="C919 协同工业制造动态",
        channel_key="business_industry",
        source_ids=["bad_src"],
        source_names=["垃圾源"],
        cluster_only_sources=True,
        updated_at=now - timedelta(hours=1),
    )
    _seed_safe_event(
        stores,
        cluster_id="evt_kw_blocked",
        title="中广核核电广告推广",
        summary_lead="C919 协同工业制造动态",
        channel_key="business_industry",
        source_ids=["xinhua"],
        source_names=["新华社"],
        updated_at=now - timedelta(hours=1),
    )

    radar_payload = {
        "radar_id": "rad_bf_filter",
        "user_id": "usr_bf",
        "name": "国产核电动态",
        "semantic_query": "关注核电机组开工建设",
        "keywords": ["核电", "C919"],
        "entities": ["中广核"],
        "exclude_keywords": ["广告"],
        "include_sources": ["xinhua"],
        "exclude_sources": ["bad_src"],
        "channel_keys": ["business_industry"],
        "min_match_score": 0.62,
        "enabled": True,
    }
    stores.radar_rules.update_one(
        {"radar_id": radar_payload["radar_id"]},
        {"$set": radar_payload},
        upsert=True,
    )

    # 1) 72h backfill emits ONLY evt_src_ok with is_backfill=True
    sync_outcome = sync_radar_rule(
        stores,
        StreamEnvelope.create("radar.upserted", radar_payload, producer="api-java"),
        embedder=_DeterministicEmbedder(),
    )
    assert sync_outcome.matches_published == 1
    entries_after_sync = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(entries_after_sync) == 1
    bf_payload = StreamEnvelope.from_redis_fields(entries_after_sync[0][1]).payload_dict()
    assert bf_payload["event_id"] == "evt_src_ok"
    assert bf_payload["is_backfill"] is True

    # 2) Real-time matching emits is_backfill=False for evt_src_ok and skips blocked events
    stores.redis.streams.clear()
    assert (
        match_event_against_radars(
            stores, "evt_src_blocked", embedder=_DeterministicEmbedder()
        ).matched_count
        == 0
    )
    assert (
        match_event_against_radars(
            stores, "evt_kw_blocked", embedder=_DeterministicEmbedder()
        ).matched_count
        == 0
    )
    rt_report = match_event_against_radars(
        stores, "evt_src_ok", embedder=_DeterministicEmbedder()
    )
    assert rt_report.matched_count == 1
    assert rt_report.matches[0]["is_backfill"] is False
    rt_entries = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(rt_entries) == 1
    rt_payload = StreamEnvelope.from_redis_fields(rt_entries[0][1]).payload_dict()
    assert rt_payload["is_backfill"] is False

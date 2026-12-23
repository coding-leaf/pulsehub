"""Offline contract tests for Redis Streams envelopes, fixtures, and DLQ after 3 failures."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

import pytest

from fakes import make_fake_stores
from pulsehub_worker.bus.streams import (
    RETRY_HASH_TTL_SECONDS,
    STREAM_DLQ,
    STREAM_SUMMARY_COMPLETED,
    STREAM_SUMMARY_REQUESTS,
    OpsCommandPayload,
    RadarSyncPayload,
    StreamEnvelope,
    SummaryRequestPayload,
    consume_summary_requests,
    publish_event,
)

FIXTURES_DIR = Path(__file__).resolve().parents[3] / "contracts" / "fixtures"


class _OkSummaryLlm:
    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        return json.dumps(
            {
                "safety_status": "passed",
                "title": "Streams 触发综述",
                "summary_lead": "通过 Redis Streams 按需触发的客观综述。",
                "key_metrics": [],
                "source_mosaic": [],
                "timeline": [
                    {
                        "ts": "2026-11-25T10:00:00Z",
                        "node_type": "首发",
                        "fact": "来自 IT之家的测试句。",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        )


def test_stream_fixtures_roundtrip_snake_case_contract() -> None:
    req_raw = json.loads((FIXTURES_DIR / "stream_summary_request.json").read_text(encoding="utf-8"))
    req_env = StreamEnvelope.from_redis_fields(req_raw)
    assert req_env.schema_version == "1.0"
    assert req_env.event_type == "summary.requested"
    req_payload = req_env.payload_dict()
    assert req_payload["cluster_id"] == "evt_01j9xsample01"
    assert req_payload["channel_key"] == "ai_tech"
    assert req_env.to_redis_fields() == req_raw

    done_raw = json.loads(
        (FIXTURES_DIR / "stream_summary_completed.json").read_text(encoding="utf-8")
    )
    done_env = StreamEnvelope.from_redis_fields(done_raw)
    assert done_env.schema_version == "1.0"
    assert done_env.event_type == "summary.completed"
    done_payload = done_env.payload_dict()
    assert done_payload["status"] == "ready"
    assert done_payload["safety_status"] == "passed"
    assert done_env.to_redis_fields() == done_raw

    # All 6 stream fixtures use schema_version "1.0" and JSON-string payloads
    for name in (
        "stream_summary_request.json",
        "stream_summary_completed.json",
        "stream_radar_sync.json",
        "stream_radar_match.json",
        "stream_ops_command.json",
        "stream_ai_request.json",
    ):
        raw = json.loads((FIXTURES_DIR / name).read_text(encoding="utf-8"))
        assert raw["schema_version"] == "1.0", name
        assert isinstance(raw["payload"], str), name
        env = StreamEnvelope.from_redis_fields(raw)
        assert env.to_redis_fields() == raw

    # Unified ID lengths & version validation
    created = StreamEnvelope.create("summary.requested", {"cluster_id": "evt_1"})
    assert created.schema_version == "1.0"
    assert created.event_id.startswith("evt_msg_") and len(created.event_id) == len("evt_msg_") + 16
    assert created.trace_id.startswith("tr_") and len(created.trace_id) == len("tr_") + 16
    for legacy_v in ("0.2", "0.3", "0.5", "1.0"):
        assert (
            StreamEnvelope.create(
                "summary.requested", {"cluster_id": "evt_1"}, schema_version=legacy_v
            ).schema_version
            == legacy_v
        )
    with pytest.raises(ValueError, match="Unsupported schema_version"):
        StreamEnvelope.create("summary.requested", {"cluster_id": "evt_1"}, schema_version="9.9")

    # Payload validation models tolerate extra fields (rolling upgrade) and reject empty IDs
    assert (
        SummaryRequestPayload.model_validate(
            {"cluster_id": "evt_1", "future_field": 123}
        ).cluster_id
        == "evt_1"
    )
    with pytest.raises(ValueError):
        SummaryRequestPayload.model_validate({"cluster_id": "   "})
    assert (
        RadarSyncPayload.model_validate({"radar_id": "rad_1", "future_field": True}).radar_id
        == "rad_1"
    )
    default_sync = RadarSyncPayload.model_validate({"radar_id": "rad_compat"})
    assert default_sync.exclude_keywords == []
    assert default_sync.include_sources == []
    assert default_sync.exclude_sources == []

    filtered_sync = RadarSyncPayload.model_validate(
        {
            "radar_id": "rad_filtered",
            "exclude_keywords": ["广告", "AI"],
            "include_sources": ["ithome", "路透社"],
            "exclude_sources": ["spam_src"],
        }
    )
    assert filtered_sync.exclude_keywords == ["广告", "AI"]
    assert filtered_sync.include_sources == ["ithome", "路透社"]
    assert filtered_sync.exclude_sources == ["spam_src"]
    with pytest.raises(ValueError):
        RadarSyncPayload.model_validate({"radar_id": ""})
    assert (
        OpsCommandPayload.model_validate({"command_id": "cmd_1", "extra_flag": "ok"}).command_id
        == "cmd_1"
    )


def test_consume_summary_requests_acks_and_routes_poison_pill_to_dlq_after_3_attempts() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    stores.raw_articles.update_one(
        {"article_id": "art_s1"},
        {
            "$setOnInsert": {
                "article_id": "art_s1",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": "https://www.ithome.com/0/800/001.htm",
                "title": "测试文章",
                "content_clean": "来自 IT之家的测试句内容足够长。",
                "content_len": 16,
                "safety_status": "passed",
                "cluster_id": "evt_01j9xsample01",
                "qdrant_point_id": 501,
            }
        },
        upsert=True,
    )
    stores.event_clusters.update_one(
        {"cluster_id": "evt_01j9xsample01"},
        {
            "$setOnInsert": {
                "cluster_id": "evt_01j9xsample01",
                "channel_key": "ai_tech",
                "representative_title": "测试事件",
                "article_ids": ["art_s1"],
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

    # 1) Valid summary request
    req_raw = json.loads((FIXTURES_DIR / "stream_summary_request.json").read_text(encoding="utf-8"))
    publish_event(stores.redis, STREAM_SUMMARY_REQUESTS, StreamEnvelope.from_redis_fields(req_raw))

    stats_ok = consume_summary_requests(
        stores,
        _OkSummaryLlm(),
        max_iterations=1,
        block_ms=0,
    )
    assert stats_ok.acked == 1
    assert stats_ok.dlq_routed == 0
    assert len(stores.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])) == 1

    # 2) Poison pill message missing valid JSON payload -> fails 3 attempts -> DLQ + XACK
    stores.redis.xadd(
        STREAM_SUMMARY_REQUESTS,
        {
            "event_id": "evt_poison_1",
            "event_type": "summary.requested",
            "schema_version": "0.2",
            "occurred_at": "2026-11-25T10:35:00Z",
            "trace_id": "tr_poison_1",
            "producer": "api-java",
            "payload": "{not-json",
        },
    )
    stats_dlq = consume_summary_requests(
        stores,
        _OkSummaryLlm(),
        max_iterations=3,
        block_ms=0,
    )
    assert stats_dlq.retried == 2
    assert stats_dlq.dlq_routed == 1
    assert stats_dlq.acked == 0
    assert stores.redis.ttls[f"pulse:retry:{STREAM_SUMMARY_REQUESTS}"] == RETRY_HASH_TTL_SECONDS

    dlq_entries = stores.redis.streams.get(STREAM_DLQ, [])
    assert len(dlq_entries) == 1
    dlq_env = StreamEnvelope.from_redis_fields(dlq_entries[0][1])
    assert dlq_env.event_type == "dlq.dead_letter"
    assert dlq_env.schema_version == "1.0"
    dlq_payload = dlq_env.payload_dict()
    assert dlq_payload["origin_stream"] == STREAM_SUMMARY_REQUESTS
    assert dlq_payload["attempts"] == 3


def test_consume_summary_requests_forwards_embedder_to_radar_matcher(monkeypatch) -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    stores.raw_articles.update_one(
        {"article_id": "art_emb"},
        {
            "$setOnInsert": {
                "article_id": "art_emb",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": "https://www.ithome.com/0/800/002.htm",
                "title": "测试文章",
                "content_clean": "来自 IT之家的测试句内容足够长。",
                "content_len": 16,
                "safety_status": "passed",
                "cluster_id": "evt_01j9xsample01",
                "qdrant_point_id": 502,
            }
        },
        upsert=True,
    )
    stores.event_clusters.update_one(
        {"cluster_id": "evt_01j9xsample01"},
        {
            "$setOnInsert": {
                "cluster_id": "evt_01j9xsample01",
                "channel_key": "ai_tech",
                "representative_title": "测试事件",
                "article_ids": ["art_emb"],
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
    captured: dict[str, object] = {}

    def _spy_match(st, cid, *, embedder=None, trace_id=None):
        captured["cluster_id"] = cid
        captured["embedder"] = embedder
        captured["trace_id"] = trace_id

    import pulsehub_worker.pipeline.radar_matcher as rm_mod

    monkeypatch.setattr(rm_mod, "match_event_against_radars", _spy_match)
    sentinel_embedder = object()
    req_raw = json.loads((FIXTURES_DIR / "stream_summary_request.json").read_text(encoding="utf-8"))
    publish_event(stores.redis, STREAM_SUMMARY_REQUESTS, StreamEnvelope.from_redis_fields(req_raw))

    stats = consume_summary_requests(
        stores,
        _OkSummaryLlm(),
        embedder=sentinel_embedder,
        max_iterations=1,
        block_ms=0,
    )
    assert stats.acked == 1
    assert captured["cluster_id"] == "evt_01j9xsample01"
    assert captured["embedder"] is sentinel_embedder

"""Offline contract tests for Redis Streams envelopes, fixtures, and DLQ after 3 failures."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

from fakes import make_fake_stores
from pulsehub_worker.bus.streams import (
    STREAM_DLQ,
    STREAM_SUMMARY_COMPLETED,
    STREAM_SUMMARY_REQUESTS,
    StreamEnvelope,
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
    assert req_env.schema_version == "0.2"
    assert req_env.event_type == "summary.requested"
    req_payload = req_env.payload_dict()
    assert req_payload["cluster_id"] == "evt_01j9xsample01"
    assert req_payload["channel_key"] == "ai_tech"
    assert req_env.to_redis_fields() == req_raw

    done_raw = json.loads((FIXTURES_DIR / "stream_summary_completed.json").read_text(encoding="utf-8"))
    done_env = StreamEnvelope.from_redis_fields(done_raw)
    assert done_env.schema_version == "0.2"
    assert done_env.event_type == "summary.completed"
    done_payload = done_env.payload_dict()
    assert done_payload["status"] == "ready"
    assert done_payload["safety_status"] == "passed"
    assert done_env.to_redis_fields() == done_raw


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

    dlq_entries = stores.redis.streams.get(STREAM_DLQ, [])
    assert len(dlq_entries) == 1
    dlq_env = StreamEnvelope.from_redis_fields(dlq_entries[0][1])
    assert dlq_env.event_type == "dlq.dead_letter"
    dlq_payload = dlq_env.payload_dict()
    assert dlq_payload["origin_stream"] == STREAM_SUMMARY_REQUESTS
    assert dlq_payload["attempts"] == 3

"""Offline tests for Stage-2 citation audit, Fail-Closed re-check, Redis lock, and fixture parity."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

from fakes import make_fake_stores
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.bus.streams import STREAM_SUMMARY_COMPLETED

FIXTURE_PATH = (
    Path(__file__).resolve().parents[3] / "contracts" / "fixtures" / "event_detail_sample.json"
)


class _SpyLlm:
    def __init__(self, response=None, exc: Exception | None = None) -> None:
        self.response = response
        self.exc = exc
        self.calls = 0

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        self.calls += 1
        if self.exc is not None:
            raise self.exc
        return self.response


def _seed_passed_cluster(stores, cluster_id: str = "evt_01j9xsample01") -> None:
    now = datetime(2026, 11, 25, 8, 0, 0, tzinfo=timezone.utc)
    articles = [
        {
            "article_id": "art_ithome_001",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/0/800/001.htm",
            "canonical_url": "https://www.ithome.com/0/800/001.htm",
            "title": "新一代开源多语言嵌入模型发布，默认支持 1024 维向量输出",
            "content_clean": "该开源模型默认输出 1024 维稠密向量，采用宽松开源协议并支持消费级显卡部署。",
            "content_len": 40,
            "safety_status": "passed",
            "cluster_id": cluster_id,
            "qdrant_point_id": 111,
        },
        {
            "article_id": "art_qbitai_002",
            "source_id": "qbitai",
            "source_name": "量子位",
            "url": "https://www.qbitai.com/2026/11/002.html",
            "canonical_url": "https://www.qbitai.com/2026/11/002.html",
            "title": "8192 上下文多语言检索基准公布，跨语种召回显著提升",
            "content_clean": "在公开评测中，模型将单次编码上限扩展至 8192 tokens，中英跨语言检索表现稳定。",
            "content_len": 44,
            "safety_status": "passed",
            "cluster_id": cluster_id,
            "qdrant_point_id": 222,
        },
    ]
    for art in articles:
        stores.raw_articles.update_one(
            {"article_id": art["article_id"]},
            {"$setOnInsert": art},
            upsert=True,
        )
    stores.qdrant.upsert(
        stores.qdrant_collection,
        [
            {"id": 111, "vector": [1.0, 0.0], "payload": {"safety_status": "passed"}},
            {"id": 222, "vector": [1.0, 0.0], "payload": {"safety_status": "passed"}},
        ],
    )
    stores.event_clusters.update_one(
        {"cluster_id": cluster_id},
        {
            "$setOnInsert": {
                "cluster_id": cluster_id,
                "channel_key": "ai_tech",
                "representative_title": "多家开源社区发布新一代多语言嵌入模型",
                "article_ids": ["art_ithome_001", "art_qbitai_002"],
                "source_ids": ["ithome", "qbitai"],
                "source_names": ["IT之家", "量子位"],
                "article_count": 2,
                "distinct_sources": 2,
                "heat_score": 86.5,
                "safety_status": "passed",
                "summary_status": "pending",
                "first_seen_at": now,
                "last_active_at": now,
                "updated_at": now,
            }
        },
        upsert=True,
    )


def test_summarizer_strips_hallucinated_citations_and_matches_fixture_contract() -> None:
    stores = make_fake_stores()
    _seed_passed_cluster(stores)

    # Note: A9-S99 is hallucinated and MUST be stripped; A1-S1 and A2-S1 are real
    llm = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "多家开源社区发布新一代多语言嵌入模型，聚焦长上下文检索效率",
                "summary_lead": "多家科技媒体报道新一代开源多语言向量模型发布进展。",
                "key_metrics": [
                    {
                        "label": "向量维度",
                        "value": "1024 维",
                        "context": "稠密输出",
                        "cite_id": "A1-S1",
                    },
                    {"label": "幻觉指标", "value": "999%", "context": "编造", "cite_id": "A9-S99"},
                ],
                "source_mosaic": [
                    {
                        "source_id": "ithome",
                        "source_name": "IT之家",
                        "angle": "部署门槛",
                        "cite_id": "A1-S1",
                    },
                    {
                        "source_id": "fake",
                        "source_name": "假源",
                        "angle": "幻觉角度",
                        "cite_id": "A9-S99",
                    },
                ],
                "timeline": [
                    {
                        "ts": "2026-11-25T08:00:00Z",
                        "node_type": "首发",
                        "fact": "公布 1024 维模型。",
                        "cite_id": "A1-S1",
                    },
                    {
                        "ts": "2026-11-25T09:15:00Z",
                        "node_type": "补充细节",
                        "fact": "公布 8192 上下文评测。",
                        "cite_id": "A2-S1",
                    },
                    {
                        "ts": "2026-11-25T10:00:00Z",
                        "node_type": "跟进",
                        "fact": "编造时间线。",
                        "cite_id": "A8-S8",
                    },
                ],
            }
        )
    )

    outcome = summarize_cluster(stores, llm, "evt_01j9xsample01", trace_id="tr_test_1")
    assert outcome.status == "ready"
    assert outcome.citations_kept == 2
    assert outcome.citations_stripped == 3

    event_doc = stores.events.find_one({"event_id": "evt_01j9xsample01"})
    assert event_doc is not None
    assert len(event_doc["key_metrics"]) == 1
    assert len(event_doc["source_mosaic"]) == 1
    assert len(event_doc["timeline"]) == 2
    assert {c["cite_id"] for c in event_doc["citations"]} == {"A1-S1", "A2-S1"}
    # Verbatim quote back-hydrated from source sentence, never LLM text
    assert "1024 维稠密向量" in event_doc["citations"][0]["verbatim_quote"]
    assert event_doc["citations"][0]["url"] == "https://www.ithome.com/0/800/001.htm"

    # Verify contract parity with contracts/fixtures/event_detail_sample.json
    fixture = json.loads(FIXTURE_PATH.read_text(encoding="utf-8"))
    for required_key in fixture.keys():
        assert required_key in event_doc, f"missing contract key {required_key}"
    for citation_key in fixture["citations"][0].keys():
        assert citation_key in event_doc["citations"][0]

    # Verify completion stream message emitted with unified schema_version "1.0"
    completed_msgs = stores.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])
    assert len(completed_msgs) == 1
    assert completed_msgs[0][1]["event_type"] == "summary.completed"
    assert completed_msgs[0][1]["schema_version"] == "1.0"
    assert event_doc["schema_version"] == "1.0"


def test_summarizer_redis_lock_prevents_duplicate_llm_calls() -> None:
    stores = make_fake_stores()
    _seed_passed_cluster(stores)
    stores.redis.set("pulse:lock:summary:evt_01j9xsample01", "other-worker", nx=True, px=120000)

    llm = _SpyLlm(response="{}")
    outcome = summarize_cluster(stores, llm, "evt_01j9xsample01")
    assert outcome.status == "skipped_locked"
    assert llm.calls == 0


def test_summarizer_stage2_transient_errors_mark_failed_without_blocked_sink() -> None:
    # 1) Non-JSON LLM outage -> failed + summary.failed (NOT permanently blocked)
    stores = make_fake_stores()
    _seed_passed_cluster(stores)
    outcome = summarize_cluster(stores, _SpyLlm(response="{bad json"), "evt_01j9xsample01")
    assert outcome.status == "failed"
    assert outcome.safety_status == "passed"
    assert stores.events.find_one({"event_id": "evt_01j9xsample01"}) is None
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_01j9xsample01"})["summary_status"]
        == "failed"
    )
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_01j9xsample01"})["safety_status"]
        == "passed"
    )
    assert (
        stores.raw_articles.find_one({"article_id": "art_ithome_001"})["safety_status"] == "passed"
    )
    assert (
        stores.qdrant.points[stores.qdrant_collection][111]["payload"]["safety_status"] == "passed"
    )
    msgs = stores.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])
    assert len(msgs) == 1
    assert msgs[0][1]["event_type"] == "summary.failed"
    assert msgs[0][1]["schema_version"] == "1.0"

    # 2) Network/LLM TimeoutError -> failed + summary.failed (NOT permanently blocked)
    stores2 = make_fake_stores()
    _seed_passed_cluster(stores2)
    outcome2 = summarize_cluster(
        stores2, _SpyLlm(exc=TimeoutError("llm timeout")), "evt_01j9xsample01"
    )
    assert outcome2.status == "failed"
    assert outcome2.safety_status == "passed"
    assert stores2.events.find_one({"event_id": "evt_01j9xsample01"}) is None
    assert (
        stores2.event_clusters.find_one({"cluster_id": "evt_01j9xsample01"})["summary_status"]
        == "failed"
    )
    assert (
        stores2.event_clusters.find_one({"cluster_id": "evt_01j9xsample01"})["safety_status"]
        == "passed"
    )
    msgs2 = stores2.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])
    assert len(msgs2) == 1
    assert msgs2[0][1]["event_type"] == "summary.failed"
    assert msgs2[0][1]["schema_version"] == "1.0"


def test_summarizer_stage2_compliance_violation_still_blocks_irreversibly() -> None:
    stores = make_fake_stores()
    _seed_passed_cluster(stores)
    outcome = summarize_cluster(
        stores,
        _SpyLlm(response=json.dumps({"title": "缺失 safety_status 字段"})),
        "evt_01j9xsample01",
    )
    assert outcome.status == "blocked"
    assert outcome.safety_status == "blocked"
    assert stores.events.find_one({"event_id": "evt_01j9xsample01"}) is None
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_01j9xsample01"})["safety_status"]
        == "blocked"
    )
    assert (
        stores.raw_articles.find_one({"article_id": "art_ithome_001"})["safety_status"] == "blocked"
    )
    assert (
        stores.qdrant.points[stores.qdrant_collection][111]["payload"]["safety_status"] == "blocked"
    )
    msgs = stores.redis.streams.get(STREAM_SUMMARY_COMPLETED, [])
    assert len(msgs) == 1
    assert msgs[0][1]["event_type"] == "summary.blocked"
    assert msgs[0][1]["schema_version"] == "1.0"


def test_summarizer_source_mosaic_falls_back_to_cited_article_source_id() -> None:
    stores = make_fake_stores()
    _seed_passed_cluster(stores)

    llm = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "多家开源社区发布新一代多语言嵌入模型",
                "summary_lead": "多家科技媒体披露模型发布进展。",
                "key_metrics": [],
                "source_mosaic": [
                    {"angle": "开源协议与硬件门槛", "cite_id": "A1-S1"},
                    {
                        "source_id": "   ",
                        "source_name": "",
                        "angle": "多语言评测数据",
                        "cite_id": "A2-S1",
                    },
                ],
                "timeline": [
                    {
                        "ts": "2026-11-25T08:00:00Z",
                        "node_type": "首发",
                        "fact": "公布 1024 维模型。",
                        "cite_id": "A1-S1",
                    },
                ],
            }
        )
    )

    outcome = summarize_cluster(stores, llm, "evt_01j9xsample01")
    assert outcome.status == "ready"
    event_doc = stores.events.find_one({"event_id": "evt_01j9xsample01"})
    assert event_doc is not None
    assert event_doc["source_mosaic"][0]["source_id"] == "ithome"
    assert event_doc["source_mosaic"][0]["source_name"] == "IT之家"
    assert event_doc["source_mosaic"][1]["source_id"] == "qbitai"
    assert event_doc["source_mosaic"][1]["source_name"] == "量子位"
    assert event_doc["timeline"][0]["ts"] == "2026-11-25T08:00:00Z"

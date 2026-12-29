"""Offline unit tests for Slice 5 Qdrant passed-corpus search, AI Q&A, Radar Digest, and pulse:ai_requests RPC."""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import pytest

from fakes import make_fake_stores
from pulsehub_worker.ai.digest_engine import (
    NO_PASSED_EVENTS_MESSAGE,
    RadarDigestRequest,
    generate_radar_digest,
)
from pulsehub_worker.ai.qa_engine import (
    BUDGET_EXCEEDED_MESSAGE,
    INSUFFICIENT_EVIDENCE_ANSWER,
    SAFETY_REFUSED_ANSWER,
    QaRequest,
    _load_radar_scope_articles,
    answer_question,
)
from pulsehub_worker.bus.streams import (
    GROUP_AI_REQUESTS,
    STREAM_AI_REQUESTS,
    STREAM_DLQ,
    StreamEnvelope,
    consume_ai_requests_once,
    handle_ai_request,
    publish_event,
)
from pulsehub_worker.cli import main as cli_main

FIXTURES_DIR = Path(__file__).resolve().parents[3] / "contracts" / "fixtures"


class _SpyLlm:
    def __init__(self, response: Any = None, exc: Exception | None = None) -> None:
        self.response = response
        self.exc = exc
        self.calls = 0
        self.last_usage = {"prompt_tokens": 120, "completion_tokens": 60}

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        self.calls += 1
        if self.exc is not None:
            raise self.exc
        return self.response


class _StaticEmbedder:
    def __init__(self, vector: list[float] | None = None, exc: Exception | None = None) -> None:
        self.vector = vector or [1.0, 0.0, 0.0]
        self.exc = exc
        self.calls = 0

    def embed_texts(self, texts):
        self.calls += 1
        if self.exc is not None:
            raise self.exc
        return [list(self.vector) for _ in texts]


def _seed_corpus(stores: Any) -> None:
    now = datetime(2026, 11, 26, 1, 0, 0, tzinfo=timezone.utc)
    stores.ensure_indexes_and_seeds()

    clusters = [
        {
            "cluster_id": "evt_passed_1",
            "channel_key": "policy_macro",
            "representative_title": "制造业数字化转型政策发布",
            "article_ids": ["art_p1", "art_p2"],
            "safety_status": "passed",
            "summary_status": "ready",
            "last_active_at": now,
            "updated_at": now,
        },
        {
            "cluster_id": "evt_passed_2",
            "channel_key": "ai_tech",
            "representative_title": "开源多语言向量模型更新",
            "article_ids": ["art_p3"],
            "safety_status": "passed",
            "summary_status": "ready",
            "last_active_at": now - timedelta(hours=2),
            "updated_at": now - timedelta(hours=2),
        },
        {
            "cluster_id": "evt_blocked_1",
            "channel_key": "business_industry",
            "representative_title": "违规荐股事件簇",
            "article_ids": ["art_b1", "art_sneaky_passed"],
            "safety_status": "blocked",
            "summary_status": "blocked",
            "last_active_at": now,
            "updated_at": now,
        },
        {
            "cluster_id": "evt_pending_1",
            "channel_key": "policy_macro",
            "representative_title": "待审事件簇",
            "article_ids": ["art_pend1"],
            "safety_status": "pending",
            "summary_status": "pending",
            "last_active_at": now,
            "updated_at": now,
        },
    ]
    for c in clusters:
        stores.event_clusters.insert_one(c)

    events = [
        {
            "event_id": "evt_passed_1",
            "cluster_id": "evt_passed_1",
            "channel_key": "policy_macro",
            "title": "制造业数字化转型政策发布",
            "safety_status": "passed",
            "published_at": now,
        },
        {
            "event_id": "evt_passed_2",
            "cluster_id": "evt_passed_2",
            "channel_key": "ai_tech",
            "title": "开源多语言向量模型更新",
            "safety_status": "passed",
            "published_at": now - timedelta(hours=2),
        },
        {
            "event_id": "evt_blocked_1",
            "cluster_id": "evt_blocked_1",
            "channel_key": "business_industry",
            "title": "违规荐股事件簇",
            "safety_status": "blocked",
            "published_at": now,
        },
    ]
    for ev in events:
        stores.events.insert_one(ev)

    articles = [
        {
            "article_id": "art_p1",
            "source_id": "qstheory",
            "source_name": "求是网",
            "url": "https://www.qstheory.cn/20261126/cccc3333dddd4444/c.html",
            "canonical_url": "https://www.qstheory.cn/20261126/cccc3333dddd4444/c.html",
            "title": "推动制造业数字化转型政策解读",
            "summary": "新型工业化与制造业数字化转型重点部署公布。",
            "content_clean": "2026年11月26日，有关部门发布制造业数字化转型行动方案。重点行业数字化研发工具普及率已达到85%。",
            "content_len": 56,
            "channel_key": "policy_macro",
            "cluster_id": "evt_passed_1",
            "safety_status": "passed",
            "published_at": now,
            "qdrant_point_id": 1001,
        },
        {
            "article_id": "art_p2",
            "source_id": "eastmoney_policy",
            "source_name": "东方财富政策",
            "url": "https://finance.eastmoney.com/a/202611260002.html",
            "canonical_url": "https://finance.eastmoney.com/a/202611260002.html",
            "title": "工信领域加快智能制造标准建设",
            "summary": "智能制造产线改造试点城市名单公布。",
            "content_clean": "2026年将新增100个智能制造示范工厂，推动中小企业上云用数赋智。",
            "content_len": 35,
            "channel_key": "policy_macro",
            "cluster_id": "evt_passed_1",
            "safety_status": "passed",
            "published_at": now - timedelta(minutes=30),
            "qdrant_point_id": 1002,
        },
        {
            "article_id": "art_p3",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/0/800/003.htm",
            "canonical_url": "https://www.ithome.com/0/800/003.htm",
            "title": "开源多语言向量模型更新",
            "summary": "支持 1024 维向量与 8192 上下文。",
            "content_clean": "新一代开源嵌入模型默认输出1024维向量，中英跨语种检索召回率提升显著。",
            "content_len": 40,
            "channel_key": "ai_tech",
            "cluster_id": "evt_passed_2",
            "safety_status": "passed",
            "published_at": now - timedelta(hours=2),
            "qdrant_point_id": 1003,
        },
        {
            "article_id": "art_b1",
            "source_id": "eastmoney",
            "source_name": "东方财富网",
            "url": "https://finance.eastmoney.com/a/bad1.html",
            "canonical_url": "https://finance.eastmoney.com/a/bad1.html",
            "title": "违规荐股内容",
            "content_clean": "强烈推荐买入目标价100元。",
            "content_len": 16,
            "channel_key": "business_industry",
            "cluster_id": "evt_blocked_1",
            "safety_status": "blocked",
            "published_at": now,
            "qdrant_point_id": 2001,
        },
        {
            "article_id": "art_sneaky_passed",
            "source_id": "eastmoney",
            "source_name": "东方财富网",
            "url": "https://finance.eastmoney.com/a/sneaky.html",
            "canonical_url": "https://finance.eastmoney.com/a/sneaky.html",
            "title": "被拦截簇下的残留过审文章",
            "content_clean": "该文章所属事件簇已被拦截，绝不能通过全局检索泄密。",
            "content_len": 26,
            "channel_key": "business_industry",
            "cluster_id": "evt_blocked_1",
            "safety_status": "passed",
            "published_at": now,
            "qdrant_point_id": 2002,
        },
        {
            "article_id": "art_pend1",
            "source_id": "qstheory",
            "source_name": "求是网",
            "url": "https://www.qstheory.cn/20261126/pending01/c.html",
            "canonical_url": "https://www.qstheory.cn/20261126/pending01/c.html",
            "title": "待审文章标题",
            "content_clean": "待审正文内容。",
            "content_len": 10,
            "channel_key": "policy_macro",
            "cluster_id": "evt_pending_1",
            "safety_status": "pending",
            "published_at": now,
            "qdrant_point_id": 2003,
        },
    ]
    for art in articles:
        stores.raw_articles.insert_one(art)

    stores.qdrant.upsert(
        stores.qdrant_collection,
        [
            {
                "id": 1001,
                "vector": [1.0, 0.0, 0.0],
                "payload": {
                    "article_id": "art_p1",
                    "cluster_id": "evt_passed_1",
                    "channel_key": "policy_macro",
                    "safety_status": "passed",
                },
            },
            {
                "id": 1002,
                "vector": [0.9, 0.1, 0.0],
                "payload": {
                    "article_id": "art_p2",
                    "cluster_id": "evt_passed_1",
                    "channel_key": "policy_macro",
                    "safety_status": "passed",
                },
            },
            {
                "id": 1003,
                "vector": [0.0, 1.0, 0.0],
                "payload": {
                    "article_id": "art_p3",
                    "cluster_id": "evt_passed_2",
                    "channel_key": "ai_tech",
                    "safety_status": "passed",
                },
            },
            {
                "id": 2001,
                "vector": [1.0, 0.0, 0.0],
                "payload": {
                    "article_id": "art_b1",
                    "cluster_id": "evt_blocked_1",
                    "channel_key": "business_industry",
                    "safety_status": "blocked",
                },
            },
            {
                "id": 2002,
                "vector": [1.0, 0.0, 0.0],
                "payload": {
                    "article_id": "art_sneaky_passed",
                    "cluster_id": "evt_blocked_1",
                    "channel_key": "business_industry",
                    "safety_status": "passed",
                },
            },
        ],
    )


def test_qdrant_search_passed_articles_filters_safety_channel_cluster_and_score() -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)

    hits = stores.qdrant_store.search_passed_articles(
        [1.0, 0.0, 0.0], limit=10, score_threshold=0.38
    )
    hit_ids = [h["payload"]["article_id"] for h in hits]
    assert "art_b1" not in hit_ids
    assert "art_p3" not in hit_ids  # cosine 0.0 < 0.38
    assert "art_p1" in hit_ids
    assert "art_p2" in hit_ids

    ch_hits = stores.qdrant_store.search_passed_articles(
        [0.0, 1.0, 0.0], limit=10, channel_key="ai_tech", score_threshold=0.38
    )
    assert [h["payload"]["article_id"] for h in ch_hits] == ["art_p3"]

    cl_hits = stores.qdrant_store.search_passed_articles(
        [1.0, 0.0, 0.0], limit=10, cluster_ids=["evt_passed_1"], score_threshold=0.38
    )
    assert {h["payload"]["article_id"] for h in cl_hits} == {"art_p1", "art_p2"}


def test_qa_engine_double_fail_closed_citations_and_contract_parity() -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)

    # 1) Global scope: Qdrant returns art_sneaky_passed (whose parent cluster evt_blocked_1 is blocked),
    #    MongoDB double-check MUST strip it before building corpus.
    llm = _SpyLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "重点行业数字化研发工具普及率已达到85% [A1-S2]，不存在的引用 [A9-S99] 将被剔除。",
                "key_points": [
                    {"text": "重点行业数字化研发工具普及率达85%。", "cite_id": "A1-S2"},
                    {"text": "幻觉要点应被剔除。", "cite_id": "A9-S99"},
                ],
            }
        )
    )
    embedder = _StaticEmbedder([1.0, 0.0, 0.0])

    res = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="global",
            scope_id=None,
            question="制造业数字化转型普及率是多少？",
        ),
        llm=llm,
        embedder=embedder,
    )
    assert res["ok"] is True
    data = res["data"]
    assert data["insufficient_evidence"] is False
    assert data["safety_status"] == "passed"
    assert "[A9-S99]" not in data["answer"]
    assert len(data["key_points"]) == 1
    assert [c["cite_id"] for c in data["citations"]] == ["A1-S2"]
    assert "85%" in data["citations"][0]["verbatim_quote"]
    assert data["citations"][0]["event_id"] == "evt_passed_1"
    assert "art_sneaky_passed" not in {c["article_id"] for c in data["citations"]}

    # Verify contract parity with contracts/fixtures/qa_answer_sample.json
    sample = json.loads((FIXTURES_DIR / "qa_answer_sample.json").read_text(encoding="utf-8"))
    for key in sample.keys():
        assert key in data, f"missing QA contract key {key}"
    for cite_key in sample["citations"][0].keys():
        assert cite_key in data["citations"][0]
    assert len(stores.qa_logs.docs) == 1

    # 2) Blocked/pending event scope -> insufficient_evidence=True WITHOUT calling LLM
    llm_blocked = _SpyLlm(response="{}")
    res_blocked = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="event",
            scope_id="evt_blocked_1",
            question="该事件讲了什么？",
        ),
        llm=llm_blocked,
    )
    assert res_blocked["ok"] is True
    assert res_blocked["data"]["insufficient_evidence"] is True
    assert res_blocked["data"]["answer"] == INSUFFICIENT_EVIDENCE_ANSWER
    assert res_blocked["data"]["citations"] == []
    assert llm_blocked.calls == 0

    # 3) Global keyword fallback when embedder fails, and unrelated query -> insufficient_evidence=True
    failing_embedder = _StaticEmbedder(exc=RuntimeError("siliconflow down"))
    res_unrelated = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="global",
            question="火星轨道空间站量子推进燃料配比是多少？",
        ),
        llm=llm_blocked,
        embedder=failing_embedder,
    )
    assert res_unrelated["ok"] is True
    assert res_unrelated["data"]["insufficient_evidence"] is True
    assert llm_blocked.calls == 0

    # Keyword fallback succeeds on matching terms
    res_kw = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="channel",
            scope_id="policy_macro",
            question="智能制造示范工厂目标是多少？",
        ),
        llm=llm,
        embedder=failing_embedder,
    )
    assert res_kw["ok"] is True
    assert res_kw["data"]["insufficient_evidence"] is False


def test_qa_engine_investment_advice_refusal_and_budget_open() -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)

    advice_llm = _SpyLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "建议强烈推荐买入600519目标价2000元 [A1-S1]。",
                "key_points": [{"text": "给出买入评级。", "cite_id": "A1-S1"}],
            }
        )
    )
    res_refused = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="event",
            scope_id="evt_passed_1",
            question="有哪些政策发布？",
        ),
        llm=advice_llm,
    )
    assert res_refused["ok"] is True
    assert res_refused["data"]["safety_status"] == "refused"
    assert res_refused["data"]["answer"] == SAFETY_REFUSED_ANSWER
    assert res_refused["data"]["citations"] == []
    assert res_refused["data"]["key_points"] == []

    # Trip daily AI budget circuit breaker -> AI_BUDGET_EXCEEDED without calling LLM
    now = datetime(2026, 11, 26, 2, 0, tzinfo=timezone.utc)
    stores.ai_budget_daily.update_one(
        {"day": "2026-11-26"},
        {"$set": {"circuit_open": True, "total_cost_usd": 99.0, "total_tokens": 9_999_999}},
        upsert=True,
    )
    spy_llm = _SpyLlm(response="{}")
    res_budget = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="event",
            scope_id="evt_passed_1",
            question="有哪些政策发布？",
        ),
        llm=spy_llm,
        now=now,
    )
    assert res_budget == {
        "ok": False,
        "error_code": "AI_BUDGET_EXCEEDED",
        "message": BUDGET_EXCEEDED_MESSAGE,
    }
    assert spy_llm.calls == 0


def test_radar_digest_engine_passes_filters_updates_latest_digest_and_handles_empty() -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_01",
            "user_id": "usr_1",
            "name": "制造业政策追踪",
            "semantic_query": "制造业数字化转型",
            "enabled": True,
        }
    )

    # 1) All blocked/pending -> NO_PASSED_EVENTS without calling LLM
    spy_llm = _SpyLlm(response="{}")
    empty_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_1",
            radar_id="rad_01",
            event_ids=["evt_blocked_1", "evt_pending_1"],
        ),
        llm=spy_llm,
    )
    assert empty_res == {
        "ok": False,
        "error_code": "NO_PASSED_EVENTS",
        "message": NO_PASSED_EVENTS_MESSAGE,
    }
    assert spy_llm.calls == 0

    # 2) Mixed passed + blocked events -> only passed events synthesized, citations audited, latest_digest $set
    ok_llm = _SpyLlm(
        response=json.dumps(
            {
                "contains_investment_advice": False,
                "summary": "该追踪主题近期围绕制造业数字化转型与开源向量模型持续演进 [A1-S1] [A9-S9]。",
                "key_changes": [
                    {
                        "fact": "制造业数字化转型行动方案明确提出普及率目标。",
                        "event_id": "evt_passed_1",
                        "cite_id": "A1-S1",
                    },
                    {
                        "fact": "幻觉变更应被剔除。",
                        "event_id": "evt_blocked_1",
                        "cite_id": "A9-S9",
                    },
                ],
            }
        )
    )
    ok_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_1",
            radar_id="rad_01",
            radar_name="制造业政策追踪",
            semantic_query="制造业数字化转型",
            event_ids=["evt_passed_1", "evt_passed_2", "evt_blocked_1"],
        ),
        llm=ok_llm,
    )
    assert ok_res["ok"] is True
    d = ok_res["data"]
    assert d["cached"] is False
    assert d["covered_event_count"] == 2
    assert set(d["source_event_ids"]) == {"evt_passed_1", "evt_passed_2"}
    assert "evt_blocked_1" not in d["source_event_ids"]
    assert "[A9-S9]" not in d["summary"]
    assert len(d["key_changes"]) == 1
    assert [c["cite_id"] for c in d["citations"]] == ["A1-S1"]
    assert d["generated_at"].endswith("Z")

    assert len(stores.radar_digests.docs) == 1
    radar_doc = stores.radar_rules.find_one({"radar_id": "rad_01"})
    assert radar_doc is not None
    assert radar_doc["latest_digest"]["digest_id"] == d["digest_id"]
    assert radar_doc["latest_digest"]["covered_event_count"] == 2


def test_ai_requests_stream_rpc_reply_dlq_and_cli_consume(monkeypatch) -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_rpc_1",
            "user_id": "usr_1",
            "name": "RPC 雷达",
            "semantic_query": "制造业",
            "enabled": True,
        }
    )

    # Verify contract fixture roundtrip
    fixture_raw = json.loads((FIXTURES_DIR / "stream_ai_request.json").read_text(encoding="utf-8"))
    fixture_env = StreamEnvelope.from_redis_fields(fixture_raw)
    assert fixture_env.event_type == "qa.ask"
    assert fixture_env.payload_dict()["reply_key"] == "pulse:rpc:reply:air_01j9xqa01"

    qa_reply_key = "pulse:rpc:reply:air_test_qa"
    dg_reply_key = "pulse:rpc:reply:air_test_dg"

    publish_event(
        stores.redis,
        STREAM_AI_REQUESTS,
        StreamEnvelope.create(
            "qa.ask",
            {
                "request_id": "air_test_qa",
                "reply_key": qa_reply_key,
                "user_id": "usr_1",
                "scope_type": "event",
                "scope_id": "evt_passed_1",
                "question": "普及率是多少？",
            },
            producer="api-java",
        ),
    )
    publish_event(
        stores.redis,
        STREAM_AI_REQUESTS,
        StreamEnvelope.create(
            "radar.digest",
            {
                "request_id": "air_test_dg",
                "reply_key": dg_reply_key,
                "user_id": "usr_1",
                "radar_id": "rad_rpc_1",
                "radar_name": "RPC 雷达",
                "semantic_query": "制造业",
                "event_ids": ["evt_passed_1"],
                "force": False,
            },
            producer="api-java",
        ),
    )

    class _DualLlm:
        def complete_json(
            self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None
        ):
            if "key_changes" in system_prompt:
                return json.dumps(
                    {
                        "contains_investment_advice": False,
                        "summary": "制造业数字化方案公布 [A1-S1]。",
                        "key_changes": [
                            {
                                "fact": "方案公布普及率达到85%。",
                                "event_id": "evt_passed_1",
                                "cite_id": "A1-S1",
                            }
                        ],
                    }
                )
            return json.dumps(
                {
                    "insufficient_evidence": False,
                    "safety_status": "passed",
                    "answer": "普及率为85% [A1-S1]。",
                    "key_points": [{"text": "普及率85%。", "cite_id": "A1-S1"}],
                }
            )

    stats = consume_ai_requests_once(stores, _DualLlm(), block_ms=0)
    assert stats.acked == 2
    assert (STREAM_AI_REQUESTS, GROUP_AI_REQUESTS) in stores.redis.groups

    qa_popped = stores.redis.blpop(qa_reply_key, timeout=1)
    assert qa_popped is not None
    qa_reply = json.loads(qa_popped[1])
    assert qa_reply["ok"] is True
    assert qa_reply["data"]["scope_id"] == "evt_passed_1"
    assert stores.redis.ttls[qa_reply_key] == 60

    dg_popped = stores.redis.blpop(dg_reply_key, timeout=1)
    assert dg_popped is not None
    dg_reply = json.loads(dg_popped[1])
    assert dg_reply["ok"] is True
    assert dg_reply["data"]["covered_event_count"] == 1
    assert stores.redis.ttls[dg_reply_key] == 60

    # Poison pill routes to DLQ after 1 attempt
    stores.redis.xadd(
        STREAM_AI_REQUESTS,
        {
            "event_id": "evt_ai_poison",
            "event_type": "qa.ask",
            "schema_version": "0.5",
            "occurred_at": "2026-11-26T01:00:00Z",
            "trace_id": "tr_ai_poison",
            "producer": "api-java",
            "payload": "{broken-json",
        },
    )
    poison_stats = consume_ai_requests_once(stores, _DualLlm(), block_ms=0)
    assert poison_stats.dlq_routed == 1
    assert len(stores.redis.streams.get(STREAM_DLQ, [])) == 1

    # CLI `consume --max-iterations 1` launches dedicated AI daemon thread and processes AI RPC
    cli_reply_key = "pulse:rpc:reply:air_cli_thread"
    publish_event(
        stores.redis,
        STREAM_AI_REQUESTS,
        StreamEnvelope.create(
            "qa.ask",
            {
                "request_id": "air_cli_thread",
                "reply_key": cli_reply_key,
                "user_id": "usr_1",
                "scope_type": "event",
                "scope_id": "evt_passed_1",
                "question": "普及率是多少？",
            },
            producer="api-java",
        ),
    )
    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )
    monkeypatch.setattr(
        "pulsehub_worker.ai.safety.DeepSeekLlmClient",
        lambda _settings: _DualLlm(),
    )
    assert cli_main(["consume", "--max-iterations", "1", "--consumer", "cli-test"]) == 0
    cli_popped = stores.redis.blpop(cli_reply_key, timeout=1)
    assert cli_popped is not None
    assert json.loads(cli_popped[1])["ok"] is True


def test_consume_ai_requests_forever_retries_transient_group_init_failure(monkeypatch) -> None:
    from pulsehub_worker.bus.streams import consume_ai_requests_forever

    stores = make_fake_stores()
    _seed_corpus(stores)

    orig_xgroup_create = stores.redis.xgroup_create
    attempts = {"count": 0}

    def _flaky_xgroup_create(stream: str, group: str, id: str = "0", mkstream: bool = True) -> bool:
        attempts["count"] += 1
        if attempts["count"] == 1:
            raise ConnectionError("redis starting up")
        return orig_xgroup_create(stream, group, id=id, mkstream=mkstream)

    monkeypatch.setattr(stores.redis, "xgroup_create", _flaky_xgroup_create)

    reply_key = "pulse:rpc:reply:air_retry_init"
    publish_event(
        stores.redis,
        STREAM_AI_REQUESTS,
        StreamEnvelope.create(
            "qa.ask",
            {
                "request_id": "air_retry_init",
                "reply_key": reply_key,
                "user_id": "usr_1",
                "scope_type": "event",
                "scope_id": "evt_passed_1",
                "question": "普及率是多少？",
            },
            producer="api-java",
        ),
    )

    class _OkLlm:
        def complete_json(
            self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None
        ):
            return json.dumps(
                {
                    "insufficient_evidence": False,
                    "safety_status": "passed",
                    "answer": "普及率为85% [A1-S1]。",
                    "key_points": [{"text": "普及率85%。", "cite_id": "A1-S1"}],
                }
            )

    stats = consume_ai_requests_forever(stores, _OkLlm(), block_ms=0, max_iterations=2)
    assert attempts["count"] == 2
    assert stats.acked == 1
    popped = stores.redis.blpop(reply_key, timeout=1)
    assert popped is not None
    assert json.loads(popped[1])["ok"] is True


def test_handle_ai_request_guards_malformed_json_and_invalid_reply_key() -> None:
    stores = make_fake_stores()

    # 1) Unparseable non-JSON payload has no reply_key -> raises so consumer routes poison pill to DLQ
    bad_json_env = StreamEnvelope.create("qa.ask", "{not-json", producer="api-java")
    with pytest.raises(ValueError):
        handle_ai_request(stores, bad_json_env)

    # 2) Valid JSON with valid reply_key that fails schema validation -> replies immediately (no 40s BLPOP hang)
    err_reply_key = "pulse:rpc:reply:air_bad_schema"
    bad_schema_env = StreamEnvelope.create(
        "qa.ask",
        {"reply_key": err_reply_key, "scope_type": "invalid_scope"},
        producer="api-java",
    )
    res_bad_schema = handle_ai_request(stores, bad_schema_env)
    assert res_bad_schema["ok"] is False
    assert res_bad_schema["error_code"] == "INTERNAL_ERROR"
    popped = stores.redis.blpop(err_reply_key, timeout=1)
    assert popped is not None
    assert json.loads(popped[1])["error_code"] == "INTERNAL_ERROR"

    # 3) Valid JSON with disallowed reply_key prefix must NOT write to Redis
    bad_key = "pulse:auth:revoked_jti:hijack"
    bad_key_env = StreamEnvelope.create(
        "qa.ask",
        {
            "request_id": "air_bad_key",
            "reply_key": bad_key,
            "user_id": "usr_1",
            "scope_type": "event",
            "scope_id": "evt_1",
            "question": "测试",
        },
        producer="api-java",
    )
    res_bad_key = handle_ai_request(stores, bad_key_env)
    assert res_bad_key["ok"] is False
    assert res_bad_key["error_code"] == "INVALID_REPLY_KEY"
    assert bad_key not in stores.redis.lists


def test_qa_engine_library_scope_isolation_empty_and_fail_closed() -> None:
    stores = make_fake_stores()
    _seed_corpus(stores)

    # 1) Strictly scoped to radar_event_ids; never leaks evt_passed_2 even when vector matches it.
    class _CaptureLlm(_SpyLlm):
        def __init__(self, response: Any) -> None:
            super().__init__(response=response)
            self.last_user_prompt = ""

        def complete_json(
            self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None
        ):
            self.last_user_prompt = user_prompt
            return super().complete_json(
                system_prompt, user_prompt, model=model, temperature=temperature, max_tokens=max_tokens
            )

    llm = _CaptureLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "重点行业数字化研发工具普及率已达到85% [A1-S2]。",
                "key_points": [{"text": "数字化研发工具普及率达85%。", "cite_id": "A1-S2"}],
            }
        )
    )
    # Vector aligns perfectly with evt_passed_2 (art_p3: [0, 1, 0]), outside the library scope.
    ai_tech_embedder = _StaticEmbedder([0.0, 1.0, 0.0])

    res = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="政策收藏",
            question="数字化转型的核心进展是什么？",
            radar_event_ids=["evt_passed_1"],
        ),
        llm=llm,
        embedder=ai_tech_embedder,
    )
    assert res["ok"] is True
    data = res["data"]
    assert data["scope_type"] == "library"
    assert data["scope_id"] == "政策收藏"
    assert data["insufficient_evidence"] is False
    assert llm.calls == 1
    assert "开源多语言向量模型" not in llm.last_user_prompt
    assert "art_p3" not in {c["article_id"] for c in data["citations"]}
    assert data["citations"][0]["event_id"] == "evt_passed_1"

    log_doc = stores.qa_logs.find_one({"qa_id": data["qa_id"]})
    assert log_doc is not None
    assert log_doc["scope_type"] == "library"
    assert log_doc["scope_id"] == "政策收藏"

    # 2) Empty radar_event_ids short-circuits with insufficient_evidence=True and ZERO LLM calls.
    spy_llm = _SpyLlm(response="{}")
    res_empty = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="有哪些最新动态？",
            radar_event_ids=[],
        ),
        llm=spy_llm,
        embedder=_StaticEmbedder([1.0, 0.0, 0.0]),
    )
    assert res_empty["ok"] is True
    assert res_empty["data"]["scope_type"] == "library"
    assert res_empty["data"]["scope_id"] == "all"
    assert res_empty["data"]["insufficient_evidence"] is True
    assert res_empty["data"]["answer"] == INSUFFICIENT_EVIDENCE_ANSWER
    assert res_empty["data"]["citations"] == []
    assert spy_llm.calls == 0

    # 3) Fail-Closed rejects blocked/pending events even when explicitly passed in radar_event_ids.
    res_blocked = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="这些收藏事件说了什么？",
            radar_event_ids=["evt_blocked_1", "evt_pending_1"],
        ),
        llm=spy_llm,
        embedder=_StaticEmbedder([1.0, 0.0, 0.0]),
    )
    assert res_blocked["ok"] is True
    assert res_blocked["data"]["insufficient_evidence"] is True
    assert res_blocked["data"]["citations"] == []
    assert spy_llm.calls == 0

    # 4) Double Fail-Closed: events doc blocked/pending overrides passed cluster/article.
    stores.events.update_one(
        {"cluster_id": "evt_passed_1"},
        {"$set": {"safety_status": "blocked"}},
    )
    res_ev_blocked = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="政策收藏",
            question="普及率是多少？",
            radar_event_ids=["evt_passed_1"],
        ),
        llm=spy_llm,
        embedder=_StaticEmbedder([1.0, 0.0, 0.0]),
    )
    assert res_ev_blocked["ok"] is True
    assert res_ev_blocked["data"]["insufficient_evidence"] is True
    assert res_ev_blocked["data"]["citations"] == []
    assert spy_llm.calls == 0

    # 5) Resolve event_id != cluster_id via stores.events (and still Fail-Closed if alias is blocked).
    stores.events.update_one(
        {"event_id": "evt_passed_1"},
        {"$set": {"safety_status": "passed"}},
    )
    stores.events.insert_one(
        {
            "event_id": "evt_alias_passed",
            "cluster_id": "evt_passed_2",
            "channel_key": "ai_tech",
            "title": "开源多语言向量模型更新",
            "safety_status": "passed",
            "published_at": datetime(2026, 11, 26, 1, 0, 0, tzinfo=timezone.utc),
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_alias_blocked",
            "cluster_id": "evt_passed_1",
            "channel_key": "policy_macro",
            "title": "被拦截别名事件",
            "safety_status": "blocked",
            "published_at": datetime(2026, 11, 26, 1, 0, 0, tzinfo=timezone.utc),
        }
    )
    alias_llm = _CaptureLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "新一代开源嵌入模型默认输出1024维向量 [A1-S1]。",
                "key_points": [{"text": "默认输出1024维向量。", "cite_id": "A1-S1"}],
            }
        )
    )
    res_alias = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="AI关注",
            question="向量模型输出多少维？",
            radar_event_ids=["evt_alias_passed", "evt_alias_blocked"],
        ),
        llm=alias_llm,
        embedder=_StaticEmbedder([0.0, 1.0, 0.0]),
    )
    assert res_alias["ok"] is True
    assert res_alias["data"]["insufficient_evidence"] is False
    assert "evt_passed_2" in {c["event_id"] for c in res_alias["data"]["citations"]}
    assert "制造业数字化转型" not in alias_llm.last_user_prompt

    # 6) End-to-end RPC envelope check for scope_type="library".
    stores.events.update_one(
        {"cluster_id": "evt_passed_1"},
        {"$set": {"safety_status": "passed"}},
    )
    reply_key = "pulse:rpc:reply:air_lib_qa"
    rpc_res = handle_ai_request(
        stores,
        StreamEnvelope.create(
            "qa.ask",
            {
                "request_id": "air_lib_qa",
                "reply_key": reply_key,
                "user_id": "usr_1",
                "scope_type": "library",
                "scope_id": "all",
                "question": "普及率是多少？",
                "radar_event_ids": ["evt_passed_1", "evt_blocked_1"],
            },
            producer="api-java",
        ),
        llm=llm,
        embedder=_StaticEmbedder([1.0, 0.0, 0.0]),
    )
    assert rpc_res["ok"] is True
    assert rpc_res["data"]["scope_type"] == "library"
    assert rpc_res["data"]["scope_id"] == "all"
    assert rpc_res["data"]["citations"][0]["event_id"] == "evt_passed_1"
    popped = stores.redis.blpop(reply_key, timeout=1)
    assert popped is not None
    assert json.loads(popped[1])["data"]["scope_type"] == "library"


def test_qa_engine_library_scope_never_backfills_unrelated_articles() -> None:
    from pulsehub_worker.config import WorkerSettings

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 26, 2, 0, 0, tzinfo=timezone.utc)

    # Seed 4 passed events in the user's library: 1 semiconductor hit + 3 unrelated topics.
    items = [
        ("evt_semi", "art_semi", "光刻机国产替代取得新进展", "极紫外光刻光源研发推进。", "光刻机核心光学组件完成ASML对标验证。", [1.0, 0.0, 0.0], 3001),
        ("evt_agri", "art_agri", "早稻春播面积稳步扩大", "南方早稻播种进度加快。", "农业农村部部署早稻田间水肥管理工作。", [0.0, 1.0, 0.0], 3002),
        ("evt_tour", "art_tour", "暑期出境游签证预约升温", "欧洲航线航班量恢复。", "多家在线旅游平台推出免签目的地线路。", [0.0, 0.0, 1.0], 3003),
        ("evt_spor", "art_spor", "城市马拉松报名人数创新高", "赛事将于下月鸣枪。", "本届城市马拉松设置全程与半程组别。", [-1.0, 0.0, 0.0], 3004),
    ]
    for idx, (eid, aid, title, summary, content, vec, point_id) in enumerate(items):
        ts = now - timedelta(minutes=idx)
        stores.event_clusters.insert_one(
            {
                "cluster_id": eid,
                "channel_key": "ai_tech",
                "representative_title": title,
                "article_ids": [aid],
                "safety_status": "passed",
                "summary_status": "ready",
                "last_active_at": ts,
                "updated_at": ts,
            }
        )
        stores.events.insert_one(
            {
                "event_id": eid,
                "cluster_id": eid,
                "channel_key": "ai_tech",
                "title": title,
                "safety_status": "passed",
                "published_at": ts,
            }
        )
        stores.raw_articles.insert_one(
            {
                "article_id": aid,
                "source_id": "src_test",
                "source_name": "测试媒体",
                "url": f"https://example.com/{aid}.html",
                "canonical_url": f"https://example.com/{aid}.html",
                "title": title,
                "summary": summary,
                "content_clean": content,
                "content_len": len(content),
                "channel_key": "ai_tech",
                "cluster_id": eid,
                "safety_status": "passed",
                "published_at": ts,
                "qdrant_point_id": point_id,
            }
        )
        stores.qdrant.upsert(
            stores.qdrant_collection,
            [
                {
                    "id": point_id,
                    "vector": vec,
                    "payload": {
                        "article_id": aid,
                        "cluster_id": eid,
                        "channel_key": "ai_tech",
                        "safety_status": "passed",
                    },
                }
            ],
        )

    all_ids = [item[0] for item in items]
    settings = WorkerSettings()

    # 1) Qdrant returns 1 semantic hit (art_semi): must NOT backfill the 3 unrelated articles.
    req_hit = QaRequest(
        user_id="usr_1",
        scope_type="library",
        scope_id="all",
        question="光刻机有哪些突破？",
        radar_event_ids=all_ids,
    )
    loaded = _load_radar_scope_articles(stores, settings, req_hit, _StaticEmbedder([1.0, 0.0, 0.0]))
    assert [a["article_id"] for a in loaded] == ["art_semi"]

    class _CaptureLlm(_SpyLlm):
        def __init__(self, response: Any) -> None:
            super().__init__(response=response)
            self.last_user_prompt = ""

        def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
            self.last_user_prompt = user_prompt
            return super().complete_json(
                system_prompt, user_prompt, model=model, temperature=temperature, max_tokens=max_tokens
            )

    llm = _CaptureLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "极紫外光刻光源研发推进 [A1-S1]。",
                "key_points": [{"text": "光刻机核心组件完成验证。", "cite_id": "A1-S1"}],
            }
        )
    )
    res_hit = answer_question(stores, req_hit, llm=llm, embedder=_StaticEmbedder([1.0, 0.0, 0.0]))
    assert res_hit["ok"] is True
    assert llm.calls == 1
    assert "光刻机" in llm.last_user_prompt
    for unrelated_title in ("早稻春播", "暑期出境游", "城市马拉松"):
        assert unrelated_title not in llm.last_user_prompt

    # 2) Qdrant hits exist in scope but NONE match by_id -> falls through to lexical filter.
    orig_search = stores.qdrant_store.search_passed_articles
    stores.qdrant_store.search_passed_articles = lambda *a, **kw: [
        {"payload": {"article_id": "art_ghost_not_in_mongo"}, "score": 0.99}
    ]
    try:
        req_ghost = QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="asml 光刻进展",
            radar_event_ids=all_ids,
        )
        loaded_ghost = _load_radar_scope_articles(
            stores, settings, req_ghost, _StaticEmbedder([1.0, 0.0, 0.0])
        )
        assert [a["article_id"] for a in loaded_ghost] == ["art_semi"]
    finally:
        stores.qdrant_store.search_passed_articles = orig_search

    # 3) Qdrant unavailable -> lexical match returns ONLY matching article(s) (case-insensitive).
    orig_qdrant = stores.qdrant
    stores.qdrant = None
    try:
        req_lex = QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="asml 光刻进展",
            radar_event_ids=all_ids,
        )
        loaded_lex = _load_radar_scope_articles(stores, settings, req_lex, None)
        assert [a["article_id"] for a in loaded_lex] == ["art_semi"]

        # 4) Qdrant unavailable + zero lexical overlap -> [] and insufficient_evidence=True without LLM call.
        req_none = QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="火星殖民地核聚变反应堆功率？",
            radar_event_ids=all_ids,
        )
        assert _load_radar_scope_articles(stores, settings, req_none, None) == []

        spy_llm = _SpyLlm(response="{}")
        res_none = answer_question(stores, req_none, llm=spy_llm, embedder=None)
        assert res_none["ok"] is True
        assert res_none["data"]["insufficient_evidence"] is True
        assert res_none["data"]["answer"] == INSUFFICIENT_EVIDENCE_ANSWER
        assert res_none["data"]["citations"] == []
        assert spy_llm.calls == 0

        # 5) Empty/stop-char-only question -> [] without LLM call.
        req_stop = QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="是什么呢？",
            radar_event_ids=all_ids,
        )
        assert _load_radar_scope_articles(stores, settings, req_stop, None) == []
    finally:
        stores.qdrant = orig_qdrant

    # 6) Qdrant/embedder raises + zero lexical overlap -> [] and insufficient_evidence=True without LLM call.
    spy_llm_err = _SpyLlm(response="{}")
    res_err_none = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="深海潜航器钛合金焊接工艺？",
            radar_event_ids=all_ids,
        ),
        llm=spy_llm_err,
        embedder=_StaticEmbedder(exc=RuntimeError("embedder down")),
    )
    assert res_err_none["ok"] is True
    assert res_err_none["data"]["insufficient_evidence"] is True
    assert res_err_none["data"]["citations"] == []
    assert spy_llm_err.calls == 0

    # 7) Radar scope keeps existing backfill behavior (regression guard for Slice 2 scope boundary).
    req_radar = QaRequest(
        user_id="usr_1",
        scope_type="radar",
        scope_id="rad_1",
        question="光刻机有哪些突破？",
        radar_event_ids=all_ids,
    )
    loaded_radar = _load_radar_scope_articles(
        stores, settings, req_radar, _StaticEmbedder([1.0, 0.0, 0.0])
    )
    assert loaded_radar[0]["article_id"] == "art_semi"
    assert len(loaded_radar) == 4


def test_qa_engine_library_overview_covers_all_saved_clusters_and_adds_scope_note() -> None:
    from pulsehub_worker.ai.qa_engine import _is_library_overview_question

    # Positive: pure collection-wide overview / starter questions.
    assert _is_library_overview_question("帮我梳理收藏夹里有哪些主要主题？") is True
    assert _is_library_overview_question("目前披露了哪些关键数据或时间节点？") is True
    assert _is_library_overview_question("有哪些值得持续跟踪的后续进展？") is True
    assert _is_library_overview_question("这些收藏事件有哪些共性进展？") is True
    # Negative: specific entity or topic questions must NOT bypass semantic/lexical filtering.
    assert _is_library_overview_question("英伟达披露了哪些关键数据？") is False
    assert _is_library_overview_question("金属镓处罚金额是多少？") is False
    assert _is_library_overview_question("关于火星殖民的最新进展") is False

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 12, 30, 1, 0, 0, tzinfo=timezone.utc)
    items = [
        ("evt_1", "art_1", "消费品以旧换新销售超2.2万亿元", "以旧换新带动销售。", "商务部披露1-11月消费品以旧换新带动销售超2.2万亿元。", [1.0, 0.0, 0.0], 4001),
        ("evt_2", "art_2", "外交部回应美芯片管制", "回应半导体管制。", "外交部就美国半导体出口管制法案作出回应。", [0.0, 1.0, 0.0], 4002),
        ("evt_3", "art_3", "两部门部署数据赋能服务业", "数据要素行动。", "发改委与国家数据局印发数据赋能服务业扩能提质行动。", [0.0, 0.0, 1.0], 4003),
        ("evt_4", "art_4", "商务部处罚违规出口金属镓企业", "行政处罚通报。", "商务部对两家擅自出口金属镓企业作出罚款。", [-1.0, 0.0, 0.0], 4004),
        ("evt_5", "art_5", "英伟达披露CEO接班人规划", "书面接班文件。", "黄仁勋表示已将英伟达接班人规划写成书面文件。", [0.0, -1.0, 0.0], 4005),
    ]
    for idx, (eid, aid, title, summary, content, vec, pid) in enumerate(items):
        ts = now - timedelta(minutes=idx)
        stores.event_clusters.insert_one(
            {
                "cluster_id": eid,
                "channel_key": "policy_macro",
                "representative_title": title,
                "article_ids": [aid],
                "safety_status": "passed",
                "summary_status": "ready",
                "last_active_at": ts,
                "updated_at": ts,
            }
        )
        stores.events.insert_one(
            {
                "event_id": eid,
                "cluster_id": eid,
                "channel_key": "policy_macro",
                "title": title,
                "safety_status": "passed",
                "published_at": ts,
            }
        )
        stores.raw_articles.insert_one(
            {
                "article_id": aid,
                "source_id": "src_test",
                "source_name": "测试媒体",
                "url": f"https://example.com/{aid}.html",
                "title": title,
                "summary": summary,
                "content_clean": content,
                "content_len": len(content),
                "cluster_id": eid,
                "safety_status": "passed",
                "published_at": ts,
                "fetched_at": ts,
            }
        )
        stores.qdrant.upsert(
            stores.qdrant_collection,
            [
                {
                    "id": pid,
                    "vector": vec,
                    "payload": {
                        "article_id": aid,
                        "cluster_id": eid,
                        "channel_key": "policy_macro",
                        "safety_status": "passed",
                    },
                }
            ],
        )

    class _CaptureLlm(_SpyLlm):
        def __init__(self, response: Any) -> None:
            super().__init__(response=response)
            self.last_user_prompt = ""

        def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
            self.last_user_prompt = user_prompt
            return super().complete_json(
                system_prompt, user_prompt, model=model, temperature=temperature, max_tokens=max_tokens
            )

    # Even when the query vector aligns with only evt_1, overview Q&A sees all 5 saved clusters.
    spy_llm = _CaptureLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "contains_investment_advice": False,
                "answer": "当前收藏涵盖消费品以旧换新[A1-S1]、芯片管制[A2-S1]与英伟达接班人规划[A5-S1]等独立议题。",
                "key_points": [
                    {"text": "消费品以旧换新带动销售超2.2万亿元", "cite_id": "A1-S1"},
                    {"text": "英伟达已形成书面CEO接班人规划", "cite_id": "A5-S1"},
                ],
            },
            ensure_ascii=False,
        )
    )
    res = answer_question(
        stores,
        QaRequest(
            user_id="usr_1",
            scope_type="library",
            scope_id="all",
            question="帮我梳理收藏夹里有哪些主要主题？",
            radar_event_ids=[x[0] for x in items],
        ),
        llm=spy_llm,
        embedder=_StaticEmbedder([1.0, 0.0, 0.0]),
    )
    assert res["ok"] is True
    assert res["data"]["insufficient_evidence"] is False
    assert "作用域说明：以下【参考报道素材】即为当前用户情报库" in spy_llm.last_user_prompt
    for expected_snippet in ("以旧换新", "芯片管制", "数据赋能服务业", "金属镓", "英伟达"):
        assert expected_snippet in spy_llm.last_user_prompt


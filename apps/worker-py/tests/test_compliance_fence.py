"""Offline tests for Python worker user-input & legacy-radar compliance fence (Tier-1 + Tier-2)."""

from __future__ import annotations

import math
from datetime import datetime, timezone

import pytest

from fakes import make_fake_stores
from pulsehub_worker.ai.compare_engine import EventsCompareRequest, compare_events
from pulsehub_worker.ai.digest_engine import RadarDigestRequest, generate_radar_digest
from pulsehub_worker.ai.qa_engine import QaRequest, answer_question
from pulsehub_worker.ai.search_engine import semantic_search_events
from pulsehub_worker.ai.sensitive_guard import get_compiled_lexicon
from pulsehub_worker.bus.streams import (
    STREAM_DLQ,
    STREAM_RADAR_MATCHES,
    STREAM_RADAR_SYNC,
    StreamEnvelope,
    consume_radar_sync,
    publish_event,
)
from pulsehub_worker.pipeline.radar_matcher import (
    match_event_against_radars,
    radar_point_id,
    sync_radar_rule,
)


def _unit_vec(angle_deg: float = 0.0, dim: int = 8) -> list[float]:
    rad = math.radians(angle_deg)
    return [math.cos(rad), math.sin(rad)] + [0.0] * (dim - 2)


class _SpyEmbedder:
    def __init__(self, vec: list[float] | None = None) -> None:
        self.vec = vec or _unit_vec(0.0)
        self.calls = 0

    def embed_texts(self, texts):
        self.calls += 1
        return [list(self.vec) for _ in texts]


class _SpyLlm:
    def __init__(self, response=None) -> None:
        self.response = response or {}
        self.calls = 0

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        self.calls += 1
        return self.response


def _sample_leader_name() -> str:
    lex = get_compiled_lexicon()
    assert lex.leader_names, "expected tier2 leader_names in lexicon"
    return lex.leader_names[0]


def _sample_blocked_fragment() -> str:
    lex = get_compiled_lexicon()
    assert lex.trend_blocked_fragments, "expected trend_blocked_fragments in lexicon"
    return next(iter(sorted(lex.trend_blocked_fragments)))


def _seed_passed_event(
    stores,
    *,
    cluster_id: str = "evt_tech_01",
    title: str = "DeepSeek 发布新一代开源推理模型",
    summary_lead: str = "多卡算力效率显著提升，企业级部署成本下降。",
    channel_key: str = "ai_tech",
    vec: list[float] | None = None,
) -> None:
    now = datetime.now(timezone.utc)
    v = vec or _unit_vec(0.0)
    stores.event_clusters.insert_one(
        {
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "representative_title": title,
            "safety_status": "passed",
            "summary_status": "ready",
            "centroid_vector": v,
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": cluster_id,
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "title": title,
            "summary_lead": summary_lead,
            "safety_status": "passed",
            "summary_status": "ready",
            "heat_score": 88.0,
            "source_names": ["新华社"],
            "published_at": now,
            "updated_at": now,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": f"art_{cluster_id}",
            "cluster_id": cluster_id,
            "source_id": "xinhua",
            "source_name": "新华社",
            "channel_key": channel_key,
            "title": title,
            "summary": summary_lead,
            "content_clean": f"{title}。{summary_lead}",
            "content_len": len(title) + len(summary_lead),
            "url": f"https://example.com/{cluster_id}",
            "safety_status": "passed",
            "published_at": now,
            "fetched_at": now,
        }
    )
    stores.qdrant_store.upsert_article_vector(
        abs(hash(cluster_id)) % 100000 + 1,
        v,
        {
            "article_id": f"art_{cluster_id}",
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "safety_status": "passed",
        },
    )


def _blocked_input_cases() -> list[tuple[str, str]]:
    return [
        ("leader_name", _sample_leader_name()),
        ("blocked_fragment", _sample_blocked_fragment()),
        ("tier1_obfuscated", "台.独"),
    ]


@pytest.mark.parametrize("kind,term", _blocked_input_cases())
def test_sync_radar_rule_blocks_disallowed_rule_deletes_vector_and_disables_without_dlq(
    kind: str, term: str
) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_passed_event(stores)
    spy = _SpyEmbedder()

    radar_id = f"rdr_blocked_{kind}"
    point_id = radar_point_id(radar_id)
    stores.qdrant_store.upsert_radar_vector(
        point_id,
        _unit_vec(0.0),
        {"radar_id": radar_id, "user_id": "usr_1", "channel_keys": [], "enabled": True},
    )
    stores.mongo_db["radar_rules"].insert_one(
        {
            "radar_id": radar_id,
            "user_id": "usr_1",
            "name": term if kind == "leader_name" else "合规测试雷达",
            "semantic_query": "跟踪科技与算力动态",
            "keywords": [term] if kind == "blocked_fragment" else ["算力"],
            "entities": [term] if kind == "tier1_obfuscated" else [],
            "channel_keys": [],
            "min_match_score": 0.5,
            "enabled": True,
            "qdrant_point_id": point_id,
            "last_sync_status": "synced",
        }
    )

    env = StreamEnvelope.create(
        "radar.upserted",
        {"radar_id": radar_id, "user_id": "usr_1", "action": "upsert"},
        producer="api-java",
    )
    outcome = sync_radar_rule(stores, env, embedder=spy)

    assert outcome.action == "blocked"
    assert outcome.point_id is None
    assert outcome.matches_published == 0
    assert outcome.sync_status == "pending"
    assert spy.calls == 0

    stored = stores.mongo_store.get_radar(radar_id)
    assert stored is not None
    assert stored["enabled"] is False
    assert stored["qdrant_point_id"] is None
    assert stored["last_sync_status"] == "pending"
    assert stores.qdrant_store.search_matching_radars(_unit_vec(0.0), channel_key="ai_tech") == []
    assert stores.redis.streams.get(STREAM_RADAR_MATCHES, []) == []

    # Re-publish via stream consumer -> ACKed cleanly, zero DLQ messages
    publish_event(stores.redis, STREAM_RADAR_SYNC, env)
    stats = consume_radar_sync(stores, embedder=spy, max_iterations=1, block_ms=0)
    assert stats.acked == 1
    assert stats.retried == 0
    assert stats.dlq_routed == 0
    assert stores.redis.streams.get(STREAM_DLQ, []) == []


def test_sync_and_match_skip_legacy_blocked_radar_while_allowing_benign_radar() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_passed_event(stores, cluster_id="evt_ai_match")
    spy = _SpyEmbedder()

    leader = _sample_leader_name()
    stores.mongo_db["radar_rules"].insert_one(
        {
            "radar_id": "rdr_legacy_bad",
            "user_id": "usr_1",
            "name": f"追踪{leader}动态",
            "semantic_query": "DeepSeek 开源推理模型",
            "keywords": ["DeepSeek"],
            "entities": [],
            "channel_keys": [],
            "min_match_score": 0.4,
            "enabled": True,
            "qdrant_point_id": None,
        }
    )
    stores.mongo_db["radar_rules"].insert_one(
        {
            "radar_id": "rdr_benign_ai",
            "user_id": "usr_2",
            "name": "AI 开源模型追踪",
            "semantic_query": "关注大模型与算力基础设施",
            "keywords": ["DeepSeek", "算力"],
            "entities": [],
            "channel_keys": ["ai_tech"],
            "min_match_score": 0.5,
            "enabled": True,
            "qdrant_point_id": None,
        }
    )

    # Sync benign radar normally
    benign_env = StreamEnvelope.create(
        "radar.upserted",
        {"radar_id": "rdr_benign_ai", "user_id": "usr_2", "action": "upsert"},
        producer="api-java",
    )
    benign_outcome = sync_radar_rule(stores, benign_env, embedder=spy)
    assert benign_outcome.action == "upserted"
    assert benign_outcome.sync_status == "synced"
    assert spy.calls >= 1

    # Match event against radars: only benign radar matches; legacy blocked radar is skipped
    report = match_event_against_radars(stores, "evt_ai_match", embedder=spy)
    matched_ids = [m["radar_id"] for m in report.matches]
    assert matched_ids == ["rdr_benign_ai"]
    assert "rdr_legacy_bad" not in matched_ids


@pytest.mark.parametrize("kind,term", _blocked_input_cases())
def test_search_qa_compare_digest_block_user_inputs(kind: str, term: str) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_passed_event(stores, cluster_id="evt_c1")
    _seed_passed_event(stores, cluster_id="evt_c2", title="芯片算力供应链扩容")
    spy_embed = _SpyEmbedder()
    spy_llm = _SpyLlm()

    # 1. semantic_search_events
    search_res = semantic_search_events(stores.mongo_db, stores.qdrant_store, spy_embed, term)
    assert search_res == {"status": "blocked", "mode": "blocked", "hits": []}
    assert spy_embed.calls == 0

    # 2. answer_question
    qa_res = answer_question(
        stores,
        QaRequest(user_id="usr_1", scope_type="global", question=term),
        llm=spy_llm,
        embedder=spy_embed,
    )
    assert qa_res["ok"] is True
    assert qa_res["data"]["safety_status"] == "refused"
    assert qa_res["data"]["question"] != term
    assert spy_llm.calls == 0

    # 3. compare_events
    cmp_res = compare_events(
        stores,
        EventsCompareRequest(user_id="usr_1", event_ids=["evt_c1", "evt_c2"], focus=term),
        llm=spy_llm,
    )
    assert cmp_res["ok"] is True
    assert cmp_res["data"]["status"] == "refused"
    assert cmp_res["data"]["safety_status"] == "refused"
    assert spy_llm.calls == 0

    # 4. generate_radar_digest (name and semantic_query)
    dg_name_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_1",
            radar_id=f"rdr_{kind}",
            radar_name=term,
            semantic_query="正常科技跟踪",
            event_ids=["evt_c1"],
        ),
        llm=spy_llm,
    )
    assert dg_name_res["ok"] is False
    assert dg_name_res["error_code"] == "SAFETY_REFUSED"

    dg_sem_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_1",
            radar_id=f"rdr_{kind}_sem",
            radar_name="AI 追踪",
            semantic_query=term,
            event_ids=["evt_c1"],
        ),
        llm=spy_llm,
    )
    assert dg_sem_res["ok"] is False
    assert dg_sem_res["error_code"] == "SAFETY_REFUSED"
    assert spy_llm.calls == 0


def test_benign_tech_finance_inputs_pass_all_engines() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    _seed_passed_event(stores, cluster_id="evt_b1")
    _seed_passed_event(stores, cluster_id="evt_b2", title="半导体设备营收同比增长15%")
    spy_embed = _SpyEmbedder()

    # Search passes
    search_res = semantic_search_events(
        stores.mongo_db, stores.qdrant_store, spy_embed, "半导体设备与开源推理模型"
    )
    assert search_res["status"] == "ok"
    assert search_res["mode"] == "hybrid_vector"
    assert len(search_res["hits"]) == 2

    # Q&A passes to LLM
    qa_llm = _SpyLlm(
        {
            "insufficient_evidence": False,
            "safety_status": "passed",
            "contains_investment_advice": False,
            "answer": "DeepSeek 发布新一代开源推理模型，降低了部署成本[A1-S1]。",
            "key_points": [{"text": "开源推理模型降低企业成本", "cite_id": "A1-S1"}],
        }
    )
    qa_res = answer_question(
        stores,
        QaRequest(user_id="usr_1", scope_type="event", scope_id="evt_b1", question="这次发布有哪些进展？"),
        llm=qa_llm,
        embedder=spy_embed,
    )
    assert qa_res["ok"] is True
    assert qa_res["data"]["safety_status"] == "passed"
    assert qa_llm.calls == 1

    # Compare passes to LLM
    cmp_llm = _SpyLlm(
        {
            "safety_status": "passed",
            "contains_investment_advice": False,
            "contains_stock_recommendation": False,
            "title": "AI 模型与半导体设备进展对比",
            "executive_summary": "两起事件均反映算力与上游产业链持续推进。",
            "common_threads": ["均涉及算力产业链"],
            "key_differences": [],
            "event_matrix": [],
        }
    )
    cmp_res = compare_events(
        stores,
        EventsCompareRequest(user_id="usr_1", event_ids=["evt_b1", "evt_b2"], focus="产业影响对比"),
        llm=cmp_llm,
    )
    assert cmp_res["ok"] is True
    assert cmp_res["data"]["status"] == "ok"
    assert cmp_llm.calls == 1

    # Digest passes to LLM
    dg_llm = _SpyLlm(
        {
            "contains_investment_advice": False,
            "contains_stock_recommendation": False,
            "summary": "本周 AI 开源模型与半导体设备均保持进展[A1-S1]。",
            "key_changes": [{"fact": "推理模型部署成本下降", "event_id": "evt_b1", "cite_id": "A1-S1"}],
        }
    )
    stores.mongo_db["radar_rules"].insert_one(
        {"radar_id": "rdr_b1", "user_id": "usr_1", "name": "AI 与半导体", "enabled": True}
    )
    dg_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_1",
            radar_id="rdr_b1",
            radar_name="AI 与半导体",
            semantic_query="追踪大模型与芯片产业链进展",
            event_ids=["evt_b1", "evt_b2"],
        ),
        llm=dg_llm,
    )
    assert dg_res["ok"] is True
    assert dg_llm.calls == 1

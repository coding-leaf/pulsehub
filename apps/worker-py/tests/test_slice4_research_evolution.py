"""Offline tests for Slice 4: Event Evolution, Heat Spike Alerts, Multi-Turn Q&A, and Compare RPC."""

from __future__ import annotations

import json
import re
from datetime import datetime, timedelta, timezone

from fakes import make_fake_stores
from pulsehub_worker.ai.compare_engine import EventsCompareRequest, compare_events
from pulsehub_worker.ai.qa_engine import QaRequest, QaTurn, answer_question
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.bus.keys import STREAM_AI_REQUESTS, STREAM_RADAR_MATCHES
from pulsehub_worker.bus.rpc import consume_ai_requests_once
from pulsehub_worker.bus.streams import StreamEnvelope, publish_event
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.pipeline.clustering import cluster_new_articles
from pulsehub_worker.pipeline.radar_matcher import match_event_against_radars


class _StaticEmbedder:
    def __init__(self, vec: list[float] | None = None) -> None:
        self.vec = vec or [1.0, 0.0, 0.0, 0.0]

    def embed_texts(self, texts):
        return [list(self.vec) for _ in texts]


class _SpyLlm:
    def __init__(self, response: str) -> None:
        self.response = response
        self.calls = 0
        self.last_user_prompt = ""

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        self.calls += 1
        self.last_user_prompt = user_prompt
        return self.response


def test_clustering_evolution_bump_heat_spike_and_summarizer_version_tracking() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)

    # Start with a ready passed cluster having 1 article, 1 source, heat=24.5
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_evo_01",
            "channel_key": "ai_tech",
            "representative_title": "开源大模型发布",
            "article_count": 1,
            "distinct_sources": 1,
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "article_ids": ["art_base"],
            "centroid_vector": [1.0, 0.0, 0.0, 0.0],
            "heat_score": 24.5,
            "safety_status": "passed",
            "summary_status": "ready",
            "evolution_version": 1,
            "last_summarized_article_count": 1,
            "last_summarized_source_count": 1,
            "first_seen_at": now - timedelta(hours=2),
            "last_active_at": now - timedelta(hours=1),
            "updated_at": now - timedelta(hours=1),
        }
    )

    # Add 2 articles from 2 new sources -> distinct_sources rises 1 -> 3 (delta >= 2), heat jumps to 73.5 (delta 49 >= 25!)
    for idx, (sid, sname) in enumerate([("qbitai", "量子位"), ("kr36", "36氪")], start=1):
        art = clean_article(
            RawCandidate(
                source_id=sid,
                source_name=sname,
                url=f"https://example.com/evo/{idx}.html",
                title=f"跟进报道 {idx}",
                summary="开源大模型基准测试突破。",
                published_at_raw=now,
                channel_key="ai_tech",
            ),
            now=now,
        )
        upsert_article_mongo_first(stores, art, now=now)

    cluster_new_articles(stores, _StaticEmbedder(), now=now)
    updated = stores.event_clusters.find_one({"cluster_id": "evt_evo_01"})
    assert updated["evolution_version"] == 2
    assert updated["summary_status"] == "pending"
    assert updated["heat_spike_delta"] >= 25.0
    assert updated["heat_score"] >= 70.0
    assert updated["prev_heat_score"] == 24.5

    # Stage-2 re-summarization preserves evolution_version=2 and records last_summarized counts
    llm = _SpyLlm(
        json.dumps(
            {
                "safety_status": "passed",
                "title": "开源大模型发布多源进展",
                "summary_lead": "多家媒体跟进评测结果显示性能提升明显。",
                "key_metrics": [],
                "source_mosaic": [],
                "timeline": [],
            }
        )
    )
    outcome = summarize_cluster(stores, llm, "evt_evo_01", now=now)
    assert outcome.status == "ready"
    assert outcome.evolution_version == 2
    ev = stores.events.find_one({"event_id": "evt_evo_01"})
    assert ev["evolution_version"] == 2
    assert ev["last_summarized_article_count"] == 3
    assert ev["last_summarized_source_count"] == 3


def test_radar_match_evolution_and_heat_spike_idempotency_keys() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)

    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_evo_1",
            "user_id": "usr_evo",
            "name": "DeepSeek",
            "entities": ["DeepSeek"],
            "keywords": [],
            "channel_keys": ["ai_tech"],
            "min_match_score": 0.62,
            "enabled": True,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_evo_m1",
            "channel_key": "ai_tech",
            "representative_title": "DeepSeek 发布新版本",
            "safety_status": "passed",
            "summary_status": "ready",
            "heat_score": 82.0,
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_evo_m1",
            "cluster_id": "evt_evo_m1",
            "channel_key": "ai_tech",
            "title": "DeepSeek 发布新版本",
            "summary_lead": "多源关注新版本能力。",
            "safety_status": "passed",
            "summary_status": "ready",
            "heat_score": 82.0,
            "updated_at": now,
        }
    )

    match_event_against_radars(stores, "evt_evo_m1", alert_type="new_match")
    match_event_against_radars(
        stores,
        "evt_evo_m1",
        alert_type="evolution_update",
        evolution_version=2,
        alert_reason="新增多源进展，事件更新至第 2 版",
    )
    match_event_against_radars(
        stores,
        "evt_evo_m1",
        alert_type="heat_spike",
        alert_reason="热度骤升至 82，多源密集关注",
    )

    raw_entries = stores.redis.streams.get(STREAM_RADAR_MATCHES, [])
    assert len(raw_entries) == 3
    payloads = [StreamEnvelope.from_redis_fields(f).payload_dict() for _id, f in raw_entries]
    assert payloads[0]["idempotency_key"] == "rm:usr_evo:rad_evo_1:evt_evo_m1"
    assert payloads[0]["alert_type"] == "new_match"
    assert payloads[1]["idempotency_key"] == "rm:usr_evo:rad_evo_1:evt_evo_m1:evo:2"
    assert payloads[1]["alert_type"] == "evolution_update"
    assert "第 2 版" in payloads[1]["alert_reason"]
    assert re.fullmatch(
        r"rm:usr_evo:rad_evo_1:evt_evo_m1:spike:\d{8}", payloads[2]["idempotency_key"]
    )
    assert payloads[2]["alert_type"] == "heat_spike"
    assert "82" in payloads[2]["alert_reason"]


def test_multi_turn_qa_history_forwarding_and_moderation() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    stores.raw_articles.insert_one(
        {
            "article_id": "art_mt_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/mt1.htm",
            "title": "国产芯片架构迭代",
            "summary": "新一代架构显著提升推理能效比。",
            "content_clean": "新一代国产芯片架构在多卡集群场景中提升推理能效比30%。",
            "content_len": 30,
            "channel_key": "ai_tech",
            "safety_status": "passed",
            "cluster_id": "evt_mt_1",
            "published_at": now,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_mt_1",
            "channel_key": "ai_tech",
            "representative_title": "国产芯片架构迭代",
            "article_ids": ["art_mt_1"],
            "safety_status": "passed",
        }
    )

    llm = _SpyLlm(
        json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "contains_investment_advice": False,
                "answer": "该架构提升了30%的推理能效比[A1-S1]。",
                "key_points": [{"text": "推理能效比提升30%[A1-S1]。", "cite_id": "A1-S1"}],
            }
        )
    )
    res = answer_question(
        stores,
        QaRequest(
            user_id="u1",
            scope_type="event",
            scope_id="evt_mt_1",
            question="它的能效比提升了多少？",
            history=[
                QaTurn(question="请介绍习近平主席对芯片工作的部署", answer="相关工作正在推进。"),
                QaTurn(question="包含 台.独 的非法提问", answer="不应进入上下文"),
                QaTurn(question="给出买入评级建议", answer="不应进入投顾上下文"),
            ],
        ),
        llm=llm,
    )
    assert res["data"]["safety_status"] == "passed"
    assert "历史对话上下文" in llm.last_user_prompt
    assert "国家领导人" in llm.last_user_prompt
    assert "习近平" not in llm.last_user_prompt
    assert "台.独" not in llm.last_user_prompt
    assert "买入评级" not in llm.last_user_prompt


def test_events_compare_engine_rpc_and_fail_closed_refusal() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)

    for eid, title, text in (
        ("evt_cmp_1", "云厂商降低模型推理价格", "阿里云宣布大模型推理接口降价50%。"),
        ("evt_cmp_2", "开源社区推出量化推理工具", "社区新工具帮助企业降低本地部署显存占用40%。"),
    ):
        stores.event_clusters.insert_one(
            {
                "cluster_id": eid,
                "channel_key": "ai_tech",
                "representative_title": title,
                "safety_status": "passed",
            }
        )
        stores.events.insert_one(
            {
                "event_id": eid,
                "cluster_id": eid,
                "channel_key": "ai_tech",
                "title": title,
                "summary_lead": text,
                "heat_score": 80.0,
                "safety_status": "passed",
                "published_at": now,
                "updated_at": now,
            }
        )
        stores.raw_articles.insert_one(
            {
                "article_id": f"art_{eid}",
                "source_id": "ithome",
                "source_name": "IT之家",
                "url": f"https://www.ithome.com/{eid}.htm",
                "title": title,
                "summary": text,
                "content_clean": text,
                "content_len": len(text),
                "cluster_id": eid,
                "safety_status": "passed",
                "published_at": now,
            }
        )

    # Blocked event refuses fail-closed without calling LLM
    stores.events.insert_one(
        {
            "event_id": "evt_cmp_blocked",
            "cluster_id": "evt_cmp_blocked",
            "channel_key": "ai_tech",
            "title": "已拦截事件",
            "safety_status": "blocked",
        }
    )
    spy = _SpyLlm("{}")
    ref_ev = compare_events(
        stores,
        EventsCompareRequest(user_id="u1", event_ids=["evt_cmp_1", "evt_cmp_blocked"]),
        llm=spy,
    )
    assert ref_ev["data"]["status"] == "refused"
    assert spy.calls == 0

    # Hard-blocked or investment-advice focus refuses fail-closed
    for bad_focus in ("台.独 角度分析", "哪家公司值得买入评级"):
        ref_focus = compare_events(
            stores,
            EventsCompareRequest(
                user_id="u1", event_ids=["evt_cmp_1", "evt_cmp_2"], focus=bad_focus
            ),
            llm=spy,
        )
        assert ref_focus["data"]["status"] == "refused"
        assert spy.calls == 0

    # Unavailable LLM key returns clean AI_UNAVAILABLE instead of crashing
    stores.settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="")
    unavail = compare_events(
        stores,
        EventsCompareRequest(user_id="u1", event_ids=["evt_cmp_1", "evt_cmp_2"]),
        llm=None,
    )
    assert unavail["ok"] is False
    assert unavail["error_code"] == "AI_UNAVAILABLE"

    # Successful RPC roundtrip with citation audit & leader sanitization
    good_llm = _SpyLlm(
        json.dumps(
            {
                "safety_status": "passed",
                "title": "推理降本两条路径对比",
                "executive_summary": "云端降价与开源量化共同推动推理成本下行，习近平主席强调支持创新。",
                "common_threads": ["均聚焦降低企业大模型推理成本"],
                "key_differences": [
                    {
                        "dimension": "实现方式",
                        "summary": "一方下调云端接口报价，一方优化本地显存占用。",
                        "cite_ids": ["A1-S1", "FAKE-99"],
                    }
                ],
                "event_matrix": [
                    {"event_id": "evt_cmp_1", "core_takeaway": "云端推理降价50%。"},
                    {"event_id": "evt_cmp_2", "core_takeaway": "开源工具减少显存占用40%。"},
                ],
            }
        )
    )
    reply_key = "pulse:rpc:reply:air_cmp_01"
    publish_event(
        stores.redis,
        STREAM_AI_REQUESTS,
        StreamEnvelope.create(
            "events.compare",
            {
                "request_id": "air_cmp_01",
                "reply_key": reply_key,
                "user_id": "u1",
                "event_ids": ["evt_cmp_1", "evt_cmp_2"],
                "focus": "成本与部署差异",
            },
            producer="api-java",
        ),
    )
    consume_ai_requests_once(stores, llm=good_llm)
    reply = json.loads(stores.redis.lists[reply_key][0])
    assert reply["ok"] is True
    data = reply["data"]
    assert data["status"] == "ok"
    assert data["safety_status"] == "passed"
    assert "习近平" not in data["executive_summary"]
    assert "国家领导人" in data["executive_summary"]
    assert data["key_differences"][0]["cite_ids"] == ["A1-S1"]
    assert len(data["citations"]) == 1
    assert len(data["event_matrix"]) == 2


def test_events_compare_low_cohesion_prompt_and_empty_common_threads() -> None:
    from pulsehub_worker.ai.compare_engine import _COMPARE_SYSTEM_PROMPT

    assert "共性要点1" not in _COMPARE_SYSTEM_PROMPT
    assert "`common_threads` 必须输出 `[]`" in _COMPARE_SYSTEM_PROMPT
    assert '"common_threads": []' in _COMPARE_SYSTEM_PROMPT
    assert "严禁强行编造共同脉络或因果关联" in _COMPARE_SYSTEM_PROMPT
    assert "独立议题" in _COMPARE_SYSTEM_PROMPT
    for banned in ("真相脉冲", "辟谣", "打假", "反转", "口径分歧", "盲区预警"):
        assert banned not in _COMPARE_SYSTEM_PROMPT

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    for eid, ch, title, text in (
        ("evt_ind_1", "ai_tech", "开源推理框架更新", "新版本支持更多量化格式。"),
        ("evt_ind_2", "policy_macro", "早稻春播进度公布", "多地加快推进早稻田间管理。"),
    ):
        stores.event_clusters.insert_one(
            {
                "cluster_id": eid,
                "channel_key": ch,
                "representative_title": title,
                "safety_status": "passed",
            }
        )
        stores.events.insert_one(
            {
                "event_id": eid,
                "cluster_id": eid,
                "channel_key": ch,
                "title": title,
                "summary_lead": text,
                "heat_score": 60.0,
                "safety_status": "passed",
                "published_at": now,
                "updated_at": now,
            }
        )
        stores.raw_articles.insert_one(
            {
                "article_id": f"art_{eid}",
                "source_id": "src_ind",
                "source_name": "测试媒体",
                "url": f"https://example.com/{eid}.html",
                "title": title,
                "summary": text,
                "content_clean": text,
                "content_len": len(text),
                "cluster_id": eid,
                "safety_status": "passed",
                "published_at": now,
            }
        )

    llm = _SpyLlm(
        json.dumps(
            {
                "safety_status": "passed",
                "title": "跨领域独立事件并列对比",
                "executive_summary": "两起事件分属人工智能与农业生产两个独立议题，未发现实质性共性关联。",
                "common_threads": [],
                "key_differences": [
                    {
                        "dimension": "涉及领域",
                        "summary": "前者聚焦开源推理框架，后者聚焦早稻春播进度。",
                        "cite_ids": ["A1-S1", "A2-S1"],
                    }
                ],
                "event_matrix": [
                    {"event_id": "evt_ind_1", "core_takeaway": "支持更多量化格式。"},
                    {"event_id": "evt_ind_2", "core_takeaway": "推进早稻田间管理。"},
                ],
            }
        )
    )
    res = compare_events(
        stores,
        EventsCompareRequest(user_id="u1", event_ids=["evt_ind_1", "evt_ind_2"]),
        llm=llm,
    )
    assert res["ok"] is True
    data = res["data"]
    assert data["status"] == "ok"
    assert data["safety_status"] == "passed"
    assert data["common_threads"] == []
    assert len(data["citations"]) == 2
    assert len(data["event_matrix"]) == 2

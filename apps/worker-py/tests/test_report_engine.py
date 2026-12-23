"""Offline unit tests for Slice 17 intelligence report engine, cost accounting, and RPC routing."""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from typing import Any

import pytest

from fakes import make_fake_stores
from pulsehub_worker.ai.budget import compute_usage_cost, get_effective_budget_config
from pulsehub_worker.ai.report_engine import (
    REPORT_MAX_TOKENS,
    VALID_TEMPLATE_TYPES,
    IntelReportRequest,
    generate_intel_report,
)
from pulsehub_worker.bus.envelope import StreamEnvelope
from pulsehub_worker.bus.rpc import handle_ai_request
from pulsehub_worker.config import WorkerSettings


class _SpyLlm:
    def __init__(
        self,
        response: Any,
        *,
        prompt_tokens: int = 1200,
        completion_tokens: int = 800,
        exc: Exception | None = None,
    ) -> None:
        self.response = response
        self.exc = exc
        self.calls = 0
        self.last_system_prompt = ""
        self.last_user_prompt = ""
        self.last_max_tokens: int | None = None
        self.last_usage = {
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
        }

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.1, max_tokens=None):
        self.calls += 1
        self.last_system_prompt = system_prompt
        self.last_user_prompt = user_prompt
        self.last_max_tokens = max_tokens
        if self.exc is not None:
            raise self.exc
        return self.response


def _seed_report_corpus(stores: Any, now: datetime) -> None:
    stores.ensure_indexes_and_seeds()
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_ok_1",
            "channel_key": "ai_tech",
            "representative_title": "新一代多模态大模型发布",
            "article_ids": ["art_ok_1"],
            "safety_status": "passed",
            "summary_status": "ready",
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_ok_1",
            "cluster_id": "evt_ok_1",
            "channel_key": "ai_tech",
            "title": "新一代多模态大模型发布",
            "summary_lead": "支持长文档分析与多语种检索。",
            "safety_status": "passed",
            "published_at": now,
            "updated_at": now,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_ok_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/0/900/001.htm",
            "canonical_url": "https://www.ithome.com/0/900/001.htm",
            "title": "新一代多模态大模型正式开放接入",
            "summary": "上下文窗口提升至128K。",
            "content_clean": "2026年12月23日，多家云厂商宣布接入新一代多模态模型。实测显示长文档检索准确率提升22%。",
            "content_len": 46,
            "channel_key": "ai_tech",
            "cluster_id": "evt_ok_1",
            "safety_status": "passed",
            "published_at": now,
        }
    )

    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_ok_2",
            "channel_key": "policy_macro",
            "representative_title": "数据要素流通试点扩围",
            "article_ids": ["art_ok_2"],
            "safety_status": "passed",
            "summary_status": "ready",
            "last_active_at": now - timedelta(hours=1),
            "updated_at": now - timedelta(hours=1),
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_ok_2",
            "cluster_id": "evt_ok_2",
            "channel_key": "policy_macro",
            "title": "数据要素流通试点扩围",
            "summary_lead": "新增12个试点城市推进跨境合规。",
            "safety_status": "passed",
            "published_at": now - timedelta(hours=1),
            "updated_at": now - timedelta(hours=1),
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_ok_2",
            "source_id": "qstheory",
            "source_name": "求是网",
            "url": "https://www.qstheory.cn/20261223/demo/c.html",
            "canonical_url": "https://www.qstheory.cn/20261223/demo/c.html",
            "title": "数据要素流通试点方案更新",
            "summary": "明确分类分级授权运营规则。",
            "content_clean": "有关部门公布12个新增数据要素试点城市名单。试点地区将优先完善公共数据授权运营细则。",
            "content_len": 44,
            "channel_key": "policy_macro",
            "cluster_id": "evt_ok_2",
            "safety_status": "passed",
            "published_at": now - timedelta(hours=1),
        }
    )

    # Blocked event
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_blocked_1",
            "channel_key": "business_industry",
            "representative_title": "违规推荐标的事件",
            "article_ids": ["art_blk_1"],
            "safety_status": "blocked",
            "summary_status": "blocked",
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_blocked_1",
            "cluster_id": "evt_blocked_1",
            "channel_key": "business_industry",
            "title": "违规推荐标的事件",
            "safety_status": "blocked",
            "published_at": now,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_blk_1",
            "source_id": "bad_src",
            "source_name": "未知来源",
            "url": "https://example.com/bad",
            "title": "违规推荐",
            "content_clean": "强烈推荐买入目标价100元。",
            "cluster_id": "evt_blocked_1",
            "safety_status": "passed",
            "published_at": now,
        }
    )

    # Pending event
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_pending_1",
            "channel_key": "ai_tech",
            "representative_title": "待审核内容",
            "article_ids": ["art_pend_1"],
            "safety_status": "pending",
            "summary_status": "pending",
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_pend_1",
            "source_id": "src_p",
            "source_name": "来源P",
            "url": "https://example.com/pending",
            "title": "待审核报道",
            "content_clean": "待审核正文内容。",
            "cluster_id": "evt_pending_1",
            "safety_status": "pending",
            "published_at": now,
        }
    )


def _valid_llm_response() -> dict[str, Any]:
    return {
        "safety_status": "passed",
        "contains_investment_advice": False,
        "contains_stock_recommendation": False,
        "title": "AI 模型与数据要素周度情报简报",
        "executive_summary": "本周多模态模型开放接入并提升检索准确率[A1-S1]。同时数据要素试点扩围至12个城市[A2-S1]。",
        "sections": [
            {
                "heading": "本周态势综述",
                "content": "云厂商集中推进多模态模型部署[A1-S1]，政策端同步完善数据流通机制[A2-S1]。",
                "bullet_points": [
                    {
                        "text": "长文档检索准确率提升22%",
                        "cite_id": "A1-S2",
                        "event_id": "evt_ok_1",
                    },
                    {
                        "text": "新增12个数据要素试点城市",
                        "cite_id": "A2-S1",
                        "event_id": "evt_ok_2",
                    },
                ],
            }
        ],
        "key_takeaways": [
            {
                "text": "持续跟踪试点城市授权运营细则落地",
                "cite_id": "A2-S2",
                "event_id": "evt_ok_2",
            }
        ],
    }


def test_happy_path_real_tokens_and_budget_ledger_match() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    stores.ai_budget_config.insert_one(
        {
            "_id": "global",
            "daily_budget_usd": 10.0,
            "daily_token_limit": 5_000_000,
            "prompt_usd_per_1m": 0.50,
            "completion_usd_per_1m": 1.50,
            "usd_to_cny_rate": 7.30,
            "emergency_stop": False,
        }
    )

    llm = _SpyLlm(_valid_llm_response(), prompt_tokens=1400, completion_tokens=600)
    res = generate_intel_report(
        stores,
        IntelReportRequest(
            request_id="air_test_1",
            reply_key="pulse:rpc:reply:air_test_1",
            user_id="usr_1",
            template_type="weekly_brief",
            event_ids=["evt_ok_1", "evt_ok_2"],
            radar_name="企业AI与合规追踪",
            focus_note="重点关注落地进展",
        ),
        llm=llm,
        now=now,
    )

    assert res["ok"] is True
    assert llm.calls == 1
    assert llm.last_max_tokens == REPORT_MAX_TOKENS
    data = res["data"]
    assert data["title"] == "AI 模型与数据要素周度情报简报"
    assert data["source_event_ids"] == ["evt_ok_1", "evt_ok_2"]
    assert data["model"] == settings.stage2_model
    assert data["prompt_tokens"] == 1400
    assert data["completion_tokens"] == 600
    assert data["total_tokens"] == 2000

    eff = get_effective_budget_config(stores, settings)
    expected_usd, expected_cny = compute_usage_cost(eff, 1400, 600)
    assert data["cost_usd"] == expected_usd
    assert data["cost_cny"] == expected_cny
    assert expected_usd == pytest.approx(0.0016, abs=1e-8)
    assert expected_cny == pytest.approx(round(0.0016 * 7.30, 6), abs=1e-6)

    ledger = stores.ai_budget_daily.find_one({"day": "2026-12-23"})
    assert ledger is not None
    breakdown = ledger["breakdown"]["intel_report"]
    assert breakdown["calls"] == 1
    assert breakdown["prompt_tokens"] == data["prompt_tokens"]
    assert breakdown["completion_tokens"] == data["completion_tokens"]
    assert breakdown["total_tokens"] == data["total_tokens"]
    assert breakdown["cost_usd"] == data["cost_usd"]

    cite_ids = {c["cite_id"] for c in data["citations"]}
    assert cite_ids == {"A1-S1", "A1-S2", "A2-S1", "A2-S2"}
    for cite in data["citations"]:
        assert cite["article_id"] in {"art_ok_1", "art_ok_2"}
        assert cite["event_id"] in {"evt_ok_1", "evt_ok_2"}
        assert cite["url"].startswith("https://")
        assert cite["source_name"]
        assert cite["verbatim_quote"]


def test_all_four_templates_produce_distinct_prompts() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    prompts = set()
    for tpl in VALID_TEMPLATE_TYPES:
        llm = _SpyLlm(_valid_llm_response())
        res = generate_intel_report(
            stores,
            IntelReportRequest(
                user_id="usr_1",
                template_type=tpl,
                event_ids=["evt_ok_1"],
            ),
            llm=llm,
            now=now,
        )
        assert res["ok"] is True
        prompts.add(llm.last_system_prompt)
    assert len(prompts) == 4


def test_hallucinated_cite_ids_are_stripped() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    payload = _valid_llm_response()
    payload["executive_summary"] = "多模态模型开放接入[A1-S1][A99-S99]。虚构引用应被移除[A88-S1]。"
    payload["sections"][0]["content"] = "模型部署加快[A1-S1][A77-S2]。"
    payload["sections"][0]["bullet_points"].append(
        {"text": "幻觉要点", "cite_id": "A99-S1", "event_id": "evt_ok_1"}
    )
    payload["key_takeaways"].append(
        {"text": "幻觉结论", "cite_id": "A55-S3", "event_id": "evt_ok_1"}
    )

    llm = _SpyLlm(payload)
    res = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="event_retrospective",
            event_ids=["evt_ok_1", "evt_ok_2"],
        ),
        llm=llm,
        now=now,
    )

    assert res["ok"] is True
    data = res["data"]
    assert "A99" not in data["executive_summary"]
    assert "A88" not in data["executive_summary"]
    assert "A77" not in data["sections"][0]["content"]
    assert all(b["text"] != "幻觉要点" for b in data["sections"][0]["bullet_points"])
    assert all(t["text"] != "幻觉结论" for t in data["key_takeaways"])
    assert all(c["cite_id"] not in {"A99-S99", "A88-S1", "A77-S2", "A99-S1", "A55-S3"} for c in data["citations"])


def test_non_passed_events_excluded_and_zero_remaining_short_circuits() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    llm = _SpyLlm(_valid_llm_response())
    # Mix passed + blocked + pending -> only passed event reaches LLM
    res_mix = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="competitor_watch",
            event_ids=["evt_ok_1", "evt_blocked_1", "evt_pending_1", "evt_missing"],
        ),
        llm=llm,
        now=now,
    )
    assert res_mix["ok"] is True
    assert res_mix["data"]["source_event_ids"] == ["evt_ok_1"]
    assert "evt_blocked_1" not in llm.last_user_prompt
    assert "evt_pending_1" not in llm.last_user_prompt

    # Only blocked / pending -> INSUFFICIENT_EVIDENCE without calling LLM
    llm_zero = _SpyLlm(_valid_llm_response())
    res_zero = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="competitor_watch",
            event_ids=["evt_blocked_1", "evt_pending_1"],
        ),
        llm=llm_zero,
        now=now,
    )
    assert res_zero["ok"] is False
    assert res_zero["error_code"] == "INSUFFICIENT_EVIDENCE"
    assert llm_zero.calls == 0


def test_investment_advice_output_rejected_and_leader_sanitized() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    advice_resp = _valid_llm_response()
    advice_resp["executive_summary"] = "建议投资者重仓买入相关概念股，目标价150元[A1-S1]。"
    llm_advice = _SpyLlm(advice_resp)
    res_advice = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="weekly_brief",
            event_ids=["evt_ok_1"],
        ),
        llm=llm_advice,
        now=now,
    )
    assert res_advice["ok"] is False
    assert res_advice["error_code"] == "SAFETY_BLOCKED"

    # LLM flag rejection
    flagged_resp = _valid_llm_response()
    flagged_resp["contains_investment_advice"] = True
    res_flagged = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="weekly_brief",
            event_ids=["evt_ok_1"],
        ),
        llm=_SpyLlm(flagged_resp),
        now=now,
    )
    assert res_flagged["ok"] is False
    assert res_flagged["error_code"] == "SAFETY_BLOCKED"

    # Tier-2 leader name sanitized instead of hard-blocked
    leader_resp = _valid_llm_response()
    leader_resp["title"] = "习近平总书记强调数据要素流通工作简报"
    leader_resp["executive_summary"] = "习近平主席强调推动制造业数字化转型[A1-S1]。"
    res_leader = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="policy_compliance",
            event_ids=["evt_ok_1"],
        ),
        llm=_SpyLlm(leader_resp),
        now=now,
    )
    assert res_leader["ok"] is True
    assert "习近平" not in res_leader["data"]["title"]
    assert "习近平" not in res_leader["data"]["executive_summary"]


def test_budget_circuit_breaker_and_sensitive_focus_note_refusal() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    # Sensitive focus_note (Tier-1 redline) refuses before budget/LLM
    llm_sens = _SpyLlm(_valid_llm_response())
    res_sens = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="policy_compliance",
            event_ids=["evt_ok_1"],
            focus_note="法轮功相关活动",
        ),
        llm=llm_sens,
        now=now,
    )
    assert res_sens["ok"] is False
    assert res_sens["error_code"] == "SENSITIVE_CONTENT_BLOCKED"
    assert llm_sens.calls == 0

    # Investment advice focus_note also refused before budget/LLM
    res_adv_focus = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="weekly_brief",
            event_ids=["evt_ok_1"],
            focus_note="推荐买入哪只股票",
        ),
        llm=llm_sens,
        now=now,
    )
    assert res_adv_focus["ok"] is False
    assert res_adv_focus["error_code"] == "SENSITIVE_CONTENT_BLOCKED"
    assert llm_sens.calls == 0

    # Invalid template type
    res_tpl = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="unknown_template",
            event_ids=["evt_ok_1"],
        ),
        llm=llm_sens,
        now=now,
    )
    assert res_tpl["ok"] is False
    assert res_tpl["error_code"] == "VALIDATION_ERROR"
    assert llm_sens.calls == 0

    # Budget emergency stop blocks before LLM and increments blocked_count
    stores.ai_budget_config.insert_one(
        {
            "_id": "global",
            "daily_budget_usd": 5.0,
            "daily_token_limit": 1_000_000,
            "emergency_stop": True,
            "emergency_stop_reason": "测试急停",
        }
    )
    llm_budget = _SpyLlm(_valid_llm_response())
    res_budget = generate_intel_report(
        stores,
        IntelReportRequest(
            user_id="usr_1",
            template_type="weekly_brief",
            event_ids=["evt_ok_1"],
        ),
        llm=llm_budget,
        now=now,
    )
    assert res_budget["ok"] is False
    assert res_budget["error_code"] == "AI_BUDGET_EXCEEDED"
    assert llm_budget.calls == 0
    ledger = stores.ai_budget_daily.find_one({"day": "2026-12-23"})
    assert ledger is not None
    assert ledger["blocked_count"] == 1


def test_handle_ai_request_rpc_roundtrip() -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="sk-test")
    stores.settings = settings
    now = datetime(2026, 12, 23, 8, 0, tzinfo=timezone.utc)
    _seed_report_corpus(stores, now)

    reply_key = "pulse:rpc:reply:air_rpt_roundtrip"
    env = StreamEnvelope.create(
        event_type="report.generate",
        producer="api-java",
        payload={
            "request_id": "air_rpt_roundtrip",
            "reply_key": reply_key,
            "user_id": "usr_1",
            "template_type": "policy_compliance",
            "event_ids": ["evt_ok_1", "evt_ok_2"],
            "radar_name": "数据合规雷达",
            "focus_note": "聚焦城市试点",
        },
    )
    llm = _SpyLlm(_valid_llm_response(), prompt_tokens=900, completion_tokens=500)
    result = handle_ai_request(stores, env, llm=llm)

    assert result["ok"] is True
    raw_items = stores.redis.lrange(reply_key, 0, -1)
    assert len(raw_items) == 1
    decoded = json.loads(raw_items[0])
    assert decoded["ok"] is True
    assert decoded["data"]["total_tokens"] == 1400
    assert decoded["data"]["source_event_ids"] == ["evt_ok_1", "evt_ok_2"]
    assert decoded["data"]["sections"]
    assert decoded["data"]["key_takeaways"]
    assert decoded["data"]["citations"]
    assert stores.redis.ttls.get(reply_key, 0) > 0

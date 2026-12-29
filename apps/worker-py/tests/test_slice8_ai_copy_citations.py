"""Offline unit tests for Slice 8: Chinese sentence splitting, citation event_id, max_tokens decoupling, and anti-robot copy."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from types import SimpleNamespace
from typing import Any

from fakes import make_fake_stores
from pulsehub_worker.ai.citations import (
    MAX_QUOTE_CHARS,
    audit_cited_text_and_items,
    build_numbered_corpus,
    split_sentences,
)
from pulsehub_worker.ai.digest_engine import (
    _DIGEST_SYSTEM_PROMPT,
    MAX_KEY_CHANGES_PER_EVENT,
    NO_PASSED_EVENTS_MESSAGE,
    RadarDigestRequest,
    generate_radar_digest,
)
from pulsehub_worker.ai.digest_engine import (
    BUDGET_EXCEEDED_MESSAGE as DIGEST_BUDGET_MSG,
)
from pulsehub_worker.ai.digest_engine import (
    SAFETY_REFUSED_MESSAGE as DIGEST_REFUSED_MSG,
)
from pulsehub_worker.ai.qa_engine import (
    _QA_SYSTEM_PROMPT,
    INSUFFICIENT_EVIDENCE_ANSWER,
    MAX_QA_KEY_POINTS,
    SAFETY_REFUSED_ANSWER,
    QaRequest,
    answer_question,
)
from pulsehub_worker.ai.qa_engine import (
    BUDGET_EXCEEDED_MESSAGE as QA_BUDGET_MSG,
)
from pulsehub_worker.ai.safety import DeepSeekLlmClient
from pulsehub_worker.ai.summarizer import _STAGE2_SYSTEM_PROMPT, summarize_cluster
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.storage.stores import STARTER_CHANNELS


class _RecordingLlm:
    def __init__(self, response: Any) -> None:
        self.response = response
        self.calls: list[dict[str, Any]] = []
        self.last_usage = {"prompt_tokens": 100, "completion_tokens": 50}

    def complete_json(
        self,
        system_prompt: str,
        user_prompt: str,
        *,
        model: str,
        temperature: float = 0.1,
        max_tokens: int | None = None,
    ) -> Any:
        self.calls.append(
            {
                "system_prompt": system_prompt,
                "user_prompt": user_prompt,
                "model": model,
                "temperature": temperature,
                "max_tokens": max_tokens,
            }
        )
        return self.response


def test_chinese_sentence_splitting_without_whitespace_quotes_decimals_and_cap() -> None:
    zh_body = (
        "北京时间11月25日晚间，标普500指数跌2.26%，纳指跌3.28%。"
        "他表示：“我们将在年内发布新模型。”分析师指出，这一表态超出预期！"
        "市场随后如何反应？各方持续关注。"
        "AI 真的来了!你准备好了吗?下一代芯片发布。"
    )
    sents = split_sentences({"content_clean": zh_body})
    assert sents == [
        "北京时间11月25日晚间，标普500指数跌2.26%，纳指跌3.28%。",
        "他表示：“我们将在年内发布新模型。”",
        "分析师指出，这一表态超出预期！",
        "市场随后如何反应？",
        "各方持续关注。",
        "AI 真的来了!",
        "你准备好了吗?",
        "下一代芯片发布。",
    ]

    # Closing Chinese/ASCII brackets stay attached; English decimals & abbreviations stay intact.
    mixed_body = (
        "OpenAI released GPT-4.5 today. "
        "Dr. Smith said U.S. labs invested $1.2B in compute. "
        "他说：「测试已通过」（详见附表）下一句继续。"
    )
    mixed_sents = split_sentences({"content_clean": mixed_body})
    assert mixed_sents[0] == "OpenAI released GPT-4.5 today."
    assert mixed_sents[1] == "Dr. Smith said U.S. labs invested $1.2B in compute."
    assert mixed_sents[2] == "他说：「测试已通过」（详见附表）下一句继续。"

    # Overlong run-on Chinese sentence without '。' must be capped cleanly <= 220 chars.
    long_run_on = "，".join([f"大型科技股标的{i}盘中波动幅度达到{i}.25%" for i in range(1, 35)])
    assert len(long_run_on) > 500
    capped = split_sentences({"content_clean": long_run_on})
    assert len(capped) == 1
    assert len(capped[0]) <= MAX_QUOTE_CHARS
    assert capped[0].endswith("…")


def test_build_numbered_corpus_includes_published_at_and_event_id() -> None:
    articles = [
        {
            "article_id": "art_01",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://example.com/1",
            "title": "标题一",
            "content_clean": "第一句核心事实。第二句补充说明。",
            "published_at": datetime(2026, 12, 9, 6, 30, 0, tzinfo=timezone.utc),
            "cluster_id": "evt_alpha_01",
        },
        {
            "article_id": "art_02",
            "source_id": "qbitai",
            "source_name": "量子位",
            "url": "https://example.com/2",
            "title": "标题二",
            "content_clean": "无发布时间和聚类字段的测试句子。",
        },
        {
            "article_id": "art_03",
            "source_id": "36kr",
            "source_name": "36氪",
            "url": "https://example.com/3",
            "title": "标题三",
            "content_clean": "仅携带 event_id 的测试句子。",
            "published_at": "2026-12-09T09:15:00Z",
            "event_id": "evt_beta_02",
        },
    ]
    corpus, lookup, _source_ids = build_numbered_corpus(articles)

    assert "published_at=2026-12-09T06:30:00Z" in corpus
    assert "published_at=未知" in corpus
    assert "published_at=2026-12-09T09:15:00Z" in corpus

    assert lookup["A1-S1"]["event_id"] == "evt_alpha_01"
    assert lookup["A1-S2"]["event_id"] == "evt_alpha_01"
    assert lookup["A2-S1"]["event_id"] is None
    assert lookup["A3-S1"]["event_id"] == "evt_beta_02"


def test_deepseek_llm_client_decouples_max_tokens_from_prompt_text() -> None:
    captured_kwargs: list[dict[str, Any]] = []

    class _FakeCompletions:
        def create(self, **kwargs: Any) -> Any:
            captured_kwargs.append(kwargs)
            return SimpleNamespace(
                choices=[SimpleNamespace(message=SimpleNamespace(content='{"ok": true}'))],
                usage=SimpleNamespace(prompt_tokens=10, completion_tokens=5, total_tokens=15),
            )

    settings = WorkerSettings(
        STAGE1_MODEL="deepseek-chat",
        STAGE2_MODEL="deepseek-chat",
        STAGE1_MAX_TOKENS=1500,
        STAGE2_MAX_TOKENS=4200,
    )
    client = DeepSeekLlmClient(settings)
    client._client = SimpleNamespace(chat=SimpleNamespace(completions=_FakeCompletions()))

    # Even with "Stage-2" in system_prompt, omitting max_tokens MUST default to stage1_max_tokens.
    client.complete_json("Stage-2 legacy text", "hello", model=settings.stage2_model)
    assert captured_kwargs[-1]["max_tokens"] == 1500

    # Explicit max_tokens overrides cleanly even without "Stage-2" in system_prompt.
    client.complete_json(
        "普通新闻编辑提示词",
        "hello",
        model=settings.stage2_model,
        max_tokens=client.stage2_max_tokens,
    )
    assert captured_kwargs[-1]["max_tokens"] == 4200


def test_summarizer_passes_stage2_max_tokens_dedups_mosaic_and_backfills_timeline_ts() -> None:
    stores = make_fake_stores()
    ref_now = datetime(2026, 12, 10, 12, 0, 0, tzinfo=timezone.utc)
    art1_pub = datetime(2026, 12, 9, 4, 15, 0, tzinfo=timezone.utc)
    art2_pub = datetime(2026, 12, 9, 7, 45, 0, tzinfo=timezone.utc)
    cluster_id = "evt_slice8_sum01"

    for art in (
        {
            "article_id": "art_s8_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://example.com/s8/1",
            "canonical_url": "https://example.com/s8/1",
            "title": "国产芯片架构更新发布",
            "content_clean": "厂商公布新架构带宽提升30%。同时披露量产路线图。",
            "content_len": 30,
            "published_at": art1_pub,
            "safety_status": "passed",
            "cluster_id": cluster_id,
            "qdrant_point_id": 801,
        },
        {
            "article_id": "art_s8_2",
            "source_id": "qbitai",
            "source_name": "量子位",
            "url": "https://example.com/s8/2",
            "canonical_url": "https://example.com/s8/2",
            "title": "行业评测公布实测表现",
            "content_clean": "第三方实测显示推理功耗下降18%。开发套件已开放下载。",
            "content_len": 30,
            "published_at": art2_pub,
            "safety_status": "passed",
            "cluster_id": cluster_id,
            "qdrant_point_id": 802,
        },
    ):
        stores.raw_articles.insert_one(art)

    stores.event_clusters.insert_one(
        {
            "cluster_id": cluster_id,
            "channel_key": "ai_tech",
            "representative_title": "国产芯片架构更新发布",
            "article_ids": ["art_s8_1", "art_s8_2"],
            "source_ids": ["ithome", "qbitai"],
            "source_names": ["IT之家", "量子位"],
            "article_count": 2,
            "distinct_sources": 2,
            "heat_score": 80.0,
            "safety_status": "passed",
            "summary_status": "pending",
            "first_seen_at": art1_pub,
            "last_active_at": art2_pub,
            "updated_at": ref_now,
        }
    )

    llm = _RecordingLlm(
        json.dumps(
            {
                "safety_status": "passed",
                "title": "国产芯片架构发布更新 [A1-S1]",
                "summary_lead": "厂商公布新一代架构带宽提升30% [A1-S1]，第三方实测功耗下降18%。",
                "key_metrics": [
                    {
                        "label": "带宽提升",
                        "value": "30%",
                        "context": "官方公布",
                        "cite_id": "A1-S1",
                    },
                ],
                "source_mosaic": [
                    {
                        "source_id": "ithome",
                        "source_name": "IT之家",
                        "angle": "披露架构带宽参数 [A1-S1]。",
                        "cite_id": "A1-S1",
                    },
                    {
                        "source_id": "ithome",
                        "source_name": "IT之家",
                        "angle": "重复条目应被去重。",
                        "cite_id": "A1-S2",
                    },
                    {
                        "source_id": "qbitai",
                        "source_name": "量子位",
                        "angle": "补充实测功耗数据。",
                        "cite_id": "A2-S1",
                    },
                ],
                "timeline": [
                    {
                        "ts": "",
                        "node_type": "首发",
                        "fact": "公布架构带宽提升30% [A1-S1]。",
                        "cite_id": "A1-S1",
                    },
                    {
                        "ts": "未知",
                        "node_type": "跟进",
                        "fact": "实测显示功耗下降18%。",
                        "cite_id": "A2-S1",
                    },
                ],
            }
        )
    )

    outcome = summarize_cluster(stores, llm, cluster_id, now=ref_now)
    assert outcome.status == "ready"
    assert len(llm.calls) == 1
    assert llm.calls[0]["max_tokens"] == stores.settings.stage2_max_tokens
    assert "published_at=2026-12-09T04:15:00Z" in llm.calls[0]["user_prompt"]

    event_doc = stores.events.find_one({"event_id": cluster_id})
    assert event_doc is not None
    # Stray inline cite tags stripped from Stage-2 prose fields
    assert "[A1-S1]" not in event_doc["title"]
    assert "[A1-S1]" not in event_doc["summary_lead"]
    assert "[A1-S1]" not in event_doc["source_mosaic"][0]["angle"]
    assert "[A1-S1]" not in event_doc["timeline"][0]["fact"]
    # source_mosaic deduplicated by source_name
    assert [m["source_name"] for m in event_doc["source_mosaic"]] == ["IT之家", "量子位"]
    # Missing/unknown timeline timestamps backfilled from cited article's published_at
    assert event_doc["timeline"][0]["ts"] == "2026-12-09T04:15:00Z"
    assert event_doc["timeline"][1]["ts"] == "2026-12-09T07:45:00Z"
    # Citations carry event_id
    assert all(c["event_id"] == cluster_id for c in event_doc["citations"])


def test_qa_and_digest_hydrate_event_id_cap_items_and_pass_stage2_max_tokens() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 12, 10, 8, 0, 0, tzinfo=timezone.utc)
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_s8_qa1",
            "channel_key": "ai_tech",
            "representative_title": "开源多模态模型发布",
            "article_ids": ["art_s8_q1"],
            "safety_status": "passed",
            "summary_status": "ready",
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_s8_qa1",
            "cluster_id": "evt_s8_qa1",
            "channel_key": "ai_tech",
            "title": "开源多模态模型发布",
            "safety_status": "passed",
            "published_at": now,
            "updated_at": now,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_s8_q1",
            "cluster_id": "evt_s8_qa1",
            "channel_key": "ai_tech",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://example.com/s8/q1",
            "canonical_url": "https://example.com/s8/q1",
            "title": "开源多模态模型正式发布",
            "content_clean": "模型支持图文与音频联合理解。推理速度提升40%。权重采用宽松许可协议。",
            "content_len": 40,
            "published_at": now,
            "safety_status": "passed",
        }
    )
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_s8_1",
            "user_id": "usr_s8",
            "name": "开源模型动态",
            "semantic_query": "开源多模态模型",
            "enabled": True,
        }
    )

    qa_llm = _RecordingLlm(
        json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "answer": "该模型支持图文与音频联合理解 [A1-S1][A1-S1] ，幻觉引用 [A9-S9] 应无残留空格。",
                "key_points": [
                    {"text": "要点一：支持图文音频联合理解。", "cite_id": "A1-S1"},
                    {"text": "要点一：支持图文音频联合理解。", "cite_id": "A1-S1"},
                    {"text": "要点二：推理速度提升40%。", "cite_id": "A1-S2"},
                    {"text": "要点三：采用宽松许可协议。", "cite_id": "A1-S3"},
                    {"text": "要点四：公开技术报告。", "cite_id": "A1-S1"},
                    {"text": "要点五：支持本地部署。", "cite_id": "A1-S2"},
                    {"text": "要点六：超出上限应被裁剪。", "cite_id": "A1-S3"},
                ],
            }
        )
    )
    qa_res = answer_question(
        stores,
        QaRequest(
            user_id="usr_s8",
            scope_type="global",
            question="开源多模态模型有什么进展？",
        ),
        llm=qa_llm,
        now=now,
    )
    assert qa_res["ok"] is True
    assert qa_llm.calls[0]["max_tokens"] == stores.settings.stage2_max_tokens
    qa_data = qa_res["data"]
    assert "[A1-S1][A1-S1]" not in qa_data["answer"]
    assert " ，" not in qa_data["answer"]
    assert len(qa_data["key_points"]) == MAX_QA_KEY_POINTS
    assert all(c["event_id"] == "evt_s8_qa1" for c in qa_data["citations"])

    digest_llm = _RecordingLlm(
        json.dumps(
            {
                "contains_investment_advice": False,
                "summary": "开源多模态模型发布并公布40%提速表现 [A1-S1]。",
                "key_changes": [
                    {
                        "fact": "模型支持图文与音频联合理解。",
                        "event_id": "evt_s8_qa1",
                        "cite_id": "A1-S1",
                    },
                    {"fact": "推理速度提升40%。", "event_id": "evt_s8_qa1", "cite_id": "A1-S2"},
                    {
                        "fact": "第三条同事件重复拆句应被裁剪。",
                        "event_id": "evt_s8_qa1",
                        "cite_id": "A1-S3",
                    },
                ],
            }
        )
    )
    digest_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="usr_s8",
            radar_id="rad_s8_1",
            radar_name="开源模型动态",
            semantic_query="开源多模态模型",
            event_ids=["evt_s8_qa1"],
        ),
        llm=digest_llm,
        now=now,
    )
    assert digest_res["ok"] is True
    assert digest_llm.calls[0]["max_tokens"] == stores.settings.stage2_max_tokens
    d_data = digest_res["data"]
    assert len(d_data["key_changes"]) == MAX_KEY_CHANGES_PER_EVENT
    # A1-S3 was only referenced by the trimmed 3rd key_change -> synced out of citations
    assert [c["cite_id"] for c in d_data["citations"]] == ["A1-S1", "A1-S2"]
    assert all(c["event_id"] == "evt_s8_qa1" for c in d_data["citations"])


def test_audit_cited_text_cleans_punctuation_and_duplicate_adjacent_tags() -> None:
    lookup = {
        "A1-S1": {
            "cite_id": "A1-S1",
            "article_id": "a1",
            "url": "https://example.com/1",
            "source_name": "测试源",
            "title": "测试标题",
            "verbatim_quote": "普及率已达85%。",
            "event_id": "evt_1",
        }
    }
    cleaned, items, cites, stripped = audit_cited_text_and_items(
        text="普及率已达85% [A1-S1][A1-S1] ，虚构内容 [A9-S9] 。",
        raw_items=[],
        lookup=lookup,
        item_text_key="text",
    )
    assert stripped == 1
    assert cleaned == "普及率已达85% [A1-S1]，虚构内容。"
    assert items == []
    assert len(cites) == 1
    assert cites[0]["event_id"] == "evt_1"


def test_anti_robot_prompts_and_cleaned_channel_and_fallback_copy() -> None:
    # Stage-2 prompt uses positive observer standards without hardcoded dates, essay padding, or cliché lists
    assert "2026-11-25T08:00:00Z" not in _STAGE2_SYSTEM_PROMPT
    assert "220-380" not in _STAGE2_SYSTEM_PROMPT
    assert "published_at" in _STAGE2_SYSTEM_PROMPT
    assert "辟谣" not in _STAGE2_SYSTEM_PROMPT
    assert "中性正式的机构或职务称谓" in _STAGE2_SYSTEM_PROMPT
    for pink_elephant in ("凸显了", "折射出", "标志着", "现实意义", "值得注意的是", "综上所述"):
        assert pink_elephant not in _STAGE2_SYSTEM_PROMPT

    # QA prompt uses positive BLUF & neutral observer standards without pink-elephant cliché lists
    assert "结论先行" in _QA_SYSTEM_PROMPT
    assert "辟谣" not in _QA_SYSTEM_PROMPT
    assert "中性正式的机构或职务称谓" in _QA_SYSTEM_PROMPT
    for pink_elephant in (
        "根据已审核语料",
        "从已审核语料看",
        "站内已审核信源",
        "综上所述",
        "总体而言",
        "值得注意的是",
        "A1、A2",
    ):
        assert pink_elephant not in _QA_SYSTEM_PROMPT

    # Digest prompt uses positive BLUF & incremental standards, caps per-event changes, no cliché list
    assert "结论先行" in _DIGEST_SYSTEM_PROMPT
    assert "1–2" in _DIGEST_SYSTEM_PROMPT
    assert "辟谣" not in _DIGEST_SYSTEM_PROMPT
    assert "中性正式的机构或职务称谓" in _DIGEST_SYSTEM_PROMPT
    for pink_elephant in ("根据已审核语料", "从已审核语料看", "综上所述", "总体而言", "值得注意的是"):
        assert pink_elephant not in _DIGEST_SYSTEM_PROMPT

    # Fallback messages contain no cold compliance/pipeline jargon
    for msg in (
        INSUFFICIENT_EVIDENCE_ANSWER,
        QA_BUDGET_MSG,
        SAFETY_REFUSED_ANSWER,
        NO_PASSED_EVENTS_MESSAGE,
        DIGEST_BUDGET_MSG,
        DIGEST_REFUSED_MSG,
    ):
        assert "已审核" not in msg
        assert "全局 AI 预算" not in msg
        assert "合规风控" not in msg

    # business_industry channel description removes compliance warning while keeping policy intact
    biz = next(ch for ch in STARTER_CHANNELS if ch["channel_key"] == "business_industry")
    assert "严禁投顾与个股推荐" not in biz["description"]
    assert biz["compliance_policy"]["forbid_investment_advice"] is True
    assert biz["compliance_policy"]["forbid_stock_recommendation"] is True


def test_digest_prompt_forbids_forced_causal_story_across_subtopics() -> None:
    assert "独立子议题" in _DIGEST_SYSTEM_PROMPT
    assert "禁止强行串联成单一因果故事" in _DIGEST_SYSTEM_PROMPT
    assert "`summary` 与 `key_changes` 应按子议题分点如实呈现各自核心进展" in _DIGEST_SYSTEM_PROMPT
    for banned in ("真相脉冲", "辟谣", "打假", "反转", "口径分歧", "盲区预警"):
        assert banned not in _DIGEST_SYSTEM_PROMPT

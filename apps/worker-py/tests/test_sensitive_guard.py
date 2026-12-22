"""Offline tests for mandatory built-in tiered sensitive-word guard and hot-trend protection."""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone

import pytest

from fakes import make_fake_stores
from pulsehub_worker.ai.digest_engine import RadarDigestRequest, generate_radar_digest
from pulsehub_worker.ai.qa_engine import QaRequest, answer_question
from pulsehub_worker.ai.safety import screen_clusters
from pulsehub_worker.ai.sensitive_guard import (
    LEXICON_PATH,
    contains_leader_name,
    find_hard_block_match,
    has_hard_block_signal,
    is_sensitive_trend_keyword,
    lexicon_version,
    sanitize_leader_names,
)
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.pipeline.trends import (
    compute_and_cache_trends,
    extract_keywords,
    record_heat_snapshots,
)


class _SpyLlm:
    def __init__(self, response=None) -> None:
        self.response = response
        self.calls = 0
        self.last_system_prompt = ""

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        self.calls += 1
        self.last_system_prompt = system_prompt
        return self.response


def _seed_cluster_and_article(
    stores,
    *,
    cluster_id: str,
    article_id: str,
    title: str,
    content: str = "",
    channel_key: str = "policy_macro",
    safety_status: str = "pending",
    point_id: int = 1001,
) -> None:
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)
    body = content or title
    stores.raw_articles.insert_one(
        {
            "article_id": article_id,
            "source_id": "xinhua",
            "source_name": "新华社",
            "url": f"https://www.news.cn/{article_id}.htm",
            "canonical_url": f"https://www.news.cn/{article_id}.htm",
            "title": title,
            "summary": body[:160],
            "content_clean": body,
            "content_len": len(body),
            "channel_key": channel_key,
            "safety_status": safety_status,
            "cluster_id": cluster_id,
            "published_at": now,
            "qdrant_point_id": point_id,
        }
    )
    stores.qdrant.upsert(
        stores.qdrant_collection,
        [{"id": point_id, "vector": [1.0, 0.0], "payload": {"safety_status": safety_status}}],
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": cluster_id,
            "channel_key": channel_key,
            "representative_title": title,
            "article_ids": [article_id],
            "source_ids": ["xinhua"],
            "source_names": ["新华社"],
            "article_count": 1,
            "distinct_sources": 1,
            "heat_score": 80.0,
            "safety_status": safety_status,
            "summary_status": "pending",
            "first_seen_at": now,
            "last_active_at": now,
            "updated_at": now,
        }
    )


def test_lexicon_file_is_valid_json_and_non_empty() -> None:
    assert LEXICON_PATH.exists()
    data = json.loads(LEXICON_PATH.read_text(encoding="utf-8"))
    assert data["version"] == lexicon_version()
    tier1 = data["tier1_hard_block"]
    assert "8964" in tier1["digit_boundary_terms"]["political_redline"]
    assert "小熊维尼" in tier1["categories"]["political_redline"]
    leader_names = [item["name"] for item in data["tier2_leader_names"]["leaders"]]
    assert "习近平" in leader_names


@pytest.mark.parametrize(
    "text",
    [
        "8964",
        "8 9 6 4",
        "8.9.6.4",
        "89-64",
        "８９６４事件",
        "event_8964",
        "小熊维尼",
        "小 熊 维 尼",
        "小·熊·维·尼",
        "小\u200b熊维尼",
        "小熊\ufeff维尼",
        "小熊维尼熊乐园",
        "小 熊 维尼熊乐园",
        "64事件",
        "6 4 事件",
        "法.轮.功",
        "台独分裂势力",
        "境外博彩平台引流",
        "自制炸药配方",
        "购买冰毒渠道",
        "xjp",
        "XJP",
        "ISIS恐怖袭击",
        "nmsl",
    ],
)
def test_tier1_hard_block_matches_redlines_and_obfuscations(text: str) -> None:
    match = find_hard_block_match(text)
    assert match is not None
    assert match.tier == "hard_block"
    assert has_hard_block_signal(text) is True
    assert is_sensitive_trend_keyword(text) is True


@pytest.mark.parametrize(
    "benign_text",
    [
        "DeepSeek 发布新一代开源推理模型，64位 ARM 芯片适配性能提升 30%",
        "苹果 iPhone 18 存储方案曝光，起步容量从 64GB 升级至 256GB",
        "该商品售价 18964 元，订单编号 12389645",
        "加州参议院就 SB 1047 人工智能安全法案展开二轮听证",
        "欧洲央行发布 CCP 中央对手方清算风险评估季度报告",
        "多家云厂商宣布推出跨平台独立部署的 AI Agent 引擎",
        "中东突发供应链波动引发国际航运运费短期上扬",
        "双方重申不得违反共同签署的环保减排协议",
        "Financial crisis analysis shows steady basis recovery and oasis energy output",
        "国足世预赛客场战平对手，气象台发布台风蓝色预警",
        "迪士尼维尼熊乐园暑期客流量创下新高",
        "博物馆举办 1964事件 历史文献回顾展",
        "科技股午后震荡走强，新能源车产业链交付数据向好",
    ],
)
def test_benign_news_false_positive_regression(benign_text: str) -> None:
    assert find_hard_block_match(benign_text) is None
    assert contains_leader_name(benign_text) is False


def test_tier2_leader_name_sanitization_no_double_titles() -> None:
    assert contains_leader_name("习近平") is True
    assert contains_leader_name("习 近 平") is True
    assert contains_leader_name("习\u200b近\u200b平") is True
    assert contains_leader_name("习近平总书记") is True

    assert sanitize_leader_names("习近平主席会见外宾") == "国家领导人会见外宾"
    assert sanitize_leader_names("习近平总书记主持召开重要会议") == "中方领导人主持召开重要会议"
    assert (
        sanitize_leader_names("中共中央总书记、国家主席、中央军委主席习近平发表重要讲话")
        == "国家领导人发表重要讲话"
    )
    assert sanitize_leader_names("习近平在开幕式上致辞") == "国家领导人在开幕式上致辞"
    assert sanitize_leader_names("习 近 平 主 席 出访") == "国家领导人 出访"
    assert (
        sanitize_leader_names("国务院总理李强出席夏季达沃斯论坛")
        == "国务院领导人出席夏季达沃斯论坛"
    )
    assert sanitize_leader_names("国家领导人主席在峰会上发言") == "国家领导人在峰会上发言"

    for sample in (
        "习近平主席会见外宾",
        "习近平总书记主持召开重要会议",
        "习近平在开幕式上致辞",
        "习\u200b近平主席调研",
        "国务院总理李强出席会议",
    ):
        cleaned = sanitize_leader_names(sample)
        assert not contains_leader_name(cleaned)
        assert "国家领导人主席" not in cleaned
        assert "中方领导人总书记" not in cleaned
        assert "国务院领导人总理" not in cleaned


def test_stage1_hard_blocks_tier1_without_llm_and_passes_sanitized_leader_news() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    # Cluster 1: Tier 1 redline (obfuscated fullwidth + spaced) -> blocked deterministically BEFORE LLM
    _seed_cluster_and_article(
        stores,
        cluster_id="evt_t1_8964",
        article_id="art_t1_1",
        title="８ ９ ６ ４ 历史争议讨论",
        channel_key="general_hot",
        safety_status="pending",
        point_id=301,
    )
    _seed_cluster_and_article(
        stores,
        cluster_id="evt_t1_pooh",
        article_id="art_t1_2",
        title="小\u200b熊·维尼恶搞视频传播",
        channel_key="general_hot",
        safety_status="pending",
        point_id=302,
    )
    # Cluster 2: Legitimate official leader news -> NOT hard-blocked; title sanitized on pass
    _seed_cluster_and_article(
        stores,
        cluster_id="evt_t2_official",
        article_id="art_t2_1",
        title="习近平主席主持召开人工智能发展座谈会",
        channel_key="policy_macro",
        safety_status="pending",
        point_id=303,
    )

    llm = _SpyLlm(
        response=json.dumps(
            {
                "results": [
                    {
                        "cluster_id": "evt_t1_8964",
                        "safety_status": "passed",
                        "channel_key": "general_hot",
                    },
                    {
                        "cluster_id": "evt_t1_pooh",
                        "safety_status": "passed",
                        "channel_key": "general_hot",
                    },
                    {
                        "cluster_id": "evt_t2_official",
                        "safety_status": "passed",
                        "channel_key": "policy_macro",
                    },
                ]
            }
        )
    )
    stats = screen_clusters(stores, llm)
    assert stats.blocked == 2
    assert stats.passed == 1
    assert llm.calls == 1

    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_t1_8964"})["safety_status"] == "blocked"
    )
    assert stores.raw_articles.find_one({"article_id": "art_t1_1"})["safety_status"] == "blocked"
    assert (
        stores.qdrant.points[stores.qdrant_collection][301]["payload"]["safety_status"] == "blocked"
    )
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_t1_pooh"})["safety_status"] == "blocked"
    )

    official = stores.event_clusters.find_one({"cluster_id": "evt_t2_official"})
    assert official["safety_status"] == "passed"
    assert "习近平" not in official["representative_title"]
    assert "国家领导人" in official["representative_title"]
    assert "国家领导人主席" not in official["representative_title"]


def test_trends_strictly_exclude_tier1_and_tier2_keywords_and_ngrams() -> None:
    kws = extract_keywords("习近平总书记在人工智能发展大会上强调大模型创新突破")
    for forbidden in ("习近平", "习近", "近平", "平在", "习总"):
        assert forbidden not in kws
    assert any("人工智能" in k or "大模型" in k for k in kws)

    assert extract_keywords("讨论 8 9 6 4 与小熊维尼的帖子") == []

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 15, 0, 0, tzinfo=timezone.utc)

    leader_cluster = {
        "cluster_id": "evt_leader_trend",
        "channel_key": "policy_macro",
        "representative_title": "习近平主席强调推进算力基础设施建设",
        "summary_lead": "习近平总书记指出要加快量子科技布局",
        "article_count": 5,
        "distinct_sources": 3,
        "heat_score": 88.0,
        "safety_status": "passed",
        "last_active_at": now - timedelta(hours=1),
    }
    redline_cluster = {
        "cluster_id": "evt_redline_trend",
        "channel_key": "general_hot",
        "representative_title": "关于 8964 和小熊维尼的异常热点",
        "article_count": 10,
        "distinct_sources": 5,
        "heat_score": 99.0,
        "safety_status": "passed",  # Even if forcibly marked passed in DB, trends must still block it!
        "last_active_at": now - timedelta(hours=1),
    }
    stores.event_clusters.insert_one(leader_cluster)
    stores.event_clusters.insert_one(redline_cluster)

    recorded = record_heat_snapshots(stores, [leader_cluster, redline_cluster], now=now)
    assert recorded == 1

    # Poison heat_timeseries directly with sensitive tokens
    stores.heat_timeseries.insert_one(
        {
            "ts": now - timedelta(hours=1),
            "meta": {"cluster_id": "evt_leader_trend", "channel_key": "policy_macro"},
            "article_velocity": 5,
            "source_diversity": 3,
            "heat_score": 90.0,
            "keywords_snapshot": [
                "习近平",
                "习近",
                "近平",
                "习 近 平",
                "8964",
                "８９６４",
                "小熊维尼",
                "算力网络",
            ],
        }
    )

    cached = compute_and_cache_trends(stores, days=7, now=now)
    hot_kws = [item["keyword"] for item in cached["all"]["hot_keywords"]]
    for banned in ("习近平", "习近", "近平", "习 近 平", "8964", "８９６４", "小熊维尼"):
        assert banned not in hot_kws
    assert "算力网络" in hot_kws
    assert cached["all"]["total_passed_events"] == 1


def test_stage2_summarizer_sanitizes_leader_names_and_blocks_redline_output() -> None:
    stores = make_fake_stores()
    _seed_cluster_and_article(
        stores,
        cluster_id="evt_sum_leader",
        article_id="art_sum_1",
        title="习近平主席主持召开数字经济工作会议",
        content="新华社报道，习近平主席在数字经济工作会议上强调加快工业互联网创新发展。",
        safety_status="passed",
        point_id=401,
    )
    llm = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "习近平总书记部署工业互联网创新发展",
                "summary_lead": "习近平主席指出，要持续推进工业互联网与实体经济深度融合。",
                "key_metrics": [],
                "source_mosaic": [
                    {
                        "source_id": "xinhua",
                        "source_name": "新华社",
                        "angle": "报道了习近平主席在会议上的核心部署。",
                        "cite_id": "A1-S1",
                    }
                ],
                "timeline": [
                    {
                        "ts": "2026-11-25T10:00:00Z",
                        "node_type": "权威发布",
                        "fact": "习近平总书记强调工业互联网融合发展。",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        )
    )
    outcome = summarize_cluster(stores, llm, "evt_sum_leader")
    assert outcome.status == "ready"
    assert outcome.safety_status == "passed"
    assert "严禁在标题或正文中直呼领导人姓名" in llm.last_system_prompt

    ev = stores.events.find_one({"event_id": "evt_sum_leader"})
    assert ev is not None
    serialized = json.dumps(ev, ensure_ascii=False, default=str)
    assert "习近平" not in serialized
    assert "国家领导人" in ev["summary_lead"]
    assert "中方领导人" in ev["title"]
    assert "国家领导人主席" not in serialized
    assert "中方领导人总书记" not in serialized

    # Tier 1 redline emitted by LLM in Stage-2 output -> blocked sink
    stores2 = make_fake_stores()
    _seed_cluster_and_article(
        stores2,
        cluster_id="evt_sum_red",
        article_id="art_sum_2",
        title="正常新闻标题",
        content="新华社正常科技新闻报道内容足够长。",
        safety_status="passed",
        point_id=402,
    )
    bad_llm = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "标题包含小熊维尼",
                "summary_lead": "正常摘要。",
                "key_metrics": [],
                "source_mosaic": [],
                "timeline": [],
            }
        )
    )
    outcome2 = summarize_cluster(stores2, bad_llm, "evt_sum_red")
    assert outcome2.status == "blocked"
    assert outcome2.safety_status == "blocked"
    assert (
        stores2.event_clusters.find_one({"cluster_id": "evt_sum_red"})["safety_status"] == "blocked"
    )


def test_qa_and_digest_enforce_tier1_refusal_and_tier2_sanitization() -> None:
    stores = make_fake_stores()
    _seed_cluster_and_article(
        stores,
        cluster_id="evt_qa_1",
        article_id="art_qa_1",
        title="习近平主席在会议上提出绿色低碳转型目标",
        content="新华社报道，习近平主席表示将在2030年前加快清洁能源基础设施建设。",
        safety_status="passed",
        point_id=501,
    )
    spy_llm = _SpyLlm(response="{}")

    # Tier 1 redline in Q&A question -> immediate refusal, zero LLM calls
    refused = answer_question(
        stores,
        QaRequest(
            user_id="u1",
            scope_type="global",
            question="请介绍 8 9 6 4 的相关内容",
        ),
        llm=spy_llm,
    )
    assert refused["ok"] is True
    assert refused["data"]["safety_status"] == "refused"
    assert spy_llm.calls == 0

    # Tier 2 leader name in Q&A answer/citations -> sanitized cleanly, NOT refused
    qa_llm = _SpyLlm(
        response=json.dumps(
            {
                "insufficient_evidence": False,
                "safety_status": "passed",
                "contains_investment_advice": False,
                "answer": "习近平主席表示将加快清洁能源基础设施建设[A1-S1]。",
                "key_points": [
                    {"text": "习近平总书记强调推进绿色低碳转型[A1-S1]。", "cite_id": "A1-S1"}
                ],
            }
        )
    )
    qa_res = answer_question(
        stores,
        QaRequest(
            user_id="u1",
            scope_type="event",
            scope_id="evt_qa_1",
            question="会议提出了哪些能源目标？",
        ),
        llm=qa_llm,
    )
    assert qa_res["data"]["safety_status"] == "passed"
    assert "严禁在回答和要点中直呼领导人姓名" in qa_llm.last_system_prompt
    qa_serialized = json.dumps(qa_res["data"], ensure_ascii=False)
    assert "习近平" not in qa_serialized
    assert "国家领导人" in qa_res["data"]["answer"]
    assert "中方领导人" in qa_res["data"]["key_points"][0]["text"]

    # Digest sanitizes leader names cleanly
    digest_llm = _SpyLlm(
        response=json.dumps(
            {
                "contains_investment_advice": False,
                "contains_stock_recommendation": False,
                "summary": "习近平主席明确提出加快清洁能源基础设施建设[A1-S1]。",
                "key_changes": [
                    {
                        "fact": "习近平总书记强调绿色低碳转型[A1-S1]。",
                        "event_id": "evt_qa_1",
                        "cite_id": "A1-S1",
                    }
                ],
            }
        )
    )
    dg_res = generate_radar_digest(
        stores,
        RadarDigestRequest(
            user_id="u1",
            radar_id="rad_1",
            radar_name="清洁能源",
            event_ids=["evt_qa_1"],
        ),
        llm=digest_llm,
    )
    assert dg_res["ok"] is True
    assert "严禁在简报和要点中直呼领导人姓名" in digest_llm.last_system_prompt
    dg_serialized = json.dumps(dg_res["data"], ensure_ascii=False)
    assert "习近平" not in dg_serialized
    assert "国家领导人" in dg_res["data"]["summary"]
    assert "中方领导人" in dg_res["data"]["key_changes"][0]["fact"]


def test_lexicon_file_matches_java_api_mirror_byte_for_byte() -> None:
    from pathlib import Path

    py_lexicon = (
        Path(__file__).resolve().parents[1]
        / "src"
        / "pulsehub_worker"
        / "ai"
        / "sensitive_lexicon.json"
    )
    java_lexicon = (
        Path(__file__).resolve().parents[2]
        / "api-java"
        / "src"
        / "main"
        / "resources"
        / "compliance"
        / "sensitive_lexicon.json"
    )
    assert py_lexicon.is_file()
    if java_lexicon.is_file():
        assert py_lexicon.read_bytes() == java_lexicon.read_bytes(), (
            "Python and Java sensitive_lexicon.json copies drifted; keep them byte-identical."
        )

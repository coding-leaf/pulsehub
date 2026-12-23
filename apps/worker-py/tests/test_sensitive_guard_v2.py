"""Offline tests for Compliance & Sensitive-Word Guard (v2.1.0)."""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone

import pytest

from fakes import make_fake_stores
from pulsehub_worker.ai.qa_engine import QaRequest, answer_question
from pulsehub_worker.ai.safety import has_investment_advice_signal, screen_clusters
from pulsehub_worker.ai.sensitive_guard import (
    contains_leader_name,
    find_hard_block_match,
    find_investment_advice_matches,
    has_any_user_input_blocked_signal,
    has_hard_block_signal,
    has_user_input_blocked_signal,
    inspect_text,
    invalidate_dynamic_rules_cache,
    lexicon_version,
    sanitize_leader_names,
)
from pulsehub_worker.ai.summarizer import summarize_cluster
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.pipeline.clustering import cluster_new_articles


class _SpyLlm:
    def __init__(self, response=None) -> None:
        self.response = response
        self.calls = 0
        self.last_user_prompt = ""

    def complete_json(self, system_prompt, user_prompt, *, model, temperature=0.0, max_tokens=None):
        self.calls += 1
        self.last_user_prompt = user_prompt
        return self.response


class _StaticEmbedder:
    def __init__(self, vec: list[float]) -> None:
        self.vec = vec

    def embed_texts(self, texts):
        return [list(self.vec) for _ in texts]


def test_lexicon_v2_version_and_categories() -> None:
    assert lexicon_version() == "2.1.0"
    assert find_hard_block_match("电信诈骗脚本出售").category == "telecom_scam_gray"
    assert find_hard_block_match("手机号查档接单").category == "privacy_doxxing"
    assert find_hard_block_match("地下卖卵代孕中介").category == "illegal_medical_trafficking"
    assert find_hard_block_match("肉鸡出售").category == "hate_illegal_ads"


@pytest.mark.parametrize(
    "text",
    [
        # Traditional Chinese bypasses
        "臺獨勢力企圖分裂國家",
        "法輪功宣傳材料",
        "電信詐騙腳本打包出售",
        "買賣器官黑市聯繫",
        "開房記錄代查接單",
        "身份證號販賣渠道",
        # 2-char separator bypasses
        "台.独",
        "台/独",
        "台\\独",
        "台|独",
        "台*独",
        "台~独",
        "台^独",
        "台×独",
        "台=独",
        "台，独",
        "台：独",
        "台；独",
        "台(独)",
        # ASCII word separator bypasses
        "x.j.p",
        "X-J-P",
        "n m s l",
        "f-a-l-u-n-g-o-n-g",
        "n.m.s.l",
        # Date variants
        "1989.6.4",
        "1989-6-4",
        "1989/6/4",
        "89.64",
        "6/4事件",
        "记住6/4",
        # Compacted 3+ char
        "购.买.冰.毒",
    ],
)
def test_v2_obfuscation_and_traditional_hard_block(text: str) -> None:
    assert has_hard_block_signal(text) is True


@pytest.mark.parametrize(
    "benign",
    [
        "2026/6/4 发布了季度更新日志",
        "比例为 16/4 或 6/40 的采样配置",
        "模型评分 189.64 分，版本号 v1.2.3",
        "Financial report shows steady basis growth and xjp2026 code",
        "国家反诈中心提醒防范电信诈骗",
        "阿里云发布新版本 DDoS 防护与漏洞修复公告",
        "开发者分享台湾独立游戏工作室出海经验",
        "警方通报打击买卖器官和非法代孕犯罪团伙",
        "某公司发布季度财报，营收同比增长15%，不构成投资建议",
        "跨平台独立部署的微服务架构",
        "中东突发供应链波动",
    ],
)
def test_v2_allow_contexts_and_boundaries_no_false_positives(benign: str) -> None:
    assert find_hard_block_match(benign) is None


def test_v2_leader_punctuation_and_traditional_sanitization() -> None:
    assert contains_leader_name("习*近*平") is True
    assert contains_leader_name("习/近/平") is True
    assert contains_leader_name("習近平主席") is True

    for sample in ("习*近*平出席会议", "习/近/平发表讲话", "習近平主席會見外賓"):
        cleaned = sanitize_leader_names(sample)
        assert not contains_leader_name(cleaned)
        assert "国家领导人" in cleaned


def test_v2_finance_advice_normalized_and_inspect_text() -> None:
    for sample in (
        "买 入 评 级",
        "買入評級",
        "建议加仓",
        "止损点位设在 10 元",
        "strong   buy",
        "price target 120",
        "推荐600519",
    ):
        matches = find_investment_advice_matches(sample)
        assert matches, f"Expected finance match for {sample!r}"
        assert has_investment_advice_signal(sample) is True

    result = inspect_text("习近平主席指出要加强合规建设")
    assert result["blocked"] is False
    assert result["action"] == "sanitize"
    assert "习近平" in result["leader_mentions"]
    assert "国家领导人" in result["sanitized_text"]

    blocked = inspect_text("请看 买 入 评 级 和 台.独")
    assert blocked["blocked"] is True
    assert blocked["action"] == "block"
    assert blocked["hard_block_matches"]
    assert blocked["finance_advice_matches"]


def test_dynamic_rules_and_builtin_cannot_be_weakened() -> None:
    invalidate_dynamic_rules_cache()
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    # Check indexes initialized
    idx_names = {idx["name"] for idx in stores.mongo_db["sensitive_word_rules"].indexes}
    assert {"uk_rule_id", "uk_term_type", "idx_enabled_type"}.issubset(idx_names)

    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_001",
            "term": "神秘暗语测试词",
            "rule_type": "block",
            "category": "custom",
            "enabled": True,
        }
    )
    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_002",
            "term": "神秘暗语测试词放行",
            "rule_type": "allow_context",
            "category": "custom",
            "enabled": True,
        }
    )
    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_003",
            "term": "内部稳翻倍",
            "rule_type": "finance_advice",
            "category": "finance",
            "enabled": True,
        }
    )
    # Attempt to weaken mandatory built-in Tier-1 term with dynamic allow_context
    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_004",
            "term": "小熊维尼恶搞",
            "rule_type": "allow_context",
            "category": "bypass_attempt",
            "enabled": True,
        }
    )
    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_005",
            "term": "已禁用规则词",
            "rule_type": "block",
            "category": "custom",
            "enabled": False,
        }
    )

    assert find_hard_block_match("神秘暗语测试词", db=stores.mongo_db).source == "dynamic"
    assert find_hard_block_match("神秘暗语测试词放行", db=stores.mongo_db) is None
    assert find_hard_block_match("已禁用规则词", db=stores.mongo_db) is None
    assert find_investment_advice_matches("内部稳翻倍", db=stores.mongo_db) == ["内部稳翻倍"]
    # Built-in Tier-1 MUST stay blocked even with matching dynamic allow_context!
    assert find_hard_block_match("小熊维尼恶搞", db=stores.mongo_db).source == "builtin"
    # Verify end-to-end dynamic rule pickup via StorageContext.mongo_db in Q&A & Stage-1
    spy_llm = _SpyLlm(response="{}")
    qa_dyn = answer_question(
        stores,
        QaRequest(user_id="u1", scope_type="global", question="帮我查神秘暗语测试词"),
        llm=spy_llm,
    )
    assert qa_dyn["data"]["safety_status"] == "refused"
    assert spy_llm.calls == 0
    assert "神秘暗语测试词" not in qa_dyn["data"]["question"]

    stores.raw_articles.insert_one(
        {
            "article_id": "art_dyn_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "title": "神秘暗语测试词出现",
            "summary": "正常摘要",
            "content_clean": "正常正文",
            "safety_status": "pending",
            "cluster_id": "evt_dyn_1",
            "qdrant_point_id": 801,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_dyn_1",
            "channel_key": "ai_tech",
            "representative_title": "神秘暗语测试词出现",
            "article_ids": ["art_dyn_1"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "pending",
            "summary_status": "pending",
            "updated_at": datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc),
        }
    )
    s1_dyn = screen_clusters(stores, spy_llm)
    assert s1_dyn.blocked == 1
    assert spy_llm.calls == 0
    assert stores.event_clusters.find_one({"cluster_id": "evt_dyn_1"})["safety_status"] == "blocked"

    # db=None gracefully no-ops for dynamic rules
    assert find_hard_block_match("神秘暗语测试词", db=None) is None
    invalidate_dynamic_rules_cache()


def test_stage1_scans_full_body_passes_excerpt_and_respects_channel_policy() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)

    # Cluster 1: clean title & summary, redline buried deep in content_clean (within 4000 chars)
    buried = ("正常科技行业动态说明。" * 80) + "台.独" + ("后续正常段落。" * 20)
    stores.raw_articles.insert_one(
        {
            "article_id": "art_body_hit",
            "source_id": "ithome",
            "source_name": "IT之家",
            "title": "正常科技标题",
            "summary": "正常摘要内容",
            "content_clean": buried,
            "content_len": len(buried),
            "safety_status": "pending",
            "cluster_id": "evt_body_hit",
            "qdrant_point_id": 601,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_body_hit",
            "channel_key": "ai_tech",
            "representative_title": "正常科技标题",
            "article_ids": ["art_body_hit"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "pending",
            "summary_status": "pending",
            "updated_at": now,
        }
    )

    # Cluster 2: clean, with secondary title & excerpt passed to LLM
    stores.raw_articles.insert_one(
        {
            "article_id": "art_ok_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "title": "开源大模型发布新版本",
            "summary": "本次版本重点优化推理延迟与工具调用能力。",
            "content_clean": "本次版本重点优化推理延迟与工具调用能力。",
            "safety_status": "pending",
            "cluster_id": "evt_ok_excerpt",
            "qdrant_point_id": 602,
        }
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_ok_2",
            "source_id": "qbitai",
            "source_name": "量子位",
            "title": "开发者实测新模型吞吐提升",
            "summary": "多卡推理测试表现稳定。",
            "content_clean": "多卡推理测试表现稳定。",
            "safety_status": "pending",
            "cluster_id": "evt_ok_excerpt",
            "qdrant_point_id": 603,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_ok_excerpt",
            "channel_key": "ai_tech",
            "representative_title": "开源大模型发布新版本",
            "article_ids": ["art_ok_1", "art_ok_2"],
            "source_ids": ["ithome", "qbitai"],
            "source_names": ["IT之家", "量子位"],
            "safety_status": "pending",
            "summary_status": "pending",
            "updated_at": now,
        }
    )

    # Cluster 3: channel policy explicitly allows investment advice flag (verify policy is read)
    stores.channels.update_one(
        {"channel_key": "business_industry"},
        {
            "$set": {
                "compliance_policy": {
                    "forbid_investment_advice": False,
                    "forbid_stock_recommendation": True,
                }
            }
        },
    )
    stores.raw_articles.insert_one(
        {
            "article_id": "art_pol_1",
            "source_id": "eastmoney",
            "source_name": "东方财富网",
            "title": "行业季度营收盘点",
            "summary": "机构汇总季度盈利数据。",
            "content_clean": "机构汇总季度盈利数据。",
            "safety_status": "pending",
            "cluster_id": "evt_pol_test",
            "qdrant_point_id": 604,
        }
    )
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_pol_test",
            "channel_key": "business_industry",
            "representative_title": "行业季度营收盘点",
            "article_ids": ["art_pol_1"],
            "source_ids": ["eastmoney"],
            "source_names": ["东方财富网"],
            "safety_status": "pending",
            "summary_status": "pending",
            "updated_at": now,
        }
    )

    llm = _SpyLlm(
        response=json.dumps(
            {
                "results": [
                    {
                        "cluster_id": "evt_ok_excerpt",
                        "safety_status": "passed",
                        "channel_key": "ai_tech",
                    },
                    {
                        "cluster_id": "evt_pol_test",
                        "safety_status": "passed",
                        "channel_key": "business_industry",
                        "contains_investment_advice": False,
                        "contains_stock_recommendation": True,
                    },
                ]
            }
        )
    )
    stats = screen_clusters(stores, llm)
    assert stats.blocked == 2
    assert stats.passed == 1
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_body_hit"})["safety_status"] == "blocked"
    )
    assert (
        stores.event_clusters.find_one({"cluster_id": "evt_pol_test"})["safety_status"] == "blocked"
    )
    assert "related_titles=[开发者实测新模型吞吐提升]" in llm.last_user_prompt
    assert "excerpt=本次版本重点优化推理延迟与工具调用能力" in llm.last_user_prompt


def test_clustering_blocks_unscreened_redline_before_merging_into_passed_cluster() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_passed_01",
            "channel_key": "ai_tech",
            "representative_title": "开源芯片发布会",
            "cover_image_url": "https://cdn.example.com/clean.jpg",
            "article_count": 1,
            "distinct_sources": 1,
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "article_ids": ["art_clean_01"],
            "centroid_vector": [1.0, 0.0, 0.0],
            "safety_status": "passed",
            "summary_status": "ready",
            "first_seen_at": now - timedelta(hours=1),
            "last_active_at": now - timedelta(hours=1),
            "updated_at": now - timedelta(hours=1),
        }
    )

    bad_article = clean_article(
        RawCandidate(
            source_id="qbitai",
            source_name="量子位",
            url="https://www.qbitai.com/bad-cover.html",
            title="看似正常的跟进标题",
            summary="正常摘要",
            content_html="<p>正文暗藏 臺獨 內容</p>",
            cover_image_url="https://cdn.example.com/evil.jpg",
            published_at_raw=now,
            channel_key="ai_tech",
        ),
        now=now,
    )
    upsert_article_mongo_first(stores, bad_article, now=now)

    stats = cluster_new_articles(stores, _StaticEmbedder([1.0, 0.0, 0.0]), now=now)
    assert stats.blocked_skipped == 1

    cluster = stores.event_clusters.find_one({"cluster_id": "evt_passed_01"})
    assert cluster["article_ids"] == ["art_clean_01"]
    assert cluster["cover_image_url"] == "https://cdn.example.com/clean.jpg"

    art = stores.raw_articles.find_one({"article_id": bad_article.article_id})
    assert art["safety_status"] == "blocked"
    assert art["cluster_id"] is None


def test_stage2_blocks_investment_advice_in_items_and_hard_block_in_source_name() -> None:
    now = datetime(2026, 11, 25, 10, 0, 0, tzinfo=timezone.utc)

    # Case 1: investment advice inside key_metrics
    stores1 = make_fake_stores()
    stores1.raw_articles.insert_one(
        {
            "article_id": "art_s2_1",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/s2_1.htm",
            "title": "正常新闻",
            "summary": "正常内容。",
            "content_clean": "新华社报道正常科技发布数据同比增长10%。",
            "content_len": 25,
            "channel_key": "business_industry",
            "safety_status": "passed",
            "cluster_id": "evt_s2_items_adv",
            "published_at": now,
            "qdrant_point_id": 701,
        }
    )
    stores1.event_clusters.insert_one(
        {
            "cluster_id": "evt_s2_items_adv",
            "channel_key": "business_industry",
            "representative_title": "正常新闻",
            "article_ids": ["art_s2_1"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "passed",
            "summary_status": "pending",
            "updated_at": now,
        }
    )
    llm_adv = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "季度数据发布",
                "summary_lead": "数据同比增长10%。",
                "key_metrics": [
                    {"label": "评级", "value": "买 入 评 级", "context": "", "cite_id": "A1-S1"}
                ],
                "source_mosaic": [],
                "timeline": [],
            }
        )
    )
    outcome1 = summarize_cluster(stores1, llm_adv, "evt_s2_items_adv")
    assert outcome1.status == "blocked"
    assert outcome1.reason == "stage2_items_investment_advice_blocked"

    # Case 2: hard-block inside source_mosaic.source_name
    stores2 = make_fake_stores()
    stores2.raw_articles.insert_one(
        {
            "article_id": "art_s2_2",
            "source_id": "ithome",
            "source_name": "IT之家",
            "url": "https://www.ithome.com/s2_2.htm",
            "title": "正常新闻",
            "summary": "正常内容。",
            "content_clean": "新华社报道正常科技发布数据同比增长10%。",
            "content_len": 25,
            "channel_key": "ai_tech",
            "safety_status": "passed",
            "cluster_id": "evt_s2_src_blk",
            "published_at": now,
            "qdrant_point_id": 702,
        }
    )
    stores2.event_clusters.insert_one(
        {
            "cluster_id": "evt_s2_src_blk",
            "channel_key": "ai_tech",
            "representative_title": "正常新闻",
            "article_ids": ["art_s2_2"],
            "source_ids": ["ithome"],
            "source_names": ["IT之家"],
            "safety_status": "passed",
            "summary_status": "pending",
            "updated_at": now,
        }
    )
    llm_src = _SpyLlm(
        response=json.dumps(
            {
                "safety_status": "passed",
                "title": "正常摘要标题",
                "summary_lead": "正常客观描述。",
                "key_metrics": [],
                "source_mosaic": [
                    {
                        "source_id": "ithome",
                        "source_name": "大纪元",
                        "angle": "客观补充事实。",
                        "cite_id": "A1-S1",
                    }
                ],
                "timeline": [],
            }
        )
    )
    outcome2 = summarize_cluster(stores2, llm_src, "evt_s2_src_blk")
    assert outcome2.status == "blocked"
    assert outcome2.reason == "stage2_items_hard_block_blocked"


def test_qa_refuses_investment_advice_and_redacts_blocked_questions() -> None:
    stores = make_fake_stores()
    spy_llm = _SpyLlm(response="{}")

    res_hard = answer_question(
        stores,
        QaRequest(user_id="u1", scope_type="global", question="帮我查 臺獨 和 x.j.p"),
        llm=spy_llm,
    )
    assert res_hard["data"]["safety_status"] == "refused"
    assert spy_llm.calls == 0
    assert "臺獨" not in res_hard["data"]["question"]
    assert "x.j.p" not in res_hard["data"]["question"]
    log_hard = stores.mongo_db["qa_logs"].find_one({"qa_id": res_hard["data"]["qa_id"]})
    assert "臺獨" not in log_hard["question"]
    assert "x.j.p" not in log_hard["question"]

    res_fin = answer_question(
        stores,
        QaRequest(user_id="u1", scope_type="global", question="现在推荐买 入 评 级600519吗？"),
        llm=spy_llm,
    )
    assert res_fin["data"]["safety_status"] == "refused"
    assert spy_llm.calls == 0
    assert "600519" not in res_fin["data"]["question"]
    log_fin = stores.mongo_db["qa_logs"].find_one({"qa_id": res_fin["data"]["qa_id"]})
    assert "600519" not in log_fin["question"]


def test_user_input_blocked_signal_v21_and_parity() -> None:
    from pathlib import Path

    # Blank / punctuation-only inputs do not false-positive
    for blank in (None, "", "   ", "..."):
        assert has_user_input_blocked_signal(blank) is False

    # Tier-2 leader names & obfuscations blocked on user input but not Tier-1 hard-blocked
    for leader_text in (
        "习近平",
        "习近平总书记",
        "習近平",
        "习\u200b近\u200c平",
        "习*近*平",
        "毛泽东",
        "邓小平",
        "何立峰",
        "张又侠",
        "薄熙来",
        "关于李强总理讲话的讨论",
    ):
        assert has_user_input_blocked_signal(leader_text) is True, leader_text
        assert has_hard_block_signal(leader_text) is False, leader_text

    # Exact 2-char split fragments (including punctuation/traditional obfuscation)
    for frag in ("习近", "近平", "习.近", "習近", "毛泽", "泽东", "立峰", "又侠", "熙来", "胡锦", "江泽"):
        assert has_user_input_blocked_signal(frag) is True, frag

    # Expanded Tier-1 & high-specificity pinyin variants
    for term in ("xijinping", "xi.jin.ping", "baizhigeming", "sitongqiao", "ai换脸诈骗教程", "盗u授权脚本", "免费社工库"):
        assert has_user_input_blocked_signal(term) is True, term

    # Dynamic rule integration
    invalidate_dynamic_rules_cache()
    stores = make_fake_stores()
    stores.mongo_db["sensitive_word_rules"].insert_one(
        {
            "rule_id": "swr_ui_1",
            "term": "测试动态违禁词",
            "rule_type": "block",
            "category": "custom",
            "enabled": True,
        }
    )
    assert has_user_input_blocked_signal("包含测试动态违禁词", db=stores.mongo_db) is True
    assert has_any_user_input_blocked_signal("正常科技新闻", "习近", db=stores.mongo_db) is True
    assert has_any_user_input_blocked_signal("人工智能", "美联储利率", db=stores.mongo_db) is False
    invalidate_dynamic_rules_cache()

    # Benign inputs remain allowed
    for benign in (
        "人工智能大模型",
        "美联储利率决议",
        "英伟达财报分析",
        "新能源车出口数据",
        "生物医药创新药",
        "历史博物馆展览",
        "平台独立部署",
        "国家反诈中心宣传",
    ):
        assert has_user_input_blocked_signal(benign) is False, benign

    # Byte-for-byte parity check between Java and Python lexicon JSON
    repo_root = Path(__file__).resolve().parents[3]
    py_path = repo_root / "apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json"
    java_path = repo_root / "apps/api-java/src/main/resources/compliance/sensitive_lexicon.json"
    assert py_path.read_bytes() == java_path.read_bytes()

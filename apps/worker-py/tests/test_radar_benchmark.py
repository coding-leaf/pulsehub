"""Realistic offline benchmark tests for Slice 2 Personal Radar scoring, overflow, and backfill."""

from __future__ import annotations

import json
import math
from datetime import datetime, timedelta, timezone
from typing import Any

from fakes import make_fake_stores
from pulsehub_worker.bus.streams import STREAM_RADAR_MATCHES, StreamEnvelope
from pulsehub_worker.pipeline.radar_matcher import (
    RADAR_BACKFILL_TOP_K,
    RADAR_QDRANT_SEARCH_LIMIT,
    compute_hybrid_score,
    match_event_against_radars,
    sync_radar_rule,
)


def _cosine_vec_pair(target_cos: float, dim: int = 8) -> tuple[list[float], list[float]]:
    """Build two L2-normalized vectors whose exact cosine similarity is `target_cos`."""
    c = max(-1.0, min(1.0, target_cos))
    s = math.sqrt(max(0.0, 1.0 - c * c))
    base = [1.0] + [0.0] * (dim - 1)
    other = [c, s] + [0.0] * (dim - 2)
    return base, other


# Realistic 24-article bilingual news corpus with realistic cosine similarities in [0.18, 0.86].
_REALISTIC_CORPUS: list[dict[str, Any]] = [
    {
        "event_id": "evt_bm_01",
        "channel_key": "ai_tech",
        "title": "DeepSeek 发布新一代开源推理模型 R2，多卡吞吐显著提升",
        "summary_lead": "新模型在代码生成与数学推理评测中表现突出。",
        "key_metrics": [{"label": "上下文", "value": "128K", "context": "原生支持"}],
        "sim_ai": 0.86,
        "sim_semi": 0.44,
        "sim_av": 0.28,
        "sim_macro": 0.20,
    },
    {
        "event_id": "evt_bm_02",
        "channel_key": "ai_tech",
        "title": "英伟达发布新一代数据中心 GPU 架构规划",
        "summary_lead": "围绕高带宽显存与液冷机柜方案推进量产。",
        "key_metrics": [{"label": "制程", "value": "先进节点", "context": "下半年交付"}],
        "sim_ai": 0.72,
        "sim_semi": 0.85,
        "sim_av": 0.24,
        "sim_macro": 0.21,
    },
    {
        "event_id": "evt_bm_03",
        "channel_key": "business_industry",
        "title": "中国商飞交付新一批 C919 客机投入暑运航线",
        "summary_lead": "干线客运执飞航班量稳步增长。",
        "key_metrics": [{"label": "机型", "value": "C919", "context": "商业交付"}],
        "sim_ai": 0.21,
        "sim_semi": 0.23,
        "sim_av": 0.84,
        "sim_macro": 0.26,
    },
    {
        "event_id": "evt_bm_04",
        "channel_key": "ai_tech",
        "title": "OpenAI 公布多模态 API 计费调整方案",
        "summary_lead": "开发者可按调用量申请批处理折扣。",
        "key_metrics": [],
        "sim_ai": 0.78,
        "sim_semi": 0.35,
        "sim_av": 0.19,
        "sim_macro": 0.22,
    },
    {
        "event_id": "evt_bm_05",
        "channel_key": "business_industry",
        "title": "某消费电子品牌发布新款智能手表",
        "summary_lead": "支持心率监测与离线支付功能，定价亲民。",
        "key_metrics": [{"label": "芯片供应商", "value": "英伟达", "context": "仅边缘测试提及"}],
        "sim_ai": 0.36,
        "sim_semi": 0.42,
        "sim_av": 0.18,
        "sim_macro": 0.19,
    },
    {
        "event_id": "evt_bm_06",
        "channel_key": "policy_macro",
        "title": "美联储会议纪要强调关注核心 PCE 通胀路径",
        "summary_lead": "官员指出需更多数据确认利率调整节奏。",
        "key_metrics": [{"label": "核心PCE", "value": "2.8%", "context": "同比涨幅"}],
        "sim_ai": 0.19,
        "sim_semi": 0.22,
        "sim_av": 0.20,
        "sim_macro": 0.83,
    },
    {
        "event_id": "evt_bm_07",
        "channel_key": "global_pulse",
        "title": "Global aviation suppliers expand composite wing capacity for C919 rivals",
        "summary_lead": "Aerospace supply chains prepare for higher narrowbody delivery targets.",
        "key_metrics": [],
        "sim_ai": 0.18,
        "sim_semi": 0.20,
        "sim_av": 0.68,
        "sim_macro": 0.23,
    },
    {
        "event_id": "evt_bm_08",
        "channel_key": "general_hot",
        "title": "12月10日国内旅游景区推出冬季联票",
        "summary_lead": "多地文旅部门发布10月客流统计，美国和中国游客均有回升。",
        "key_metrics": [],
        "sim_ai": 0.18,
        "sim_semi": 0.19,
        "sim_av": 0.22,
        "sim_macro": 0.21,
    },
    {
        "event_id": "evt_bm_09",
        "channel_key": "business_industry",
        "title": "家电评测对比多款净水器滤芯寿命",
        "summary_lead": "提及所谓 PCE 环保塑料材料与美联储加息无关的消费趋势。",
        "key_metrics": [],
        "sim_ai": 0.18,
        "sim_semi": 0.20,
        "sim_av": 0.19,
        "sim_macro": 0.21,
    },
    {
        "event_id": "evt_bm_10",
        "channel_key": "ai_tech",
        "title": "多家云厂商宣布接入 DeepSeek 接口降低推理成本",
        "summary_lead": "企业级私有化部署需求明显上升。",
        "key_metrics": [],
        "sim_ai": 0.81,
        "sim_semi": 0.39,
        "sim_av": 0.20,
        "sim_macro": 0.21,
    },
    {
        "event_id": "evt_bm_11",
        "channel_key": "global_pulse",
        "title": "NVIDIA partners with European labs on sovereign AI clusters",
        "summary_lead": "High-efficiency GPU racks will power climate and protein simulations.",
        "key_metrics": [],
        "sim_ai": 0.74,
        "sim_semi": 0.79,
        "sim_av": 0.21,
        "sim_macro": 0.20,
    },
    {
        "event_id": "evt_bm_12",
        "channel_key": "ai_tech",
        "title": "开源社区推出轻量级端侧 AI 语音助手框架",
        "summary_lead": "支持离线唤醒与低功耗本地部署。",
        "key_metrics": [],
        "sim_ai": 0.66,
        "sim_semi": 0.31,
        "sim_av": 0.19,
        "sim_macro": 0.18,
    },
    {
        "event_id": "evt_bm_13",
        "channel_key": "business_industry",
        "title": "新能源汽车电池回收网络覆盖超百城",
        "summary_lead": "动力电池梯次利用标准进一步完善。",
        "key_metrics": [],
        "sim_ai": 0.22,
        "sim_semi": 0.29,
        "sim_av": 0.25,
        "sim_macro": 0.24,
    },
    {
        "event_id": "evt_bm_14",
        "channel_key": "policy_macro",
        "title": "央行开展逆回购操作维护流动性合理充裕",
        "summary_lead": "银行间市场资金利率保持平稳。",
        "key_metrics": [],
        "sim_ai": 0.19,
        "sim_semi": 0.21,
        "sim_av": 0.20,
        "sim_macro": 0.67,
    },
    {
        "event_id": "evt_bm_15",
        "channel_key": "ai_tech",
        "title": "晶圆厂公布下一代封装产能扩张计划",
        "summary_lead": "重点支撑高算力芯片与光互连模块需求。",
        "key_metrics": [{"label": "产能目标", "value": "翻倍", "context": "算力芯片配套"}],
        "sim_ai": 0.54,
        "sim_semi": 0.77,
        "sim_av": 0.22,
        "sim_macro": 0.20,
    },
    {
        "event_id": "evt_bm_16",
        "channel_key": "general_hot",
        "title": "城市马拉松报名开启，十万名跑者参与抽签",
        "summary_lead": "赛事医疗保障点增至 30 处。",
        "key_metrics": [],
        "sim_ai": 0.18,
        "sim_semi": 0.18,
        "sim_av": 0.19,
        "sim_macro": 0.18,
    },
    {
        "event_id": "evt_bm_17",
        "channel_key": "ai_tech",
        "title": "新一代空间站科研载荷完成地面联调",
        "summary_lead": "涉及 SPACE 探索与轨道通信测试。",
        "key_metrics": [],
        "sim_ai": 0.23,
        "sim_semi": 0.25,
        "sim_av": 0.34,
        "sim_macro": 0.19,
    },
    {
        "event_id": "evt_bm_18",
        "channel_key": "business_industry",
        "title": "国产半导体测试设备进入多家封测厂产线",
        "summary_lead": "良率监控与自动化分选效率显著改善。",
        "key_metrics": [],
        "sim_ai": 0.33,
        "sim_semi": 0.71,
        "sim_av": 0.21,
        "sim_macro": 0.20,
    },
    {
        "event_id": "evt_bm_19",
        "channel_key": "global_pulse",
        "title": "European airlines evaluate long-haul fleet renewal options",
        "summary_lead": "Fuel burn metrics drive procurement timelines.",
        "key_metrics": [],
        "sim_ai": 0.19,
        "sim_semi": 0.20,
        "sim_av": 0.56,
        "sim_macro": 0.22,
    },
    {
        "event_id": "evt_bm_20",
        "channel_key": "business_industry",
        "title": "数据中心液冷服务器订单环比增长",
        "summary_lead": "推理集群能耗标准推动改造需求。",
        "key_metrics": [{"label": "客户", "value": "云厂商", "context": "DeepSeek 适配"}],
        "sim_ai": 0.62,
        "sim_semi": 0.58,
        "sim_av": 0.20,
        "sim_macro": 0.21,
    },
]


def test_benchmark_single_entity_and_keyword_deadlock_fixed() -> None:
    for entity in ("DeepSeek", "英伟达", "C919"):
        radar = {
            "radar_id": f"rad_{entity}",
            "user_id": "u1",
            "entities": [entity],
            "keywords": [],
            "channel_keys": [],
            "min_match_score": 0.62,
            "enabled": True,
        }
        event = {
            "channel_key": "ai_tech",
            "title": f"行业快讯：关注 {entity} 最新动态",
            "summary_lead": "市场各方持续跟进产品迭代进展。",
            "safety_status": "passed",
        }
        # Degraded mode (no vectors): single entity hits 0.72 >= 0.62
        degraded = compute_hybrid_score(radar, event, semantic_score=0.0, vector_available=False)
        assert degraded.matched is True
        assert degraded.score == 0.72
        assert degraded.matched_terms == [entity]

        # Vector mode with moderate semantic relevance (0.34 >= 0.30): >= 0.68 matches!
        vec_ok = compute_hybrid_score(radar, event, semantic_score=0.34, vector_available=True)
        assert vec_ok.matched is True
        assert vec_ok.score == 0.68

        # Vector mode with clearly irrelevant cosine (0.19 < 0.30): capped at 0.50 -> blocked
        vec_low = compute_hybrid_score(radar, event, semantic_score=0.19, vector_available=True)
        assert vec_low.matched is False
        assert vec_low.score == 0.50

    # Entity strictly outranks keyword when both have 1 hit in degraded & vector modes
    kw_radar = {
        "radar_id": "rad_kw",
        "user_id": "u1",
        "entities": [],
        "keywords": ["算力"],
        "min_match_score": 0.62,
        "enabled": True,
    }
    ent_radar = {
        "radar_id": "rad_ent",
        "user_id": "u1",
        "entities": ["英伟达"],
        "keywords": [],
        "min_match_score": 0.62,
        "enabled": True,
    }
    ev = {
        "channel_key": "ai_tech",
        "title": "英伟达扩大算力供给",
        "summary_lead": "新一代数据中心交付加速。",
        "safety_status": "passed",
    }
    assert compute_hybrid_score(ent_radar, ev, vector_available=False).score == 0.72
    assert compute_hybrid_score(kw_radar, ev, vector_available=False).score == 0.64
    assert (
        compute_hybrid_score(ent_radar, ev, semantic_score=0.42, vector_available=True).score
        > compute_hybrid_score(kw_radar, ev, semantic_score=0.42, vector_available=True).score
    )


def test_benchmark_realistic_20_event_corpus_precision_and_recall() -> None:
    ai_radar = {
        "radar_id": "rad_ai",
        "user_id": "u_bm",
        "entities": ["DeepSeek"],
        "keywords": ["AI", "算力", "10月", "美国"],
        "channel_keys": [],
        "min_match_score": 0.62,
        "enabled": True,
    }
    macro_radar = {
        "radar_id": "rad_macro",
        "user_id": "u_bm",
        "entities": [],
        "keywords": ["PCE", "美联储", "12月10日", "中国"],
        "channel_keys": [],
        "min_match_score": 0.62,
        "enabled": True,
    }

    ai_matched = set()
    macro_matched = set()
    for item in _REALISTIC_CORPUS:
        ev = {**item, "safety_status": "passed"}
        res_ai = compute_hybrid_score(ai_radar, ev, semantic_score=item["sim_ai"])
        if res_ai.matched:
            ai_matched.add(item["event_id"])
        res_macro = compute_hybrid_score(macro_radar, ev, semantic_score=item["sim_macro"])
        if res_macro.matched:
            macro_matched.add(item["event_id"])

    # DeepSeek hit in title (01, 10) AND via key_metrics (20), plus OpenAI excluded from "AI" keyword
    assert {"evt_bm_01", "evt_bm_10", "evt_bm_20"}.issubset(ai_matched)
    # Anti-FP: marathon, tourism (10月/美国), SPACE, appliance PCE noise all excluded
    assert "evt_bm_08" not in ai_matched
    assert "evt_bm_09" not in ai_matched
    assert "evt_bm_16" not in ai_matched
    assert "evt_bm_17" not in ai_matched
    # Key metric entity match check: evt_bm_05 carries 英伟达 inside key_metrics
    nv_radar = {
        "radar_id": "rad_nv",
        "user_id": "u_bm",
        "entities": ["英伟达"],
        "keywords": [],
        "min_match_score": 0.62,
        "enabled": True,
    }
    ev_05 = {**_REALISTIC_CORPUS[4], "safety_status": "passed"}
    nv_res = compute_hybrid_score(nv_radar, ev_05, semantic_score=ev_05["sim_semi"])
    assert nv_res.matched is True
    assert nv_res.matched_terms == ["英伟达"]

    # ASCII word boundary: OpenAI does NOT match bare keyword "AI"
    oa_res = compute_hybrid_score(
        {"radar_id": "r_oa", "keywords": ["AI"], "entities": [], "min_match_score": 0.62},
        {**_REALISTIC_CORPUS[3], "safety_status": "passed"},
        semantic_score=0.20,
        vector_available=True,
    )
    assert oa_res.matched_terms == []
    assert oa_res.matched is False

    # Macro precision: Fed/PCE matches evt_bm_06; irrelevant appliance/tourism excluded
    assert "evt_bm_06" in macro_matched
    assert "evt_bm_08" not in macro_matched
    assert "evt_bm_09" not in macro_matched


def test_qdrant_overflow_limit_200_does_not_falsely_gate_radar() -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()

    base_vec, other_vec = _cosine_vec_pair(0.75)

    # Seed 200+ dummy radars inside Qdrant radars_vec so search returns >= 200 hits
    for i in range(RADAR_QDRANT_SEARCH_LIMIT + 5):
        stores.qdrant_store.upsert_radar_vector(
            10_000 + i,
            list(base_vec),
            {
                "radar_id": f"rad_filler_{i}",
                "user_id": "u_fill",
                "channel_keys": ["ai_tech"],
                "enabled": True,
                "min_match_score": 0.62,
            },
        )

    # Target radar HAS qdrant_point_id set, but intentionally omitted from Qdrant top-200 hits
    stores.radar_rules.insert_one(
        {
            "radar_id": "rad_overflow_target",
            "user_id": "u_target",
            "name": "DeepSeek 追踪",
            "entities": ["DeepSeek"],
            "keywords": [],
            "channel_keys": ["ai_tech"],
            "min_match_score": 0.62,
            "qdrant_point_id": 999_999,
            "enabled": True,
        }
    )

    now = datetime.now(timezone.utc)
    stores.event_clusters.insert_one(
        {
            "cluster_id": "evt_overflow_1",
            "channel_key": "ai_tech",
            "representative_title": "DeepSeek 新模型上线",
            "safety_status": "passed",
            "summary_status": "ready",
            "centroid_vector": list(other_vec),
            "last_active_at": now,
            "updated_at": now,
        }
    )
    stores.events.insert_one(
        {
            "event_id": "evt_overflow_1",
            "cluster_id": "evt_overflow_1",
            "channel_key": "ai_tech",
            "title": "DeepSeek 新模型上线",
            "summary_lead": "多项基准性能提升。",
            "safety_status": "passed",
            "summary_status": "ready",
            "heat_score": 88.0,
            "updated_at": now,
        }
    )

    report = match_event_against_radars(stores, "evt_overflow_1")
    matched_ids = {m["radar_id"] for m in report.matches}
    # Because Qdrant returned >= 200 hits, missing target must fall back to lexical_only (0.72), NOT sem=0.0!
    assert "rad_overflow_target" in matched_ids


def test_backfill_top10_and_last_sync_status_persisted() -> None:
    class _StaticEmbedder:
        def embed_texts(self, texts):
            v, _ = _cosine_vec_pair(0.80)
            return [list(v) for _ in texts]

    class _FailingEmbedder:
        def embed_texts(self, texts):
            raise RuntimeError("embedder down")

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime.now(timezone.utc)

    # Seed 14 recent safe ready events matching C919
    for i in range(14):
        cid = f"evt_bf_{i:02d}"
        ts = now - timedelta(hours=i + 1)
        stores.event_clusters.insert_one(
            {
                "cluster_id": cid,
                "channel_key": "business_industry",
                "representative_title": f"C919 交付进展 {i}",
                "safety_status": "passed",
                "summary_status": "ready",
                "heat_score": 60.0 + i,
                "centroid_vector": _cosine_vec_pair(0.82)[0],
                "last_active_at": ts,
                "updated_at": ts,
            }
        )
        stores.events.insert_one(
            {
                "event_id": cid,
                "cluster_id": cid,
                "channel_key": "business_industry",
                "title": f"C919 交付进展 {i}",
                "summary_lead": "商飞推进交付。",
                "safety_status": "passed",
                "summary_status": "ready",
                "heat_score": 60.0 + i,
                "updated_at": ts,
            }
        )

    payload = {
        "radar_id": "rad_bf_sync",
        "user_id": "u_bf",
        "name": "C919",
        "semantic_query": "C919 商业交付",
        "keywords": [],
        "entities": ["C919"],
        "channel_keys": ["business_industry"],
        "min_match_score": 0.62,
        "enabled": True,
    }
    stores.radar_rules.insert_one(dict(payload))
    env = StreamEnvelope.create("radar.upserted", payload, producer="api-java")

    outcome = sync_radar_rule(stores, env, embedder=_StaticEmbedder())
    assert outcome.matches_published == RADAR_BACKFILL_TOP_K == 10
    assert outcome.sync_status == "synced"
    doc = stores.radar_rules.find_one({"radar_id": "rad_bf_sync"})
    assert doc["last_sync_status"] == "synced"
    assert doc["last_synced_at"] is not None
    assert len(stores.redis.streams.get(STREAM_RADAR_MATCHES, [])) == 10

    # When embedder fails -> last_sync_status == "lexical_only" and backfill still succeeds
    payload_lex = {**payload, "radar_id": "rad_bf_lex"}
    stores.radar_rules.insert_one(dict(payload_lex))
    env_lex = StreamEnvelope.create("radar.upserted", payload_lex, producer="api-java")
    outcome_lex = sync_radar_rule(stores, env_lex, embedder=_FailingEmbedder())
    assert outcome_lex.sync_status == "lexical_only"
    assert outcome_lex.matches_published == 10
    doc_lex = stores.radar_rules.find_one({"radar_id": "rad_bf_lex"})
    assert doc_lex["last_sync_status"] == "lexical_only"
    assert doc_lex["last_synced_at"] is not None
    assert doc_lex["qdrant_point_id"] is None

    # Verify serialized payload in stream is snake_case
    first_env = StreamEnvelope.from_redis_fields(stores.redis.streams[STREAM_RADAR_MATCHES][0][1])
    parsed = json.loads(first_env.payload)
    assert {"radar_id", "user_id", "event_id", "match_score", "matched_terms"}.issubset(
        parsed.keys()
    )

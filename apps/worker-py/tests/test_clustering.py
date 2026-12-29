"""Offline tests for 72h sliding-window clustering and irreversible blocked invariant."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

from fakes import make_fake_stores
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.connectors.fetcher import RawCandidate
from pulsehub_worker.pipeline.cleaner import clean_article, upsert_article_mongo_first
from pulsehub_worker.pipeline.clustering import cluster_new_articles


class _MapEmbedder:
    def __init__(self, mapping: dict[str, list[float]]) -> None:
        self.mapping = mapping

    def embed_texts(self, texts):
        out = []
        for text in texts:
            matched = [1.0, 0.0, 0.0]
            for key, vec in self.mapping.items():
                if key in text:
                    matched = vec
                    break
            out.append(matched)
        return out


def test_clustering_72h_window_and_stable_cluster_id() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)
    settings = WorkerSettings(
        _env_file=None, CLUSTER_WINDOW_HOURS=72, CLUSTER_SIMILARITY_THRESHOLD=0.76
    )

    a1 = clean_article(
        RawCandidate(
            source_id="ithome",
            source_name="IT之家",
            url="https://www.ithome.com/1.htm",
            title="新一代向量模型发布",
            summary="发布 1024 维模型",
            published_at_raw=now - timedelta(hours=2),
            channel_key="ai_tech",
        ),
        now=now,
    )
    a2 = clean_article(
        RawCandidate(
            source_id="qbitai",
            source_name="量子位",
            url="https://www.qbitai.com/2.html",
            title="量子位跟进向量模型评测",
            summary="8192 上下文评测",
            published_at_raw=now - timedelta(hours=1),
            channel_key="ai_tech",
        ),
        now=now,
    )
    upsert_article_mongo_first(stores, a1, now=now)
    upsert_article_mongo_first(stores, a2, now=now)

    embedder = _MapEmbedder(
        {
            "新一代向量模型发布": [1.0, 0.0, 0.0],
            "量子位跟进向量模型评测": [0.98, 0.1, 0.0],
        }
    )
    stats = cluster_new_articles(stores, embedder, settings, now=now)
    assert stats.clusters_created == 1
    assert stats.clusters_updated == 1

    clusters = stores.event_clusters.find({})
    assert len(clusters) == 1
    cid = clusters[0]["cluster_id"]
    assert cid.startswith("evt_")
    assert clusters[0]["article_count"] == 2
    assert clusters[0]["distinct_sources"] == 2

    # Expired (> 72h) cluster should not absorb new similar article
    stores.event_clusters.update_one(
        {"cluster_id": cid},
        {"$set": {"last_active_at": now - timedelta(hours=80)}},
    )
    a3 = clean_article(
        RawCandidate(
            source_id="hackernews",
            source_name="Hacker News",
            url="https://news.ycombinator.com/item?id=99",
            title="向量模型后续讨论",
            summary="社区基准测试",
            published_at_raw=now,
            channel_key="global_pulse",
        ),
        now=now,
    )
    upsert_article_mongo_first(stores, a3, now=now)
    stats2 = cluster_new_articles(
        stores,
        _MapEmbedder({"向量模型后续讨论": [1.0, 0.0, 0.0]}),
        settings,
        now=now,
    )
    assert stats2.clusters_created == 1
    assert len(stores.event_clusters.find({})) == 2


def test_blocked_cluster_is_never_resurrected_by_reclustering() -> None:
    stores = make_fake_stores()
    now = datetime(2026, 11, 25, 12, 0, 0, tzinfo=timezone.utc)
    stores.event_clusters.update_one(
        {"cluster_id": "evt_blocked_01"},
        {
            "$setOnInsert": {
                "cluster_id": "evt_blocked_01",
                "channel_key": "business_industry",
                "representative_title": "违规荐股内容",
                "article_count": 1,
                "distinct_sources": 1,
                "source_ids": ["eastmoney"],
                "source_names": ["东方财富网"],
                "article_ids": ["art_old_01"],
                "centroid_vector": [0.0, 1.0, 0.0],
                "safety_status": "blocked",
                "summary_status": "blocked",
                "first_seen_at": now - timedelta(hours=1),
                "last_active_at": now - timedelta(hours=1),
                "updated_at": now - timedelta(hours=1),
            }
        },
        upsert=True,
    )

    follow_up = clean_article(
        RawCandidate(
            source_id="eastmoney",
            source_name="东方财富网",
            url="https://finance.eastmoney.com/a/blocked_followup.html",
            title="违规荐股跟进报道",
            summary="同样的话题",
            published_at_raw=now,
            channel_key="business_industry",
        ),
        now=now,
    )
    upsert_article_mongo_first(stores, follow_up, now=now)

    stats = cluster_new_articles(
        stores,
        _MapEmbedder({"违规荐股跟进报道": [0.0, 1.0, 0.0]}),
        now=now,
    )
    assert stats.blocked_skipped == 1

    cluster = stores.event_clusters.find_one({"cluster_id": "evt_blocked_01"})
    assert cluster is not None
    assert cluster["safety_status"] == "blocked"
    assert cluster["summary_status"] == "blocked"

    art = stores.raw_articles.find_one({"article_id": follow_up.article_id})
    assert art is not None
    assert art["safety_status"] == "blocked"


def test_new_cluster_from_old_article_uses_published_at_for_last_active_at() -> None:
    stores = make_fake_stores()
    ref_now = datetime(2026, 12, 29, 12, 0, 0, tzinfo=timezone.utc)
    old_pub = datetime(2025, 6, 5, 8, 30, 0, tzinfo=timezone.utc)

    old_art = clean_article(
        RawCandidate(
            source_id="chinanews_gn",
            source_name="中新网时政",
            url="https://www.chinanews.com.cn/gn/2025/06-05/123456.shtml",
            title="去年旧稿回归测试标题",
            summary="验证新建簇活跃时间不被抓取时间覆盖",
            published_at_raw=old_pub,
            channel_key="policy_macro",
        ),
        now=ref_now,
    )
    upsert_article_mongo_first(stores, old_art, now=ref_now)

    stats = cluster_new_articles(
        stores,
        _MapEmbedder({"去年旧稿回归测试标题": [0.0, 0.0, 1.0]}),
        now=ref_now,
    )
    assert stats.clusters_created == 1

    clusters = stores.event_clusters.find({})
    assert len(clusters) == 1
    assert clusters[0]["first_seen_at"] == old_pub
    assert clusters[0]["last_active_at"] == old_pub
    assert clusters[0]["updated_at"] == ref_now

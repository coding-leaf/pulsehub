"""Zero-LLM heat time-series recording, burst keyword extraction, and Redis trend caching."""

from __future__ import annotations

import json
import logging
import re
from collections import Counter
from collections.abc import Mapping, Sequence
from datetime import datetime, timedelta, timezone
from typing import Any

from pulsehub_worker.ai.sensitive_guard import (
    get_compiled_lexicon,
    has_hard_block_signal,
    is_sensitive_trend_keyword,
)
from pulsehub_worker.bus.keys import TREND_CACHE_KEY_PREFIX, TREND_CACHE_TTL_SECONDS
from pulsehub_worker.storage.seeds import DEFAULT_CHANNEL_KEYS
from pulsehub_worker.utils.time import ensure_utc as _ensure_utc

logger = logging.getLogger(__name__)

_EN_TOKEN_RE = re.compile(r"\b[A-Za-z][A-Za-z0-9.+#_-]{1,24}\b")
_ZH_RUN_RE = re.compile(r"[\u4e00-\u9fff]{2,}")
_ZH_SPLIT_CHARS_RE = re.compile(
    r"[的了着过吗呢啊吧在和与及或并而但将把被让向从到以为于由至使给这那该其等中有无不是]"
)
_URL_RE = re.compile(r"https?://\S+")
_HTML_TAG_RE = re.compile(r"<[^>]+>")

_EN_STOPWORDS = frozenset(
    {
        "the",
        "and",
        "for",
        "with",
        "from",
        "that",
        "this",
        "are",
        "was",
        "were",
        "will",
        "has",
        "have",
        "had",
        "been",
        "not",
        "but",
        "you",
        "your",
        "our",
        "its",
        "they",
        "their",
        "them",
        "who",
        "what",
        "when",
        "where",
        "why",
        "how",
        "all",
        "can",
        "could",
        "would",
        "should",
        "may",
        "might",
        "more",
        "most",
        "some",
        "such",
        "than",
        "then",
        "into",
        "over",
        "after",
        "before",
        "about",
        "under",
        "between",
        "through",
        "during",
        "new",
        "news",
        "says",
        "said",
        "report",
        "reports",
        "reported",
        "release",
        "releases",
        "released",
        "update",
        "updates",
        "updated",
        "launch",
        "launches",
        "launched",
        "via",
        "http",
        "https",
        "www",
        "com",
        "org",
        "net",
        "html",
        "htm",
        "rss",
        "feed",
        "utm",
        "amp",
        "post",
        "article",
        "read",
        "today",
        "now",
        "first",
        "latest",
        "company",
        "companies",
        "industry",
        "market",
        "global",
        "world",
        "china",
        "using",
        "used",
        "use",
        "make",
        "made",
        "makes",
        "show",
        "shows",
    }
)

_ZH_STOPWORDS = frozenset(
    {
        "报道",
        "发布",
        "宣布",
        "公司",
        "表示",
        "指出",
        "认为",
        "显示",
        "消息",
        "获悉",
        "日前",
        "近日",
        "今日",
        "昨日",
        "今年",
        "去年",
        "明年",
        "目前",
        "当前",
        "未来",
        "通过",
        "进行",
        "实现",
        "提供",
        "支持",
        "推出",
        "正式",
        "公布",
        "披露",
        "回应",
        "方面",
        "相关",
        "主要",
        "核心",
        "全面",
        "持续",
        "不断",
        "进一步",
        "已经",
        "正在",
        "可以",
        "可能",
        "需要",
        "应该",
        "成为",
        "带来",
        "引发",
        "关注",
        "市场",
        "行业",
        "领域",
        "企业",
        "机构",
        "用户",
        "平台",
        "系统",
        "技术",
        "产品",
        "服务",
        "数据",
        "功能",
        "方案",
        "模式",
        "发展",
        "增长",
        "提升",
        "升级",
        "合作",
        "战略",
        "布局",
        "记者",
        "编辑",
        "来源",
        "原文",
        "更多",
        "查看",
        "详情",
        "点击",
        "阅读",
        "文章",
        "内容",
        "问题",
        "情况",
        "影响",
        "结果",
        "研究",
        "报告",
        "分析",
        "预期",
        "预计",
        "超过",
        "亿元",
        "万元",
        "美元",
        "人民币",
        "同比",
        "环比",
        "多家",
        "多个",
        "最新",
        "重磅",
        "快讯",
        "观察",
        "动态",
        "进展",
        "突破",
        "创新",
        "打造",
        "构建",
        "加速",
        "推动",
        "促进",
        "加强",
        "深化",
        "优化",
        "完善",
        "建立",
        "开启",
        "亮相",
        "登场",
        "迎来",
        "全球",
        "国内",
        "海外",
        "中国",
        "美国",
    }
)


def _strip_leader_spans_for_keywords(text: str) -> str:
    """Replace protected leader name spans with spaces so neither full names nor n-grams leak."""
    if not text:
        return ""
    result = text
    for _name, pat in get_compiled_lexicon().leader_detect_patterns:
        if pat.search(result):
            result = pat.sub(" ", result)
    return result


def extract_keywords(text: str, *, max_keywords: int = 12) -> list[str]:
    """Extract clean Chinese/English entity phrases and high-frequency terms without LLMs."""
    if not text or not isinstance(text, str):
        return []
    if has_hard_block_signal(text):
        return []

    cleaned = _URL_RE.sub(" ", text)
    cleaned = _HTML_TAG_RE.sub(" ", cleaned)
    cleaned = _strip_leader_spans_for_keywords(cleaned)

    scores: Counter[str] = Counter()
    display_form: dict[str, str] = {}

    for match in _EN_TOKEN_RE.finditer(cleaned):
        raw = match.group(0).strip(".-_")
        if len(raw) < 2 or raw.isdigit():
            continue
        low = raw.lower()
        if low in _EN_STOPWORDS:
            continue
        # Prefer proper-case / uppercase / versioned terms like GPT-5, DeepSeek, AI
        weight = 2 if (any(c.isupper() for c in raw) or any(c.isdigit() for c in raw)) else 1
        scores[low] += weight
        display_form.setdefault(low, raw)

    for run in _ZH_RUN_RE.findall(cleaned):
        for seg in _ZH_SPLIT_CHARS_RE.split(run):
            seg = seg.strip()
            if len(seg) < 2:
                continue
            if 2 <= len(seg) <= 4:
                if seg not in _ZH_STOPWORDS:
                    scores[seg] += 2
                    display_form.setdefault(seg, seg)
            else:
                # Generate 2-3 char phrases for longer unsplit Chinese runs
                for size in (3, 2):
                    for idx in range(0, len(seg) - size + 1):
                        sub = seg[idx : idx + size]
                        if sub not in _ZH_STOPWORDS:
                            scores[sub] += 1
                            display_form.setdefault(sub, sub)

    ordered = sorted(scores.items(), key=lambda kv: (-kv[1], -len(display_form[kv[0]]), kv[0]))
    safe_keywords: list[str] = []
    for key, _ in ordered:
        candidate = display_form[key]
        if is_sensitive_trend_keyword(candidate):
            continue
        safe_keywords.append(candidate)
        if len(safe_keywords) >= max_keywords:
            break
    return safe_keywords


def record_heat_snapshots(
    stores: Any,
    passed_clusters: Sequence[Mapping[str, Any]] | None = None,
    *,
    now: datetime | None = None,
) -> int:
    """Append hourly heat_timeseries snapshots strictly for safety_status == 'passed' clusters."""
    ref_now = _ensure_utc(now) or datetime.now(timezone.utc)
    hour_ts = ref_now.replace(minute=0, second=0, microsecond=0)
    cutoff = ref_now - timedelta(hours=72)

    if passed_clusters is None:
        candidates = list(stores.event_clusters.find({"safety_status": "passed"}))
    else:
        candidates = list(passed_clusters)

    inserted = 0
    for cluster in candidates:
        if cluster.get("safety_status") != "passed":
            continue
        cid = str(cluster.get("cluster_id") or "").strip()
        if not cid:
            continue

        last_active = _ensure_utc(
            cluster.get("last_active_at")
            or cluster.get("updated_at")
            or cluster.get("first_seen_at")
        )
        if last_active is not None and last_active < cutoff:
            continue

        existing = stores.heat_timeseries.find_one({"meta.cluster_id": cid, "ts": hour_ts})
        if existing is not None:
            continue

        channel_key = str(cluster.get("channel_key") or "general_hot")
        kw_source = (
            f"{cluster.get('representative_title') or ''} {cluster.get('summary_lead') or ''}"
        )
        if has_hard_block_signal(kw_source):
            continue
        keywords = extract_keywords(kw_source, max_keywords=10)

        snapshot = {
            "ts": hour_ts,
            "meta": {
                "cluster_id": cid,
                "channel_key": channel_key,
            },
            "article_velocity": int(cluster.get("article_count") or 1),
            "source_diversity": int(cluster.get("distinct_sources") or 1),
            "heat_score": float(cluster.get("heat_score") or 0.0),
            "keywords_snapshot": keywords,
        }
        stores.heat_timeseries.insert_one(snapshot)
        inserted += 1

    return inserted


def _build_channel_trend_payload(
    *,
    channel_key: str,
    days: int,
    ref_now: datetime,
    passed_clusters: dict[str, dict[str, Any]],
    ts_points: list[dict[str, Any]],
    active_sources_count: int,
) -> dict[str, Any]:
    scoped_clusters = {
        cid: c
        for cid, c in passed_clusters.items()
        if channel_key == "all" or str(c.get("channel_key") or "") == channel_key
    }
    scoped_ids = set(scoped_clusters.keys())

    start_date = (ref_now - timedelta(days=days - 1)).date()
    day_buckets: dict[str, dict[str, dict[str, Any]]] = {
        (start_date + timedelta(days=offset)).strftime("%Y-%m-%d"): {} for offset in range(days)
    }

    for pt in ts_points:
        meta = pt.get("meta") or {}
        cid = str(meta.get("cluster_id") or "")
        if cid not in scoped_ids:
            continue
        pt_dt = _ensure_utc(pt.get("ts"))
        if pt_dt is None:
            continue
        bucket = pt_dt.strftime("%Y-%m-%d")
        if bucket not in day_buckets:
            continue
        prev = day_buckets[bucket].get(cid)
        heat = float(pt.get("heat_score") or 0.0)
        velocity = int(pt.get("article_velocity") or 0)
        if prev is None or heat >= prev["heat_score"]:
            day_buckets[bucket][cid] = {
                "heat_score": heat,
                "article_count": velocity,
            }

    for cid, cluster in scoped_clusters.items():
        ref_dt = _ensure_utc(
            cluster.get("last_active_at")
            or cluster.get("updated_at")
            or cluster.get("published_at")
            or cluster.get("first_seen_at")
        )
        if ref_dt is None:
            continue
        bucket = ref_dt.strftime("%Y-%m-%d")
        if bucket in day_buckets and cid not in day_buckets[bucket]:
            day_buckets[bucket][cid] = {
                "heat_score": float(cluster.get("heat_score") or 0.0),
                "article_count": int(cluster.get("article_count") or 1),
            }

    series: list[dict[str, Any]] = []
    for bucket_str in sorted(day_buckets.keys()):
        entries = list(day_buckets[bucket_str].values())
        event_count = len(entries)
        article_count = sum(e["article_count"] for e in entries)
        if event_count:
            avg_heat = round(sum(e["heat_score"] for e in entries) / event_count, 2)
            max_heat = round(max(e["heat_score"] for e in entries), 2)
        else:
            avg_heat = 0.0
            max_heat = 0.0
        series.append(
            {
                "bucket": bucket_str,
                "event_count": event_count,
                "article_count": article_count,
                "avg_heat": avg_heat,
                "max_heat": max_heat,
            }
        )

    # Burst keywords: recent 24h vs previous 48h across strictly passed clusters
    t_24h = ref_now - timedelta(hours=24)
    t_72h = ref_now - timedelta(hours=72)

    cluster_kw_24h: dict[str, set[str]] = {}
    cluster_kw_prev48h: dict[str, set[str]] = {}

    for pt in ts_points:
        meta = pt.get("meta") or {}
        cid = str(meta.get("cluster_id") or "")
        if cid not in scoped_ids:
            continue
        pt_dt = _ensure_utc(pt.get("ts"))
        if pt_dt is None:
            continue
        kws = [
            str(k).strip()
            for k in (pt.get("keywords_snapshot") or [])
            if str(k).strip() and not is_sensitive_trend_keyword(str(k).strip())
        ]
        if not kws:
            continue
        if pt_dt >= t_24h:
            cluster_kw_24h.setdefault(cid, set()).update(kws)
        elif pt_dt >= t_72h:
            cluster_kw_prev48h.setdefault(cid, set()).update(kws)

    for cid, cluster in scoped_clusters.items():
        if cid in cluster_kw_24h or cid in cluster_kw_prev48h:
            continue
        ref_dt = _ensure_utc(
            cluster.get("last_active_at")
            or cluster.get("updated_at")
            or cluster.get("published_at")
            or cluster.get("first_seen_at")
        )
        if ref_dt is None or ref_dt < t_72h:
            continue
        text = f"{cluster.get('title') or cluster.get('representative_title') or ''} {cluster.get('summary_lead') or ''}"
        kws = extract_keywords(text, max_keywords=10)
        if not kws:
            continue
        if ref_dt >= t_24h:
            cluster_kw_24h.setdefault(cid, set()).update(kws)
        else:
            cluster_kw_prev48h.setdefault(cid, set()).update(kws)

    c_24h: Counter[str] = Counter()
    c_prev48h: Counter[str] = Counter()
    best_sample_for_kw: dict[str, tuple[float, str, str]] = {}

    for cid, kws in cluster_kw_24h.items():
        cluster = scoped_clusters[cid]
        heat = float(cluster.get("heat_score") or 0.0)
        ch = str(cluster.get("channel_key") or "general_hot")
        for kw in kws:
            c_24h[kw] += 1
            prev_sample = best_sample_for_kw.get(kw)
            if prev_sample is None or heat > prev_sample[0]:
                best_sample_for_kw[kw] = (heat, cid, ch)

    for _cid, kws in cluster_kw_prev48h.items():
        for kw in kws:
            c_prev48h[kw] += 1

    hot_keywords: list[dict[str, Any]] = []
    for kw, count_now in c_24h.items():
        prev_count = c_prev48h.get(kw, 0)
        burst_ratio = round((count_now + 1.0) / ((prev_count / 2.0) + 1.0), 2)
        _heat, sample_cid, sample_ch = best_sample_for_kw[kw]
        hot_keywords.append(
            {
                "keyword": kw,
                "count": int(count_now),
                "burst_ratio": burst_ratio,
                "channel_key": sample_ch,
                "sample_event_id": sample_cid,
            }
        )

    hot_keywords.sort(key=lambda item: (-item["burst_ratio"], -item["count"], item["keyword"]))

    return {
        "channel_key": channel_key,
        "days": days,
        "series": series,
        "hot_keywords": hot_keywords[:12],
        "active_sources_count": active_sources_count,
        "total_passed_events": len(scoped_clusters),
        "updated_at": ref_now.strftime("%Y-%m-%dT%H:%M:%SZ"),
    }


def compute_and_cache_trends(
    stores: Any,
    days: int = 7,
    *,
    now: datetime | None = None,
) -> dict[str, dict[str, Any]]:
    """Aggregate passed events & heat_timeseries into Redis TrendOverview payloads for all + channels."""
    ref_now = _ensure_utc(now) or datetime.now(timezone.utc)
    eff_days = max(1, min(int(days), 30))
    cutoff = ref_now - timedelta(days=eff_days)

    # Fail-Closed: only safety_status == "passed" clusters/events are eligible
    passed_clusters_list = list(stores.event_clusters.find({"safety_status": "passed"}))
    passed_by_id: dict[str, dict[str, Any]] = {}
    for cluster in passed_clusters_list:
        cid = str(cluster.get("cluster_id") or "").strip()
        if not cid:
            continue
        c_text = f"{cluster.get('representative_title') or ''} {cluster.get('summary_lead') or ''}"
        if has_hard_block_signal(c_text):
            continue
        passed_by_id[cid] = dict(cluster)

    for ev in stores.events.find({"safety_status": "passed"}):
        cid = str(ev.get("cluster_id") or ev.get("event_id") or "").strip()
        if not cid:
            continue
        ev_text = f"{ev.get('title') or ''} {ev.get('summary_lead') or ''}"
        if has_hard_block_signal(ev_text):
            passed_by_id.pop(cid, None)
            continue
        if cid in passed_by_id:
            merged = dict(passed_by_id[cid])
            merged.update({k: v for k, v in ev.items() if v is not None})
            passed_by_id[cid] = merged
        else:
            # Verify cluster isn't blocked if it exists
            raw_cluster = stores.event_clusters.find_one({"cluster_id": cid})
            if raw_cluster is not None and raw_cluster.get("safety_status") != "passed":
                continue
            passed_by_id[cid] = dict(ev)

    ts_points = [
        pt
        for pt in stores.heat_timeseries.find({"ts": {"$gte": cutoff}})
        if str((pt.get("meta") or {}).get("cluster_id") or "") in passed_by_id
    ]

    enabled_sources = list(stores.sources.find({"enabled": True}))
    active_sources_count = 0
    for src in enabled_sources:
        open_until = _ensure_utc(src.get("circuit_open_until"))
        if src.get("circuit_state") == "open" and open_until is not None and open_until > ref_now:
            continue
        active_sources_count += 1

    channel_keys = ["all"]
    seeded_channels = [
        str(ch["channel_key"])
        for ch in stores.channels.find({"enabled": True})
        if ch.get("channel_key")
    ]
    for ch_key in seeded_channels or list(DEFAULT_CHANNEL_KEYS):
        if ch_key not in channel_keys:
            channel_keys.append(ch_key)

    outputs: dict[str, dict[str, Any]] = {}
    for ch_key in channel_keys:
        payload = _build_channel_trend_payload(
            channel_key=ch_key,
            days=eff_days,
            ref_now=ref_now,
            passed_clusters=passed_by_id,
            ts_points=ts_points,
            active_sources_count=active_sources_count,
        )
        outputs[ch_key] = payload
        if getattr(stores, "redis", None) is not None:
            cache_key = f"{TREND_CACHE_KEY_PREFIX}{ch_key}"
            stores.redis.set(
                cache_key,
                json.dumps(payload, ensure_ascii=False),
                ex=TREND_CACHE_TTL_SECONDS,
            )

    return outputs

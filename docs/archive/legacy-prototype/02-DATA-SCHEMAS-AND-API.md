# 02 · 数据契约与 REST API 接口规范（Data Schemas & API Contract）

> **交接定位**：新工程建立 Pydantic v2 Model、MongoDB/Qdrant 索引初始化脚本、Redis Key 管理及前端 TypeScript 类型定义的权威依据。

---

## 1. 多模 NoSQL 存储契约

### 1.1 MongoDB 7.0（原型库名 `truth_pulse_demo`，端口 `27018:27017`）

#### 集合 1：`raw_articles`（原始清洗后报道主表）
- **现有索引**：
  - `fingerprint_1`（Unique Ascending）：`SHA-256(url.strip() or title.strip())`
  - `source_id_1_fetched_at_-1`（Compound）
  - **工程版建议补充索引**：`(safety_blocked, is_video_stub, published_at_utc DESC)`、`url_1`（供集群回查加速）、`(qdrant_indexed, published_at_utc)`
- **文档 Schema**：
```json
{
  "fingerprint": "sha256_hex_64",
  "source_id": "eastmoney",
  "source_name": "东方财富网",
  "tier": "T1 | T2 | T3",
  "layer": "L1_FULL | L2_HOT | L2_STUB",
  "title": "清洗后标题",
  "url": "https://...",
  "summary": "正文前240字摘要",
  "content": "完整清洗后正文",
  "content_len": 1586,
  "published_at": "原始发布时间字符串或时间戳",
  "published_at_utc": "2026-11-19T03:37:12+00:00",
  "fetched_at": "ISODate(...)",
  "last_seen_at": "ISODate(...)",
  "is_video_stub": false,
  "safety_blocked": false,
  "qdrant_indexed": true,
  "qdrant_point_id": 123456789012345,
  "rank": 1,
  "heat_score": 7904058.0,
  "raw_meta": {
    "comment_count": 312,
    "media_source": "澎湃新闻"
  }
}
```

#### 集合 2：`heat_timeseries`（原生 Time-Series 集合）
- **建表参数**：`timeseries={"timeField": "ts", "metaField": "meta", "granularity": "minutes"}`
- **写入条件**：`eff_layer == "L2_HOT"` 且 `heat_score is not None`
```json
{
  "ts": "ISODate('2026-11-18T14:32:21.496Z')",
  "meta": { "source_id": "baidu_hot", "title": "热榜词条前80字" },
  "rank": 1,
  "heat_score": 7904058.0
}
```

#### 集合 3：`event_clusters`（跨源事件聚簇 + Stage-1 安全门状态）
- **建议索引**：`cluster_id_1`（Unique）、`(safe_to_display, category, distinct_sources DESC)`、`article_refs.url`（供 RAG 关联事件簇查询）
```json
{
  "cluster_id": "evt_4eef470482",
  "safe_to_display": true,
  "category": "科技创新 | 商业财经 | 宏观与产业政策 | 国际动态 | 民生文体 | 已拦截",
  "risk_tag": "none | domestic_negative | domestic_sensitive | china_redline | parse_fallback",
  "screened_at": "2026-11-19T04:24:50+00:00",
  "distinct_sources": 6,
  "article_count": 24,
  "l1_long_count": 22,
  "sources": ["新浪科技", "新浪财经", "第一财经", "IT之家"],
  "tier_breakdown": { "T1": 1, "T2": 23, "T3": 0 },
  "coverage_tag": "多圈层均衡覆盖 | 权威/专业媒体聚焦 | 大众热榜升温",
  "sample_titles": ["标题1", "标题2", "标题3", "标题4"],
  "article_refs": [
    {
      "source_name": "新浪科技",
      "tier": "T2",
      "title": "...",
      "url": "https://...",
      "published_at_utc": "2026-11-16T09:09:46+00:00",
      "content_len": 1420
    }
  ]
}
```

#### 集合 4：`events`（Stage-2 深度多源客观综述文档，当前标准 `schema_version = 2`）
- **建议索引**：`cluster_id_1`（Unique）、`(safe_to_display, schema_version)`
```json
{
  "cluster_id": "evt_4eef470482",
  "schema_version": 2,
  "safe_to_display": true,
  "category": "商业财经",
  "risk_tag": "none",
  "coverage_tag": "多圈层均衡覆盖",
  "distinct_sources": 6,
  "article_count": 24,
  "sources": ["新浪科技", "新浪财经", "第一财经"],
  "tier_breakdown": { "T1": 1, "T2": 23, "T3": 0 },
  "article_refs": [ "...同 event_clusters..." ],
  "summary_data": {
    "safe_to_display": true,
    "category": "商业财经",
    "risk_tag": "none",
    "neutral_title": "百度与腾讯发布2026年第三季度财报，披露AI业务进展与投入规划",
    "summary": "2-3句客观事实综述...",
    "is_coherent_event": true,
    "excluded_articles": ["A3"],
    "key_metrics": [
      {
        "label": "百度Q3总营收",
        "value": "308亿元",
        "context": "2026年第三季度",
        "cite_id": "A1-S1",
        "source_name": "新浪科技",
        "url": "https://..."
      }
    ],
    "entities": [
      { "name": "百度", "type": "企业 | 机构 | 政策 | 技术 | 地区" }
    ],
    "timeline": [
      {
        "time_utc": "2026-11-16T09:09:46+00:00",
        "source_name": "新浪科技",
        "node_type": "首发 | 权威发布 | 跟进 | 补充细节",
        "fact": "客观进展摘要",
        "cite_id": "A1-S1",
        "verbatim_quote": "后台按 cite_id 回填的逐字原句",
        "url": "https://..."
      }
    ],
    "facets": [
      {
        "dimension": "核心财务数据",
        "summary": "一句话概述该维度要点",
        "contributions": [
          {
            "source_name": "新浪科技",
            "point": "该信源补充的具体客观要点",
            "cite_id": "A1-S2",
            "verbatim_quote": "原句...",
            "url": "https://..."
          }
        ]
      }
    ]
  }
}
```

#### 集合 5 & 6：`subscriptions` / `keyword_subscriptions`
- `subscriptions`: `{"cluster_id": "evt_xxx", "subscribed_at": "UTC ISO"}`
- `keyword_subscriptions`: `{"keyword": "AI", "created_at": "UTC ISO"}`

---

### 1.2 Redis 7（端口 `6380:6379`，开启 `--appendonly yes`）
| Key 命名 | 类型 | TTL | 用途 |
| :--- | :--- | :--- | :--- |
| `truth_pulse:seen_fingerprints` | `SET` | 永久（工程版建议按需设周期/布隆过滤器） | 采集入库 `O(1)` 指纹去重 |
| `truth_pulse:realtime_titles` | `ZSET` | 永久（工程版建议按天分桶 `realtime_titles:YYYYMMDD` + 7天 TTL） | 实时加权热词标题榜（`L1_FULL +3.0`, `L2_HOT +1.5`） |
| `truth_pulse:kw_stats:v3:{days}:{limit}` | `STRING` (JSON) | `300s` | 词云与 Burst 检测缓存；新入库或安全拦截后主动 `DELETE` 失效 |

---

### 1.3 Qdrant 向量库（端口 `6333` HTTP / `6334` gRPC）
- **Collection**: `truth_pulse_articles`
- **Vectors Config**: `size = 1024`, `distance = COSINE`（模型 `BAAI/bge-m3`）
- **Deterministic Point ID**: `int(hashlib.md5(fingerprint.encode("utf-8")).hexdigest()[:15], 16)`
- **Payload Fields**: `mongo_id`, `fingerprint`, `source_id`, `source_name`, `tier`, `layer`, `title`, `url`, `published_at_utc`, `content_len`
- **工程版建议补充**：在 Qdrant Payload 上增加 `safety_blocked` 字段并建 Payload Index（`source_id`、`published_at_utc`、`safety_blocked`），可在向量召回阶段直接下推过滤，无需回查 MongoDB 后再剔除。

---

## 2. REST API 契约清单（基于现有 `src/app.py`）

> 工程版建议统一加版本前缀 `/api/v1/...`，并统一响应包装或保持 RESTful 状态码。

| 方法与路径 | 查询/请求体参数 | 核心响应结构与约束 |
| :--- | :--- | :--- |
| `GET /api/overview` | 无 | 返回 `nosql_health`, `counts`（合规总库/干净长文/向量点/已放行簇/已综述数）, `safety_gateway`（`screened_total`, `passed_count`, `blocked_count`, `pass_rate`, `by_category` 5赛道分布；**禁止返回被拦标题**） |
| `GET /api/events` | `filter_mode` (`all\|summarized\|coverage_focus\|subscribed`), `category` (5赛道名或空), `q` (关键字) | **硬约束：只查 `safe_to_display: true`**；按 `(is_summarized, distinct_sources, article_count)` 降序返回 `{total, items[]}` |
| `GET /api/events/{cluster_id}` | 路径 `cluster_id` | 仅返回 `safe_to_display: true` 的详情（合并 `events` v2 与 `event_clusters`）；被拦截或不存在返回 `404` |
| `POST /api/events/{cluster_id}/summarize` | 路径 `cluster_id`（兼容别名 `/verify`） | 命中 v2 缓存且 `article_count` 未变则返 `{cached: true, blocked: false, event}`；否则调 DeepSeek Stage-2，若二次安全复核拦截则立即写库屏蔽并返 `{cached: false, blocked: true}` |
| `POST /api/events/{cluster_id}/subscribe` | 路径 `cluster_id` | 切换追踪状态，返回 `{cluster_id, is_subscribed}` |
| `POST /api/search/semantic` | JSON `{query: str(1..200), mode: "rag_qa"\|"search", category?: str, top_k?: int(3..12)}` | 执行 LangGraph 4 节点 Agentic RAG，返回 `query_safe`, `safety_reason`, `rewritten_query`, `search_keywords`, `attempts`, `dense_count`, `sparse_count`, `top_rerank_score`, `answer`, `key_findings[]`, `citations_verified`, `citation_audit`, `documents[]`, `related_clusters[]`, `trace[]`, `usage`, `total_ms` |
| `POST /api/ingest/refresh` | 无 | 实时拉取 7 个快速国内源并失效词云缓存，返回 `{fetched, new_inserted, dedup_skipped, total_in_mongo, details[]}` |
| `GET /api/analytics/keywords` | `days` (1..35), `limit` (默认45) | 排除 `safety_blocked` 与红线词，返回 `{days, docs_analyzed, keywords[], bursts[]}` |
| `GET /api/analytics/trend` | `keyword`, `days` (3..35) | 返回按天对齐的 `dates[]`, `total[]`, `t1[]`, `t2[]`, `t3[]`, `comments[]`, `top_sources[]`, `articles[]`（最多20篇） |
| `GET /api/analytics/who_watches` | 无 | 返回 `tier_totals`, `top_commented[]`（网易高评论榜，已过滤敏感词）, `top_baidu_hot[]` |
| `GET /api/brief/event/{cluster_id}` | 路径 `cluster_id` | 返回 `{cluster_id, markdown}`（被拦截返回 `404`） |
| `GET /api/brief/daily` | 无 | 返回今日全库合规综述 Markdown `{markdown}` |
| `GET/POST/DELETE /api/keyword-subscriptions` | POST `{keyword}` / DELETE `/{keyword}` | 关键词长期追更 CRUD（`GET` 返回含近7天与今日命中数的列表） |

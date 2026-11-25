# 04 · Demo 到工程化重构蓝图与迁移指南（Engineering Blueprint）

> **交接定位**：指导新工作区如何从 `truth-pulse-demo` 平滑升级为结构清晰、可维护、可测试、可一键部署的工程级项目。

---

## 1. 推荐目标工程目录结构

新工作区建议采用 **清晰分层 + 全栈 Docker 编排**（保留核心算法逻辑，彻底剥离 `scripts/` 里的临时探测脚本）：

```text
pulsehub/
├── docker-compose.yml              # 一键拉起 mongo + redis + qdrant + api + worker (+ frontend)
├── .env.example                    # 完整环境变量模板（禁止提交真实 .env）
├── backend/
│   ├── Dockerfile
│   ├── pyproject.toml              # 依赖锁定（uv / poetry / pip）
│   ├── app/
│   │   ├── main.py                 # FastAPI 入口 + lifespan（启动连接池与定时调度器）
│   │   ├── core/
│   │   │   ├── config.py           # pydantic-settings 强类型配置
│   │   │   ├── logging.py          # 结构化 JSON 日志 + trace_id
│   │   │   └── safety_rules.py     # 红线正则、黑名单源与 5 赛道枚举
│   │   ├── schemas/                # Pydantic v2 请求/响应契约（对齐 02 文档）
│   │   ├── infra/
│   │   │   ├── mongo.py            # 异步 Motor 或同步 PyMongo 仓储封装 + 索引初始化
│   │   │   ├── redis_store.py      # 指纹去重、按天分桶热榜、缓存失效
│   │   │   └── qdrant_store.py     # 向量集合管理 + Payload 索引 + 增量查询
│   │   ├── ingestion/
│   │   │   ├── base.py             # 统一重试/限速/超时 HTTP 客户端封装
│   │   │   ├── extractors.py       # 直接平移原 src/extractors.py
│   │   │   ├── cleaners.py         # 直接平移原 src/cleaners.py
│   │   │   └── connectors/         # 按来源拆文件（t1_official.py / t2_finance.py / t2_tech_rss.py / t3_hot.py）
│   │   ├── workflows/
│   │   │   ├── clustering.py       # 升级版：72h 滑动窗口增量聚簇
│   │   │   ├── safety_gateway.py   # Stage-1 批量安全门 + raw_articles 下沉同步
│   │   │   ├── summarizer.py       # Stage-2 多源客观综述 + 指标卡 + 拼图
│   │   │   └── rag_graph.py        # 直接平移并模块化原 src/rag_agent.py（LangGraph StateGraph）
│   │   ├── analytics/
│   │   │   ├── radar.py            # 词云、Burst 检测、30天趋势（平移原 src/analytics.py）
│   │   │   └── brief.py            # 事件/每日 Markdown 简报生成器
│   │   ├── api/v1/                 # 按领域拆 Router（overview / events / rag / radar / briefs / ops）
│   │   └── workers/
│   │       └── scheduler.py        # APScheduler 定时任务 + 运行审计日志表 pipeline_runs
│   └── tests/                      # pytest 单测（cleaners / safety Fail-Closed / citation audit / API mock）
├── frontend/                       # 可选：继续保留轻量单页打包，或迁至 React + Vite + TypeScript
└── docs/                           # 直接放入本交接包 01-04 文档
```

---

## 2. 哪些直接平移，哪些必须工程化重构？

### 2.1 可直接平移复用的高质量资产
- `src/extractors.py`（`trafilatura` → `BeautifulSoup` 双引擎）；
- `src/cleaners.py`（6 类时间格式归一化 + 站点去噪正则 + 空壳隔离）；
- `src/sources.py` & `src/sources_extra.py` 中 24 路已验证国内信源解析逻辑（建议加 `tenacity` 指数退避重试，解决 `xinhua` 偶发 DNS 抖动）；
- `src/ai_pipeline.py` 与 `src/rag_agent.py` 的核心 LangGraph 状态机、RRF 融合、BGE-Reranker 调用与程序化引文审计；
- `static/index.html` 的明暗双主题 `light-dark()` 设计系统与组件视觉规范。

### 2.2 工程化必须解决的 5 个关键改造点（按优先级排序）
1. **P0 · 全量聚类 → 72h 滑动窗口增量吸收（将 135s 压至 2s 内）**
   - 原型瓶颈：`scripts/cluster_and_verify.py` 每轮对全库 `7,424` 篇做全量 `query_points`，耗时 ~135 秒；
   - 工程方案：增量入库新文章写入 Qdrant 后，**仅用新文章向量检索近 72 小时内的近邻（`published_at_utc >= now - 72h`）**；若命中已有事件簇则直接并入该簇并刷新 `article_count`（自动触发下次综述更新），未命中则仅在新文章间建新簇并送入 Stage-1 安全门。
2. **P0 · 无人值守调度 + 运行可观测性（`pipeline_runs` 集合）**
   - 引入 `APScheduler`（或独立 Worker 进程）：每 30 分钟跑一轮 `增量采集 -> 增量向量化 -> 增量聚簇 -> Stage-1 安全门`；
   - 每次执行写入 MongoDB `pipeline_runs`（记录各通道抓取数、新增数、失败原因、耗时、DeepSeek Token 消耗），供前端或 `/api/v1/ops/runs` 查看。
3. **P1 · 数据库连接复用与并发安全**
   - 原型 `src/app.py` 每次请求都执行 `DemoStorage()`（新建 `MongoClient` / `Redis` / `QdrantClient`）；
   - 工程版必须在 FastAPI `lifespan` 启动阶段初始化**全局单例连接池**并在关闭时优雅释放，彻底消除高并发下的连接泄露与额外建连延迟。
4. **P1 · Qdrant Payload 过滤下推 + Redis Key 生命周期治理**
   - 为 Qdrant `truth_pulse_articles` 建立 `safety_blocked`（bool）、`source_id`（keyword）、`published_at_utc`（datetime/integer）Payload 索引，RAG 召回与聚类检索直接在 Qdrant 侧过滤；
   - Redis `realtime_titles` 改为按天分桶 `pulsehub:realtime_titles:YYYYMMDD` 并设 7 天过期。
5. **P2 · 自动化测试与 CI 基线**
   - 必写 4 类核心单元测试（无需真实调用付费 API，使用 Mock）：
     1. `test_cleaners.py`：各站点广告去噪、6 种时间格式转 UTC、空壳视频判定；
     2. `test_safety_fail_closed.py`：验证 JSON 畸形/缺失 `cluster_id` 时默认判 `safe_to_display=False`，验证 `/api/v1/events` 与详情接口绝不泄漏被拦截簇；
     3. `test_citation_audit.py`：验证 RAG 回答中编造 `[D99]` 时被代码自动剥离并标记 `citations_verified=False`；
     4. `test_rrf_fusion.py`：验证 Dense + Sparse RRF 排名融合正确性。

---

## 3. 环境变量契约（`.env.example` 基准）

```env
# 多模 NoSQL 存储（新工程统一命名为 pulsehub）
MONGO_URI=mongodb://localhost:27018/pulsehub
MONGO_DB=pulsehub
REDIS_URL=redis://localhost:6380/0
QDRANT_URL=http://localhost:6333

# SiliconFlow（免费向量 + Cross-Encoder 重排）
SILICONFLOW_API_KEY=
SILICONFLOW_BASE_URL=https://api.siliconflow.cn/v1
SILICONFLOW_EMBED_MODEL=BAAI/bge-m3
SILICONFLOW_RERANK_MODEL=BAAI/bge-reranker-v2-m3

# DeepSeek（安全分流 + 多源综述 + Agentic RAG）
DEEPSEEK_API_KEY=
DEEPSEEK_BASE_URL=https://api.deepseek.com/v1
DEEPSEEK_MODEL=deepseek-chat

# 调度与运行参数（工程版新增）
SCHEDULER_ENABLED=true
CRAWL_INTERVAL_MINUTES=30
CLUSTER_WINDOW_HOURS=72
```

---

## 4. 原型存量数据迁移建议（可选复用现有 8,344 篇历史语料）

如果希望新工程一启动就自带原型积累的 **36 天连续数据（8,344 篇报道 + 8,469 向量点）**，无需重新全量抓取，可按以下命令备份迁移：

```bash
# 1. 从原型 MongoDB 容器导出数据（端口 27018）
docker exec truth_pulse_demo_mongo mongodump --db truth_pulse_demo --archive=/tmp/pulse_seed.archive --gzip
docker cp truth_pulse_demo_mongo:/tmp/pulse_seed.archive ./seed/pulse_seed.archive

# 2. 导入到新工程 MongoDB（支持库名重映射）
docker cp ./seed/pulse_seed.archive <new_mongo_container>:/tmp/pulse_seed.archive
docker exec <new_mongo_container> mongorestore --archive=/tmp/pulse_seed.archive --gzip \
  --nsFrom="truth_pulse_demo.*" --nsTo="pulsehub.*"

# 3. Qdrant 向量快照（或直接在新工程跑一次增量向量化脚本，BAAI/bge-m3 免费，8000篇约2分钟）
curl -X POST "http://localhost:6333/collections/truth_pulse_articles/snapshots"
```

---

## 5. 新工作区推荐 3 阶段推进节奏

1. **Milestone 1（底座骨架，Day 1–2）**：搭建 `backend/` 分层目录 + `docker-compose.yml` + 单例连接池 + Pydantic v2 Schema + `cleaners`/`extractors`/`connectors` 平移 + `pytest` 跑绿。
2. **Milestone 2（核心工作流，Day 3–4）**：落地 72h 增量聚簇 + Stage-1/Stage-2 安全综述 + LangGraph Agentic RAG + `APScheduler` 定时调度与 `pipeline_runs` 监控接口。
3. **Milestone 3（前端与交付，Day 5–6）**：接入现代前端工程（或沿用升级后的轻量界面），新增“调度运行日志面板”，完成全栈 Docker 一键启停验收。

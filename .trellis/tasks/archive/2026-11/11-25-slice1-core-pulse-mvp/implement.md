# Slice 1 Implementation Plan（小步原子批次清单）

> 执行纪律：严格遵循 **KISS / 非必要不抽象 / 深模块 / 低参数**；每个批次结束后立即运行对应端的离线验证，全部 6 项门禁绿灯后方可收尾。

---

## Ordered Execution Batches

### Batch 1 · 共享契约 `v0.2` 与跨语言 Fixture
- [ ] 更新 `contracts/mongodb-schema.md`（增补 `pipeline_runs`、不可逆 `blocked` 下沉不变量、`citations[].verbatim_quote`、索引清单）
- [ ] 更新 `contracts/redis-streams.md`（增补 `pulse:radar_sync`、`pulse:ops_commands` 与 `pulse:summary_*` 精确载荷）
- [ ] 更新 `contracts/openapi-skeleton.yaml`（补齐 Slice 1 5 个接口 DTO 与 `POST /api/v1/events/{cluster_id}/summarize`）
- [ ] 新增 `contracts/fixtures/{event_detail_sample,stream_summary_request,stream_summary_completed}.json`
- [ ] 更新 `.env.example`（补充 `AUTO_SUMMARIZE_TOP_N=5`、`CLUSTER_WINDOW_HOURS=72` 等运行配置）

### Batch 2 · `apps/worker-py` 底座、索引种子与 5 源采集清洗
- [ ] 完善 `apps/worker-py/pyproject.toml` 依赖（`pymongo`、`redis`、`qdrant-client`、`httpx`、`tenacity`、`feedparser`、`trafilatura`、`beautifulsoup4`、`lxml`、`openai`、`respx`）与 `config.py`
- [ ] 实现 `storage/stores.py`（Mongo/Redis/Qdrant 连接上下文 + 幂等建索引 + 5 频道/5 首发信源种子初始化）
- [ ] 实现 `connectors/fetcher.py`（配置驱动 `rss` + `eastmoney_json`，按源可选代理，无代理/不可达优雅降级不阻塞）
- [ ] 实现 `pipeline/cleaner.py`（双引擎正文抽取、站点去噪、毫秒时间戳/跨年日期修复、URL 归一化与 SHA-256 指纹、Mongo-first 去重入库）
- [ ] 补齐离线单元测试：`tests/test_cleaner.py`、`tests/test_fetcher.py`、`tests/test_storage_dedup.py`

### Batch 3 · `apps/worker-py` 向量聚簇、两级 AI 安全综述与 Streams 闭环
- [ ] 实现 `pipeline/clustering.py`（`bge-m3` 批量嵌入写入 `articles_vec`、72h 窗口质心/近邻增量聚簇、不可变 `evt_{uuid}` 原子 Upsert）
- [ ] 实现 `ai/safety.py`（Stage-1 批量安全与频道门控、商业频道禁投顾/禁个股红线、严格 Fail-Closed、不可逆 `blocked` 下沉至 `raw_articles` 与 Qdrant）
- [ ] 实现 `ai/summarizer.py`（Redis 分布式锁、多样性选稿分句、Stage-2 二次安全复核、代码级 `cite_id` 审计剔除幻觉、原子写 `events` 并广播 `pulse:summary_completed`）
- [ ] 实现 `bus/streams.py`（`StreamEnvelope` 编解码、消费 `pulse:summary_requests`、`XACK` / `XAUTOCLAIM` / `pulse:dlq`）与 `pipeline/runner.py` + `cli.py`（`health` / `init-db` / `run-once` / `consume`）
- [ ] 补齐离线反例与契约单测：`tests/test_clustering.py`、`tests/test_safety_fail_closed.py`、`tests/test_summarizer_citation_audit.py`、`tests/test_streams_contract.py`

### Batch 4 · `apps/api-java` 公共读 API、按需派发、简报导出与缓存失效
- [ ] 补齐领域文档与 DTO（`@Field("snake_case")` 映射 `ChannelDocument`、`EventClusterDocument`、`EventDocument`、响应 DTO 与 `EventQuery` record）
- [ ] 实现 `ChannelService`、`EventQueryService`（强制 `safety_status=passed` 过滤、批量查 `events` 无 N+1、拦截/不存在返回 40401）、`EventSummaryCommandService`（投递 `pulse:summary_requests`）、`MarkdownBriefRenderer`
- [ ] 实现 `ChannelController`、`EventController`（5 个 `/api/v1/*` 接口）与 `SummaryCompletedListener`（消费 `pulse:summary_completed` 失效缓存）
- [ ] 补齐离线单测：`ChannelControllerTest`、`EventControllerTest`（含 `blocked`/`pending` 返回 404 反例测试、Markdown 导出测试、共享 Fixture 契约序列化测试）、`EventSummaryCommandServiceTest`

### Batch 5 · `apps/web` 公共广场与事件脉络详情页
- [ ] 封装强类型 API 客户端 `services/events.ts` 与 `stores/theme.ts`（明暗双主题切换）
- [ ] 实现 `views/PlazaView.vue`（5 频道 Tabs、搜索 `q`、热度/最新排序、分页、骨架屏与空态）
- [ ] 实现 `views/EventDetailView.vue` 及深子组件（导语、关键数据卡、多源拼图、可点击 `[cite_id]` 滚动高亮溯源时间线、原始引用列表、Markdown 下载、按需生成与 `generating` 轻轮询）
- [ ] 保持 `/radars`、`/notifications`、`/admin`、`/login` 干净占位与 WCAG 1.4.1 可访问导航

### Batch 6 · 质量门禁、Spec 沉淀与（可选）真库冒烟
- [ ] 执行全量 6 项离线门禁验证全绿
- [ ] 将 KISS / 深模块 / 低参数约束与 Slice 1 新实践沉淀至 `.trellis/spec/backend/` 与 `.trellis/spec/frontend/`

---

## Validation Commands

```powershell
docker compose -f deploy/docker-compose.yml config -q
mvn -f apps/api-java/pom.xml test
python -m pytest apps/worker-py/tests
python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"
pnpm --dir apps/web type-check
pnpm --dir apps/web build
```

## Risky Files & Rollback Points

- **跨语言字段一致点**：`contracts/fixtures/*.json` 与 Java `@Field` / Python Pydantic Model / TS Interfaces — 变更前必须同步核对三端单测。
- **Spring Boot 离线测试隔离**：新增 MongoDB/Redis 仓库与 Stream 监听组件时，确保测试配置与 `@WebMvcTest` 不要求本地提前启动 Docker 容器。
- **回滚点**：当前 `main` 基线为 `e6e387f`（Phase 0 全绿），Slice 1 所有代码均在清晰增量文件上扩展，可随时按批次 `git diff` 审计与回滚。

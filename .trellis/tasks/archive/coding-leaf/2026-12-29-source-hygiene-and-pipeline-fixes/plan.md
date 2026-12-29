# Plan: source-hygiene-and-pipeline-fixes

## 本片目标与改动（一个可独立验收的结果）
完成后端信源质量治理与流水线精度修复，使公开事件不再混入停更旧源、旧稿不再被标为“今日活跃”、短 RSS 摘要可正确补抓正文、并全链路打通 `xinhua_html`（新华网时政）权威政经源与合法雷达模板频道键：

1. **停用失效默认源 + 新增新华网时政源 (`xinhua_html`)**：
   - `apps/worker-py/src/pulsehub_worker/storage/seeds.py`：`_source()` 增加 `enabled: bool = True` 参数；保留 `people_politics`、`people_tech`、`people_finance`、`people_world`、`36kr` 种子文档但默认置 `enabled=False`（保留原记录避免破坏已有库与 `test_ops_commands.py` 熔断重置测试）；新增 `xinhua_politics`（`connector_type="xinhua_html"`，`base_url="https://www.news.cn/politics/"`，`default_channel_key="policy_macro"`，`max_items_per_run=10`，`enabled=True`）。
   - 跨端契约与白名单 6 处同步支持 `xinhua_html`：`contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`、`apps/worker-py/src/pulsehub_worker/connectors/fetcher.py`（实现 `_extract_xinhua_links` / `_parse_xinhua_article_html` / `_fetch_xinhua_html` 离线可测采集器）、`apps/api-java/src/main/java/com/pulsehub/api/service/AdminSourceChannelService.java`（`VALID_CONNECTOR_TYPES` 与预览条目估算正则）、`apps/web/src/types/admin.ts`、`apps/web/src/components/admin/AdminSourcesPanel.vue`。
2. **修复新簇旧稿标新缺陷**：
   - `apps/worker-py/src/pulsehub_worker/pipeline/clustering.py:348`：新建簇 `last_active_at` 由 `max(pub_dt, ref_now)` 改为 `pub_dt`（与 L250 合并路径对齐，`updated_at` 继续保留 `ref_now`）。
3. **统一提高正文回抓门槛（单一常量真相）**：
   - `apps/worker-py/src/pulsehub_worker/pipeline/cleaner.py`：定义 `FULL_ARTICLE_HYDRATION_MIN_CHARS = 300`，`needs_full_article_hydration` 将短摘要门槛从 `100` 调整至 `FULL_ARTICLE_HYDRATION_MIN_CHARS`（原文提示词判断上限同步放宽至 `400`）。
   - `apps/worker-py/src/pulsehub_worker/pipeline/hydration.py`：复用 `FULL_ARTICLE_HYDRATION_MIN_CHARS`，消除重复硬编码 `100`。
4. **修复 Java 雷达模板旧频道键**：
   - `apps/api-java/src/main/java/com/pulsehub/api/service/RadarPreviewService.java:118`：`tpl_geo_supply` 模板的 `world_affairs` 修正为 `global_pulse`。
5. **离线单测与行为断言**：
   - 新增 `apps/worker-py/tests/test_xinhua_fetcher.py`（覆盖链接提取、单篇失败隔离、正文与发布时间解析、空列表）；
   - 补齐 `test_clustering.py`（旧稿新簇 `last_active_at == pub_dt` 断言）；
   - 同步迁移 `test_slice3_features.py`、`test_storage_dedup.py`、`test_slice11_rss_hydration.py` 断言；
   - 补齐 Java `AdminSourceChannelServiceTest.java`（`xinhua_html` 允许与预览计数）及 `Slice2RadarOverhaulTest.java`（全部模板频道键合法性断言）。

- **通过条件**：离线单测全绿、OpenAPI YAML 合法、前端类型检查与构建通过、无外部网络/数据库依赖。
- **留待后续切片**：前端「发现 → 盯盘 → 沉淀 → 研报」四步调研闭环界面改造（`App.vue` 导航重排、`PlazaView` 调研闭环条与搜索词一键建雷达、`RadarWorkspaceView`/`RadarFeedList` 一键入库与雷达转研报、`EventDetailView` 一键生成研报、`ReportCreateDialog` `initialRadarId` 支持与 Vitest 交互测试），将在本片验收归档后紧接立项实施。

## 不动区与风险
- **不动区**：不改 `stores.py` 的 `$setOnInsert` 语义（避免覆盖管理员在已有部署库手工启停的源状态，已部署环境可在 `/admin` 后台一键同步停用旧源）；不新增其他部委爬虫；不改动 `runner.py` Top-15 调度与 `sensitive_guard.py`。
- **潜在风险**：`seeds.py` 新增 1 源后总默认源为 29 条（启用 24 条、默认停用 5 条），已盘点受影响测试（`test_slice3_features.py`、`test_storage_dedup.py`）同步迁移断言；`xinhua_html` 离线测试验证解析逻辑，线上抓稿效果依赖目标站点结构稳定（已知未测项：本片单测不发起线上请求）。

## 验证方式
- OpenAPI 校验 + Python 全量单测 + Worker 健康探针：
  `python -X utf8 -c "import yaml; d=yaml.safe_load(open('contracts/openapi-skeleton.yaml', encoding='utf-8')); print('OPENAPI_OK', d['info']['version'])"`、
  `python -m pytest apps/worker-py/tests`、
  `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`
- Java 全量单测：
  `mvn -f apps/api-java/pom.xml test`
- 前端类型检查、单测与构建（验证 `admin.ts` / `AdminSourcesPanel.vue` 同步）：
  `pnpm --dir apps/web type-check`、`pnpm --dir apps/web exec vitest run`、`pnpm --dir apps/web build`
- Compose 校验：
  `docker compose -f deploy/docker-compose.yml config -q`

## 关键文件与接力
- **关键文件**：
  - `contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`
  - `apps/worker-py/src/pulsehub_worker/storage/seeds.py`
  - `apps/worker-py/src/pulsehub_worker/connectors/fetcher.py`
  - `apps/worker-py/src/pulsehub_worker/pipeline/cleaner.py`、`apps/worker-py/src/pulsehub_worker/pipeline/hydration.py`、`apps/worker-py/src/pulsehub_worker/pipeline/clustering.py`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/AdminSourceChannelService.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/RadarPreviewService.java`
  - `apps/web/src/types/admin.ts`、`apps/web/src/components/admin/AdminSourcesPanel.vue`
  - `apps/worker-py/tests/test_xinhua_fetcher.py`、`test_clustering.py`、`test_slice3_features.py`、`test_storage_dedup.py`、`test_slice11_rss_hydration.py`
  - `apps/api-java/src/test/java/com/pulsehub/api/service/AdminSourceChannelServiceTest.java`、`apps/api-java/src/test/java/com/pulsehub/api/radar/Slice2RadarOverhaulTest.java`
- **治理变更**：`contracts/mongodb-schema.md`、`contracts/openapi-skeleton.yaml`（跨端 `connector_type` 枚举新增 `xinhua_html`；不改 `.trellis/spec/` 与 `AGENTS.md`）
- **决策与理由**：
  - **拆为两片先后交付**：后端信源/契约/流水线修复与前端调研四步闭环属于两个可独立验收的业务结果，按切片推进可确保每一片都完整跑通单测与独立验收，降低回归定位成本。
  - **保留 5 个失效源种子但置 `enabled=False`**（弃：直接从 `DEFAULT_SOURCES` 删除）：既有测试 `test_ops_commands.py` 依赖 `36kr` 种子且 `stores.py` 采用 `$setOnInsert`，保留并默认关闭最稳妥，且可在 `/admin` 清晰查看与按需恢复。
  - **`xinhua_html` 沿用 `qstheory_html` 两步 HTML 抓取模式**：[docs/research/live-sources.md](../../../../docs/research/live-sources.md) 已实测新华网时政页列表与正文均稳定可读，复用同一成熟模式零新增依赖。
  - **Swarm 并行编排（用户指定 `/swarm` + `gemini-helium-high`）**：划定严格互不重叠文件组并行实现——`py-worker` 独占 `contracts/` + `apps/worker-py/**`；`java-web-worker` 独占 `apps/api-java/**` + `apps/web/src/types/admin.ts` + `apps/web/src/components/admin/AdminSourcesPanel.vue`；`verifier` 只读执行 `tlx-verify` 独立验收（均使用 `gemini-helium-high`）。
- **下一步**：已获用户确认启动 `/swarm`，执行 `node .trellis/bin/cli.js task start source-hygiene-and-pipeline-fixes` 进入 `building` 态并派工；本片验收归档后，立即开立切片 2（`frontend-research-loop-ux`）推进前端调研闭环改造。

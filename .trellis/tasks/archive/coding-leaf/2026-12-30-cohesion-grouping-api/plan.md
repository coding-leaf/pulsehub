# Plan: cohesion-grouping-api

## 本片目标与改动（一个可独立验收的结果）

建立零 LLM Token 成本、严格 Fail-Closed 的**事件关联度与智能聚组后端底座**，同时修复 `RelatedEventService` 把「纯同频道但零相似、零关键词重叠」的事件误标为「同主题相关进展」的硬伤 bug。验收通过条件：
1. **契约先行（`snake_case`）**：在 `contracts/openapi-skeleton.yaml` 补齐 3 个只读接口契约及 Schema：`GET /api/v1/library/groups`、`GET /api/v1/library/suggestions`、`POST /api/v1/events/cohesion-check`。
2. **修复 `RelatedEventService` 纯同频道误判**：
   - 有向量时：移除 `&& !sameChannel` 绕过门限的逻辑；仅当 `similarity >= 0.45`（或 `overlap >= 2` 且 `similarity >= 0.30`）时判定为相关，不再把低余弦、零重叠的同频道新闻误标为「同主题相关进展」。
   - 无向量时：禁止纯 `sameChannel`（`overlap == 0`）直接放行（`0.32 >= 0.30`）；要求至少存在有效关键词重叠（复用 `RadarKeywordExtractor` 过滤停用词/纯数字日期）。
   - 将余弦相似度计算、关键词提取与两两评分收口为包内共享纯工具 `EventCohesionScorer`（`EventCohesionService` 编排读取与 Fail-Closed 过滤），避免后续 `LibraryService`、`IntelReportService`、`QaService` 重复实现。
3. **新增共享聚组与内聚度评估服务 `EventCohesionService`**（复用 `EventClusterDocument.centroidVector()` + `RadarKeywordExtractor.deriveKeywords()`，公开方法参数 ≤ 3 个，全部使用不可变 `record` DTO 并显式 `@JsonProperty("snake_case")`）：
   - **`POST /api/v1/events/cohesion-check`**：接收 `event_ids`（1–12 个，去重，仅查询 `safety_status == "passed"` 且未命中硬拦截词的事件；未放行或不存在的 ID 计入 `skipped_count` 但绝不泄露标题或原因）。返回：
     - `cohesion_level`: `"single" | "high" | "partial" | "low"`（1 条有效为 `"single"`；全连通且平均两两分 ≥ 0.55 为 `"high"`；存在至少一组 ≥ 2 条相连但不全连通为 `"partial"`；互不相连为 `"low"`）
     - `cohesion_score`: `[0, 1]` 均值/最小连通度摘要分
     - `groups`: `[{ group_id, suggested_label, shared_keywords, event_ids, avg_similarity }]`（仅包含 ≥ 2 条真正相关的事件）
     - `outlier_event_ids`: 无法归入任何专题组的独立事件 ID
     - `warning`: 低/部分相关时返回简明中文提示（高相关或单事件为 `null`）
   - **`GET /api/v1/library/groups`**：（`@RequireAuth`）可选 `folder` 筛选；基于当前用户已收藏且 `safety_status == "passed"` 的事件，执行并查集/连通分量聚组，返回：
     - `groups`: 关联专题组（≥ 2 条），带 `suggested_label`（优先共同关键词拼接，回退主话题短语）、`shared_keywords`、`avg_similarity`、`items`（含 `saved_id`, `event_id`, `title`, `channel_key`, `folder`, `tags`, `suggested_tags`, `source_count`, `updated_at`）
     - `outliers`: 独立事件（与其他收藏无明显关联），**绝不强行凑假专题**，每条附 `suggested_tags`
     - `summary`: `{ total_events, grouped_events, group_count, outlier_count }`
   - **`GET /api/v1/library/suggestions?event_id=...`**：（`@RequireAuth`）校验目标事件为 `passed`（否则 `404 EVENT_NOT_FOUND`）；复用 `RadarKeywordExtractor.deriveKeywords` 产出最多 5 个 `suggested_tags`，并在用户已有自定义分组中用 `centroid_vector`/关键词相似度匹配最高分分组作为 `suggested_folder`（低于阈值时返回 `null`，不硬猜）。
4. **单测全覆盖（纯离线 Mock，不依赖真实 Mongo/Redis/Qdrant）**：
   - 新增 `EventCohesionServiceTest.java` 覆盖：纯同频道无向量/低余弦被拒绝、高相似事件聚成一组、5 条互不相关新闻如实产出 0 组 + 5 条 `outliers`、`cohesion-check` 的 `single`/`high`/`partial`/`low` 四态、`pending`/`blocked`/硬拦截词事件被 Fail-Closed 过滤且零标题泄露、`suggestions` 推荐标签与低相关不推荐分组、领导人姓名脱敏。
   - 同步更新 `Slice3SearchAndLibraryTest.java` 中 `RelatedEventService` 断言，补充同频道低余弦反例。

```mermaid
flowchart LR
  RC["contracts/openapi-skeleton.yaml"] --> DTO["CohesionDtos / LibraryGroupDtos"]
  EC["EventClusterDocument.centroid_vector"] --> SC["EventCohesionScorer (pure)"]
  RK["RadarKeywordExtractor"] --> SC
  SC --> RS["RelatedEventService (/events/{id}/related)"]
  SC --> CS["EventCohesionService"]
  CS --> C1["POST /api/v1/events/cohesion-check"]
  CS --> C2["GET /api/v1/library/groups"]
  CS --> C3["GET /api/v1/library/suggestions"]
```

- **留待后续切片**：
  - **Slice 2（`library-smart-grouping`）**：情报库前端「按关联聚组」视图、独立事件一键「查找相关事件」、`LibraryEditModal` 推荐标签点选、`RadarWorkspaceView` 收藏自动带上 `radar.name` 与 `matched_terms`、混合导出按专题/分组归类、情报库 Q&A 引导问题修正 + 修复 `qa_engine.py` 无条件回填无关文章的 bug。
  - **Slice 3（`report-compare-cohesion`）**：`ReportCreateDialog` 分层选材 + 选中高亮相关 + 低相关提醒 + 预选 ID 超过 50 条静默丢弃修复 + 雷达命中数预览 + 单事件默认复盘模板；`EventCompareModal` 低相关提醒与元信息；`report_engine.py` 与 `compare_engine.py` 低相关时「分议题并列 / `common_threads: []`」防硬编提示词。
  - **Slice 4（`radar-digest-and-polish`，P1）**：雷达阶段简报/定时研报按 `match_score` 与子话题组织、事件详情页一键带相关事件生成研报、广场/雷达动态引导问题。

## 不动区与风险
- 不修改 MongoDB 集合结构与索引（零迁移风险），仅读既有 `event_clusters.centroid_vector`、`events`、`saved_events`。
- 不修改 `apps/worker-py` 与 `apps/web`（留待 Slice 2 / Slice 3）。
- 现有 `GET /api/v1/library` 与 `GET /api/v1/events/{id}/related` 响应字段保持兼容；仅收紧 `/related` 的相关性判定阈值，避免无关同频道新闻混入。
- **待确认默认假设**：`POST /api/v1/events/cohesion-check` 设为 `@RequireAuth`（与研报、对比、情报库接口鉴权一致），且暂定相关判定阈值为向量余弦 `>= 0.45`、关键词回退 `overlap >= 2`（实施时结合单测与中文语义样例复核，必要时微调常量）。

## 验证方式
- Java API 单测：`mvn -f apps/api-java/pom.xml test`（预期全部通过，含新增 `EventCohesionServiceTest` 与更新后的 `Slice3SearchAndLibraryTest`）。
- 契约核查：检查 `contracts/openapi-skeleton.yaml` YAML 合法且新增 3 个路径与 DTO 字段均为 `snake_case`。
- 说明：本片纯后端与契约改动，不涉及 UI 截图；UI 交互验证在 Slice 2 / Slice 3 执行。

## 关键文件与接力
- **关键文件**：
  - `contracts/openapi-skeleton.yaml`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/EventCohesionScorer.java`（新增）
  - `apps/api-java/src/main/java/com/pulsehub/api/service/EventCohesionService.java`（新增）
  - `apps/api-java/src/main/java/com/pulsehub/api/api/dto/CohesionDtos.java`（新增）
  - `apps/api-java/src/main/java/com/pulsehub/api/service/RelatedEventService.java`
  - `apps/api-java/src/main/java/com/pulsehub/api/api/EventController.java`
  - `apps/api-java/src/main/java/com/pulsehub/api/api/LibraryController.java`
  - `apps/api-java/src/test/java/com/pulsehub/api/service/EventCohesionServiceTest.java`（新增）
  - `apps/api-java/src/test/java/com/pulsehub/api/library/Slice3SearchAndLibraryTest.java`
- **治理变更**：无（`contracts/openapi-skeleton.yaml` 为业务 API 契约同步，不涉及 `AGENTS.md`、`.trellis/spec/` 或 `.agents/`）
- **决策与理由**：
  - 选 **零 LLM 的纯确定性聚组（复用 `centroid_vector` + `RadarKeywordExtractor`）**，弃「调 LLM 对收藏夹聚类」：零额外 Token 成本、毫秒级响应、无幻觉风险，且完全复用仓内既有信号；重评前提是后续真实语料中发现纯余弦+关键词在短标题上召回率显著不足。
  - 选 **拆为 3 个独立 P0 切片（Slice 1 后端底座 → Slice 2 情报库 → Slice 3 研报与对比）**，弃「一次大改跨 3 端」：保证每片可独立验收、回滚边界清晰，符合 `tlx-plan`「一份 `plan.md` 只覆盖一个可独立验收结果」。
  - 选 **收紧 `RelatedEventService` 移除纯 `sameChannel` 绕过逻辑**，弃「保留纯同频道兜底」：老师截图里的 5 条无关新闻全都在「政策与宏观」频道下，保留纯同频道兜底会让聚组结果继续糊成一团。
- **下一步**：用户确认本 `plan.md` 后，执行 `node .trellis/bin/cli.js task start cohesion-grouping-api` 进入编码实现（若需新会话接力可执行 `node .trellis/bin/cli.js task use cohesion-grouping-api`）。

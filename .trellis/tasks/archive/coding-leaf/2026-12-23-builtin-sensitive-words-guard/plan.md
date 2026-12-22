# Plan: builtin-sensitive-words-guard

## 本片目标与改动（仅 1 个可独立验证的最小闭环）
- **目标**：在 Python Worker 写入/AI 链路与 Java API 读路径落地强制内置分级敏感词与热搜防护（并配套双端词库 SHA256 一致性离线自检）。
  - **Tier-1（强制硬拦截 `blocked` / `refused`）**：覆盖 8 大合规高危分类（含 `8964`、`小熊维尼`、`64事件` 等及其全角/空格/符号插值变体），配数字边界、ASCII 词边界与 `allow_contexts` 防误杀保护；在预算/LLM 调用前即 Fail-Closed 拦截。
  - **Tier-2（国家领导人姓名不上热搜 + 不直呼）**：覆盖 16 位核心国家领导人（含 `习近平` 等），热词提取前先剥离人名跨度并拦截碎片（防 `习近`/`近平` 上热搜），正文/标题/摘要/问答/简报通过 AI 提示词约束 + 最长优先称谓替换与冗余后缀清理，保留合规新闻同时避免直呼。
- **留待后续切片**：无（本切片已随切片 1、切片 2 一并闭环完成）。

## 不动区与风险
- 不依赖外网/真实 MongoDB/Redis/Qdrant 运行单测；保留既有测试断言不被削弱。
- 残余风险：`EventQueryService.listEvents()` 过滤历史遗留 Tier-1 脏数据时为查询后过滤，`total` 可能计入历史遗留行（新入库均在 Worker 阶段硬拦截）。

## 验证方式
- `python -m pytest apps/worker-py/tests`（含双端词库一致性断言）与 Worker CLI `health` 均通过。
- `mvn -f apps/api-java/pom.xml test`（含 `BuiltInSensitiveWordGuardTest` 及双端词库一致性断言）全部通过。

## 关键文件与接力
- **关键文件**：
  - `apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json`、`sensitive_guard.py`、`safety.py`、`summarizer.py`、`qa_engine.py`、`digest_engine.py`、`pipeline/trends.py`、`tests/test_sensitive_guard.py`
  - `apps/api-java/src/main/resources/compliance/sensitive_lexicon.json`、`BuiltInSensitiveWordGuard.java`、`TrendQueryService.java`、`EventQueryService.java`、`QaService.java`、`RadarWorkspaceService.java`、`PersonalRssService.java`、`BuiltInSensitiveWordGuardTest.java`
- **决策与理由**：采用分级策略（Tier-1 全链路硬拦截 + Tier-2 不上热搜且去直呼保留合规新闻），弃用“领导人相关新闻全部硬拦截”以避免误杀正常官方资讯；若未来产品策略要求完全屏蔽涉政新闻则重评。
- **下一步**：已验收通过并归档。

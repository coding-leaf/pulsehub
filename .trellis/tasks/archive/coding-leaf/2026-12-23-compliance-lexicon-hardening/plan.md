# Plan: compliance-lexicon-hardening

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

将 PulseHub 合规违禁词围栏从 `v2.0.0` 升级至 `v2.1.0`，并将全链路**用户输入**与**存量雷达规则**收口到统一的双层严格围栏（Tier-1 硬阻断 + 动态黑名单 + Tier-2 领导人姓名及拆字敏感片段），同时保持官方合规新闻正文/标题的既有脱敏展示策略不被误杀：

1. **双端共享词库 `v2.1.0` 扩围（字节级 100% 一致）**：
   - 同步更新 `apps/api-java/src/main/resources/compliance/sensitive_lexicon.json` 与 `apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json`。
   - 扩充 `tier2_leader_names.leaders`（现任/历任核心国家领导人全名与中性职称替换）与对应高区分度 2 字拆字片段 `trend_blocked_fragments`。
   - 扩充 `tier1_hard_block`（高区分度拼音变体 `ascii_word_terms`、高频违规词各分类及缺失繁简映射 `traditional_to_simplified`），保留完整 `allow_contexts` 防误杀保护。
2. **Java / Python 统一用户输入围栏共享契约**：
   - Java `BuiltInSensitiveWordGuard.java` 新增 `hasUserInputBlockedSignal(text)`、`hasUserInputBlockedSignal(text, dynamicRules)`、`hasAnyUserInputBlockedSignal(dynamicRules, texts...)`（空串/纯空白不误报，仅对非空 `trim` 后文本生效）。
   - Python `sensitive_guard.py` 镜像新增 `has_user_input_blocked_signal(text, *, db=None)` 与 `has_any_user_input_blocked_signal(*texts, db=None)`。
3. **Java API 全链路用户输入与历史雷达展示收口**：
   - `ComplianceLexiconService.assertTextAllowed`、`RadarService`（含 `toResponse` 存量雷达脱敏）、`RadarPreviewService`、`EventQueryService`、`QaService`、`LibraryService`、`AuthService`、`AdminSourceChannelService` 全面升级至 `hasUserInputBlockedSignal`。
4. **Python Worker 雷达同步/匹配与 AI 引擎纵深拦截**：
   - `radar_matcher.py` 拦截含违禁词/领导人/敏感片段的雷达同步（不写向量、清理已有 Qdrant 向量、标记禁用/拦截且正常 ACK）与匹配/回溯（跳过历史违规雷达）。
   - `search_engine.py`、`qa_engine.py`、`compare_engine.py`、`digest_engine.py` 全部升级为 `has_user_input_blocked_signal` Fail-Closed 拦截。

### 3 个并行无重叠文件组

- **组 1（`@tokens-spec`）**：`.trellis/tasks/coding-leaf/2026-12-23-compliance-lexicon-hardening/plan.md`、双端 `sensitive_lexicon.json`、`BuiltInSensitiveWordGuard.java` 及 `BuiltInSensitiveWordGuardTest.java`、`sensitive_guard.py` 及 `test_sensitive_guard_v2.py`
- **组 2（`@shell-flows`）**：`ComplianceLexiconService.java`、`RadarService.java`、`RadarPreviewService.java`、`EventQueryService.java`、`QaService.java`、`LibraryService.java`、`AuthService.java`、`AdminSourceChannelService.java` 及对应 Java 单测（含 `Slice1ComplianceOverhaulTest.java` 版本号断言同步）
- **组 3（`@dialogs-a11y`）**：`radar_matcher.py`、`search_engine.py`、`qa_engine.py`、`compare_engine.py`、`digest_engine.py` 及对应 Python 离线单测

- **留待后续切片**：无（若后续发现特定绕过样本再按需增量补充词条与回归用例）。

## 不动区与风险

- 不改变官方新闻入库/展示的两级合规策略（新闻正文提及领导人仍经 `sanitizeLeaderNames` 中性脱敏而非硬阻断），不修改前端 UI 或外部 REST/Mongo 契约枚举，不误伤正常科技/财经/医药/历史百科文本。
- 主要风险是新增 2 字拆字片段或拼音词条误伤正常词语；通过仅收录高区分度全名/全拼、保留 `allow_contexts` 以及 Java/Python 双向防误杀回归单测兜底。

## 验证方式

- `mvn -f apps/api-java/pom.xml test`（含字节级词库一致性、新增 `hasUserInputBlockedSignal` 与全链路 API 围栏单测）
- `python -m pytest apps/worker-py/tests`（含 `v2.1.0` 词库、防误杀边界与雷达/AI 引擎 Fail-Closed 单测）

## 关键文件与接力

- **关键文件**：`apps/api-java/src/main/resources/compliance/sensitive_lexicon.json`、`apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json`、`BuiltInSensitiveWordGuard.java`、`sensitive_guard.py`、`RadarService.java`、`radar_matcher.py`
- **决策与理由**：选择复用现有双端共享 JSON 词库并单独暴露 `hasUserInputBlockedSignal`（而非把 Tier-2 领导人直接升为 Tier-1 硬阻断），以同时满足“用户输入零容忍拦截”与“官方合规新闻脱敏可见”双重业务约束。
- **下一步**：3 组并行实现完成后统一执行 Java/Python 全量离线测试与独立验收。

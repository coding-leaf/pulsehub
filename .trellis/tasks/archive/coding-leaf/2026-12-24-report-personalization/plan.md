# Plan: report-personalization

> **定位说明**：4 切片路线中的 **切片 ②（个性化研报与抗注入边界）**，紧随已归档的切片 ①（`4ca856a`）与切片 ③（`1dba212`）推进；后续独立推进切片 ④（`global-prompt-governance`）。

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

打通「写作风格 + 篇幅深度 + 自定义风格要求」的跨语言全栈链路，统一各端 `focus_note` 长度上限，并为所有用户输入配置建立显式 Prompt Injection 边界隔离：

### 1. 跨语言契约同步（`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`）
- `intel_reports` 与 `pulse:report_requests` 新增向后兼容可选字段（全链路 `snake_case`）：
  - `writing_style`：`"executive" | "analyst" | "newsletter" | "plain"`（可空）
  - `length_tier`：`"concise" | "standard" | "deep"`（可空，默认 `"standard"`，对应预算 `4096 / 16384 / 32768`）
  - `custom_style_note`：可选自然语言风格要求（≤ `200` 字）
- `radar_rules` 新增定时研报个性化继承字段：`report_schedule_writing_style`、`report_schedule_length_tier`、`report_schedule_custom_style_note`（均向后兼容可空）。
- **全栈统一 `focus_note` / `default_focus_note` 长度上限为 `400` 字**（消除原先前端 200 / 模板 300 / Python 400 / Java 500 截断与校验不一致）。

### 2. Python 研报引擎（`apps/worker-py/src/pulsehub_worker/ai/report_engine.py`）
- `IntelReportRequest` 新增可选 `writing_style`、`length_tier`、`custom_style_note`；`generate_intel_report` 自动优先采用 `request.length_tier`（覆盖旧默认），并将 `REPORT_TIER_TIMEOUT_SECONDS["deep"]` 校准为 `105.0s`（使 `105s × 2 = 210s < 240s` 租约，消除切片 ① 遗留 Nit）。
- **四维职责分离与风格优先级**：明确「模板=结构、关注重点=议题、写作风格=受众与表达、篇幅深度=展开程度」，实现优先级 **`custom_style_note > writing_style > custom_tone > executive`**，并为 4 种 `writing_style` 与 3 档 `length_tier` 提供清晰正向写作与篇幅引导。
- **合规校验与统一上限**：`focus_note` 上限 `400`、`custom_style_note` 上限 `200`；对所有模板的 `custom_style_note` 执行 `has_user_input_blocked_signal`、`has_investment_advice_signal` 与 `sanitize_leader_names`。
- **Prompt Injection 边界隔离**：新增 `_sanitize_untrusted_preference` 与 `<user_preferences>...</user_preferences>` 隔离容器包裹所有用户自定义输入（`focus_note`、`custom_style_note`、`custom_tone`、`template_name`、`custom_sections`、`radar_name`），清洗闭合标签与控制字符，并在 `system_prompt` 中声明不可被覆盖的安全/引用/JSON 边界，补齐抗注入离线单测。

### 3. Java 控制面与定时研报继承（`apps/api-java/**`）
- `IntelReportDocument`、`IntelReportDtos`（`GenerateReportRequest` / `ReportSummaryItem` / `ReportDetailResponse`）：新增 `writing_style`、`length_tier`、`custom_style_note`（保留全部向后兼容构造器）。
- `IntelReportService`：
  - `MAX_FOCUS_NOTE_LENGTH` 统一为 `400`，新增 `MAX_CUSTOM_STYLE_NOTE_LENGTH = 200` 与 `writing_style` / `length_tier` 白名单校验；
  - `generateReport`、`retryReport` 均校验 `custom_style_note` 合规性（复用 `ReportTemplateService.assertFieldAllowed`），`retryReport` 完整保留快照中的 `writing_style` / `length_tier` / `custom_style_note`；
  - `sanitizeReportForRead` 同步清洗 `custom_style_note`；`buildReportRequestPayload` 透传 3 个新字段至 `pulse:report_requests`。
- `ReportTemplateService`：`MAX_DEFAULT_FOCUS_NOTE_LENGTH` 统一为 `400`。
- `RadarRuleDocument`、`RadarUpsertRequest`、`RadarPatchRequest`、`RadarResponse`、`RadarService`、`IntelReportScheduleService`：
  - 支持配置与持久化 `report_schedule_writing_style`、`report_schedule_length_tier`、`report_schedule_custom_style_note`（保留全部向后兼容构造器，校验枚举与合规性，读取脱敏）；
  - `IntelReportScheduleService` 生成定时研报时自动继承这 3 个个性化配置并写入快照与流载荷。

### 4. 前端自然语言个性化配置 UI（`apps/web/**`）
- `types/reports.ts` & `types/radars.ts`：新增 `ReportWritingStyle`、`ReportLengthTier`、中文标签与说明选项常量（`REPORT_WRITING_STYLE_OPTIONS`、`REPORT_LENGTH_TIER_OPTIONS`）、`MAX_REPORT_FOCUS_NOTE_LENGTH = 400`、`MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH = 200`，扩展报告与雷达类型。
- `ReportCreateDialog.vue`：克制紧凑地加入「写作风格（4 选 1）」「篇幅深度（3 档）」「可选自定义风格补充（≤ 200 字）」与统一 `400` 字 `focus_note` 计数；提交与重置状态闭环。
- `ReportReaderPane.vue`：在报告元信息栏展示当前研报的写作风格与篇幅档位徽章（非默认或已设置时清晰展示）。
- `ReportTemplateManagerDialog.vue`：`default_focus_note` 上限同步更新为 `400`。
- `RadarReportScheduleSection.vue` & `RadarRuleDrawer.vue`：在定时专题研报配置区加入写作风格、篇幅深度与可选自定义风格要求，完整回填与提交。

### 留待后续切片
- **切片 ④（`global-prompt-governance`）**：全站其余 5 套 Prompt（`compare_engine`、`digest_engine`、`qa_engine`、`summarizer`、`safety`）独立治理。

## 不动区与风险
- **不动区**：不改动 `compare_engine` / `digest_engine` / `qa_engine` / `summarizer` / `safety` 5 套既有 Prompt，不改动 `deploy/**`，不改动 `PublicShareView` 公开外链协议（外链无需暴露私有 `custom_style_note`）。
- **风险与对策**：
  - `IntelReportDocument` / `RadarRuleDocument` / DTO `record` 新增字段可能影响既有单测构造器 → 全部保留原有参数数的向后兼容构造器重载。
  - `focus_note` 上限统一为 `400` 后，需同步检查既有测试中测试超长截断/报错的边界值（如 `> 500` 或 `> 300`）。

## 验证方式
1. Python：`python -m pytest apps/worker-py/tests` 与 `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`。
2. Java：`mvn -f apps/api-java/pom.xml test`。
3. Web：`pnpm --dir apps/web test`、`pnpm --dir apps/web type-check`、`pnpm --dir apps/web build`。
4. Trellis：`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。

## 关键文件与接力
- **关键文件**：
  - 契约：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`contracts/openapi-skeleton.yaml`
  - Python：`apps/worker-py/src/pulsehub_worker/ai/report_engine.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/domain/{IntelReportDocument,RadarRuleDocument}.java`、`apps/api-java/src/main/java/com/pulsehub/api/api/dto/{IntelReportDtos,RadarUpsertRequest,RadarPatchRequest,RadarResponse}.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/{IntelReportService,IntelReportScheduleService,ReportTemplateService,RadarService}.java`
  - Web：`apps/web/src/types/{reports,radars}.ts`、`apps/web/src/components/reports/{ReportCreateDialog,ReportReaderPane,ReportTemplateManagerDialog}.vue`、`apps/web/src/components/radars/{RadarReportScheduleSection,RadarRuleDrawer}.vue`
- **决策与理由**：
  - **统一 `focus_note` / `default_focus_note` 上限为 `400` 字**：与 Python 既有上限一致，避免 Java 放行 500 字而被 Python 静默截断，同时比旧前端 200 字更充裕；重评前提：后续若支持超长背景资料上传再独立设计附件字段。
  - **`deep` 档单次超时校准为 `105s`（`105s × 2 = 210s < 240s` 租约）**：无需拉长全局 `240s` 租约或 `6m` 过期阈值即可给深度长文重试留足安全余量。
- **Swarm 并行编排参数**：固定使用 `gemini-helium-high`（Gemini Helium High）按互不重叠文件组执行 + `monitor`（`gemini-helium-low`）全程防卡死：
  - `monitor`（`gemini-helium-low`）：按 `swarm_monitor` 技能监控防死锁
  - `s5b-py`：`contracts/**`、`apps/worker-py/**`
  - `s5b-java`：`apps/api-java/**`
  - `s5b-web`：`apps/web/**`
  - `s5b-verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：执行 `node .trellis/bin/cli.js task start report-personalization --large` 后启动 `monitor` 与三端并行编码。

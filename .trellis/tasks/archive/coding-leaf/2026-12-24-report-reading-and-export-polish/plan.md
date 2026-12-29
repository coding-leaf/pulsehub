# Plan: report-reading-and-export-polish

> **定位说明**：4 切片路线中的 **切片 ③（阅读与导出体验）**，紧随已归档的切片 ①（`prompt-overhaul-and-markdown-polish`，提交 `4ca856a`）推进；后续独立推进切片 ②（`report-personalization`）与切片 ④（`global-prompt-governance`）。

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

解决研报 Markdown 导出、网页端引用展示与外部渠道推送中的体验和合规短板（核心改动 8 个文件）：

### 1. 公共文本与模板中文名收口（`EditorialTextUtils.java`）
- **统一模板中文名唯一真相**：新增 `reportTemplateDisplayName(templateType, customTemplateName)`：`weekly_brief` → `行业周报`、`competitor_watch` → `竞品动态监测`、`event_retrospective` → `热点事件复盘`、`policy_compliance` → `政策合规简报`、`custom` → 优先自定义名否则 `自定义模板`（与前端 `REPORT_TEMPLATE_OPTIONS` 对齐）；`MarkdownBriefRenderer`、`IntelReportService`、`IntelReportScheduleService` 统一复用。
- **全角与分组引用清理**：升级 `INLINE_CITE_BLOCK`（同步覆盖 `IntelReportService.stripRemovedCitationRefs`），同时识别 `[A1-S1]`、`[A1-S1, A2-S3]`、`【A1-S1】`、`【A1-S1、A2-S3】`、`/` 分隔符与孤立裸编号括号（如 `（A1）`/`(A1、A2)`/`(A1-S1)`），清理中文标点及右括号前多余空格（`[。！？，；：、）》」』]`）。
- **句末标点智能截断**：新增 `smartTruncate(text, maxChars)`，先清理内联引用与多余空白，超长时优先在 `[55%, 100%]` 窗口内回退至句末标点（`。！？!?；;…`），其次分句标点/空格（`，、, `），避免拦腰截断数字、小数或英文单词，句末已有终止符时不再拼 `…`。

### 2. Markdown 导出美化与安全加固（`MarkdownBriefRenderer.java`）
- **按文章合并编号 & 同句重复链接去重**：`indexCitations` 按文章（`articleId` → 归一化 `url` → `citeId`）归并编号，同一篇文章的多条句级引用共享一个来源编号 `[1]`，并将该文章去重后的多条 `verbatimQuote` 紧凑聚合在文末同一来源条目下；正文内 `[A1-S1, A1-S2]` 自动去重为单个 `[1](url)`。
- **修复尾挂引用重复与分组失效**：`appendCiteLinkIfMissing` 解析分组/全角 `citeId` 并按去重后的链接判断是否已出现在当前行内（不再仅判断 `endsWith`，彻底消除 `"...[1](url)。 [1](url)"` 重复角标）。
- **URL 安全校验与多行引用转义**：仅允许 `http://` / `https://` 渲染为 Markdown 链接（非法协议降级纯文本），转义链接文本中的 `[`/`]` 与 URL 中的 `)`/空白；多行 `verbatimQuote` 逐行加 `   > ` 防止逃逸 blockquote。
- **新版式对齐**：补充来源篇数与 `focusNote`（如有）元信息，节标题对齐前端（`核心结论与观察点`、`研究批注`）。

### 3. 定时简报与定时研报外推加固（`ChannelDigestSchedulerService.java` & `IntelReportScheduleService.java`）
- `ChannelDigestSchedulerService`：注入 `EventClusterRepository`（保留兼容构造器），在构造定时推送前补齐 `event_clusters.safety_status == "passed"` 与 `representativeTitle` 硬拦截、以及 `hasInvestmentAdviceSignal` Fail-Closed 校验；使用 `EditorialTextUtils.smartTruncate` 替代硬切 `cleanSnippet`。
- `IntelReportScheduleService`：使用 `EditorialTextUtils.smartTruncate` 替代硬切 `truncate`，复用 `EditorialTextUtils.reportTemplateDisplayName`，并在定时研报外部推送摘要中按句末标点自然收口（兼顾首条核心结论预览与简洁长度）。

### 4. 前端网页引用聚合与研报正文交互（`citations.ts`、`CitationSourceList.vue`、`ReportBody.vue`）
- `apps/web/src/utils/citations.ts`：新增共享 `resolveTrailingCitations(index, text, rawCiteId)`，解析分组/全角 `cite_id` 并跳过 `text` 中已内联引用的编号，返回待尾挂的 `IndexedCitation[]`。
- `apps/web/src/components/event/CitationSourceList.vue`：保持所有句级 `cite_id` 的 1:1 序号与 `${idPrefix}-${cite_id}` 锚点不变；按文章（复用 `groupCitationsByArticle`）聚合为紧凑来源卡片（展示篇数/摘录数、序号区间如 `1–3`、来源与标题外链），单篇多条摘录默认展示首条并提供就地展开/收起控件，且当 `activeCiteId`（大小写归一化）命中隐藏摘录时自动展开并高亮滚动定位；空 `verbatim_quote` 不渲染空 `<blockquote>`。
- `apps/web/src/components/reports/ReportBody.vue`：接入 `useCitationHighlight`（自动清除高亮、`prefers-reduced-motion`、切换研报重置），用 `resolveTrailingCitations` 替换单条 `resolveBulletChip`（支持分组/全角 `bullet_points[].cite_id` 与 `key_takeaways[].cite_id` 且避免模板重复计算）。

### 留待后续切片
- **切片 ②（`report-personalization`）**：`writing_style` / `length_tier` / `custom_style_note` 契约、各端 `focus_note` 统一上限、自然语言配置 UI、Prompt Injection 边界隔离。
- **切片 ④（`global-prompt-governance`）**：全站其余 5 套 Prompt（`compare`/`digest`/`qa`/`summarizer`/`safety`）治理。

## 不动区与风险
- **不动区**：不改动 Python Worker（`apps/worker-py/**`）、不改动数据库/Stream 契约（`contracts/**`）、不改动 `deploy/**`。
- **风险与对策**：
  - `IntelReportService.templateLabel` 统一为 `"行业周报"` 等与前端一致的中文名后，既有 `IntelReportServiceTest` 与 `IntelReportControllerTest` 中断言旧 `"周报简报"` 的用例需同步迁移（等价契约更新，保留完整断言强度）。
  - `CitationSourceList.vue` 聚合展示时必须确保点击正文任意句级角标 `[2]` 仍能准确高亮并滚动到对应 `cite-item-*` 节点：通过在激活 `activeCiteId` 匹配某文章时自动展开该文章摘录列表，并在 `watch(activeCiteId)` / `nextTick` 兼容滚动定位，且在单测中显式验证。

## 验证方式
1. Java 离线单测：`mvn -f apps/api-java/pom.xml test`（含新增 `EditorialTextUtilsTest`、扩展 `MarkdownBriefRendererTest`、`ChannelDigestSchedulerServiceTest`、`IntelReportScheduleServiceTest`）。
2. 前端全量门禁：`pnpm --dir apps/web test`、`pnpm --dir apps/web type-check`、`pnpm --dir apps/web build`（含扩展 `citations.test.ts` 与新增 `CitationSourceList.test.ts` / `ReportBody.test.ts`）。
3. 编排与 Trellis 门禁：`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。

## 关键文件与接力
- **关键文件**：
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/common/EditorialTextUtils.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/{MarkdownBriefRenderer,IntelReportService,IntelReportScheduleService}.java`、`apps/api-java/src/main/java/com/pulsehub/api/notification/ChannelDigestSchedulerService.java`
  - Web：`apps/web/src/utils/citations.ts`、`apps/web/src/components/event/CitationSourceList.vue`、`apps/web/src/components/reports/ReportBody.vue`
- **决策与理由**：
  - **在渲染层（`MarkdownBriefRenderer` 与 `CitationSourceList`）做文章级聚合，数据层保持完整句级 `citations`**：既消除同一文章反复刷屏，又保证每句原文摘录可追溯可展开；重评前提：若未来需跨端共享导出格式再考虑抽独立渲染服务。
  - **模板中文名统一到 `EditorialTextUtils.reportTemplateDisplayName`**：消除 `IntelReportService`（`"周报简报"`）与 `MarkdownBriefRenderer`/前端（`"行业周报"`）长期不一致。
- **Swarm 并行编排参数**：固定使用 `gemini-helium-high`（Gemini Helium High）按互不重叠文件组并行执行：
  - `s5c-java`：`apps/api-java/**`
  - `s5c-web`：`apps/web/**`
  - `s5c-verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：执行 `node .trellis/bin/cli.js task start report-reading-and-export-polish` 后派发 `s5c-java` 与 `s5c-web` 并行编码。

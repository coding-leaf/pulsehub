# Plan: prompt-overhaul-and-markdown-polish

> **定位说明**：按独立验证闭环原则，将原大方案拆分为 **4 个独立切片**。本 `plan.md` 仅覆盖 **切片 ①（研报生成质量、结构化证据与异步并发安全）**；切片 ②（个性化研报）、切片 ③（阅读与导出体验）、切片 ④（全站其余 5 套 Prompt 治理）将在本片验收归档后分别独立建 task 推进。

## 本片目标与改动（仅 1 个可独立验证的最小闭环）

解决源码查证暴露的 **3 个并发可靠性真缺陷** 与 **研报内容空洞复读** 问题，在不破坏证据链、不盲目拉高全局 Token 上限、不堆砌粉红大象禁词的前提下，落成可独立回归和对照评测的研报引擎底座：

### 1. 异步并发安全与任务生命周期（修复 3 个源码实锤 Bug）
- **源码查证结论**：
  1. `report_engine.py:876,917` 成功/失败回写为无条件 `update_one`，且 `_refund_report_quota` 不校验生成批次——旧任务晚到会覆盖新重试结果并误退新重试的配额。
  2. `report_engine.py:831` 仅 CAS 认领 `status == "queued"`——Worker 崩溃后 Redis `XAUTOCLAIM` 重投时因库里已是 `generating`，消息会被**静默跳过并 ACK**，任务永远卡死到超时。
  3. `bus/streams.py:250-300` 将 `pulse:report_requests` 塞在 `consume_worker_streams` 主顺序循环中——长研报不仅阻塞 `summary_requests`、`radar_sync`、`ops_commands`，还会令 90s TTL 的 `pulse:heartbeat:worker:consumer` 过期误报 Worker 宕机。
- **本片改动（轻量化、零新容器）**：
  - **契约与模型**：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`IntelReportDocument.java`、`IntelReportRequest` 新增向后兼容字段 `generation_id`（`"gen_" + hex12`，Java 在新建/手动重试/定时入队时生成）与 `lease_expires_at`（Worker 认领时写入 `now + 240s`）。
  - **Java `IntelReportService.java` & `IntelReportScheduleService.java`**：
    - `STALE_JOB_THRESHOLD` 从 5 分钟校准为 **6 分钟**（严格大于单任务最坏耗时预算）。
    - 新建/重试/定时入队均生成新的 `generation_id` 写入文档与 `pulse:report_requests` 载荷；旧批次自然失去回写资格。
    - 顺手修补实锤合规缺口：Java `generateReport` / `retryReport` / `updateReport` 补齐 `hasInvestmentAdviceSignal`（防 `focus_note` 白走队列及防编辑标题夹带投顾词外泄至公开分享），`retryReport` 复检快照模板与雷达字段，`sanitizeReportForRead` 清洗 `focus_note`，`IntelReportScheduleService` 外推前复核 `sourceEventIds` 放行态与投顾词。
  - **Python `report_engine.py`（`process_async_intel_report`）**：
    - **认领 CAS**：匹配 `{report_id, user_id, generation_id}` 且 `(status == "queued" OR (status == "generating" AND lease_expires_at <= now))`（历史无 `generation_id` 消息兼容放行），既挡住旧批次，又支持崩溃 Worker 租约过期后被 `XAUTOCLAIM` 真正接管。
    - **终态 CAS**：成功回写与失败回写均强制带 `{report_id, user_id, generation_id, status: "generating"}` 且以实际完成时刻 `utc_now()`（测试注入 `now` 时保持确定性）刷新 `updated_at`（修正原代码复用入场 `ref_now` 导致完成时间滞后的细节）；**仅当 `modified_count == 1` 时才写 `delivery_logs` 通知或执行退款**；`_refund_report_quota` 同步按 `generation_id` + `quota_refunded != True` 校验，彻底杜绝跨批次误退或重复通知。
  - **Python `cli.py` & `bus/streams.py`（隔离长任务流）**：
    - 将 `pulse:report_requests` 从 `consume_worker_streams` 主循环拆出，在 `cli.py` 中运行于独立守护线程 `pulse-report-requests-consumer`（复用既有 `pulse-ai-requests-consumer` 线程模式，不增新容器、不占 2GB 服务器额外内存），`min_idle_ms = 240_000` 与 `lease_expires_at` 对齐，且有独立心跳/异常恢复，彻底消除对其他流与主心跳的阻塞。

### 2. 分场景动态 Token 预算、生产配置生效与消除重试叠加
- **源码查证结论**：
  - `deploy/docker-compose.prod.yml:23-24` 与 `.env.example:55-56` 显式写死了 `STAGE1_MAX_TOKENS=2048`、`STAGE2_MAX_TOKENS=4096`，且缺失 `REPORT_MAX_TOKENS`——仅改 Python 默认值会被生产环境覆写。
  - `llm_client.py:55` 未传 `max_retries`，OpenAI SDK 默认 `max_retries=2`（3 次尝试），与 `report_engine.py` 紧凑重试叠加可能把单次任务拉长至超过过期阈值。
- **本片改动**：
  - **分场景预算**：
    - `STAGE1_MAX_TOKENS` 保持 **`2048`**（25 条短分类 JSON 已够用，不盲目扩容）。
    - `STAGE2_MAX_TOKENS` 调整为 **`8192`**（同步更新 `config.py`、`deploy/docker-compose.prod.yml`、`.env.example`）。
    - `REPORT_MAX_TOKENS` 作为全局硬顶默认设为 **`32768`**（补入 `deploy/docker-compose.prod.yml` 与 `.env.example`）；`report_engine.py` 按篇幅档位解析单次请求预算（`concise=4096`、`standard=16384`、`deep=32768`，均以 `min(tier_budget, settings.report_max_tokens)` 封顶；本片未接前端三档前默认走 `standard=16384`）。
  - **严控重试叠加与总耗时预算**：
    - `llm_client.py` 显式配置 `max_retries=1`（覆盖 SDK 默认 `2`），单次超时支持按调用传入（研报按档位：`concise=60s`、`standard=90s`、`deep=120s`）。
    - `report_engine.py` 的“参数超限 400 降级（仅捕获显式 `max_tokens` 报错时降级到 `8192` 并同步收敛提示词篇幅目标）”与“`length`/JSON 解析失败紧凑重试”**共享最多 1 次额外重试预算**（单任务总 LLM 调用次数硬封顶 ≤ 2 次），确保总耗时始终 `< 240s` 租约与 `6m` 过期阈值；不做未经验证的“兼容所有 OpenAI 网关”承诺。

### 3. 去机械化的正面行为驱动研报 Prompt + 证据链完整保留
- **新建精简底座 `apps/worker-py/src/pulsehub_worker/ai/prompt_standards.py`**：
  - 仅沉淀真正跨引擎通用的极简核心（第三方中立客观商业观察立场、基础事实与信源确信度原则），不强行塞入 `safety` 分类或其他引擎专属规则，也不堆砌负面禁词清单（规避粉红大象效应；确定性违禁词与敏感词继续由代码守卫兜底，同时在文档/注释中明确关键词守卫只能覆盖已知词面风险，语义合规依赖“前置守卫 + 模型 Fail-Closed 分类 + 后置审计”纵深防线）。
- **重构 `report_engine.py` 提示词与 4 套内置模板**：
  - **条件化、自然的正面写作引导**（摒弃“每句必主语/必含数字/只附 1 引用/硬凑字数”的机械条款）：
    - 有可靠数据时优先给出数字、单位、时间范围与对比基准；
    - 可核查事实必须具备原文证据支撑；明确区分「客观事实 / 信源主张 / 分析推断 / 待验证信息」；
    - 多来源综合结论允许附多个不同信源引用；相关性不直接写成因果；不确定性如实表达；
    - 篇幅作为参考目标，证据稀少时主动收敛分析范围、自然缩短，绝不扩写、复读或虚构；允许自然中文句式变化。
  - **四层清晰分工（允许必要呼应，避免无增量复读）**：
    - `executive_summary`：最重要的发现与整体判断；
    - `sections[].content`：跨事件关联、背景、原因分析与影响；
    - `sections[].bullet_points`：关键事实、硬数据与补充证据；
    - `key_takeaways`：后续值得验证的具体指标与时间节点。
  - **正交重写 4 套内置模板章节**（如 `weekly_brief`：`核心主线与格局判断` / `关键动作与硬数据拆解` / `争议焦点与风险信号` / `下周可验证跟踪指标`，消除原“态势综述”与“事件脉络”重名撞车）。
- **保留完整句级证据链 + 修复分组引用审计盲区（明确撤回原方案在 `citations.py` 删除同篇文章引用的设计）**：
  - AI 生成层与数据层完整保留全部句级 `cite_id`、`article_id`、`verbatim_quote`；
  - 同步修复源码实锤盲区：`citations.py:26` 原 `_INLINE_CITE_RE` 仅匹配单个 `[A1-S1]`，无法识别多源分组引用 `[A1-S1, A2-S3]` 或全角 `【A1-S1】`（会漏注册合法引用、漏剔除幻觉编号）——本片升级为支持分组与全角引用审计（拆解逐项校验），确保“多来源综合结论允许多引用”真正可落地、可审计；文章级展示去重与多摘录展开留待切片 ③ 在渲染层实现。

### 4. Stage-2 结构化证据（`key_metrics` & `timeline`）可信映射注入
- **源码查证结论**：`_select_verified_events_and_articles` 已返回 `meta_by_event`（含 `events.key_metrics`、`timeline`、`citations`），但 Stage-2 存的 `cite_id`（如 `A1-S3`）属于单事件语料旧编号，与研报重新编号后的多事件语料完全不一致。
- **本片改动**：
  - 新增 `_build_verified_structured_evidence(meta_by_event, lookup)`：
    - 通过 Stage-2 `ev.citations` 取回每条 `key_metrics` / `timeline` 的 `(article_id, verbatim_quote, source_name)`，再反查本次研报 `lookup` 映射到**新的有效 `[A{i}-S{j}]`**（因 Stage-2 落库前对 `verbatim_quote` 做过 `sanitize_leader_names`，匹配时先比原文再比 `sanitize_leader_names(lookup_quote)`）；
    - **无法映射到本次原文分句的条目直接降级丢弃**（绝不把无根二次摘要喂给模型当作独立信源）；
    - 保留原始数值、单位、时间、统计口径与来源媒体；多来源对同一事件给出不同数值时并列保留，由模型如实标注数据差异；
    - 施加固定输入预算（每事件最多 4 条指标 + 3 条时间线，总注入 ≤ 2500 字符），且在 prompt 中明确标注为“已锚定原文分句的结构化索引，事实口径以对应 `[A{i}-S{j}]` 原文为准”。

### 5. 离线回归单测 + 独立 AI 输出质量对照评测框架
- **离线单元测试（不依赖外网/真实模型）**：
  - Python：覆盖 `generation_id` 晚到拦截、Worker 崩溃租约过期接管、跨批次退款隔离、通知不重发、预算分档与单次 400 降级不叠加、结构化数据映射成功/无根丢弃/多源冲突保留、正交模板提示词与合规拦截。
  - Java：覆盖 `generation_id` 生成与重试递增、`STALE_JOB_THRESHOLD=6m`、`focus_note` 投顾前置拦截。
- **独立质量对照评测脚本（`apps/worker-py/scripts/eval_report_prompts.py` + `eval_fixtures/`，独立于 `pytest` 手动运行）**：
  - 内置 **6 类固定语料**：① 单事件信息稀少；② 多事件多源综合；③ 冲突数据与对立信源主张；④ 高密度财经/科技数据；⑤ 长文本截断边界；⑥ 自定义口径与恶意注入。
  - **程序自动验证指标**：JSON 合法率、引用合法率（目标 `100%`）、摘要/正文/要点 4-gram 重叠率（目标较旧 Prompt 显著下降）、关键数字/单位保真率、合规拦截率（目标 `100%`）、Token 消耗 / 耗时 / 截断率 / 失败率。
  - **人工抽样评审 Rubric（导出并排 Markdown 对照表）**：事实准确性、分析增量、信息密度、中文自然度、证据支撑程度（5 分制盲评）。

---

### 留待后续切片（4 切片串联路线）
- **切片 ②（`report-personalization`）**：个性化研报——跨语言契约新增 `writing_style`（4 风格）、`length_tier`（3 档 `4096/16384/32768`）、`custom_style_note`；理顺 `模板=结构` / `关注重点=议题` / `写作风格=受众与表达` / `篇幅深度=展开程度` 四字段职责与优先级（`custom_style_note > writing_style > custom_tone > executive`），统一各端 `focus_note` 长度上限（当前前端 200 / 模板 300 / Python 400 / Java 500 不一致）；前端自然语言配置 UI、重试快照与定时研报继承；用户自定义内容 Prompt Injection 边界隔离与抗注入单测。
- **切片 ③（`report-reading-and-export-polish`）**：阅读与导出体验——`MarkdownBriefRenderer` 按文章合并编号、同句重复链接去重、文末参考来源按文章紧凑去重、URL `http(s)` 安全校验与多行引用转义、全角/裸编号清理、新版式与统一模板中文名；前端 `CitationSourceList` / `ReportBody` 按文章聚合且支持查看全部句级摘录；`ChannelDigestSchedulerService`（补 `event_clusters` 校验）与 `IntelReportScheduleService` 句末标点智能截断与定时研报外推增强。
- **切片 ④（`global-prompt-governance`）**：全站其余 5 套 Prompt 独立治理——`compare_engine`、`digest_engine`（补 `db=db` 与列表引用清理）、`qa_engine`（列表引用清理与 BLUF）、`summarizer`、`safety`（保持分类与写作职责分离），逐一独立回归防质量退化不可归因。

*(注：切片 ③ 与切片 ② 无代码强耦合，如你希望更早看到导出的 `.md` 变清爽，可优先将切片 ③ 排在切片 ② 之前；切片 ② 依赖本片 ① 的动态预算槽位与 `generation_id` 机制。)*

## 不动区与风险
- **不动区**：本片不改动前端 Vue 页面、不改动 `MarkdownBriefRenderer.java`、不改动推送文案、不改动 `compare`/`digest`/`qa`/`summarizer`/`safety` 5 套既有提示词、不改动采集/聚类管线、不修改线上 `ssh aliyun` 部署。
- **风险与对策**：
  - 线上 `/opt/pulsehub/.env` 已存在 `STAGE2_MAX_TOKENS=4096`（实测已确认），本片除修改 `deploy/docker-compose.prod.yml` 和 `.env.example` 外，部署时须同步核对并更新服务器 `.env` 中的 `STAGE2_MAX_TOKENS` / `REPORT_MAX_TOKENS` 才会真正生效。
  - `pulse:report_requests` 拆到独立守护线程后，原有 `test_ops_commands.py` 断言 `consume_worker_streams` 返回键包含 `report_requests` 需同步迁移至独立消费线程测试（保证测试覆盖强度完整）。
  - 历史研报文档无 `generation_id` / `lease_expires_at` → Java `IntelReportDocument` 保留兼容构造器且 Python 认领/回写兼容 `generation_id` 为空的旧消息。

## 验证方式
1. Python 离线单测与健康检查：`python -m pytest apps/worker-py/tests` 与 `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`。
2. Java 离线单测：`mvn -f apps/api-java/pom.xml test`。
3. 编排与门禁：`docker compose -f deploy/docker-compose.yml config -q`、`docker compose -f deploy/docker-compose.prod.yml config -q`、`node .trellis/bin/cli.js diff-tests`、`node .trellis/bin/cli.js spec check`。
4. 质量对照评测（可选真实 DeepSeek Key 独立实跑）：`python apps/worker-py/scripts/eval_report_prompts.py --dry-run`（离线校验脚本与 6 组语料完整性），及带 Key 跑新旧 Prompt 对照输出评审报告。

## 关键文件与接力
- **关键文件**：
  - 契约与编排：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`deploy/docker-compose.prod.yml`、`.env.example`
  - Python：`apps/worker-py/src/pulsehub_worker/config.py`、`apps/worker-py/src/pulsehub_worker/cli.py`、`apps/worker-py/src/pulsehub_worker/bus/streams.py`、`apps/worker-py/src/pulsehub_worker/ai/{llm_client,prompt_standards,report_engine}.py`、`apps/worker-py/scripts/eval_report_prompts.py`
  - Java：`apps/api-java/src/main/java/com/pulsehub/api/domain/IntelReportDocument.java`、`apps/api-java/src/main/java/com/pulsehub/api/service/{IntelReportService,IntelReportScheduleService}.java`
- **决策与理由**：
  - **用 `generation_id` + `lease_expires_at` + 独立消费线程替代“单纯延长超时”或“引入 Redis 分布式锁/独立容器”**：最小改动同时解决旧任务覆盖、崩溃 Worker 无法被 `XAUTOCLAIM` 接管、以及长研报阻塞主消费循环和 90s 心跳过期 3 个实锤缺陷，契合 2GB 服务器资源约束。重评前提：未来多节点水平扩研报 Worker 时再引入显式租约续期心跳。
  - **在数据层 100% 保留句级引用，把展示去重推迟到切片 ③ 渲染层（撤回 `citations.py` 折叠）**：同一篇文章不同句子支撑不同事实，数据层删引用会破坏证据可核验性。
  - **结构化数据（`key_metrics`/`timeline`）必须反查映射到本次原文分句，无映射则丢弃**：防止 Stage-2 二次摘要错误逐层放大或引用错位。
  - **4 切片独立推进（而非一次改 6 套 Prompt + 契约 + 前端）**：每片核心文件数收敛在 ~12 个以内，任何质量或回归问题均可精准归因。
- **Swarm 并行编排参数**：经用户确认后，使用 `/swarm` + `gemini-helium-high`（Gemini Helium High）按互不重叠文件组执行：
  - `s5a-py`：`contracts/mongodb-schema.md`、`contracts/redis-streams.md`、`deploy/docker-compose.prod.yml`、`.env.example`、`apps/worker-py/**`
  - `s5a-java`：`apps/api-java/**`
  - `s5a-verifier`：只读 `tlx-verify` 全栈验收
- **下一步**：待用户审阅确认本修订版 `plan.md`（以及切片 ②/③ 推进顺序）后，再执行 `node .trellis/bin/cli.js task start prompt-overhaul-and-markdown-polish` 进入 `building` 态。

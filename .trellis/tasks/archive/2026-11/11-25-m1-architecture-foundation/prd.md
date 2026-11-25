# PulseHub（脉络智汇）— 产品功能流程对齐、架构规范与 Milestone 1 底座

## Goal

重新对齐 PulseHub（脉络智汇）的**软件使用体验、核心功能流程、系统架构与工程规范（`.trellis/spec/`）**，并在达成共识后完成 Milestone 1 工程底座（Docker 编排、全原生异步连接池、Pydantic v2 契约、29 路国内采集/清洗模块、离线 `pytest`/`ruff`/`mypy` 门禁）的落地。

## Confirmed Facts & Hard Constraints

- **产品定位与合规红线**（见 `docs/handover/01-PRD-AND-COMPLIANCE.md`）：
  - 实时热点聚合 + AIGC 内容安全网关 + 多源客观综述与 Agentic RAG 研报工作台；
  - 严禁出现“真相脉冲/辟谣/反转/口径分歧/盲区预警”等 1 代对抗性文案；
  - 安全网关严格执行 **Fail-Closed**（仅显式放行内容对外展示）与“国内不佳新闻（`domestic_negative` / `domestic_sensitive`）+ 涉华红线（`china_redline`）拦截，国外常规新闻放行”；
  - 前台与公开接口绝不返回被拦截标题或原文链接，拦截须同步下沉屏蔽底层 `raw_articles` 与向量检索池；
  - 永久下线 `bbc_zh`、`sina_world` 及强登录墙/反爬失效源（`36kr` / `huxiu` / `jiqizhixin` 等）。
- **已拍板的技术底座决策**：
  - 端口策略：与旧原型错开独立运行（MongoDB `27019` / Redis `6381` / Qdrant `6335-6336` / Backend API `8000` / Frontend Dev `5173`）；
  - 数据策略：完全冷启动，不迁移旧原型历史语料，全部由新采集流水线从零抓取；
  - 后端栈：`Python 3.11` + `uv` + `FastAPI` + `Pydantic v2` + 全原生异步栈（`AsyncMongoClient`、`redis.asyncio`、`AsyncQdrantClient`、`httpx.AsyncClient`、`AsyncOpenAI` + `asyncio.to_thread` 隔离同步/CPU 库）；
  - API 风格：严格 RESTful（成功直接返回强类型 Pydantic 模型 + 统一结构化错误体 `{code, message, trace_id, details}`，全量 `/api/v1` + kebab-case + 分页）；
  - 信源范围：28 路原型实测稳定国内通道 + M1 新增 `bilibili_hot`（B站公开热门榜），共 **29 路**；
  - 前端目标栈（Milestone 3）：`pnpm` + `React` + `Vite` + `TypeScript`；
  - 实施编排：创建 Trellis 任务，Milestone 1 采用 `Subagent` 流水线（`trellis-implement` → `trellis-check`，沿用当前 Gemini 4 模型 `inherit`）。
- **参考原型代码审计证据**：见 `research/prototype-audit.md`（仅作只读参考，不照搬其 Fail-Open 漏洞、连接池缺陷与割裂的单页交互）。

- **已拍板的产品功能流程决策**：
  - **核心产品形态（方案 A）**：联动式情报研究工作台（发现 → 事件研判 → 事件内上下文 RAG 追问 → 追踪与简报沉淀）。
    - 首页「今日脉络」融合 5 赛道事件焦点流 + 右侧紧凑「突发升温（Burst）雷达」与「我的追踪动态」+ 顶部安全网关脱敏状态条；
    - 突发词可一键过滤关联事件簇或跳转 30 天圈层趋势雷达；
    - 事件详情页展示客观综述 / 关键指标卡 / 时间线 / 多源互补拼图 / 原链，并内嵌「针对本事件发起 Agentic RAG 追问」、一键追更与 Markdown/PDF 简报导出；
    - 独立保留「Agentic RAG 专题研报台」（跨事件综合问答）、「热词与圈层趋势雷达」（全量分析）以及「追踪简报 & 系统运行台」。

## Open Product & Architecture Decisions (Blocking Planning)

### Product Usage & Functional Flow (Priority 1)
1. **AI 综述生成触发与 RAG 交互体验**：热点事件综述采用后台自动预生成还是纯按需点击？Agentic RAG（含事件内追问）是否支持 SSE 实时节点轨迹流式输出与轻量多轮追问？
2. **用户追踪、简报与系统运行台的使用边界**：追更/简报面向单人工作台（无登录）还是需要轻量工作区/身份隔离？前端是否需要“系统运行台”（查看 29 路信源状态、采集耗时、手动触发刷新）以及写操作防刷保护？

### Architecture & Operational Boundaries (Priority 2, after Product Flow converges)
4. **安全网关空窗期策略**：新入库未过 Stage-1 审核的文章，是否先经文章级准入（`pending / approved / blocked`）后才允许出现在词云、趋势与 RAG 中。
5. **进程拓扑与异步任务交互**：API 与后台调度 Worker 是否拆为独立容器；手动刷新是否走 `202 Accepted` + `run_id` 进度追踪。
6. **后端目录结构、增量聚簇与 RAG 稀疏检索选型**：写入 `design.md` 与 `.trellis/spec/`。

## Out of Scope

- 不触碰强登录墙/反爬平台（小红书、抖音评论、知乎登录内容、付费墙文章）；
- 不做盗版全文搬运（前台仅展示客观综述、短句引用与原站外链）；
- 不做用户人工逐条审核/采纳证据功能（审核全部自动化）；
- Milestone 1 不实现前端页面代码与付费 LLM 实测调用（M1 仅完成底座、契约、采集清洗与离线测试门禁）。

## Acceptance Criteria

- [ ] 待产品功能流程与架构决策全部收敛后补齐可验证验收标准（PRD Convergence Pass）。

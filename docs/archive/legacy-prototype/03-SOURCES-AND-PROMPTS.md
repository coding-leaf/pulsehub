# 03 · 信源实测台账、避坑指南与 AI Prompt 资产库

> **交接定位**：沉淀原型期所有已验证可用的国内免登录采集接口、站点专属清洗踩坑经验、不可用/已下线源黑名单，以及已调优验证的 4 套 LLM Prompt 与向量/重排模型调用规范。

---

## 1. 已验证可用的国内免登录信源台账（24 路稳定通道）

所有通道均使用标准浏览器 `User-Agent`（见 `src/extractors.py` `DEFAULT_HEADERS`），详情抓取礼貌延时 `0.08s ~ 0.25s`，**无需任何 Cookie 或代理**。

### 1.1 T1 央媒 / 权威媒体（7 路）
| `source_id` | 名称 | 协议与入口 URL | 关键解析要点 / 避坑 |
| :--- | :--- | :--- | :--- |
| `qstheory` | 求是网 | HTML 首页 `https://www.qstheory.cn/` | **编码坑**：`httpx` 中不可在读 `.text` 后改 `.encoding`，直接 `resp.content.decode("utf-8", errors="ignore")`；匹配 `/(20\d{2})(\d{2})(\d{2})/[^?#\s]+\.html?$` 从路径提取日期 |
| `xinhua` | 新华网 | HTML 首页 `https://www.news.cn/` | 同上用 `resp.content.decode("utf-8")`；匹配 `news.cn/.*/(20\d{2})(\d{2})(\d{2})/[a-z0-9]+/c.html`；高并发下偶发 DNS 抖动，工程版需加重试退避 |
| `chinanews` | 中国新闻网 | HTML 分页 `https://www.chinanews.com.cn/scroll-news/news{pg}.html`（亦支持 RSS `scroll-news.xml`） | 选择器 `.content_list li` → `.dd_bt a` 与 `.dd_time`；支持翻页回溯近 30 天历史 |
| `cctv_china` / `cctv_society` | 央视网国内 / 社会 | JSONP 分页 `https://news.cctv.com/2019/07/gaiban/cmsdatainterface/page/{channel}_{pg}.jsonp?cb={channel}` | 剥离首尾 `{channel}(...)` 后 `json.loads`，取 `data.list` 的 `title/url/brief/focus_date` |
| `cls_telegraph` | 财联社电报 | AKShare `stock_news_global_cls()` / `stock_info_global_cls()` | 返回 DataFrame（`标题/内容/发布日期/发布时间`），无独立 URL 时用 `https://www.cls.cn/telegraph#{sha256[:16]}` 作唯一键；短电报不能被标为 `is_video_stub` |
| `thepaper_hot` | 澎湃热榜 | JSON `https://cache.thepaper.cn/contentapi/wwwIndex/rightSidebar` | 取 `data.hotNews`，文章 URL 为 `https://www.thepaper.cn/newsDetail_forward_{contId}` |

### 1.2 T2 专业财经 / 科技 / 综合媒体（15 路）
| `source_id` | 名称 | 协议与入口 URL | 关键解析要点 / 避坑 |
| :--- | :--- | :--- | :--- |
| `eastmoney` | 东方财富网 | JSON 分页 `https://np-listapi.eastmoney.com/comm/web/getNewsByColumns?client=web&biz=web_news_col&column=350&order=1&needInteractData=0&page_index={pg}&page_size={size}&req_trace=1` | 取 `data.list` 的 `title/url/summary/showTime`，支持稳定分页回溯 |
| `wallstreetcn_live` | 华尔街见闻快讯 | JSON `https://api-one-wscn.awtmt.com/apiv1/content/lives?channel=global-channel&client=pc&limit=35` | 取 `data.items` 的 `content_text/title/uri/display_time/comment_count`，自带实时评论数 |
| `wallstreetcn` | 华尔街见闻文章 | JSON `https://api-one-wscn.awtmt.com/apiv1/content/information-flow?channel=global&accept=article&limit=35` | 取 `item.resource`，**必须跳过 `is_paid == True` 或 `is_priced == True` 的付费墙文章** |
| `yicai` | 第一财经 | AJAX 分页 `https://www.yicai.com/api/ajax/getlatest?page={pg}&pagesize=20` | 相对路径补 `https://www.yicai.com`，`NewsNotes` 作正文回退 |
| `sina_roll` / `sina_tech` / `sina_finance` / `sina_china` | 新浪滚动 / 科技 / 财经 / 国内 | JSON 分页 `https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid={lid}&num=50&page={pg}` | `lid`: `2509`要闻 / `2515`科技 / `2516`财经 / `2510`国内；`ctime` 为 Unix 秒时间戳 |
| `netease_hot` / `netease_finance` / `netease_tech` | 网易要闻 / 财经 / 科技 | JSONP `https://m.163.com/touch/reconstruct/article/list/{board_id}/{offset}-20.html` | `board_id`: `BBM54PGAwangning` / `BA8E6OEOwangning` / `BA8D4A3Rwangning`；剥离 `artiList(...)`，含宝贵的真实 `commentCount`；**注意 `netease_tech` 与 `sina_china` 偶有旧时间戳历史稿，聚类与分析须按 `published_at_utc >= cutoff` 过滤** |
| `qq_hot` | 腾讯新闻热点榜 | JSON `https://r.inews.qq.com/gw/event/hot_ranking_list?page_size=25` | 跳过 `articletype == "560"`（推广/卡片占位）；视频链接 `view.inews.qq.com/a/\d+V0` 易抽空正文 |
| `tmtpost` | 钛媒体 | RSS `https://www.tmtpost.com/rss` | 深度商业科技长文，RSS 内容不足 220 字时拉详情页 |
| `qbitai` | 量子位 | RSS `https://www.qbitai.com/feed` | AI/芯片硬核垂直媒体 |
| `solidot` | Solidot 奇客 | RSS `https://www.solidot.org/index.rss` | 极客与开源科技资讯 |
| `ithome` / `geekpark` / `ifanr` / `sspai` / `oschina` | IT之家 / 极客公园 / 爱范儿 / 少数派 / 开源中国 | 标准 RSS（`ithome.com/rss/`、`geekpark.net/rss`、`ifanr.com/feed`、`sspai.com/feed`、`oschina.net/news/rss`） | 均走 `_fetch_rss_entries` 统一解析 |

### 1.3 T3 大众热榜（2 路）
| `source_id` | 名称 | 协议与入口 URL | 解析要点 |
| :--- | :--- | :--- | :--- |
| `baidu_hot` | 百度热搜公开榜 | HTML 内嵌 JSON `https://top.baidu.com/board?tab=realtime` | 正则提取 `<!--s-data:(.*?)-->`，取 `data.cards[0].content` 的 `word/desc/hotScore/url`，写入 `heat_timeseries` |
| `bilibili_hot` | B站公开热门榜 | 公开榜单接口（仅 `L2_HOT` 热度与标题） | 用于捕捉大众文娱科技热点 |

### 1.4 已排雷的黑名单 / 不可用源（新工程切勿重复踩坑）
- **合规永久下线**：`bbc_zh`（外网源）、`sina_world`（高地缘冲突风险频道，国际新闻由国内常规频道覆盖并经 AI 分流）。
- **技术不可用（存在前端校验/反爬）**：`https://36kr.com/feed`、`https://www.huxiu.com/rss/0.xml`、`https://www.jiqizhixin.com/rss`（实测均返回 HTML 拦截页、`0` entries）；小红书/抖音/知乎登录态评论区不做抓取。

---

## 2. 正文抽取与 6 套站点专属去噪规则

1. **正文抽取双引擎**（`src/extractors.py`）：`trafilatura.extract(..., include_comments=False, include_tables=False, favor_precision=True)`，若提取结果 `< 80` 字则回退 `BeautifulSoup(lxml)` 移除 `script/style/nav/header/footer/aside` 后拼接 `len(p) >= 12` 的 `<p>`。
2. **站点正则去噪**（`src/cleaners.py`）：
   - **新浪**：去首部 `^炒股就看金麒麟分析师研报[^\n]*\n?`，去尾部 `\n?(责任编辑[:：]|海量资讯、精准解读|VIP课程推荐|APP专享直播).*$`
   - **澎湃**：标题去 `^(推荐\s*\d+\s*|置顶\s+)`，正文去 `^(-\s*\+1\s*\n+|\+1\s*\n+)` 及重复开头的标题
   - **网易**：去尾部 `\n?(本文来源[:：].*|责任编辑[:：].*)$`
   - **第一财经**：去首部 `^\{\{aisd\}\}\s*(?:AI生成\s*免责声明\s*)?`
   - **求是网**：去尾部 `\s*网站编辑\s*[-–—].*$`
3. **空壳视频隔离**：非 `cls_telegraph` 且（URL 命中 `view\.inews\.qq\.com/a/\d+V0|m\.163\.com/news/article/V` 或标题以 `视频丨`/`现场画面！` 开头且正文 `< 120` 字，或正文 `< 80` 字）→ 降级为 `L2_STUB` + `is_video_stub = True`。

---

## 3. 模型调用参数与 4 套核心 Prompt 资产

### 3.1 外部模型服务配置
- **Embedding**：SiliconFlow OpenAI 兼容接口 `https://api.siliconflow.cn/v1` · 模型 `BAAI/bge-m3`（1024 维，免费，批大小 16，输入截断 500 字符：`title + "\n" + summary[:200]`）。
- **Reranker**：SiliconFlow 原生接口 `POST https://api.siliconflow.cn/v1/rerank` · 模型 `BAAI/bge-reranker-v2-m3`（`return_documents=False`，实测相关分区分度极高：`0.93` vs `0.00001`）。
- **LLM**：DeepSeek OpenAI 兼容接口 `https://api.deepseek.com/v1` · 模型 `deepseek-chat`（统一开启 `response_format={"type": "json_object"}`）。

### 3.2 四套核心 Prompt 设计契约（源码见 `src/ai_pipeline.py` 与 `src/rag_agent.py`）
1. **Prompt 1：Stage-1 批量安全分流与赛道路由（`temperature=0.0`，25 簇/批）**
   - 输入：每行 `- {cluster_id} | 来源: [...] | 标题样本: t1 / t2 / t3`
   - 规则：拦截 `domestic_negative` / `domestic_sensitive` / `china_redline`；放行归入 5 大赛道；解析缺失按 Fail-Closed 判拦截。
   - 输出：`{"results": [{"cluster_id": "...", "safe_to_display": true, "category": "...", "risk_tag": "none"}]}`
2. **Prompt 2：Stage-2 多源客观综述与数据实体抽取（`temperature=0.1`，最多 6 篇 × 12 句）**
   - 输入：按多样性+正文长度选出的 `[A1-S1]`..`[A6-S12]` 编号原句。
   - 规则：二次全文安全复核；严禁辟谣/反转/分歧词；剔除误聚 `excluded_articles`；仅引用给定 `cite_id`；后台按 `cite_id` 反查回填 `verbatim_quote` 与 `url`。
   - 输出：`safe_to_display`, `category`, `risk_tag`, `neutral_title`, `summary`, `is_coherent_event`, `excluded_articles`, `key_metrics[]`, `entities[]`, `timeline[]`, `facets[]`。
3. **Prompt 3：Agentic RAG 安全路由与 Query 改写（`temperature=0.0` 首轮 / `0.3` 回环）**
   - 前置先过本地红线正则 `_SENSITIVE_RE`（`0ms` 拦截：`落马|违纪|被查|双开|处分|遇难|身亡|辟谣|网传监管|爆雷|维权|台独|辱华|反华|分裂势力|疆独|藏独|港独`）。
   - 输出：`{"query_safe": true, "safety_reason": "", "rewritten_query": "...", "keywords": ["..."]}`。
4. **Prompt 4：Agentic RAG 多源客观研报合成 + 程序化引文审计（`temperature=0.1`）**
   - 输入：BGE-Reranker 精排后的 `[D1]`..`[D8]` 文档摘录（每篇最多 450 字）。
   - 输出：`{"answer": "...[D1]...", "key_findings": [{"point": "...", "doc_id": "D1"}]}`。
   - **代码审计**：正则提取 `answer` 中所有 `\[(D\d+)\]` 与 `key_findings.doc_id`，核验是否在 `doc_lookup` 中，自动剔除越界编号并输出 `citation_audit`。

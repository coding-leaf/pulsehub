"""Canonical starter channels, sources, and default channel policies (single source of truth)."""

from __future__ import annotations

from typing import Any

CURRENT_MONGO_SCHEMA_VERSION = "1.0"

STARTER_CHANNELS: tuple[dict[str, Any], ...] = (
    {
        "channel_key": "ai_tech",
        "display_name": "AI 与科技",
        "description": "人工智能、基础模型、算力芯片、开源生态与前沿技术发布",
        "sort_order": 1,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    },
    {
        "channel_key": "business_industry",
        "display_name": "商业与产业",
        "description": "企业财报、产业链供应链、商业并购与行业数据披露",
        "sort_order": 2,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": True,
            "forbid_stock_recommendation": True,
        },
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    },
    {
        "channel_key": "policy_macro",
        "display_name": "政策与宏观",
        "description": "权威政策发布、监管条例、宏观经济与行业标准动态",
        "sort_order": 3,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    },
    {
        "channel_key": "global_pulse",
        "display_name": "全球动态",
        "description": "海外一手科技与商业媒体动态、开源社区与全球产业观察",
        "sort_order": 4,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    },
    {
        "channel_key": "general_hot",
        "display_name": "综合热点",
        "description": "跨领域公共关注焦点、数字生活与社会科技进展",
        "sort_order": 5,
        "enabled": True,
        "compliance_policy": {
            "forbid_investment_advice": False,
            "forbid_stock_recommendation": False,
        },
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    },
)

DEFAULT_CHANNEL_KEYS: tuple[str, ...] = tuple(ch["channel_key"] for ch in STARTER_CHANNELS)

DEFAULT_CHANNEL_POLICIES: dict[str, dict[str, bool]] = {
    ch["channel_key"]: dict(ch["compliance_policy"]) for ch in STARTER_CHANNELS
}


def _source(
    source_id: str,
    name: str,
    region: str,
    connector_type: str,
    base_url: str,
    default_channel_key: str,
    *,
    use_proxy: bool = False,
    max_items_per_run: int = 15,
    enabled: bool = True,
) -> dict[str, Any]:
    return {
        "source_id": source_id,
        "name": name,
        "region": region,
        "connector_type": connector_type,
        "base_url": base_url,
        "use_proxy": use_proxy,
        "default_channel_key": default_channel_key,
        "max_items_per_run": max_items_per_run,
        "enabled": enabled,
        "circuit_state": "closed",
        "failure_count": 0,
        "circuit_open_until": None,
        "last_fetched_at": None,
        "last_error": None,
        "schema_version": CURRENT_MONGO_SCHEMA_VERSION,
    }


STARTER_SOURCES: tuple[dict[str, Any], ...] = (
    # ai_tech (8)
    _source("ithome", "IT之家", "domestic", "rss", "https://www.ithome.com/rss/", "ai_tech"),
    _source("qbitai", "量子位", "domestic", "rss", "https://www.qbitai.com/feed", "ai_tech"),
    _source(
        "36kr",
        "36氪",
        "domestic",
        "rss",
        "https://36kr.com/feed",
        "ai_tech",
        enabled=False,
    ),
    _source("infoq_cn", "InfoQ 中国", "domestic", "rss", "https://www.infoq.cn/feed", "ai_tech"),
    _source(
        "solidot", "Solidot", "domestic", "rss", "https://www.solidot.org/index.rss", "ai_tech"
    ),
    _source(
        "people_tech",
        "人民网科技",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/it.xml",
        "ai_tech",
        enabled=False,
    ),
    _source(
        "mit_tech_review",
        "MIT Technology Review",
        "overseas",
        "rss",
        "https://www.technologyreview.com/feed/",
        "ai_tech",
        use_proxy=True,
    ),
    _source(
        "huggingface_blog",
        "Hugging Face Blog",
        "overseas",
        "rss",
        "https://huggingface.co/blog/feed.xml",
        "ai_tech",
        use_proxy=True,
    ),
    # business_industry (5)
    _source(
        "eastmoney",
        "东方财富网",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=350&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "business_industry",
    ),
    _source(
        "eastmoney_industry",
        "东方财富产业",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=351&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "business_industry",
    ),
    _source(
        "chinanews_cj",
        "中新网财经",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/finance.xml",
        "business_industry",
    ),
    _source(
        "people_finance",
        "人民网财经",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/finance.xml",
        "business_industry",
        enabled=False,
    ),
    _source(
        "bbc_business",
        "BBC Business",
        "overseas",
        "rss",
        "https://feeds.bbci.co.uk/news/business/rss.xml",
        "business_industry",
        use_proxy=True,
    ),
    # policy_macro (5)
    _source(
        "eastmoney_policy",
        "东方财富政策",
        "domestic",
        "eastmoney_json",
        "https://np-listapi.eastmoney.com/comm/web/getNewsByColumns"
        "?client=web&biz=web_news_col&column=345&order=1"
        "&needInteractData=0&page_index=1&page_size=25&req_trace=1",
        "policy_macro",
    ),
    _source(
        "chinanews_gn",
        "中新网时政",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/china.xml",
        "policy_macro",
    ),
    _source(
        "people_politics",
        "人民网时政",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/politics.xml",
        "policy_macro",
        enabled=False,
    ),
    _source(
        "qstheory",
        "求是网",
        "domestic",
        "qstheory_html",
        "https://www.qstheory.cn/",
        "policy_macro",
        use_proxy=False,
        max_items_per_run=10,
    ),
    _source(
        "xinhua_politics",
        "新华网时政",
        "domestic",
        "xinhua_html",
        "https://www.news.cn/politics/",
        "policy_macro",
        use_proxy=False,
        max_items_per_run=10,
        enabled=True,
    ),
    # global_pulse (8)
    _source(
        "chinanews_gj",
        "中新网国际",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/world.xml",
        "global_pulse",
    ),
    _source(
        "people_world",
        "人民网国际",
        "domestic",
        "rss",
        "http://www.people.com.cn/rss/world.xml",
        "global_pulse",
        enabled=False,
    ),
    _source(
        "hackernews",
        "Hacker News",
        "overseas",
        "rss",
        "https://hnrss.org/frontpage",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "techcrunch",
        "TechCrunch",
        "overseas",
        "rss",
        "https://techcrunch.com/feed/",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "theverge",
        "The Verge",
        "overseas",
        "rss",
        "https://www.theverge.com/rss/index.xml",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "arstechnica",
        "Ars Technica",
        "overseas",
        "rss",
        "https://feeds.arstechnica.com/arstechnica/index",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "bbc_world",
        "BBC World",
        "overseas",
        "rss",
        "https://feeds.bbci.co.uk/news/world/rss.xml",
        "global_pulse",
        use_proxy=True,
    ),
    _source(
        "wired",
        "Wired",
        "overseas",
        "rss",
        "https://www.wired.com/feed/rss",
        "global_pulse",
        use_proxy=True,
    ),
    # general_hot (3)
    _source(
        "chinanews_sh",
        "中新网滚动",
        "domestic",
        "rss",
        "https://www.chinanews.com.cn/rss/scroll-news.xml",
        "general_hot",
    ),
    _source(
        "cnbeta",
        "cnBeta",
        "domestic",
        "rss",
        "https://www.cnbeta.com.tw/backend.php",
        "general_hot",
    ),
    _source(
        "gcores",
        "机核网",
        "domestic",
        "rss",
        "https://www.gcores.com/rss",
        "general_hot",
    ),
)

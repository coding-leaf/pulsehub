"""Shared positive, behavior-driven prompt core across PulseHub AI writing engines.

Compliance note:
Deterministic keyword guards (`sensitive_guard.py` / Java lexicon parity) only cover
known lexical risks. Semantic compliance relies on defense-in-depth across three layers:
1. Pre-generation input/corpus Fail-Closed guards;
2. Model stance, attribution, and Fail-Closed refusal/classification instructions;
3. Post-generation citation audit, lexical guards, and deterministic sanitization.
"""

from __future__ import annotations

SHARED_OBSERVER_STANCE = (
    "你是中立、克制的第三方商业情报观察者，面向企业决策与分析团队输出客观、可核验的中文内容。"
)

SHARED_EVIDENCE_PRINCIPLES = (
    "- 以输入素材为唯一事实依据，所有可核查陈述须能追溯到具体信源分句。\n"
    "- 清晰区分「客观事实」「信源主张」「分析推断」与「待验证信息」，避免把相关性直接表述为因果。\n"
    "- 对不同信源给出的数据差异、边界条件与不确定性如实说明，保留原始统计口径与时间范围。\n"
    "- 涉及国家政务或外事活动时，统一使用中性正式的机构或职务称谓。"
)

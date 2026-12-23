"""Mandatory built-in tiered sensitive-word guard, finance advice rules, and leader sanitizer.

Loads `sensitive_lexicon.json` from package data (cannot be disabled via env config).
Mirrored across `apps/api-java` using the exact same JSON schema and normalization rules:
  - Tier 1 (`hard_block`): forces Fail-Closed `safety_status = "blocked"` and excludes content
    from all public feeds, trends, Q&A, digests, and user inputs.
  - Finance advice (`finance_advice_rules`): normalized detection of investment advice and
    stock recommendation phrases/tickers (enforced in both built-in and dynamic rules).
  - Tier 2 (`leader_no_direct_naming`): legitimate official news remains visible, but bare
    leader names are strictly excluded from hot keywords/trends and deterministically replaced
    with formal neutral references (e.g., `国家领导人`, `中方领导人`, `国务院领导人`).
  - Dynamic rules (`sensitive_word_rules` MongoDB collection): optional 30s TTL-cached runtime
    extensions (`block` | `allow_context` | `finance_advice`). Built-in Tier-1 rules can NEVER
    be weakened by dynamic `allow_context`.
"""

from __future__ import annotations

import json
import logging
import re
import threading
import time
import unicodedata
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

LEXICON_PATH = Path(__file__).resolve().parent / "sensitive_lexicon.json"
DYNAMIC_RULES_COLLECTION = "sensitive_word_rules"
DYNAMIC_RULES_TTL_SECONDS = 30.0
_MAX_CACHE_ENTRIES = 16

# Zero-width, BOM, soft-hyphen, and bidi control characters commonly used for obfuscation.
_ZERO_WIDTH_RE = re.compile(r"[\u200b-\u200f\u202a-\u202e\u2060-\u206f\ufeff\u00ad\u180e\u034f]")

# Inline obfuscation separators stripped when matching obfuscated variants.
_INLINE_SEP_CLASS = (
    r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./\\|*~^`'\"+×=：:，,、；;（）()\[\]{}<>《》【】]+"
)
_INLINE_SEP_RE = re.compile(_INLINE_SEP_CLASS)
_LEADER_GAP_PATTERN = (
    r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./\\|*~^`'\"+×=：:，,、；;（）()\[\]{}<>《》【】]*"
)
_INLINE_TWO_CHAR_GAP = (
    r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./\\|*~^`'\"+×=：:，,、；;（）()\[\]{}<>《》【】]*"
)
_ASCII_INLINE_SEP = r"[\s.\-_*|/]?"
_MULTI_SPACE_RE = re.compile(r"\s+")
_CJK_RE = re.compile(r"[\u4e00-\u9fff]")


@dataclass(frozen=True)
class SensitiveMatch:
    """Structured result when a compliance rule matches."""

    tier: str  # "hard_block" | "leader_no_direct_naming"
    category: str
    term: str
    source: str = "builtin"  # "builtin" | "dynamic"


@dataclass(frozen=True)
class _DynamicRules:
    block_exact_3plus: tuple[tuple[str, str, str], ...]
    block_short_2char: tuple[tuple[str, str, re.Pattern[str]], ...]
    block_ascii: tuple[tuple[str, str, re.Pattern[str]], ...]
    block_digits: tuple[tuple[str, str, re.Pattern[str]], ...]
    allow_contexts: tuple[str, ...]
    finance_cjk_phrases: tuple[tuple[str, str], ...]
    finance_ascii_patterns: tuple[tuple[str, re.Pattern[str]], ...]


@dataclass
class _DynamicCacheEntry:
    db: Any
    loaded_at: float
    rules: _DynamicRules


@dataclass(frozen=True)
class _CompiledLexicon:
    version: str
    trad_to_simp_table: dict[int, str]
    digit_patterns: tuple[tuple[str, str, re.Pattern[str]], ...]
    ascii_patterns: tuple[tuple[str, str, re.Pattern[str]], ...]
    exact_terms_3plus: tuple[tuple[str, str, str], ...]
    short_patterns_2char: tuple[tuple[str, str, re.Pattern[str]], ...]
    allow_contexts: tuple[str, ...]
    finance_cjk_phrases: tuple[tuple[str, str], ...]
    finance_ascii_patterns: tuple[tuple[str, re.Pattern[str]], ...]
    ticker_advice_re: re.Pattern[str] | None
    leader_names: tuple[str, ...]
    leader_detect_patterns: tuple[tuple[str, re.Pattern[str]], ...]
    leader_replace_rules: tuple[tuple[re.Pattern[str], str], ...]
    redundant_suffix_re: re.Pattern[str] | None
    trend_blocked_fragments: frozenset[str]


_EMPTY_DYNAMIC_RULES = _DynamicRules(
    block_exact_3plus=(),
    block_short_2char=(),
    block_ascii=(),
    block_digits=(),
    allow_contexts=(),
    finance_cjk_phrases=(),
    finance_ascii_patterns=(),
)
_cache_lock = threading.Lock()
_dynamic_cache: dict[int, _DynamicCacheEntry] = {}


def _build_spaced_regex(term: str, gap_pattern: str) -> re.Pattern[str]:
    escaped_chars = [re.escape(ch) for ch in term]
    return re.compile(gap_pattern.join(escaped_chars), re.IGNORECASE)


def _build_ascii_pattern(norm_term: str) -> re.Pattern[str]:
    body = _ASCII_INLINE_SEP.join(re.escape(ch) for ch in norm_term)
    return re.compile(rf"(?<![a-z0-9]){body}(?![a-z0-9])", re.IGNORECASE)


def _build_digit_pattern(norm_term: str) -> re.Pattern[str]:
    if "/" in norm_term:
        # Date slash variants (e.g. `6/4`, `1989/6/4`) require the slash separator so normal
        # dates like `2026/6/4` or decimals/versions do not trigger false positives.
        sep_parts = [re.escape(ch) if ch != "/" else r"[\s\u200b-\u200f]*/[\s\u200b-\u200f]*" for ch in norm_term]
        body = "".join(sep_parts)
        if len(norm_term) <= 4:
            return re.compile(rf"(?<![\d./\-]){body}(?![\d./\-])")
        return re.compile(rf"(?<!\d){body}(?!\d)")
    if "." in norm_term or "-" in norm_term:
        # Keep explicit dot/hyphen separator while allowing optional inline spaces around it.
        parts = []
        for ch in norm_term:
            if ch in (".", "-"):
                parts.append(rf"[\s\u200b-\u200f]*{re.escape(ch)}[\s\u200b-\u200f]*")
            else:
                parts.append(re.escape(ch))
        body = "".join(parts)
        return re.compile(rf"(?<!\d){body}(?!\d)")
    gap = r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./]*"
    body = gap.join(re.escape(ch) for ch in norm_term)
    return re.compile(rf"(?<!\d){body}(?!\d)")


def _build_finance_ascii_pattern(norm_phrase: str) -> re.Pattern[str]:
    tokens = [re.escape(tok) for tok in norm_phrase.split() if tok]
    body = r"[\s\-_]+".join(tokens)
    return re.compile(rf"(?<![a-z0-9]){body}(?![a-z0-9])", re.IGNORECASE)


def _is_pure_ascii_phrase(text: str) -> bool:
    return bool(text) and all(ord(ch) < 128 for ch in text)


def _load_raw_lexicon() -> dict[str, Any]:
    return json.loads(LEXICON_PATH.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def get_compiled_lexicon() -> _CompiledLexicon:
    raw = _load_raw_lexicon()
    tier1 = raw.get("tier1_hard_block") or {}
    tier2 = raw.get("tier2_leader_names") or {}
    finance = raw.get("finance_advice_rules") or {}

    t2s_raw = raw.get("traditional_to_simplified") or {}
    trad_to_simp_table = str.maketrans(
        {str(k): str(v) for k, v in t2s_raw.items() if len(str(k)) == 1 and len(str(v)) == 1}
    )

    def _norm(val: str) -> str:
        nfkc = unicodedata.normalize("NFKC", str(val))
        cleaned = _ZERO_WIDTH_RE.sub("", nfkc)
        return cleaned.translate(trad_to_simp_table).lower()

    digit_patterns: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("digit_boundary_terms") or {}).items():
        for term in terms or []:
            norm_term = _norm(term)
            if not norm_term:
                continue
            digit_patterns.append((category, term, _build_digit_pattern(norm_term)))

    ascii_patterns: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("ascii_word_terms") or {}).items():
        for term in terms or []:
            norm_term = _norm(term)
            if not norm_term:
                continue
            ascii_patterns.append((category, term, _build_ascii_pattern(norm_term)))

    exact_terms_3plus: list[tuple[str, str, str]] = []
    short_patterns_2char: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("categories") or {}).items():
        for term in terms or []:
            norm_term = _INLINE_SEP_RE.sub("", _norm(term))
            if not norm_term:
                continue
            if len(norm_term) <= 2:
                short_patterns_2char.append(
                    (category, term, _build_spaced_regex(norm_term, _INLINE_TWO_CHAR_GAP))
                )
            else:
                exact_terms_3plus.append((category, term, norm_term))

    allow_contexts = tuple(
        sorted(
            {_norm(p) for p in (tier1.get("allow_contexts") or []) if p},
            key=len,
            reverse=True,
        )
    )

    finance_cjk_phrases: list[tuple[str, str]] = []
    finance_ascii_patterns: list[tuple[str, re.Pattern[str]]] = []
    for phrase in finance.get("phrases") or []:
        norm_phrase = _norm(str(phrase)).strip()
        if not norm_phrase:
            continue
        if _is_pure_ascii_phrase(norm_phrase):
            finance_ascii_patterns.append((str(phrase), _build_finance_ascii_pattern(norm_phrase)))
        else:
            compact_phrase = _INLINE_SEP_RE.sub("", norm_phrase)
            if compact_phrase:
                finance_cjk_phrases.append((str(phrase), compact_phrase))

    ticker_pat_raw = str(finance.get("ticker_advice_pattern") or "").strip()
    ticker_advice_re = re.compile(ticker_pat_raw, re.IGNORECASE) if ticker_pat_raw else None

    leaders_raw = tier2.get("leaders") or []
    leader_names: list[str] = []
    leader_detect_patterns: list[tuple[str, re.Pattern[str]]] = []
    raw_replace_pairs: list[tuple[str, str]] = []

    for entry in leaders_raw:
        name = str(entry.get("name") or "").strip()
        if not name:
            continue
        default_rep = str(entry.get("default_replacement") or "国家领导人").strip()
        leader_names.append(name)
        leader_detect_patterns.append((name, _build_spaced_regex(name, _LEADER_GAP_PATTERN)))
        for tr in entry.get("title_replacements") or []:
            pat_str = str(tr.get("pattern") or "").strip()
            rep_str = str(tr.get("replacement") or default_rep).strip()
            if pat_str:
                raw_replace_pairs.append((pat_str, rep_str))
        raw_replace_pairs.append((name, default_rep))

    raw_replace_pairs.sort(key=lambda pair: len(pair[0]), reverse=True)
    leader_replace_rules: list[tuple[re.Pattern[str], str]] = []
    for pat_str, rep_str in raw_replace_pairs:
        norm_pat = _norm(pat_str)
        leader_replace_rules.append((_build_spaced_regex(norm_pat, _LEADER_GAP_PATTERN), rep_str))

    suffixes = sorted(
        {str(s).strip() for s in (tier2.get("redundant_title_suffixes") or []) if str(s).strip()},
        key=len,
        reverse=True,
    )
    redundant_suffix_re = (
        re.compile(
            r"(国家领导人|中方领导人|国务院领导人|中央领导人|有关领导人)(?:"
            + "|".join(re.escape(s) for s in suffixes)
            + r")+"
        )
        if suffixes
        else None
    )

    trend_blocked_fragments = frozenset(
        _norm(frag) for frag in (tier2.get("trend_blocked_fragments") or []) if str(frag).strip()
    )

    return _CompiledLexicon(
        version=str(raw.get("version") or "2.1.0"),
        trad_to_simp_table=trad_to_simp_table,
        digit_patterns=tuple(digit_patterns),
        ascii_patterns=tuple(ascii_patterns),
        exact_terms_3plus=tuple(exact_terms_3plus),
        short_patterns_2char=tuple(short_patterns_2char),
        allow_contexts=allow_contexts,
        finance_cjk_phrases=tuple(finance_cjk_phrases),
        finance_ascii_patterns=tuple(finance_ascii_patterns),
        ticker_advice_re=ticker_advice_re,
        leader_names=tuple(leader_names),
        leader_detect_patterns=tuple(leader_detect_patterns),
        leader_replace_rules=tuple(leader_replace_rules),
        redundant_suffix_re=redundant_suffix_re,
        trend_blocked_fragments=trend_blocked_fragments,
    )


def normalize_for_match(text: str) -> str:
    """Normalize NFKC -> strip zero-width/BOM/bidi/soft-hyphen -> traditional->simplified -> lower."""
    if not text:
        return ""
    lex = get_compiled_lexicon()
    nfkc = unicodedata.normalize("NFKC", str(text))
    cleaned = _ZERO_WIDTH_RE.sub("", nfkc)
    simplified = cleaned.translate(lex.trad_to_simp_table)
    return simplified.lower()


def compact_for_match(text: str) -> str:
    """Aggressively strip whitespace and punctuation separators after normalization."""
    norm = normalize_for_match(text)
    if not norm:
        return ""
    return _INLINE_SEP_RE.sub("", norm)


def _mask_allow_contexts(text: str, allow_contexts: tuple[str, ...]) -> str:
    masked = text
    for phrase in allow_contexts:
        if phrase == "维尼熊乐园":
            # Applied after compacting so spaced "小 熊 维尼熊乐园" cannot bypass "小熊维尼".
            continue
        if phrase in masked:
            masked = masked.replace(phrase, "\u0000")
    return masked


def invalidate_dynamic_rules_cache() -> None:
    """Clear the 30s TTL dynamic sensitive-word rules cache."""
    with _cache_lock:
        _dynamic_cache.clear()


def _compile_dynamic_rules(docs: list[dict[str, Any]]) -> _DynamicRules:
    block_exact_3plus: list[tuple[str, str, str]] = []
    block_short_2char: list[tuple[str, str, re.Pattern[str]]] = []
    block_ascii: list[tuple[str, str, re.Pattern[str]]] = []
    block_digits: list[tuple[str, str, re.Pattern[str]]] = []
    allow_contexts: list[str] = []
    finance_cjk_phrases: list[tuple[str, str]] = []
    finance_ascii_patterns: list[tuple[str, re.Pattern[str]]] = []

    for doc in docs:
        if doc.get("enabled") is False:
            continue
        term = str(doc.get("term") or "").strip()
        if not term:
            continue
        rule_type = str(doc.get("rule_type") or "block").strip().lower()
        category = str(doc.get("category") or "custom").strip() or "custom"
        norm_term = normalize_for_match(term).strip()
        if not norm_term:
            continue

        if rule_type == "allow_context":
            allow_contexts.append(norm_term)
        elif rule_type == "finance_advice":
            if _is_pure_ascii_phrase(norm_term):
                finance_ascii_patterns.append((term, _build_finance_ascii_pattern(norm_term)))
            else:
                compact_term = _INLINE_SEP_RE.sub("", norm_term)
                if compact_term:
                    finance_cjk_phrases.append((term, compact_term))
        elif rule_type == "block":
            if all(ch.isdigit() or ch in "./-" for ch in norm_term) and any(
                ch.isdigit() for ch in norm_term
            ):
                block_digits.append((category, term, _build_digit_pattern(norm_term)))
            elif _is_pure_ascii_phrase(norm_term) and " " not in norm_term:
                block_ascii.append((category, term, _build_ascii_pattern(norm_term)))
            else:
                compact_term = _INLINE_SEP_RE.sub("", norm_term)
                if not compact_term:
                    continue
                if len(compact_term) <= 2 and _CJK_RE.search(compact_term):
                    block_short_2char.append(
                        (category, term, _build_spaced_regex(compact_term, _INLINE_TWO_CHAR_GAP))
                    )
                else:
                    block_exact_3plus.append((category, term, compact_term))

    return _DynamicRules(
        block_exact_3plus=tuple(block_exact_3plus),
        block_short_2char=tuple(block_short_2char),
        block_ascii=tuple(block_ascii),
        block_digits=tuple(block_digits),
        allow_contexts=tuple(sorted(set(allow_contexts), key=len, reverse=True)),
        finance_cjk_phrases=tuple(finance_cjk_phrases),
        finance_ascii_patterns=tuple(finance_ascii_patterns),
    )


def _load_dynamic_rules(db: Any | None) -> _DynamicRules:
    if db is None:
        return _EMPTY_DYNAMIC_RULES
    key = id(db)
    now_mono = time.monotonic()
    with _cache_lock:
        entry = _dynamic_cache.get(key)
        if (
            entry is not None
            and entry.db is db
            and (now_mono - entry.loaded_at) < DYNAMIC_RULES_TTL_SECONDS
        ):
            return entry.rules

    try:
        coll = db[DYNAMIC_RULES_COLLECTION]
        docs = list(coll.find({"enabled": True}))
        compiled = _compile_dynamic_rules(docs)
    except Exception as exc:
        logger.debug("Dynamic sensitive_word_rules load skipped: %s", exc)
        return _EMPTY_DYNAMIC_RULES

    with _cache_lock:
        if len(_dynamic_cache) >= _MAX_CACHE_ENTRIES:
            _dynamic_cache.clear()
        _dynamic_cache[key] = _DynamicCacheEntry(db=db, loaded_at=now_mono, rules=compiled)
    return compiled


def lexicon_version() -> str:
    """Return the active built-in sensitive lexicon version."""
    return get_compiled_lexicon().version


def _scan_tier1_builtin(
    masked_norm: str,
    compact: str,
    lex: _CompiledLexicon,
    *,
    stop_at_first: bool,
) -> list[SensitiveMatch]:
    matches: list[SensitiveMatch] = []
    seen: set[tuple[str, str]] = set()

    def _add(category: str, term: str) -> None:
        sig = (category, term)
        if sig not in seen:
            seen.add(sig)
            matches.append(
                SensitiveMatch(tier="hard_block", category=category, term=term, source="builtin")
            )

    for category, term, pat in lex.digit_patterns:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, pat in lex.ascii_patterns:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, pat in lex.short_patterns_2char:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, norm_term in lex.exact_terms_3plus:
        if norm_term in compact:
            _add(category, term)
            if stop_at_first:
                return matches

    return matches


def _scan_tier1_dynamic(
    masked_norm: str,
    compact: str,
    dyn: _DynamicRules,
    *,
    stop_at_first: bool,
) -> list[SensitiveMatch]:
    matches: list[SensitiveMatch] = []
    seen: set[tuple[str, str]] = set()

    def _add(category: str, term: str) -> None:
        sig = (category, term)
        if sig not in seen:
            seen.add(sig)
            matches.append(
                SensitiveMatch(tier="hard_block", category=category, term=term, source="dynamic")
            )

    for category, term, pat in dyn.block_digits:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, pat in dyn.block_ascii:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, pat in dyn.block_short_2char:
        if pat.search(masked_norm):
            _add(category, term)
            if stop_at_first:
                return matches

    for category, term, norm_term in dyn.block_exact_3plus:
        if norm_term in compact:
            _add(category, term)
            if stop_at_first:
                return matches

    return matches


def _prepare_masked_views(norm: str, allow_contexts: tuple[str, ...]) -> tuple[str, str]:
    masked_norm = _mask_allow_contexts(norm, allow_contexts)
    compact = _INLINE_SEP_RE.sub("", masked_norm)
    if "维尼熊乐园" in allow_contexts and "维尼熊乐园" in compact:
        compact = re.sub(r"(?<!小熊)维尼熊乐园", "\u0000", compact)
    return masked_norm, compact


def find_hard_block_matches(text: str, db: Any | None = None) -> list[SensitiveMatch]:
    """Return all Tier-1 hard-block matches (built-in + optional dynamic rules).

    Built-in Tier-1 rules are evaluated strictly against built-in `allow_contexts` so dynamic
    `allow_context` entries can never weaken mandatory built-in redlines.
    """
    if not text:
        return []
    lex = get_compiled_lexicon()
    norm = normalize_for_match(text)
    if not norm:
        return []

    builtin_masked, builtin_compact = _prepare_masked_views(norm, lex.allow_contexts)
    matches = _scan_tier1_builtin(builtin_masked, builtin_compact, lex, stop_at_first=False)

    dyn = _load_dynamic_rules(db)
    if dyn.block_exact_3plus or dyn.block_short_2char or dyn.block_ascii or dyn.block_digits:
        if dyn.allow_contexts:
            combined_allows = tuple(
                sorted(set(lex.allow_contexts) | set(dyn.allow_contexts), key=len, reverse=True)
            )
            dyn_masked, dyn_compact = _prepare_masked_views(norm, combined_allows)
        else:
            dyn_masked, dyn_compact = builtin_masked, builtin_compact
        matches.extend(_scan_tier1_dynamic(dyn_masked, dyn_compact, dyn, stop_at_first=False))

    return matches


def find_hard_block_match(text: str, db: Any | None = None) -> SensitiveMatch | None:
    """Return the first Tier-1 hard-block match, or None if text passes deterministic screening."""
    if not text:
        return None
    lex = get_compiled_lexicon()
    norm = normalize_for_match(text)
    if not norm:
        return None

    builtin_masked, builtin_compact = _prepare_masked_views(norm, lex.allow_contexts)
    builtin_hits = _scan_tier1_builtin(builtin_masked, builtin_compact, lex, stop_at_first=True)
    if builtin_hits:
        return builtin_hits[0]

    dyn = _load_dynamic_rules(db)
    if dyn.block_exact_3plus or dyn.block_short_2char or dyn.block_ascii or dyn.block_digits:
        if dyn.allow_contexts:
            combined_allows = tuple(
                sorted(set(lex.allow_contexts) | set(dyn.allow_contexts), key=len, reverse=True)
            )
            dyn_masked, dyn_compact = _prepare_masked_views(norm, combined_allows)
        else:
            dyn_masked, dyn_compact = builtin_masked, builtin_compact
        dyn_hits = _scan_tier1_dynamic(dyn_masked, dyn_compact, dyn, stop_at_first=True)
        if dyn_hits:
            return dyn_hits[0]

    return None


def has_hard_block_signal(text: str, db: Any | None = None) -> bool:
    """Return True if text matches any mandatory Tier-1 or dynamic hard-block rule."""
    return find_hard_block_match(text, db=db) is not None


def find_investment_advice_matches(text: str, db: Any | None = None) -> list[str]:
    """Detect investment-advice / stock-recommendation phrases after full normalization."""
    if not text:
        return []
    lex = get_compiled_lexicon()
    norm = normalize_for_match(text)
    if not norm:
        return []

    compact = _INLINE_SEP_RE.sub("", norm)
    spaced_norm = _MULTI_SPACE_RE.sub(" ", norm)
    dyn = _load_dynamic_rules(db)

    hits: list[str] = []
    seen: set[str] = set()

    def _add(label: str) -> None:
        if label not in seen:
            seen.add(label)
            hits.append(label)

    for original, compact_phrase in (*lex.finance_cjk_phrases, *dyn.finance_cjk_phrases):
        if compact_phrase in compact:
            _add(original)

    for original, pat in (*lex.finance_ascii_patterns, *dyn.finance_ascii_patterns):
        if pat.search(spaced_norm):
            _add(original)

    if lex.ticker_advice_re is not None:
        match = lex.ticker_advice_re.search(norm)
        if match:
            _add(match.group(0).strip())

    return hits


def find_leader_mentions(text: str) -> list[str]:
    """Return distinct Tier-2 state leader names detected in text (incl. obfuscations)."""
    if not text:
        return []
    norm = normalize_for_match(text)
    if not norm:
        return []
    found: list[str] = []
    for name, pat in get_compiled_lexicon().leader_detect_patterns:
        if pat.search(norm):
            found.append(name)
    return found


def contains_leader_name(text: str) -> bool:
    """Return True if text mentions any protected Tier-2 state leader name (incl. obfuscations)."""
    return bool(find_leader_mentions(text))


def is_sensitive_trend_keyword(keyword: str, db: Any | None = None) -> bool:
    """Return True if a trend keyword must be strictly excluded (Tier 1 or Tier 2)."""
    if not keyword or not str(keyword).strip():
        return True
    raw = str(keyword).strip()
    if has_hard_block_signal(raw, db=db):
        return True
    if contains_leader_name(raw):
        return True
    norm_compact = compact_for_match(raw)
    if norm_compact in get_compiled_lexicon().trend_blocked_fragments:
        return True
    return False


def has_user_input_blocked_signal(text: str | None, *, db: Any = None) -> bool:
    """Return True when non-blank user input hits Tier-1, dynamic block, Tier-2 leader name, or split fragment."""
    if not text or not str(text).strip():
        return False
    raw = str(text).strip()
    if has_hard_block_signal(raw, db=db) or contains_leader_name(raw):
        return True
    norm_compact = compact_for_match(raw)
    return bool(norm_compact) and norm_compact in get_compiled_lexicon().trend_blocked_fragments


def has_any_user_input_blocked_signal(*texts: str | None, db: Any = None) -> bool:
    """Return True if any provided non-blank user input string triggers the strict user-input fence."""
    return any(has_user_input_blocked_signal(text, db=db) for text in texts)


def sanitize_leader_names(text: str) -> str:
    """Deterministically replace Tier-2 direct leader names with formal neutral references.

    Handles full/compound titles before bare names (e.g., `习近平总书记` -> `中方领导人`,
    `习近平主席` -> `国家领导人`), Traditional Chinese variants, obfuscation punctuation,
    and redundant adjacent title fragments.
    """
    if not text:
        return text or ""
    lex = get_compiled_lexicon()
    result = str(text)

    if contains_leader_name(result):
        result = _ZERO_WIDTH_RE.sub("", result)
        for pat, replacement in lex.leader_replace_rules:
            if pat.search(result):
                result = pat.sub(replacement, result)

        # Fallback: normalize NFKC + traditional->simplified so obfuscated/traditional forms sanitize.
        if contains_leader_name(result):
            result = unicodedata.normalize("NFKC", result).translate(lex.trad_to_simp_table)
            for pat, replacement in lex.leader_replace_rules:
                if pat.search(result):
                    result = pat.sub(replacement, result)

    if lex.redundant_suffix_re is not None and "领导人" in result:
        result = lex.redundant_suffix_re.sub(r"\1", result)

    return result


def sanitize_citations(citations: list[dict[str, Any]]) -> None:
    """In-place Tier-2 leader-name sanitization for citation title and verbatim_quote fields."""
    for cite in citations:
        cite["title"] = sanitize_leader_names(str(cite.get("title") or ""))
        cite["verbatim_quote"] = sanitize_leader_names(str(cite.get("verbatim_quote") or ""))


def redact_sensitive_text(reason: str = "sensitive") -> str:
    """Return a safe redacted placeholder instead of echoing/storing raw sensitive input."""
    if reason == "investment_advice":
        return "[已拦截的投顾/荐股提问]"
    return "[已拦截的敏感提问]"


def inspect_text(text: str, db: Any | None = None) -> dict[str, Any]:
    """Run full compliance inspection returning structured match details and sanitized preview."""
    raw = text or ""
    hard_matches = find_hard_block_matches(raw, db=db)
    finance_matches = find_investment_advice_matches(raw, db=db)
    leader_mentions = find_leader_mentions(raw)
    sanitized = sanitize_leader_names(raw) if leader_mentions or "领导人" in raw else raw

    blocked = bool(hard_matches or finance_matches)
    if blocked:
        action = "block"
    elif sanitized != raw or leader_mentions:
        action = "sanitize"
    else:
        action = "pass"

    return {
        "blocked": blocked,
        "action": action,
        "hard_block_matches": [
            {"term": m.term, "category": m.category, "source": m.source} for m in hard_matches
        ],
        "finance_advice_matches": finance_matches,
        "leader_mentions": leader_mentions,
        "sanitized_text": sanitized,
    }

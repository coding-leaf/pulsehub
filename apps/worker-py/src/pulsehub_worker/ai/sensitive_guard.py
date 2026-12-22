"""Mandatory built-in tiered sensitive-word guard and state-leader name sanitizer.

Loads `sensitive_lexicon.json` from package data (cannot be disabled via env config).
Mirrored across `apps/api-java` using the exact same JSON schema and normalization rules:
  - Tier 1 (`hard_block`): forces Fail-Closed `safety_status = "blocked"` and excludes content
    from all public feeds, trends, Q&A, and digests.
  - Tier 2 (`leader_no_direct_naming`): legitimate official news remains visible, but bare
    leader names are strictly excluded from hot keywords/trends and deterministically replaced
    with formal neutral references (e.g., `国家领导人`, `中方领导人`, `国务院领导人`).
"""

from __future__ import annotations

import json
import re
import unicodedata
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Any

LEXICON_PATH = Path(__file__).resolve().parent / "sensitive_lexicon.json"

# Zero-width, BOM, soft-hyphen, and bidi control characters commonly used for obfuscation.
_ZERO_WIDTH_RE = re.compile(r"[\u200b-\u200f\u202a-\u202e\u2060-\u206f\ufeff\u00ad\u180e\u034f]")

# Inline obfuscation separators stripped when matching obfuscated variants.
_INLINE_SEP_CLASS = (
    r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./\\|*~^`'\"+×=：:，,、；;（）()\[\]{}<>《》【】]+"
)
_INLINE_SEP_RE = re.compile(_INLINE_SEP_CLASS)
_LEADER_GAP_PATTERN = r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_.]*"
_INLINE_TWO_CHAR_GAP = r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_/*~^`'\"+]*"


@dataclass(frozen=True)
class SensitiveMatch:
    """Structured result when a built-in compliance rule matches."""

    tier: str  # "hard_block" | "leader_no_direct_naming"
    category: str
    term: str


@dataclass(frozen=True)
class _CompiledLexicon:
    version: str
    digit_patterns: tuple[tuple[str, str, re.Pattern[str]], ...]
    ascii_patterns: tuple[tuple[str, str, re.Pattern[str]], ...]
    exact_terms_3plus: tuple[tuple[str, str, str], ...]
    short_patterns_2char: tuple[tuple[str, str, re.Pattern[str]], ...]
    allow_contexts: tuple[str, ...]
    leader_names: tuple[str, ...]
    leader_detect_patterns: tuple[tuple[str, re.Pattern[str]], ...]
    leader_replace_rules: tuple[tuple[re.Pattern[str], str], ...]
    redundant_suffix_re: re.Pattern[str] | None
    trend_blocked_fragments: frozenset[str]


def _build_spaced_regex(term: str, gap_pattern: str) -> re.Pattern[str]:
    escaped_chars = [re.escape(ch) for ch in term]
    return re.compile(gap_pattern.join(escaped_chars), re.IGNORECASE)


def normalize_for_match(text: str) -> str:
    """Normalize NFKC (fullwidth -> halfwidth), lowercase, and strip zero-width chars."""
    if not text:
        return ""
    nfkc = unicodedata.normalize("NFKC", str(text))
    cleaned = _ZERO_WIDTH_RE.sub("", nfkc)
    return cleaned.lower()


def compact_for_match(text: str) -> str:
    """Aggressively strip whitespace and punctuation separators for >=3-char redline matching."""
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


def _load_raw_lexicon() -> dict[str, Any]:
    return json.loads(LEXICON_PATH.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def get_compiled_lexicon() -> _CompiledLexicon:
    raw = _load_raw_lexicon()
    tier1 = raw.get("tier1_hard_block") or {}
    tier2 = raw.get("tier2_leader_names") or {}

    digit_patterns: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("digit_boundary_terms") or {}).items():
        for term in terms or []:
            norm_term = normalize_for_match(term)
            if not norm_term:
                continue
            gap = r"[\s\u200b-\u200f\u2060\ufeff\u00ad·•・‧\-_./]*"
            body = gap.join(re.escape(ch) for ch in norm_term)
            pat = re.compile(rf"(?<!\d){body}(?!\d)")
            digit_patterns.append((category, term, pat))

    ascii_patterns: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("ascii_word_terms") or {}).items():
        for term in terms or []:
            norm_term = normalize_for_match(term)
            if not norm_term:
                continue
            pat = re.compile(rf"(?<![a-z0-9]){re.escape(norm_term)}(?![a-z0-9])", re.IGNORECASE)
            ascii_patterns.append((category, term, pat))

    exact_terms_3plus: list[tuple[str, str, str]] = []
    short_patterns_2char: list[tuple[str, str, re.Pattern[str]]] = []
    for category, terms in (tier1.get("categories") or {}).items():
        for term in terms or []:
            norm_term = compact_for_match(term)
            if not norm_term:
                continue
            if len(norm_term) <= 2:
                # Avoid cross-sentence punctuation false positives on 2-char Chinese terms.
                pat = _build_spaced_regex(norm_term, _INLINE_TWO_CHAR_GAP)
                short_patterns_2char.append((category, term, pat))
            else:
                exact_terms_3plus.append((category, term, norm_term))

    allow_contexts = tuple(
        sorted(
            {normalize_for_match(p) for p in (tier1.get("allow_contexts") or []) if p},
            key=len,
            reverse=True,
        )
    )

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

    # Longest patterns first so compound titles (e.g. 习近平主席) always match before bare names.
    raw_replace_pairs.sort(key=lambda pair: len(pair[0]), reverse=True)
    leader_replace_rules: list[tuple[re.Pattern[str], str]] = []
    for pat_str, rep_str in raw_replace_pairs:
        norm_pat = normalize_for_match(pat_str)
        # Allow optional obfuscation spaces/zero-width chars between characters.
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
        normalize_for_match(frag)
        for frag in (tier2.get("trend_blocked_fragments") or [])
        if str(frag).strip()
    )

    return _CompiledLexicon(
        version=str(raw.get("version") or "1.0.0"),
        digit_patterns=tuple(digit_patterns),
        ascii_patterns=tuple(ascii_patterns),
        exact_terms_3plus=tuple(exact_terms_3plus),
        short_patterns_2char=tuple(short_patterns_2char),
        allow_contexts=allow_contexts,
        leader_names=tuple(leader_names),
        leader_detect_patterns=tuple(leader_detect_patterns),
        leader_replace_rules=tuple(leader_replace_rules),
        redundant_suffix_re=redundant_suffix_re,
        trend_blocked_fragments=trend_blocked_fragments,
    )


def lexicon_version() -> str:
    """Return the active built-in sensitive lexicon version."""
    return get_compiled_lexicon().version


def find_hard_block_match(text: str) -> SensitiveMatch | None:
    """Return the first Tier-1 hard-block match, or None if text passes deterministic screening."""
    if not text:
        return None
    lex = get_compiled_lexicon()
    norm = normalize_for_match(text)
    if not norm:
        return None

    masked_norm = _mask_allow_contexts(norm, lex.allow_contexts)
    compact = _INLINE_SEP_RE.sub("", masked_norm)
    if "维尼熊乐园" in lex.allow_contexts and "维尼熊乐园" in compact:
        compact = re.sub(r"(?<!小熊)维尼熊乐园", "\u0000", compact)

    for category, term, pat in lex.digit_patterns:
        if pat.search(masked_norm):
            return SensitiveMatch(tier="hard_block", category=category, term=term)

    for category, term, pat in lex.ascii_patterns:
        if pat.search(masked_norm):
            return SensitiveMatch(tier="hard_block", category=category, term=term)

    for category, term, pat in lex.short_patterns_2char:
        if pat.search(masked_norm):
            return SensitiveMatch(tier="hard_block", category=category, term=term)

    for category, term, norm_term in lex.exact_terms_3plus:
        if norm_term in compact:
            return SensitiveMatch(tier="hard_block", category=category, term=term)

    return None


def has_hard_block_signal(text: str) -> bool:
    """Return True if text matches any mandatory Tier-1 hard-block rule."""
    return find_hard_block_match(text) is not None


def contains_leader_name(text: str) -> bool:
    """Return True if text mentions any protected Tier-2 state leader name (incl. obfuscations)."""
    if not text:
        return False
    norm = normalize_for_match(text)
    if not norm:
        return False
    for _name, pat in get_compiled_lexicon().leader_detect_patterns:
        if pat.search(norm):
            return True
    return False


def is_sensitive_trend_keyword(keyword: str) -> bool:
    """Return True if a trend keyword must be strictly excluded (Tier 1 or Tier 2)."""
    if not keyword or not str(keyword).strip():
        return True
    raw = str(keyword).strip()
    if has_hard_block_signal(raw):
        return True
    if contains_leader_name(raw):
        return True
    norm_compact = compact_for_match(raw)
    if norm_compact in get_compiled_lexicon().trend_blocked_fragments:
        return True
    return False


def sanitize_leader_names(text: str) -> str:
    """Deterministically replace Tier-2 direct leader names with formal neutral references.

    Handles full/compound titles before bare names (e.g., `习近平总书记` -> `中方领导人`,
    `习近平主席` -> `国家领导人`) and removes any redundant adjacent title fragments.
    """
    if not text:
        return text or ""
    lex = get_compiled_lexicon()
    result = str(text)

    if contains_leader_name(result):
        # Strip zero-width characters first so matches stay exact and output stays clean.
        result = _ZERO_WIDTH_RE.sub("", result)
        for pat, replacement in lex.leader_replace_rules:
            if pat.search(result):
                result = pat.sub(replacement, result)

        # Fallback: if a fullwidth variant escaped raw pattern match, normalize then replace.
        if contains_leader_name(result):
            result = unicodedata.normalize("NFKC", result)
            for pat, replacement in lex.leader_replace_rules:
                if pat.search(result):
                    result = pat.sub(replacement, result)

    # Always strip redundant title fragments (even if LLM obeyed the prompt without bare names).
    if lex.redundant_suffix_re is not None and "领导人" in result:
        result = lex.redundant_suffix_re.sub(r"\1", result)

    return result


def sanitize_citations(citations: list[dict[str, Any]]) -> None:
    """In-place Tier-2 leader-name sanitization for citation title and verbatim_quote fields."""
    for cite in citations:
        cite["title"] = sanitize_leader_names(str(cite.get("title") or ""))
        cite["verbatim_quote"] = sanitize_leader_names(str(cite.get("verbatim_quote") or ""))

import type { CitationItem } from '@/types/events';

export interface IndexedCitation {
  index: number;
  item: CitationItem;
}

export interface CitationIndex {
  byId: Map<string, IndexedCitation>;
  ordered: IndexedCitation[];
}

export interface ArticleCitationGroup {
  key: string;
  indices: number[];
  citeIds: string[];
  rangeLabel: string;
  primary: CitationItem;
  entries: IndexedCitation[];
  eventId: string | null;
}

export type CitedInlineToken =
  | { type: 'text'; text: string }
  | { type: 'strong'; text: string }
  | { type: 'cite'; citeId: string; index: number; item: CitationItem };

export type CitedBlock =
  | { type: 'paragraph'; tokens: CitedInlineToken[] }
  | { type: 'ul'; items: CitedInlineToken[][] }
  | { type: 'ol'; items: CitedInlineToken[][] };

const CITE_ID_TOKEN_RE = /A\d+-S\d+/gi;
const BRACKET_CITE_GROUP_RE = /[[【]\s*(?:A\d+-S\d+(?:\s*[,，、;；/\s]+\s*A\d+-S\d+)*)\s*[\]】]/gi;
const BARE_PAREN_ARTICLE_REF_RE =
  /[（(]\s*(?:A\d+(?:-S\d+)?)(?:\s*[,，、;；/\s]+\s*A\d+(?:-S\d+)?)*\s*[）)]/gi;
const INLINE_TOKEN_RE =
  /[[【]\s*(A\d+-S\d+(?:\s*[,，、;；/\s]+\s*A\d+-S\d+)*)\s*[\]】]|[（(]\s*(?:A\d+(?:-S\d+)?)(?:\s*[,，、;；/\s]+\s*A\d+(?:-S\d+)?)*\s*[）)]|\*\*([^*\n]+?)\*\*/gi;

const UL_ITEM_RE = /^\s*[-*•·]\s+(.+)$/;
const OL_ITEM_RE = /^\s*\d+[.、)]\s+(.+)$/;

export function normalizeCiteId(citeId?: string | null): string {
  return (citeId ?? '').trim().toUpperCase();
}

export function citeIdsMatch(a?: string | null, b?: string | null): boolean {
  const normA = normalizeCiteId(a);
  if (!normA) return false;
  return normA === normalizeCiteId(b);
}

export function isSafeHttpUrl(rawUrl?: string | null): boolean {
  return /^https?:\/\//i.test((rawUrl ?? '').trim());
}

export function normalizeSourceUrl(rawUrl?: string | null): string {
  const trimmed = (rawUrl ?? '').trim();
  if (!trimmed) return '';
  try {
    const parsed = new URL(trimmed);
    parsed.hash = '';
    const pathname = parsed.pathname.replace(/\/+$/, '');
    return `${parsed.protocol.toLowerCase()}//${parsed.host.toLowerCase()}${pathname}${parsed.search}`;
  } catch {
    return trimmed.replace(/#.*$/, '').replace(/\/+$/, '');
  }
}

export function formatCitationIndexRanges(indices: readonly number[]): string {
  const uniqueSorted = Array.from(
    new Set(indices.filter((n) => Number.isInteger(n) && n > 0)),
  ).sort((a, b) => a - b);

  if (uniqueSorted.length === 0) return '';

  const parts: string[] = [];
  let start = uniqueSorted[0]!;
  let end = start;

  for (let i = 1; i < uniqueSorted.length; i += 1) {
    const current = uniqueSorted[i]!;
    if (current === end + 1) {
      end = current;
    } else {
      parts.push(start === end ? `${start}` : `${start}–${end}`);
      start = current;
      end = current;
    }
  }
  parts.push(start === end ? `${start}` : `${start}–${end}`);

  return parts.join(', ');
}

function resolveArticleFallbackKey(item: CitationItem): string {
  const sourceName = (item.source_name ?? '').trim().toLowerCase();
  const title = (item.title ?? '').trim().toLowerCase();
  if (sourceName || title) {
    return `meta:${sourceName}::${title}`;
  }
  return `cite:${(item.cite_id ?? '').trim().toUpperCase()}`;
}

export function groupCitationsByArticle(
  citations?: readonly CitationItem[] | null,
): ArticleCitationGroup[] {
  const ordered = buildCitationIndex(citations).ordered;
  if (ordered.length === 0) return [];

  interface MutableArticleGroup {
    key: string;
    articleId: string;
    indices: number[];
    citeIds: string[];
    primary: CitationItem;
    entries: IndexedCitation[];
    eventId: string | null;
  }

  const groups: MutableArticleGroup[] = [];
  const byArticleId = new Map<string, MutableArticleGroup>();
  const byUrl = new Map<string, MutableArticleGroup>();
  const byFallbackKey = new Map<string, MutableArticleGroup>();

  for (const entry of ordered) {
    const { item, index } = entry;
    const articleId = (item.article_id ?? '').trim();
    const normalizedUrl = normalizeSourceUrl(item.url);
    const fallbackKey = resolveArticleFallbackKey(item);
    const entryEventId = (item.event_id ?? '').trim() || null;

    let group: MutableArticleGroup | undefined;
    if (articleId) {
      group = byArticleId.get(articleId);
      if (!group && normalizedUrl) {
        const urlGroup = byUrl.get(normalizedUrl);
        if (urlGroup && !urlGroup.articleId) {
          group = urlGroup;
          group.articleId = articleId;
          byArticleId.set(articleId, group);
        }
      }
    } else if (normalizedUrl) {
      group = byUrl.get(normalizedUrl);
    } else {
      group = byFallbackKey.get(fallbackKey);
    }

    if (!group) {
      const key = articleId
        ? `article:${articleId}`
        : normalizedUrl
          ? `url:${normalizedUrl}`
          : fallbackKey;
      group = {
        key,
        articleId,
        indices: [index],
        citeIds: [item.cite_id],
        primary: item,
        entries: [entry],
        eventId: entryEventId,
      };
      groups.push(group);
      if (articleId) {
        byArticleId.set(articleId, group);
      }
      if (normalizedUrl && !byUrl.has(normalizedUrl)) {
        byUrl.set(normalizedUrl, group);
      }
      if (!articleId && !normalizedUrl) {
        byFallbackKey.set(fallbackKey, group);
      }
      continue;
    }

    group.indices.push(index);
    group.citeIds.push(item.cite_id);
    group.entries.push(entry);
    if (!group.eventId && entryEventId) {
      group.eventId = entryEventId;
    }
    if (normalizedUrl && !byUrl.has(normalizedUrl)) {
      byUrl.set(normalizedUrl, group);
    }
  }

  return groups.map((group) => {
    const sortedIndices = [...group.indices].sort((a, b) => a - b);
    return {
      key: group.key,
      indices: sortedIndices,
      citeIds: group.citeIds,
      rangeLabel: formatCitationIndexRanges(sortedIndices),
      primary: group.primary,
      entries: group.entries,
      eventId: group.eventId,
    };
  });
}

export function buildCitationIndex(citations?: readonly CitationItem[] | null): CitationIndex {
  const byId = new Map<string, IndexedCitation>();
  const ordered: IndexedCitation[] = [];

  if (!citations || citations.length === 0) {
    return { byId, ordered };
  }

  for (const item of citations) {
    const rawId = (item.cite_id ?? '').trim();
    if (!rawId) continue;
    const key = rawId.toUpperCase();
    if (byId.has(key)) continue;

    const entry: IndexedCitation = {
      index: ordered.length + 1,
      item,
    };
    byId.set(key, entry);
    if (rawId !== key) {
      byId.set(rawId, entry);
    }
    ordered.push(entry);
  }

  return { byId, ordered };
}

export function lookupCitation(
  citationIndex: CitationIndex,
  citeId?: string | null,
): IndexedCitation | undefined {
  const raw = (citeId ?? '').trim();
  if (!raw) return undefined;
  return citationIndex.byId.get(raw.toUpperCase()) ?? citationIndex.byId.get(raw);
}

function cleanSpacingAroundPunctuation(text: string): string {
  return text
    .replace(/[ \t]{2,}/g, ' ')
    .replace(/\s+([，。！？；：、,.;!?）》」』)])/g, '$1')
    .replace(/([（(《「『])\s+/g, '$1');
}

export function stripInlineCiteTags(text?: string | null): string {
  if (!text) return '';

  const stripped = text
    .replace(BRACKET_CITE_GROUP_RE, '')
    .replace(BARE_PAREN_ARTICLE_REF_RE, '')
    .replace(/\*\*([^*\n]+?)\*\*/g, '$1')
    .replace(/\r\n/g, '\n')
    .replace(/[ \t]*\n[ \t]*/g, ' ')
    .trim();

  return cleanSpacingAroundPunctuation(stripped).trim();
}

export function resolveTrailingCitations(
  citationIndex: CitationIndex,
  text?: string | null,
  rawCiteId?: string | null,
): IndexedCitation[] {
  const raw = (rawCiteId ?? '').trim();
  if (!raw) return [];

  const unwrapped = raw.replace(/^[[【（(\s]+/, '').replace(/[\]】）)\s]+$/, '').trim();
  if (!unwrapped) return [];

  const inlineIds = extractCitedIds(text);
  const seen = new Set<string>();
  const resolved: IndexedCitation[] = [];

  for (const part of unwrapped.split(/[,，、;；/\s]+/)) {
    const token = part.trim();
    if (!token) continue;
    const entry = lookupCitation(citationIndex, token);
    if (!entry) continue;

    const normalized = normalizeCiteId(entry.item.cite_id);
    if (!normalized || inlineIds.has(normalized) || seen.has(normalized)) continue;
    seen.add(normalized);
    resolved.push(entry);
  }

  return resolved;
}

export function extractCitedIds(text?: string | null): Set<string> {
  const ids = new Set<string>();
  if (!text) return ids;

  const matches = text.match(BRACKET_CITE_GROUP_RE);
  if (!matches) return ids;

  for (const group of matches) {
    const innerIds = group.match(CITE_ID_TOKEN_RE);
    if (!innerIds) continue;
    for (const id of innerIds) {
      ids.add(id.toUpperCase());
    }
  }

  return ids;
}

function pushTextToken(tokens: CitedInlineToken[], rawText: string): void {
  if (!rawText) return;
  const prev = tokens[tokens.length - 1];
  if (prev && prev.type === 'text') {
    prev.text += rawText;
  } else {
    tokens.push({ type: 'text', text: rawText });
  }
}

function appendCiteGroup(
  tokens: CitedInlineToken[],
  groupContent: string,
  citationIndex: CitationIndex,
): void {
  const matches = groupContent.match(CITE_ID_TOKEN_RE);
  if (!matches) return;

  const seenInGroup = new Set<string>();
  for (const rawId of matches) {
    const normalized = rawId.toUpperCase();
    if (seenInGroup.has(normalized)) continue;
    seenInGroup.add(normalized);

    const entry = lookupCitation(citationIndex, normalized);
    if (!entry) continue;

    tokens.push({
      type: 'cite',
      citeId: entry.item.cite_id,
      index: entry.index,
      item: entry.item,
    });
  }
}

function normalizeInlineTokens(tokens: CitedInlineToken[]): CitedInlineToken[] {
  const cleaned: CitedInlineToken[] = [];

  for (const token of tokens) {
    if (token.type !== 'text') {
      cleaned.push(token);
      continue;
    }

    const nextText = cleanSpacingAroundPunctuation(token.text);
    if (!nextText) continue;
    pushTextToken(cleaned, nextText);
  }

  if (cleaned.length > 0 && cleaned[0]?.type === 'text') {
    cleaned[0].text = cleaned[0].text.replace(/^\s+/, '');
    if (!cleaned[0].text) cleaned.shift();
  }
  if (cleaned.length > 0) {
    const last = cleaned[cleaned.length - 1];
    if (last?.type === 'text') {
      last.text = last.text.replace(/\s+$/, '');
      if (!last.text) cleaned.pop();
    }
  }

  return cleaned;
}

export function parseInlineCitedTokens(
  line: string,
  citationIndex: CitationIndex,
): CitedInlineToken[] {
  const tokens: CitedInlineToken[] = [];
  let lastIndex = 0;

  INLINE_TOKEN_RE.lastIndex = 0;
  let match = INLINE_TOKEN_RE.exec(line);
  while (match !== null) {
    if (match.index > lastIndex) {
      pushTextToken(tokens, line.slice(lastIndex, match.index));
    }

    const citeGroup = match[1];
    const boldInner = match[2];

    if (citeGroup) {
      appendCiteGroup(tokens, citeGroup, citationIndex);
    } else if (boldInner !== undefined) {
      const innerGroups = boldInner.match(BRACKET_CITE_GROUP_RE);
      const cleanBold = stripInlineCiteTags(boldInner);
      if (cleanBold) {
        tokens.push({ type: 'strong', text: cleanBold });
      }
      if (innerGroups) {
        for (const group of innerGroups) {
          appendCiteGroup(tokens, group, citationIndex);
        }
      }
    }
    // Else: bare parenthetical ref like (A1, A2) -> silently dropped

    lastIndex = INLINE_TOKEN_RE.lastIndex;
    match = INLINE_TOKEN_RE.exec(line);
  }

  if (lastIndex < line.length) {
    pushTextToken(tokens, line.slice(lastIndex));
  }

  return normalizeInlineTokens(tokens);
}

export function parseCitedBlocks(
  text: string | null | undefined,
  citationIndex: CitationIndex,
): CitedBlock[] {
  if (!text || !text.trim()) return [];

  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const blocks: CitedBlock[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;

    const ulMatch = UL_ITEM_RE.exec(line);
    if (ulMatch?.[1]) {
      const tokens = parseInlineCitedTokens(ulMatch[1], citationIndex);
      if (tokens.length === 0) continue;
      const lastBlock = blocks[blocks.length - 1];
      if (lastBlock && lastBlock.type === 'ul') {
        lastBlock.items.push(tokens);
      } else {
        blocks.push({ type: 'ul', items: [tokens] });
      }
      continue;
    }

    const olMatch = OL_ITEM_RE.exec(line);
    if (olMatch?.[1]) {
      const tokens = parseInlineCitedTokens(olMatch[1], citationIndex);
      if (tokens.length === 0) continue;
      const lastBlock = blocks[blocks.length - 1];
      if (lastBlock && lastBlock.type === 'ol') {
        lastBlock.items.push(tokens);
      } else {
        blocks.push({ type: 'ol', items: [tokens] });
      }
      continue;
    }

    const tokens = parseInlineCitedTokens(line, citationIndex);
    if (tokens.length > 0) {
      blocks.push({ type: 'paragraph', tokens });
    }
  }

  return blocks;
}

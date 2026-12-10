import type { CitationItem } from '@/types/events';

export interface IndexedCitation {
  index: number;
  item: CitationItem;
}

export interface CitationIndex {
  byId: Map<string, IndexedCitation>;
  ordered: IndexedCitation[];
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
const BRACKET_CITE_GROUP_RE = /[\[【]\s*(?:A\d+-S\d+(?:\s*[,，、;；/\s]+\s*A\d+-S\d+)*)\s*[\]】]/gi;
const BARE_PAREN_ARTICLE_REF_RE =
  /[（(]\s*(?:A\d+(?:-S\d+)?)(?:\s*[,，、;；/\s]+\s*A\d+(?:-S\d+)?)*\s*[）)]/gi;
const INLINE_TOKEN_RE =
  /[\[【]\s*(A\d+-S\d+(?:\s*[,，、;；/\s]+\s*A\d+-S\d+)*)\s*[\]】]|[（(]\s*(?:A\d+(?:-S\d+)?)(?:\s*[,，、;；/\s]+\s*A\d+(?:-S\d+)?)*\s*[）)]|\*\*([^*\n]+?)\*\*/gi;

const UL_ITEM_RE = /^\s*[-*•·]\s+(.+)$/;
const OL_ITEM_RE = /^\s*\d+[.、)]\s+(.+)$/;

export function isSafeHttpUrl(rawUrl?: string | null): boolean {
  return /^https?:\/\//i.test((rawUrl ?? '').trim());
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
    .replace(/\s+([，。！？；：、,.;!?）)])/g, '$1')
    .replace(/([（(])\s+/g, '$1');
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

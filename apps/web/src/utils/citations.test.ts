import { describe, expect, it } from 'vitest';
import type { CitationItem } from '@/types/events';
import {
  buildCitationIndex,
  extractCitedIds,
  formatCitationIndexRanges,
  groupCitationsByArticle,
  isSafeHttpUrl,
  lookupCitation,
  parseInlineCitedTokens,
  resolveTrailingCitations,
  stripInlineCiteTags,
} from '@/utils/citations';

const makeCitation = (
  cite_id: string,
  overrides: Partial<CitationItem> = {},
): CitationItem => ({
  cite_id,
  article_id: `art-${cite_id}`,
  url: `https://example.com/${cite_id.toLowerCase()}`,
  source_name: '测试来源',
  title: `Title ${cite_id}`,
  verbatim_quote: `引用原文 ${cite_id}`,
  ...overrides,
});

describe('buildCitationIndex & lookupCitation', () => {
  it('returns empty structures for missing or empty citations', () => {
    expect(buildCitationIndex(undefined).ordered).toEqual([]);
    expect(buildCitationIndex(null).ordered).toEqual([]);
    expect(buildCitationIndex([]).ordered).toEqual([]);
  });

  it('indexes citations sequentially, deduplicates case-insensitively, and skips blanks', () => {
    const index = buildCitationIndex([
      makeCitation(''),
      makeCitation('a1-s1', { title: 'First' }),
      makeCitation('A1-S1', { title: 'Duplicate' }),
      makeCitation('A2-S3', { title: 'Second' }),
    ]);

    expect(index.ordered).toHaveLength(2);
    expect(index.ordered[0]?.index).toBe(1);
    expect(index.ordered[0]?.item.title).toBe('First');
    expect(index.ordered[1]?.index).toBe(2);

    expect(lookupCitation(index, 'A1-S1')?.index).toBe(1);
    expect(lookupCitation(index, ' a1-s1 ')?.item.title).toBe('First');
    expect(lookupCitation(index, 'a2-s3')?.index).toBe(2);
    expect(lookupCitation(index, 'A9-S9')).toBeUndefined();
    expect(lookupCitation(index, '')).toBeUndefined();
  });
});

describe('formatCitationIndexRanges', () => {
  it('formats consecutive, non-consecutive, duplicate, and empty indices cleanly', () => {
    expect(formatCitationIndexRanges([])).toBe('');
    expect(formatCitationIndexRanges([1])).toBe('1');
    expect(formatCitationIndexRanges([3, 1, 2, 2])).toBe('1–3');
    expect(formatCitationIndexRanges([1, 2, 4, 6, 7, 8])).toBe('1–2, 4, 6–8');
  });
});

describe('groupCitationsByArticle', () => {
  it('groups citations by article_id, then normalized url, keeping sentence-level entries', () => {
    const groups = groupCitationsByArticle([
      makeCitation('A1-S1', {
        article_id: 'art_1',
        url: 'https://example.com/a1/#frag',
        event_id: 'evt_1',
      }),
      makeCitation('A1-S2', {
        article_id: 'art_1',
        url: 'https://example.com/a1/',
      }),
      makeCitation('A2-S1', {
        article_id: '',
        url: 'https://EXAMPLE.com/shared/',
      }),
      makeCitation('A2-S2', {
        article_id: '',
        url: 'https://example.com/shared#section',
      }),
      makeCitation('A3-S1', {
        article_id: 'art_3',
        url: 'https://example.com/a3',
      }),
    ]);

    expect(groups).toHaveLength(3);
    expect(groups[0]?.indices).toEqual([1, 2]);
    expect(groups[0]?.rangeLabel).toBe('1–2');
    expect(groups[0]?.entries.map((e) => e.item.cite_id)).toEqual(['A1-S1', 'A1-S2']);
    expect(groups[0]?.eventId).toBe('evt_1');

    expect(groups[1]?.indices).toEqual([3, 4]);
    expect(groups[1]?.rangeLabel).toBe('3–4');

    expect(groups[2]?.indices).toEqual([5]);
    expect(groups[2]?.rangeLabel).toBe('5');
  });
});

describe('parseInlineCitedTokens', () => {
  const index = buildCitationIndex([
    makeCitation('A1-S1'),
    makeCitation('A2-S1'),
    makeCitation('A3-S2'),
  ]);

  it('parses grouped ASCII and full-width citation brackets and drops unknown IDs', () => {
    const tokens = parseInlineCitedTokens(
      '核心事实 [A1-S1, a2-s1, A9-S9] 以及【A2-S1、A3-S2】（A1）。',
      index,
    );

    const cites = tokens.filter((t) => t.type === 'cite');
    expect(cites.map((c) => c.index)).toEqual([1, 2, 2, 3]);
    expect(cites.map((c) => c.citeId)).toEqual(['A1-S1', 'A2-S1', 'A2-S1', 'A3-S2']);

    const renderedText = tokens
      .filter((t) => t.type === 'text')
      .map((t) => t.text)
      .join('');
    expect(renderedText).not.toContain('A1-S1');
    expect(renderedText).not.toContain('A9-S9');
    expect(renderedText).not.toContain('（A1）');
  });

  it('deduplicates identical IDs within the same bracket group', () => {
    const tokens = parseInlineCitedTokens('结论【A1-S1、a1-s1】', index);
    expect(tokens.filter((t) => t.type === 'cite')).toHaveLength(1);
  });

  it('extracts inline cited IDs case-insensitively from full-width and ASCII brackets', () => {
    const ids = extractCitedIds('甲[a1-s1, A2-S1]乙【A3-S2】');
    expect(Array.from(ids)).toEqual(['A1-S1', 'A2-S1', 'A3-S2']);
  });
});

describe('resolveTrailingCitations', () => {
  const index = buildCitationIndex([
    makeCitation('A1-S1'),
    makeCitation('A2-S1'),
    makeCitation('A3-S2'),
    makeCitation('C1-S1'),
  ]);

  it('resolves single, grouped, bracketed, and full-width raw cite_id values', () => {
    expect(resolveTrailingCitations(index, '无内联引用', 'A1-S1').map((c) => c.index)).toEqual([
      1,
    ]);
    expect(
      resolveTrailingCitations(index, '无内联引用', '[a1-s1, A2-S1, A1-S1]').map((c) => c.index),
    ).toEqual([1, 2]);
    expect(
      resolveTrailingCitations(index, '无内联引用', '【A3-S2、A1-S1；C1-S1】').map(
        (c) => c.item.cite_id,
      ),
    ).toEqual(['A3-S2', 'A1-S1', 'C1-S1']);
  });

  it('skips citations already present inline in text and ignores unknown IDs', () => {
    expect(
      resolveTrailingCitations(index, '已引用 [A1-S1] 以及【a2-s1】。', 'A1-S1, A2-S1, A3-S2, A9-S9').map(
        (c) => c.item.cite_id,
      ),
    ).toEqual(['A3-S2']);
    expect(resolveTrailingCitations(index, '纯文本', null)).toEqual([]);
    expect(resolveTrailingCitations(index, '纯文本', '   ')).toEqual([]);
    expect(resolveTrailingCitations(index, '纯文本', 'UNKNOWN-1')).toEqual([]);
  });
});

describe('stripInlineCiteTags', () => {
  it('removes bracket citations, bare parenthetical article refs, and bold markers', () => {
    const input =
      '监管部门发布新规 [A1-S1, A2-S2]（A1, A2），**重点强调**合规要求【A3-S1】。\n第二行';
    expect(stripInlineCiteTags(input)).toBe('监管部门发布新规，重点强调合规要求。 第二行');
  });

  it('returns empty string for nullish or empty input', () => {
    expect(stripInlineCiteTags(null)).toBe('');
    expect(stripInlineCiteTags(undefined)).toBe('');
    expect(stripInlineCiteTags('')).toBe('');
  });
});

describe('isSafeHttpUrl', () => {
  it('allows http and https URLs case-insensitively', () => {
    expect(isSafeHttpUrl('https://example.com/news')).toBe(true);
    expect(isSafeHttpUrl('  HTTP://example.com/a?b=1  ')).toBe(true);
  });

  it('blocks javascript:, data:, relative, and empty URLs', () => {
    expect(isSafeHttpUrl('javascript:alert(1)')).toBe(false);
    expect(isSafeHttpUrl('JAVASCRIPT:void(0)')).toBe(false);
    expect(isSafeHttpUrl('data:text/html,<script>alert(1)</script>')).toBe(false);
    expect(isSafeHttpUrl('/events/123')).toBe(false);
    expect(isSafeHttpUrl('')).toBe(false);
    expect(isSafeHttpUrl(null)).toBe(false);
  });
});

import { describe, expect, it } from 'vitest';
import type { CitationItem } from '@/types/events';
import {
  buildCitationIndex,
  isSafeHttpUrl,
  lookupCitation,
  stripInlineCiteTags,
} from '@/utils/citations';

const makeCitation = (cite_id: string, title = `Title ${cite_id}`): CitationItem => ({
  cite_id,
  article_id: `art-${cite_id}`,
  url: `https://example.com/${cite_id.toLowerCase()}`,
  source_name: '测试来源',
  title,
  verbatim_quote: '引用原文',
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
      makeCitation('a1-s1', 'First'),
      makeCitation('A1-S1', 'Duplicate'),
      makeCitation('A2-S3', 'Second'),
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

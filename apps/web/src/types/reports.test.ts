import { describe, expect, it } from 'vitest';
import {
  MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH,
  MAX_REPORT_FOCUS_NOTE_LENGTH,
  REPORT_LENGTH_TIER_OPTIONS,
  REPORT_WRITING_STYLE_OPTIONS,
  resolveLengthTierLabel,
  resolveWritingStyleLabel,
} from '@/types/reports';

describe('types/reports personalization helpers', () => {
  it('defines unified length limits matching cross-language contract', () => {
    expect(MAX_REPORT_FOCUS_NOTE_LENGTH).toBe(400);
    expect(MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH).toBe(200);
  });

  it('provides 4 writing style options and 3 length tier options', () => {
    expect(REPORT_WRITING_STYLE_OPTIONS.map((o) => o.value)).toEqual([
      'executive',
      'analyst',
      'newsletter',
      'plain',
    ]);
    expect(REPORT_LENGTH_TIER_OPTIONS.map((o) => o.value)).toEqual([
      'concise',
      'standard',
      'deep',
    ]);
  });

  it('resolves known labels and returns null for empty or unknown values', () => {
    expect(resolveWritingStyleLabel('executive')).toBe('高管决策版');
    expect(resolveWritingStyleLabel('analyst')).toBe('深度研究版');
    expect(resolveWritingStyleLabel('newsletter')).toBe('行业简讯版');
    expect(resolveWritingStyleLabel('plain')).toBe('通俗解读版');
    expect(resolveWritingStyleLabel(null)).toBeNull();
    expect(resolveWritingStyleLabel(undefined)).toBeNull();
    expect(resolveWritingStyleLabel('unknown_style')).toBeNull();

    expect(resolveLengthTierLabel('concise')).toBe('精简速览');
    expect(resolveLengthTierLabel('standard')).toBe('标准研报');
    expect(resolveLengthTierLabel('deep')).toBe('深度长文');
    expect(resolveLengthTierLabel(null)).toBeNull();
    expect(resolveLengthTierLabel(undefined)).toBeNull();
    expect(resolveLengthTierLabel('ultra')).toBeNull();
  });
});

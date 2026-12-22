import { describe, expect, it } from 'vitest';
import { RADAR_SCORE_PRESETS, resolveMatchStrategyLabel } from '@/utils/radarStrategy';

describe('radarStrategy', () => {
  it.each([
    [0.52, '宽泛发现'],
    [0.55, '宽泛发现'],
    [0.62, '均衡覆盖'],
    [0.69, '均衡覆盖'],
    [0.7, '精准匹配'],
    [0.74, '精准匹配'],
  ])('maps score %s to %s', (score, expected) => {
    expect(resolveMatchStrategyLabel(score)).toBe(expected);
  });

  it('keeps preset labels aligned with resolveMatchStrategyLabel', () => {
    for (const preset of RADAR_SCORE_PRESETS) {
      expect(resolveMatchStrategyLabel(preset.value)).toBe(preset.label);
    }
  });
});

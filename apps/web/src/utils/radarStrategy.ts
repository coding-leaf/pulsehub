export interface RadarScorePreset {
  label: string;
  value: number;
  hint: string;
}

export const RADAR_SCORE_PRESETS: readonly RadarScorePreset[] = [
  { label: '宽泛发现', value: 0.52, hint: '覆盖更广' },
  { label: '均衡覆盖', value: 0.62, hint: '推荐默认' },
  { label: '精准匹配', value: 0.74, hint: '严格聚焦' },
] as const;

export function resolveMatchStrategyLabel(score: number): string {
  if (score <= 0.55) return '宽泛发现';
  if (score >= 0.7) return '精准匹配';
  return '均衡覆盖';
}

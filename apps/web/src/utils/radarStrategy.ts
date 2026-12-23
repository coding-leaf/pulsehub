import type { RadarSyncStatus } from '@/types/radars';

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

export interface RadarSyncMeta {
  label: string;
  badgeClass: string;
}

export function resolveRadarSyncMeta(status?: RadarSyncStatus | null): RadarSyncMeta {
  if (status === 'synced') {
    return {
      label: '向量+词面',
      badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
    };
  }
  if (status === 'lexical_only') {
    return {
      label: '仅关键词',
      badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
    };
  }
  return {
    label: '同步中',
    badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
  };
}

export function formatRadarChannelSummary(channelIds?: readonly string[] | null): string {
  const count = channelIds?.length ?? 0;
  if (count === 0) return '全部外部渠道';
  return `指定 ${count} 个渠道`;
}

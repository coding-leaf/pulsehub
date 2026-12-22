import type { ChannelItem, SummaryStatus } from '@/types/events';

export const DEFAULT_CHANNEL_NAMES: Record<string, string> = {
  ai_tech: 'AI 与科技',
  business_industry: '商业与产业',
  policy_macro: '政策与宏观',
  global_pulse: '全球动态',
  general_hot: '综合热点',
};

const dateTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

export function formatDateTime(iso?: string | null): string {
  if (!iso) return '—';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return iso;
  return dateTimeFormatter.format(parsed);
}

export function formatRelativeTime(iso?: string | null): string {
  if (!iso) return '—';
  const parsed = new Date(iso);
  const timeMs = parsed.getTime();
  if (Number.isNaN(timeMs)) return iso;
  const diffSeconds = Math.floor((Date.now() - timeMs) / 1000);
  if (diffSeconds < 60) return '刚刚';
  const diffMinutes = Math.floor(diffSeconds / 60);
  if (diffMinutes < 60) return `${diffMinutes} 分钟前`;
  const diffHours = Math.floor(diffMinutes / 60);
  if (diffHours < 24) return `${diffHours} 小时前`;
  const diffDays = Math.floor(diffHours / 24);
  if (diffDays < 7) return `${diffDays} 天前`;
  return dateTimeFormatter.format(parsed);
}

export function resolveChannelLabel(channelKey: string, channels: ChannelItem[] = []): string {
  const matched = channels.find((item) => item.channel_key === channelKey);
  if (matched) return matched.display_name;
  return DEFAULT_CHANNEL_NAMES[channelKey] ?? channelKey;
}

export interface SummaryStatusMeta {
  label: string;
  hint: string;
  badgeClass: string;
}

export const SUMMARY_STATUS_META: Record<SummaryStatus, SummaryStatusMeta> = {
  pending: {
    label: '待整理摘要',
    hint: '点击上方「生成深度摘要」，即可整合多方报道并附上原文出处。',
    badgeClass:
      'border-slate-300 bg-slate-100 text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300',
  },
  generating: {
    label: '摘要整理中',
    hint: '正在整合多方报道并核对原文出处，请稍候…',
    badgeClass:
      'border-amber-300 bg-amber-50 text-amber-800 dark:border-amber-700/60 dark:bg-amber-950/50 dark:text-amber-300',
  },
  ready: {
    label: '摘要已就绪',
    hint: '已整合多方报道并附上原文出处。',
    badgeClass:
      'border-emerald-300 bg-emerald-50 text-emerald-800 dark:border-emerald-700/60 dark:bg-emerald-950/50 dark:text-emerald-300',
  },
  failed: {
    label: '摘要生成失败',
    hint: '本次摘要未能生成，请点击上方按钮重试。',
    badgeClass:
      'border-rose-300 bg-rose-50 text-rose-800 dark:border-rose-700/60 dark:bg-rose-950/50 dark:text-rose-300',
  },
};

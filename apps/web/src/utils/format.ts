import type { ChannelItem, SummaryStatus } from '@/types/events';

const DEFAULT_CHANNEL_NAMES: Record<string, string> = {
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
    label: '待生成综述',
    hint: '该事件已通过安全门控，进入详情页可按需生成多源客观综述。',
    badgeClass:
      'border-slate-300 bg-slate-100 text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300',
  },
  generating: {
    label: '综述生成中',
    hint: '正在汇聚多源原文并校验逐句 cite_id 溯源索引，请稍候...',
    badgeClass:
      'border-amber-300 bg-amber-50 text-amber-800 dark:border-amber-700/60 dark:bg-amber-950/50 dark:text-amber-300',
  },
  ready: {
    label: '综述已就绪',
    hint: '多源综述与逐句溯源索引已生成。',
    badgeClass:
      'border-emerald-300 bg-emerald-50 text-emerald-800 dark:border-emerald-700/60 dark:bg-emerald-950/50 dark:text-emerald-300',
  },
  failed: {
    label: '综述生成失败',
    hint: '本次多源综述未成功完成，可点击重试重新派发生成任务。',
    badgeClass:
      'border-rose-300 bg-rose-50 text-rose-800 dark:border-rose-700/60 dark:bg-rose-950/50 dark:text-rose-300',
  },
};

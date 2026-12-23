import type {
  CreatableNotificationChannelType,
  DigestFrequency,
  NotificationChannelItem,
  NotificationChannelType,
  NotificationPushMode,
} from '@/types/notifications';

export interface NotificationChannelMeta {
  label: string;
  shortLabel: string;
  targetLabel: string;
  placeholder: string;
  hint: string;
  setupTitle: string;
  setupSteps: string[];
}

export const CHANNEL_TYPE_META: Record<NotificationChannelType, NotificationChannelMeta> = {
  in_app: {
    label: '站内消息',
    shortLabel: '站内',
    targetLabel: '站内收件箱',
    placeholder: '',
    hint: '系统默认开启的站内提醒通道，支持启停但不可删除。',
    setupTitle: '站内消息说明',
    setupSteps: [],
  },
  feishu: {
    label: '飞书机器人',
    shortLabel: '飞书',
    targetLabel: '飞书机器人地址（Webhook）',
    placeholder: 'https://open.feishu.cn/open-apis/bot/v2/hook/...',
    hint: '仅支持 https://open.feishu.cn/... 或 https://open.larksuite.com/... 官方机器人地址。',
    setupTitle: '飞书自定义机器人 3 步获取 Webhook',
    setupSteps: [
      '打开目标飞书群 → 点击右上角「设置」→「群机器人」→「添加机器人」→ 选择「自定义机器人」。',
      '填写机器人名称并完成添加，复制生成的 Webhook 地址（以 https://open.feishu.cn/open-apis/bot/v2/hook/ 开头）。',
      '粘贴到下方保存，并点击列表中的「发送测试」确认群聊收到提醒。',
    ],
  },
  dingtalk: {
    label: '钉钉机器人',
    shortLabel: '钉钉',
    targetLabel: '钉钉机器人地址（Webhook）',
    placeholder: 'https://oapi.dingtalk.com/robot/send?access_token=...',
    hint: '仅支持 https://oapi.dingtalk.com/... 官方机器人地址。',
    setupTitle: '钉钉自定义机器人 3 步获取 Webhook',
    setupSteps: [
      '打开目标钉钉群 →「群设置」→「机器人」→「添加机器人」→ 选择「自定义」。',
      '安全设置请选择「自定义关键词」（例如填写 PulseHub 或雷达相关词），完成后复制 Webhook 地址。',
      '粘贴到下方保存，并点击列表中的「发送测试」验证推送是否正常到达。',
    ],
  },
  wecom: {
    label: '企业微信',
    shortLabel: '企微',
    targetLabel: '企微机器人地址（Webhook）',
    placeholder: 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=...',
    hint: '仅支持 https://qyapi.weixin.qq.com/... 官方机器人地址。',
    setupTitle: '企业微信群机器人 3 步获取 Webhook',
    setupSteps: [
      '在企业微信电脑端打开目标群聊 → 右键群聊或进入「群设置」→「添加群机器人」→「新创建一个机器人」。',
      '命名完成后复制 Webhook 地址（以 https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key= 开头）。',
      '粘贴到下方保存，并点击列表中的「发送测试」确认群内收到消息。',
    ],
  },
  email: {
    label: '电子邮箱',
    shortLabel: '邮件',
    targetLabel: '接收邮箱地址',
    placeholder: 'name@example.com',
    hint: '默认按设定时段定时合并汇总（零打扰），也可在推送策略中切换为实时推送。',
    setupTitle: '邮件推送 2 步完成绑定',
    setupSteps: [
      '在下方填写常用邮箱地址并选择汇总频率（默认每天 08:30 合并发送 1 封）。',
      '在上方列表点击「发送测试」，确认收件箱（或垃圾邮件箱）正常收信即可。',
    ],
  },
  rss: {
    label: 'RSS 订阅',
    shortLabel: 'RSS',
    targetLabel: '专属订阅链接',
    placeholder: '',
    hint: '专属 RSS 订阅地址可在上方直接复制或重置。',
    setupTitle: 'RSS 订阅说明',
    setupSteps: [],
  },
};

export const CREATABLE_CHANNEL_TYPES: CreatableNotificationChannelType[] = [
  'feishu',
  'dingtalk',
  'wecom',
  'email',
];

export function filterExternalChannels(
  channels: NotificationChannelItem[],
): NotificationChannelItem[] {
  return channels.filter((item) => item.channel_type !== 'in_app' && item.channel_type !== 'rss');
}

export function filterEnabledExternalChannels(
  channels: NotificationChannelItem[],
): NotificationChannelItem[] {
  return filterExternalChannels(channels).filter((item) => item.enabled);
}

export function formatChannelDisplayName(ch: NotificationChannelItem): string {
  const meta = CHANNEL_TYPE_META[ch.channel_type];
  const shortLabel = meta?.shortLabel ?? ch.channel_type;
  const fullLabel = meta?.label ?? ch.channel_type;
  const trimmedLabel = ch.label?.trim();
  if (!trimmedLabel || trimmedLabel === fullLabel || trimmedLabel === shortLabel) {
    return fullLabel;
  }
  return `${shortLabel} · ${trimmedLabel}`;
}

export const DIGEST_FREQUENCY_OPTIONS: ReadonlyArray<{
  value: DigestFrequency;
  label: string;
}> = [
  { value: 'daily', label: '每天' },
  { value: 'weekdays', label: '仅工作日' },
  { value: 'weekly_monday', label: '每周一' },
];

export const DEFAULT_DIGEST_TIME = '08:30';
export const DEFAULT_QUIET_START = '22:00';
export const DEFAULT_QUIET_END = '08:00';

export function defaultPushModeForChannelType(
  channelType: NotificationChannelType,
): NotificationPushMode {
  return channelType === 'email' ? 'digest_only' : 'realtime';
}

export function resolveChannelPushMode(ch: NotificationChannelItem): NotificationPushMode {
  if (ch.push_mode === 'realtime' || ch.push_mode === 'digest_only') {
    return ch.push_mode;
  }
  return defaultPushModeForChannelType(ch.channel_type);
}

export function resolveChannelDigestFrequency(ch: NotificationChannelItem): DigestFrequency {
  if (
    ch.digest_frequency === 'daily' ||
    ch.digest_frequency === 'weekdays' ||
    ch.digest_frequency === 'weekly_monday'
  ) {
    return ch.digest_frequency;
  }
  return 'daily';
}

export function resolveChannelDigestTime(ch: NotificationChannelItem): string {
  const val = ch.digest_time?.trim();
  return val ? val : DEFAULT_DIGEST_TIME;
}

export function formatDigestFrequencyLabel(frequency: DigestFrequency): string {
  return DIGEST_FREQUENCY_OPTIONS.find((opt) => opt.value === frequency)?.label ?? '每天';
}

export function formatChannelPolicySummary(ch: NotificationChannelItem): string {
  const mode = resolveChannelPushMode(ch);
  if (mode === 'digest_only') {
    const freqLabel = formatDigestFrequencyLabel(resolveChannelDigestFrequency(ch));
    const time = resolveChannelDigestTime(ch);
    return `定时汇总 · ${freqLabel} ${time}`;
  }
  const parts = ['实时推送'];
  if (typeof ch.daily_push_limit === 'number' && ch.daily_push_limit > 0) {
    parts.push(`每日上限 ${ch.daily_push_limit} 条`);
  }
  if (ch.quiet_hours_enabled) {
    const start = ch.quiet_start?.trim() || DEFAULT_QUIET_START;
    const end = ch.quiet_end?.trim() || DEFAULT_QUIET_END;
    parts.push(`${start}–${end} 免打扰`);
  }
  return parts.join(' · ');
}

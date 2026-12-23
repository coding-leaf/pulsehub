<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import NotificationChannelPolicyForm, {
  type NotificationChannelPolicyValue,
} from '@/components/notifications/NotificationChannelPolicyForm.vue';
import PersonalRssCard from '@/components/notifications/PersonalRssCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  createNotificationChannel,
  deleteNotificationChannel,
  sendChannelDigestNow,
  testNotificationChannel,
  updateNotificationChannel,
} from '@/services/notifications';
import { useNotificationChannelsStore } from '@/stores/notificationChannels';
import type {
  CreatableNotificationChannelType,
  NotificationChannelItem,
} from '@/types/notifications';
import {
  CHANNEL_TYPE_META,
  CREATABLE_CHANNEL_TYPES,
  DEFAULT_DIGEST_TIME,
  DEFAULT_QUIET_END,
  DEFAULT_QUIET_START,
  defaultPushModeForChannelType,
  formatChannelPolicySummary,
  resolveChannelDigestFrequency,
  resolveChannelDigestTime,
  resolveChannelPushMode,
} from '@/utils/notificationChannels';
import { EMAIL_PATTERN } from '@/utils/validation';

const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/;

function createDefaultPolicy(
  channelType: CreatableNotificationChannelType,
): NotificationChannelPolicyValue {
  return {
    push_mode: defaultPushModeForChannelType(channelType),
    digest_frequency: 'daily',
    digest_time: DEFAULT_DIGEST_TIME,
    daily_push_limit: null,
    quiet_hours_enabled: false,
    quiet_start: DEFAULT_QUIET_START,
    quiet_end: DEFAULT_QUIET_END,
  };
}

function buildPolicyFromChannel(ch: NotificationChannelItem): NotificationChannelPolicyValue {
  return {
    push_mode: resolveChannelPushMode(ch),
    digest_frequency: resolveChannelDigestFrequency(ch),
    digest_time: resolveChannelDigestTime(ch),
    daily_push_limit: typeof ch.daily_push_limit === 'number' ? ch.daily_push_limit : null,
    quiet_hours_enabled: Boolean(ch.quiet_hours_enabled),
    quiet_start: ch.quiet_start?.trim() || DEFAULT_QUIET_START,
    quiet_end: ch.quiet_end?.trim() || DEFAULT_QUIET_END,
  };
}

function validatePolicy(policy: NotificationChannelPolicyValue): string | null {
  if (policy.push_mode === 'digest_only') {
    if (!TIME_PATTERN.test(policy.digest_time.trim())) {
      return '请输入有效的汇总时刻（HH:mm）';
    }
    return null;
  }
  if (policy.daily_push_limit !== null) {
    if (
      !Number.isInteger(policy.daily_push_limit) ||
      policy.daily_push_limit < 1 ||
      policy.daily_push_limit > 200
    ) {
      return '每日推送上限需为 1–200 的整数，或留空表示不限';
    }
  }
  if (policy.quiet_hours_enabled) {
    const start = policy.quiet_start.trim();
    const end = policy.quiet_end.trim();
    if (!TIME_PATTERN.test(start) || !TIME_PATTERN.test(end)) {
      return '请输入有效的免打扰起止时间（HH:mm）';
    }
    if (start === end) {
      return '免打扰开始时间与结束时间不能相同';
    }
  }
  return null;
}

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
}>();

const notificationChannelsStore = useNotificationChannelsStore();

const deliveryChannels = computed(() => notificationChannelsStore.channels);
const channelsLoading = computed(
  () => notificationChannelsStore.loading && !notificationChannelsStore.loaded,
);
const channelsError = computed(() => notificationChannelsStore.error);

const togglingChannelId = ref<string | null>(null);
const testingChannelId = ref<string | null>(null);
const digestSendingChannelId = ref<string | null>(null);
const confirmDeleteChannelId = ref<string | null>(null);
const deletingChannelId = ref<string | null>(null);

const editingPolicyChannelId = ref<string | null>(null);
const savingPolicyChannelId = ref<string | null>(null);
const policyEditError = ref<string | null>(null);
const editingPolicy = ref<NotificationChannelPolicyValue>(createDefaultPolicy('feishu'));

const creatingChannel = ref(false);
const channelFormError = ref<string | null>(null);
const channelForm = reactive<{
  channel_type: CreatableNotificationChannelType;
  label: string;
  target: string;
}>({
  channel_type: 'feishu',
  label: '',
  target: '',
});
const createPolicy = ref<NotificationChannelPolicyValue>(createDefaultPolicy('feishu'));

const selectedTypeMeta = computed(() => CHANNEL_TYPE_META[channelForm.channel_type]);

function selectCreateChannelType(typeKey: CreatableNotificationChannelType): void {
  channelForm.channel_type = typeKey;
  channelFormError.value = null;
  createPolicy.value = {
    ...createPolicy.value,
    push_mode: defaultPushModeForChannelType(typeKey),
  };
}

function toggleEditPolicy(channel: NotificationChannelItem): void {
  policyEditError.value = null;
  if (editingPolicyChannelId.value === channel.channel_config_id) {
    editingPolicyChannelId.value = null;
    return;
  }
  editingPolicy.value = buildPolicyFromChannel(channel);
  editingPolicyChannelId.value = channel.channel_config_id;
}

async function handleSavePolicy(channel: NotificationChannelItem): Promise<void> {
  if (savingPolicyChannelId.value) return;
  policyEditError.value = null;

  const validationError = validatePolicy(editingPolicy.value);
  if (validationError) {
    policyEditError.value = validationError;
    return;
  }

  const hadDailyLimit =
    typeof channel.daily_push_limit === 'number' && channel.daily_push_limit > 0;
  const p = editingPolicy.value;

  savingPolicyChannelId.value = channel.channel_config_id;
  try {
    const updated = await updateNotificationChannel(channel.channel_config_id, {
      push_mode: p.push_mode,
      digest_frequency: p.digest_frequency,
      digest_time: p.digest_time.trim() || DEFAULT_DIGEST_TIME,
      ...(p.daily_push_limit !== null
        ? { daily_push_limit: p.daily_push_limit }
        : hadDailyLimit
          ? { clear_daily_push_limit: true }
          : {}),
      quiet_hours_enabled: p.quiet_hours_enabled,
      quiet_start: p.quiet_start.trim() || DEFAULT_QUIET_START,
      quiet_end: p.quiet_end.trim() || DEFAULT_QUIET_END,
    });
    notificationChannelsStore.upsertChannel(updated);
    editingPolicyChannelId.value = null;
    emit('feedback', {
      type: 'success',
      text: `已更新「${updated.label || CHANNEL_TYPE_META[updated.channel_type].label}」的推送策略`,
    });
  } catch (err) {
    policyEditError.value = formatApiErrorMessage(err, '保存推送策略失败，请稍后重试');
  } finally {
    savingPolicyChannelId.value = null;
  }
}

async function handleSendDigestNow(channel: NotificationChannelItem): Promise<void> {
  if (digestSendingChannelId.value || !channel.enabled) return;
  digestSendingChannelId.value = channel.channel_config_id;
  try {
    const result = await sendChannelDigestNow(channel.channel_config_id);
    const feedbackType = result.delivered || result.event_count === 0 ? 'success' : 'error';
    const fallbackText = result.delivered
      ? `已发送汇总（${result.radar_count} 个雷达，${result.event_count} 条事件）`
      : '最近周期内暂无新增已审校雷达命中，未发送空汇总';
    emit('feedback', {
      type: feedbackType,
      text: result.message || fallbackText,
    });
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '发送汇总失败，请稍后重试') });
  } finally {
    digestSendingChannelId.value = null;
  }
}

async function loadDeliveryChannels(): Promise<void> {
  await notificationChannelsStore.refresh();
}

async function handleToggleDeliveryChannel(channel: NotificationChannelItem): Promise<void> {
  if (togglingChannelId.value) return;
  togglingChannelId.value = channel.channel_config_id;
  try {
    const updated = await updateNotificationChannel(channel.channel_config_id, {
      enabled: !channel.enabled,
    });
    notificationChannelsStore.upsertChannel(updated);
    emit('feedback', {
      type: 'success',
      text: updated.enabled
        ? `已开启「${updated.label || CHANNEL_TYPE_META[updated.channel_type].label}」`
        : `已暂停「${updated.label || CHANNEL_TYPE_META[updated.channel_type].label}」`,
    });
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '更新渠道状态失败') });
  } finally {
    togglingChannelId.value = null;
  }
}

async function handleTestChannel(channel: NotificationChannelItem): Promise<void> {
  if (testingChannelId.value) return;
  testingChannelId.value = channel.channel_config_id;
  try {
    const result = await testNotificationChannel(channel.channel_config_id);
    const hasChineseMessage =
      Boolean(result.message) &&
      /[\u4e00-\u9fff]/.test(result.message) &&
      !/DevLogMailSender|SmtpMailSender|WebhookClient/.test(result.message);
    if (result.delivered) {
      notificationChannelsStore.markVerified(channel.channel_config_id);
      emit('feedback', {
        type: 'success',
        text: hasChineseMessage ? result.message : '测试消息已发送，请查收',
      });
    } else {
      emit('feedback', {
        type: 'error',
        text: hasChineseMessage ? result.message : '测试消息未能成功投递，请检查目标配置',
      });
    }
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '发送测试消息失败') });
  } finally {
    testingChannelId.value = null;
  }
}

async function handleDeleteChannel(channel: NotificationChannelItem): Promise<void> {
  if (deletingChannelId.value) return;
  deletingChannelId.value = channel.channel_config_id;
  try {
    await deleteNotificationChannel(channel.channel_config_id);
    notificationChannelsStore.removeChannel(channel.channel_config_id);
    confirmDeleteChannelId.value = null;
    emit('feedback', {
      type: 'success',
      text: `已移除渠道「${channel.label || CHANNEL_TYPE_META[channel.channel_type].label}」`,
    });
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '删除推送渠道失败') });
  } finally {
    deletingChannelId.value = null;
  }
}

function validateChannelTarget(
  type: CreatableNotificationChannelType,
  target: string,
): string | null {
  if (!target) {
    return type === 'email' ? '请填写接收邮箱地址' : '请填写群机器人推送地址';
  }
  if (type === 'email') {
    return EMAIL_PATTERN.test(target) ? null : '请输入格式正确的电子邮箱地址';
  }
  let parsed: URL;
  try {
    parsed = new URL(target);
  } catch {
    return '请输入完整的 https:// 地址';
  }
  if (parsed.protocol !== 'https:') {
    return '仅支持 https:// 开头的安全链接';
  }
  const host = parsed.hostname.toLowerCase();
  const allowedHosts: Record<Exclude<CreatableNotificationChannelType, 'email'>, string[]> = {
    feishu: ['open.feishu.cn', 'open.larksuite.com'],
    dingtalk: ['oapi.dingtalk.com'],
    wecom: ['qyapi.weixin.qq.com'],
  };
  if (!allowedHosts[type].includes(host)) {
    return CHANNEL_TYPE_META[type].hint;
  }
  return null;
}

async function handleCreateChannel(): Promise<void> {
  if (creatingChannel.value) return;
  channelFormError.value = null;

  const trimmedTarget = channelForm.target.trim();
  const trimmedLabel = channelForm.label.trim();
  const validationError = validateChannelTarget(channelForm.channel_type, trimmedTarget);
  if (validationError) {
    channelFormError.value = validationError;
    return;
  }
  const policyError = validatePolicy(createPolicy.value);
  if (policyError) {
    channelFormError.value = policyError;
    return;
  }

  const p = createPolicy.value;
  creatingChannel.value = true;
  try {
    const created = await createNotificationChannel({
      channel_type: channelForm.channel_type,
      label: trimmedLabel || undefined,
      target: trimmedTarget,
      enabled: true,
      push_mode: p.push_mode,
      digest_frequency: p.digest_frequency,
      digest_time: p.digest_time.trim() || DEFAULT_DIGEST_TIME,
      daily_push_limit: p.daily_push_limit ?? undefined,
      quiet_hours_enabled: p.quiet_hours_enabled,
      quiet_start: p.quiet_start.trim() || DEFAULT_QUIET_START,
      quiet_end: p.quiet_end.trim() || DEFAULT_QUIET_END,
    });
    notificationChannelsStore.upsertChannel(created);
    channelForm.label = '';
    channelForm.target = '';
    createPolicy.value = createDefaultPolicy(channelForm.channel_type);
    emit('feedback', {
      type: 'success',
      text: `已添加「${created.label || CHANNEL_TYPE_META[created.channel_type].label}」，建议点击“发送测试”确认连通`,
    });
  } catch (err) {
    channelFormError.value = formatApiErrorMessage(err, '添加推送渠道失败，请检查地址是否符合规范');
  } finally {
    creatingChannel.value = false;
  }
}

onMounted(() => {
  void notificationChannelsStore.ensureLoaded();
});
</script>

<template>
  <section class="space-y-6">
    <!-- Personal RSS Card -->
    <PersonalRssCard
      input-id="notifications-rss-url"
      layout="inline"
      description="汇总你关注雷达的最新事件更新，可导入任意 RSS 阅读器订阅。"
      @feedback="emit('feedback', $event)"
    />

    <!-- Configured Channels List -->
    <article class="ph-card rounded-xl p-5">
      <div class="flex items-center justify-between">
        <div>
          <h2 class="text-base font-semibold text-[var(--ph-text)]">已配置推送渠道</h2>
          <p class="mt-1 text-xs text-[var(--ph-text-secondary)]">
            邮箱默认按设定时段定时合并汇总，群机器人默认实时推送并支持每日上限与免打扰；站内收件箱始终保留全部命中。
          </p>
        </div>
        <button
          type="button"
          class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
          @click="loadDeliveryChannels"
        >
          刷新
        </button>
      </div>

      <div v-if="channelsLoading" class="mt-4 space-y-2.5">
        <div
          v-for="idx in 2"
          :key="idx"
          class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <div
        v-else-if="channelsError"
        role="alert"
        class="mt-4 rounded-xl bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
      >
        {{ channelsError }}
      </div>

      <div v-else class="mt-4 divide-y divide-[var(--ph-border)]">
        <div
          v-for="ch in deliveryChannels"
          :key="ch.channel_config_id"
          class="py-3.5 first:pt-0 last:pb-0"
        >
          <div class="flex flex-wrap items-center justify-between gap-3">
            <div class="min-w-0 flex-1">
              <div class="flex flex-wrap items-center gap-2">
                <span
                  class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                >
                  {{ CHANNEL_TYPE_META[ch.channel_type]?.label || ch.channel_type }}
                </span>
                <span class="text-sm font-medium text-[var(--ph-text)]">
                  {{ ch.label || CHANNEL_TYPE_META[ch.channel_type]?.label }}
                </span>
                <span
                  v-if="ch.channel_type !== 'in_app'"
                  :class="[
                    'rounded-md px-1.5 py-0.5 text-[10px] font-medium',
                    ch.verified
                      ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                      : 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
                  ]"
                >
                  {{ ch.verified ? '已验证' : '待测试' }}
                </span>
                <span
                  v-if="ch.channel_type !== 'in_app' && ch.channel_type !== 'rss'"
                  :data-testid="`channel-policy-badge-${ch.channel_config_id}`"
                  class="ph-tabular rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
                >
                  {{ formatChannelPolicySummary(ch) }}
                </span>
              </div>

              <p class="mt-1 truncate text-xs text-[var(--ph-text-muted)]">
                {{
                  ch.channel_type === 'in_app'
                    ? '默认站内收件箱提醒（支持启停，不可删除）'
                    : ch.target_masked
                }}
              </p>
            </div>

            <div class="flex shrink-0 flex-wrap items-center gap-2">
              <button
                type="button"
                role="switch"
                :aria-checked="ch.enabled"
                :aria-label="`${ch.enabled ? '停用' : '启用'} ${ch.label || CHANNEL_TYPE_META[ch.channel_type]?.label}`"
                :disabled="togglingChannelId === ch.channel_config_id"
                :class="[
                  'relative inline-flex h-5 w-9 shrink-0 cursor-pointer items-center rounded-full border border-transparent transition-colors disabled:opacity-50',
                  ch.enabled ? 'bg-[var(--ph-accent)]' : 'bg-[var(--ph-border-strong)]',
                ]"
                @click="handleToggleDeliveryChannel(ch)"
              >
                <span
                  :class="[
                    'inline-block h-3.5 w-3.5 rounded-full bg-white transition-transform',
                    ch.enabled ? 'translate-x-4' : 'translate-x-0.5',
                  ]"
                />
              </button>

              <template v-if="ch.channel_type !== 'in_app'">
                <button
                  v-if="ch.channel_type !== 'rss'"
                  type="button"
                  :data-testid="`channel-policy-toggle-${ch.channel_config_id}`"
                  :class="[
                    'rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors',
                    editingPolicyChannelId === ch.channel_config_id
                      ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                      : 'border-[var(--ph-border-strong)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
                  ]"
                  @click="toggleEditPolicy(ch)"
                >
                  推送策略
                </button>

                <button
                  v-if="ch.channel_type !== 'rss'"
                  type="button"
                  :data-testid="`channel-digest-now-${ch.channel_config_id}`"
                  :disabled="!ch.enabled || digestSendingChannelId === ch.channel_config_id"
                  class="rounded-lg border border-[var(--ph-border-strong)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                  @click="handleSendDigestNow(ch)"
                >
                  {{ digestSendingChannelId === ch.channel_config_id ? '汇总中…' : '发一次汇总' }}
                </button>

                <button
                  type="button"
                  :disabled="testingChannelId === ch.channel_config_id"
                  class="rounded-lg border border-[var(--ph-border-strong)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                  @click="handleTestChannel(ch)"
                >
                  {{ testingChannelId === ch.channel_config_id ? '发送中…' : '发送测试' }}
                </button>

                <template v-if="confirmDeleteChannelId === ch.channel_config_id">
                  <button
                    type="button"
                    :disabled="deletingChannelId === ch.channel_config_id"
                    class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-xs font-medium text-[var(--ph-on-danger)] hover:opacity-90"
                    @click="handleDeleteChannel(ch)"
                  >
                    确认
                  </button>
                  <button
                    type="button"
                    class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-xs text-[var(--ph-text-muted)]"
                    @click="confirmDeleteChannelId = null"
                  >
                    取消
                  </button>
                </template>
                <button
                  v-else
                  type="button"
                  class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-muted)] hover:border-[var(--ph-danger)]/40 hover:text-[var(--ph-danger)]"
                  @click="confirmDeleteChannelId = ch.channel_config_id"
                >
                  删除
                </button>
              </template>
            </div>
          </div>

          <div
            v-if="editingPolicyChannelId === ch.channel_config_id"
            :data-testid="`channel-policy-editor-${ch.channel_config_id}`"
            class="mt-3 space-y-3"
          >
            <div
              v-if="policyEditError"
              role="alert"
              class="rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
            >
              {{ policyEditError }}
            </div>
            <NotificationChannelPolicyForm
              v-model="editingPolicy"
              :id-prefix="`edit-${ch.channel_config_id}`"
              :disabled="savingPolicyChannelId === ch.channel_config_id"
            />
            <div class="flex items-center justify-end gap-2">
              <button
                type="button"
                class="rounded-lg border border-[var(--ph-border)] px-3 py-1 text-xs text-[var(--ph-text-secondary)]"
                @click="
                  editingPolicyChannelId = null;
                  policyEditError = null;
                "
              >
                取消
              </button>
              <button
                type="button"
                :data-testid="`channel-policy-save-${ch.channel_config_id}`"
                :disabled="savingPolicyChannelId === ch.channel_config_id"
                class="rounded-lg bg-[var(--ph-accent)] px-3 py-1 text-xs font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
                @click="handleSavePolicy(ch)"
              >
                {{ savingPolicyChannelId === ch.channel_config_id ? '保存中…' : '保存策略' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </article>

    <!-- Add External Channel Form -->
    <article class="ph-card rounded-xl p-5">
      <h2 class="text-base font-semibold text-[var(--ph-text)]">添加推送渠道</h2>

      <div
        v-if="channelFormError"
        role="alert"
        class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs text-[var(--ph-danger)]"
      >
        {{ channelFormError }}
      </div>

      <form class="mt-4 space-y-4" @submit.prevent="handleCreateChannel">
        <div>
          <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">渠道类型</span>
          <div class="mt-2 flex flex-wrap gap-2">
            <button
              v-for="typeKey in CREATABLE_CHANNEL_TYPES"
              :key="typeKey"
              type="button"
              :data-testid="`create-channel-type-${typeKey}`"
              :class="[
                'rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors',
                channelForm.channel_type === typeKey
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="selectCreateChannelType(typeKey)"
            >
              {{ CHANNEL_TYPE_META[typeKey].label }}
            </button>
          </div>
        </div>

        <!-- Platform Setup Guide -->
        <div
          v-if="selectedTypeMeta.setupSteps.length > 0"
          class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/70 px-3.5 py-3"
        >
          <p class="text-xs font-medium text-[var(--ph-text)]">
            {{ selectedTypeMeta.setupTitle }}
          </p>
          <ol
            class="mt-2 list-decimal space-y-1 pl-4 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
          >
            <li v-for="(step, idx) in selectedTypeMeta.setupSteps" :key="idx">
              {{ step }}
            </li>
          </ol>
        </div>

        <div class="grid gap-4 sm:grid-cols-3">
          <div class="sm:col-span-1">
            <label
              for="channel-label"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              备注名称 <span class="font-normal text-[var(--ph-text-muted)]">(选填)</span>
            </label>
            <input
              id="channel-label"
              v-model="channelForm.label"
              type="text"
              maxlength="50"
              placeholder="例如：研发群通知"
              class="ph-input mt-1.5 w-full rounded-xl px-3 py-2 text-sm placeholder:text-[var(--ph-text-muted)]"
            />
          </div>

          <div class="sm:col-span-2">
            <label
              for="channel-target"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              {{ selectedTypeMeta.targetLabel }} <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="channel-target"
              v-model="channelForm.target"
              :type="channelForm.channel_type === 'email' ? 'email' : 'url'"
              maxlength="512"
              required
              :placeholder="selectedTypeMeta.placeholder"
              class="ph-input mt-1.5 w-full rounded-xl px-3 py-2 text-sm placeholder:text-[var(--ph-text-muted)]"
            />
          </div>
        </div>

        <NotificationChannelPolicyForm
          v-model="createPolicy"
          id-prefix="create"
          :disabled="creatingChannel"
        />

        <div class="flex flex-wrap items-center justify-between gap-3">
          <p class="text-[11px] text-[var(--ph-text-muted)]">
            {{ selectedTypeMeta.hint }}
          </p>
          <button
            type="submit"
            :disabled="creatingChannel"
            class="shrink-0 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60"
          >
            {{ creatingChannel ? '添加中…' : '添加渠道' }}
          </button>
        </div>
      </form>
    </article>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import PersonalRssCard from '@/components/notifications/PersonalRssCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  createNotificationChannel,
  deleteNotificationChannel,
  testNotificationChannel,
  updateNotificationChannel,
} from '@/services/notifications';
import { useNotificationChannelsStore } from '@/stores/notificationChannels';
import type {
  CreatableNotificationChannelType,
  NotificationChannelItem,
} from '@/types/notifications';
import { CHANNEL_TYPE_META, CREATABLE_CHANNEL_TYPES } from '@/utils/notificationChannels';
import { EMAIL_PATTERN } from '@/utils/validation';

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
const confirmDeleteChannelId = ref<string | null>(null);
const deletingChannelId = ref<string | null>(null);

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

const selectedTypeMeta = computed(() => CHANNEL_TYPE_META[channelForm.channel_type]);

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

  creatingChannel.value = true;
  try {
    const created = await createNotificationChannel({
      channel_type: channelForm.channel_type,
      label: trimmedLabel || undefined,
      target: trimmedTarget,
      enabled: true,
    });
    notificationChannelsStore.upsertChannel(created);
    channelForm.label = '';
    channelForm.target = '';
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
            启用中的外部渠道将在雷达每 5 分钟自动匹配新事件及每日定时简报触发时同步发送提醒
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
        class="mt-4 rounded-xl bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
      >
        {{ channelsError }}
      </div>

      <div v-else class="mt-4 divide-y divide-[var(--ph-border)]">
        <div
          v-for="ch in deliveryChannels"
          :key="ch.channel_config_id"
          class="flex flex-wrap items-center justify-between gap-3 py-3.5 first:pt-0 last:pb-0"
        >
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
            </div>

            <p class="mt-1 truncate text-xs text-[var(--ph-text-muted)]">
              {{
                ch.channel_type === 'in_app'
                  ? '默认站内收件箱提醒（支持启停，不可删除）'
                  : ch.target_masked
              }}
            </p>
          </div>

          <div class="flex shrink-0 items-center gap-2">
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
                type="button"
                :disabled="testingChannelId === ch.channel_config_id"
                class="rounded-lg border border-[var(--ph-border-strong)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                @click="handleTestChannel(ch)"
              >
                {{ testingChannelId === ch.channel_config_id ? '发送中...' : '发送测试' }}
              </button>

              <template v-if="confirmDeleteChannelId === ch.channel_config_id">
                <button
                  type="button"
                  :disabled="deletingChannelId === ch.channel_config_id"
                  class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-xs font-medium text-white hover:opacity-90"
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
      </div>
    </article>

    <!-- Add External Channel Form -->
    <article class="ph-card rounded-xl p-5">
      <h2 class="text-base font-semibold text-[var(--ph-text)]">添加推送渠道</h2>
      <p class="mt-1 text-xs text-[var(--ph-text-secondary)]">
        支持飞书、钉钉、企微群机器人与个人电子邮箱，配置地址将加密保存并自动脱敏展示
      </p>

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
              :class="[
                'rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors',
                channelForm.channel_type === typeKey
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="
                channelForm.channel_type = typeKey;
                channelFormError = null;
              "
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
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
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
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>
        </div>

        <div class="flex flex-wrap items-center justify-between gap-3">
          <p class="text-[11px] text-[var(--ph-text-muted)]">
            {{ selectedTypeMeta.hint }}
          </p>
          <button
            type="submit"
            :disabled="creatingChannel"
            class="shrink-0 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
          >
            {{ creatingChannel ? '添加中...' : '添加渠道' }}
          </button>
        </div>
      </form>
    </article>
  </section>
</template>

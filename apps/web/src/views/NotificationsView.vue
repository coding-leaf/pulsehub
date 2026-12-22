<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { formatApiErrorMessage } from '@/services/api';
import { fetchChannels } from '@/services/events';
import {
  createNotificationChannel,
  deleteNotificationChannel,
  fetchNotificationChannels,
  fetchNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  retryNotificationDelivery,
  testNotificationChannel,
  updateNotificationChannel,
} from '@/services/notifications';
import { fetchRadars } from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import type { ChannelItem } from '@/types/events';
import type {
  CreatableNotificationChannelType,
  NotificationChannelItem,
  NotificationChannelType,
  NotificationItem,
} from '@/types/notifications';
import type { RadarItem } from '@/types/radars';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';
import { CHANNEL_TYPE_META, CREATABLE_CHANNEL_TYPES } from '@/utils/notificationChannels';

type ActiveTab = 'hits' | 'channels';
type ChannelScopeFilter = 'in_app' | 'external';

const PAGE_SIZE = 15;

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

function resolveTabFromQuery(rawTab: unknown): ActiveTab {
  const first = Array.isArray(rawTab) ? rawTab[0] : rawTab;
  return first === 'channels' ? 'channels' : 'hits';
}

const activeTab = ref<ActiveTab>(resolveTabFromQuery(route.query.tab));
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

// Tab 1: Hits
const notifications = ref<NotificationItem[]>([]);
const radars = ref<RadarItem[]>([]);
const channels = ref<ChannelItem[]>([]);
const selectedRadarId = ref('');
const channelScope = ref<ChannelScopeFilter>('in_app');
const unreadOnly = ref(false);
const page = ref(1);
const total = ref(0);
const hitsLoading = ref(true);
const hitsError = ref<string | null>(null);
const markingAll = ref(false);
const retryingDeliveryId = ref<string | null>(null);

// Tab 2: RSS & Delivery Channels
const deliveryChannels = ref<NotificationChannelItem[]>([]);
const channelsLoading = ref(activeTab.value === 'channels');
const channelsError = ref<string | null>(null);
const copiedRss = ref(false);
const confirmRotateRss = ref(false);
const rotatingRss = ref(false);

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

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

const resolvedRssUrl = computed(() => {
  const raw = authStore.rssUrl?.trim();
  if (!raw) return '';
  if (raw.startsWith('http://') || raw.startsWith('https://')) return raw;
  if (typeof window !== 'undefined' && raw.startsWith('/')) {
    return `${window.location.origin}${raw}`;
  }
  return raw;
});

const selectedTypeMeta = computed(() => CHANNEL_TYPE_META[channelForm.channel_type]);

function showFeedback(type: 'success' | 'error', text: string): void {
  feedback.value = { type, text };
}

function resolveDeliveryChannelLabel(channelType?: string): string {
  if (!channelType) return '外部渠道';
  if (channelType === 'webhook') return 'Webhook 机器人';
  const meta = CHANNEL_TYPE_META[channelType as NotificationChannelType];
  return meta?.label ?? channelType;
}

async function loadNotifications(): Promise<void> {
  hitsLoading.value = true;
  hitsError.value = null;
  try {
    const payload = await fetchNotifications({
      unread_only: channelScope.value === 'in_app' && unreadOnly.value ? true : undefined,
      radar_id: selectedRadarId.value || undefined,
      channel_scope: channelScope.value,
      status: channelScope.value === 'external' ? 'failed' : undefined,
      page: page.value,
      page_size: PAGE_SIZE,
    });
    notifications.value = payload.items;
    total.value = payload.total;
    authStore.setUnreadCount(payload.unread_count);
  } catch (err) {
    hitsError.value = formatApiErrorMessage(err, '加载命中消息失败，请稍后重试');
  } finally {
    hitsLoading.value = false;
  }
}

async function loadDeliveryChannels(): Promise<void> {
  channelsLoading.value = true;
  channelsError.value = null;
  try {
    deliveryChannels.value = await fetchNotificationChannels();
  } catch (err) {
    channelsError.value = formatApiErrorMessage(err, '加载推送渠道失败，请稍后重试');
  } finally {
    channelsLoading.value = false;
  }
}

function switchTab(tab: ActiveTab): void {
  activeTab.value = tab;
  const nextQuery = { ...route.query };
  if (tab === 'channels') {
    nextQuery.tab = 'channels';
  } else {
    delete nextQuery.tab;
  }
  void router.replace({ query: nextQuery });
  if (tab === 'channels' && deliveryChannels.value.length === 0 && !channelsLoading.value) {
    void loadDeliveryChannels();
  }
}

watch(
  () => route.query.tab,
  (rawTab) => {
    const nextTab = resolveTabFromQuery(rawTab);
    if (activeTab.value !== nextTab) {
      activeTab.value = nextTab;
    }
    if (nextTab === 'channels' && deliveryChannels.value.length === 0 && !channelsLoading.value) {
      void loadDeliveryChannels();
    }
  },
);

function handleFilterChange(): void {
  page.value = 1;
  void loadNotifications();
}

function switchChannelScope(scope: ChannelScopeFilter): void {
  if (channelScope.value === scope) return;
  channelScope.value = scope;
  page.value = 1;
  void loadNotifications();
}

async function handleRetryDelivery(item: NotificationItem): Promise<void> {
  if (retryingDeliveryId.value || (item.attempt_count ?? 0) >= 3) return;
  retryingDeliveryId.value = item.delivery_id;
  try {
    const updated = await retryNotificationDelivery(item.delivery_id);
    if (updated.status === 'sent') {
      showFeedback('success', `已重新发送至「${resolveDeliveryChannelLabel(item.channel_type)}」`);
    } else {
      showFeedback(
        'error',
        updated.error_message ? `重新发送失败：${updated.error_message}` : '重新发送失败，请检查渠道配置',
      );
    }
    await loadNotifications();
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '重新发送失败，请稍后重试'));
    await loadNotifications();
  } finally {
    retryingDeliveryId.value = null;
  }
}

function goToPage(nextPage: number): void {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) return;
  page.value = nextPage;
  void loadNotifications();
}

async function handleMarkRead(item: NotificationItem): Promise<void> {
  if (item.is_read) return;
  try {
    await markNotificationRead(item.delivery_id);
    item.is_read = true;
    authStore.setUnreadCount(authStore.unreadCount - 1);
    if (unreadOnly.value) {
      notifications.value = notifications.value.filter((entry) => entry.delivery_id !== item.delivery_id);
      total.value = Math.max(0, total.value - 1);
    }
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '标记已读失败'));
  }
}

async function handleOpenEvent(item: NotificationItem): Promise<void> {
  if (!item.is_read) {
    await handleMarkRead(item);
  }
  await router.push(`/events/${encodeURIComponent(item.event_id)}`);
}

async function handleMarkAllRead(): Promise<void> {
  if (markingAll.value || authStore.unreadCount === 0) return;
  markingAll.value = true;
  try {
    await markAllNotificationsRead();
    notifications.value = notifications.value.map((item) => ({ ...item, is_read: true }));
    authStore.setUnreadCount(0);
    if (unreadOnly.value) {
      notifications.value = [];
      total.value = 0;
    }
    showFeedback('success', '已将全部命中消息标为已读');
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '全部标为已读失败'));
  } finally {
    markingAll.value = false;
  }
}

async function handleCopyRss(): Promise<void> {
  const url = resolvedRssUrl.value;
  if (!url) return;
  try {
    await navigator.clipboard.writeText(url);
    copiedRss.value = true;
    window.setTimeout(() => {
      copiedRss.value = false;
    }, 2000);
  } catch {
    showFeedback('error', '无法访问剪贴板，请手动选中链接复制');
  }
}

async function handleRotateRss(): Promise<void> {
  if (rotatingRss.value) return;
  rotatingRss.value = true;
  try {
    await authStore.rotateRssToken();
    confirmRotateRss.value = false;
    showFeedback('success', '个人 RSS 订阅链接已重置，旧链接已立即失效');
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '重置 RSS 链接失败'));
  } finally {
    rotatingRss.value = false;
  }
}

async function handleToggleDeliveryChannel(channel: NotificationChannelItem): Promise<void> {
  if (togglingChannelId.value) return;
  togglingChannelId.value = channel.channel_config_id;
  try {
    const updated = await updateNotificationChannel(channel.channel_config_id, {
      enabled: !channel.enabled,
    });
    const idx = deliveryChannels.value.findIndex(
      (item) => item.channel_config_id === updated.channel_config_id,
    );
    if (idx >= 0) {
      deliveryChannels.value[idx] = updated;
    }
    showFeedback(
      'success',
      updated.enabled
        ? `已开启「${updated.label || CHANNEL_TYPE_META[updated.channel_type].label}」`
        : `已暂停「${updated.label || CHANNEL_TYPE_META[updated.channel_type].label}」`,
    );
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '更新渠道状态失败'));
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
      channel.verified = true;
      showFeedback('success', hasChineseMessage ? result.message : '测试消息已发送，请查收');
    } else {
      showFeedback('error', hasChineseMessage ? result.message : '测试消息未能成功投递，请检查目标配置');
    }
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '发送测试消息失败'));
  } finally {
    testingChannelId.value = null;
  }
}

async function handleDeleteChannel(channel: NotificationChannelItem): Promise<void> {
  if (deletingChannelId.value) return;
  deletingChannelId.value = channel.channel_config_id;
  try {
    await deleteNotificationChannel(channel.channel_config_id);
    deliveryChannels.value = deliveryChannels.value.filter(
      (item) => item.channel_config_id !== channel.channel_config_id,
    );
    confirmDeleteChannelId.value = null;
    showFeedback('success', `已移除渠道「${channel.label || CHANNEL_TYPE_META[channel.channel_type].label}」`);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '删除推送渠道失败'));
  } finally {
    deletingChannelId.value = null;
  }
}

function validateChannelTarget(type: CreatableNotificationChannelType, target: string): string | null {
  if (!target) {
    return type === 'email' ? '请填写接收邮箱地址' : '请填写群机器人推送地址';
  }
  if (type === 'email') {
    const emailRe = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
    return emailRe.test(target) ? null : '请输入格式正确的电子邮箱地址';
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
    deliveryChannels.value.push(created);
    channelForm.label = '';
    channelForm.target = '';
    showFeedback(
      'success',
      `已添加「${created.label || CHANNEL_TYPE_META[created.channel_type].label}」，建议点击“发送测试”确认连通`,
    );
  } catch (err) {
    channelFormError.value = formatApiErrorMessage(err, '添加推送渠道失败，请检查地址是否符合规范');
  } finally {
    creatingChannel.value = false;
  }
}

onMounted(() => {
  void loadNotifications();
  if (activeTab.value === 'channels') {
    void loadDeliveryChannels();
  }
  void fetchRadars()
    .then((list) => {
      radars.value = list;
    })
    .catch(() => {});
  void fetchChannels()
    .then((list) => {
      channels.value = list;
    })
    .catch(() => {});
});
</script>

<template>
  <div class="mx-auto max-w-[920px] space-y-6">
    <!-- Header -->
    <header class="flex flex-wrap items-end justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          消息中心
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          查看雷达命中提醒，管理个人专属 RSS 与外部推送渠道
        </p>
      </div>

      <!-- Dual Tabs -->
      <div
        role="tablist"
        aria-label="消息中心分类"
        class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'hits'"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'hits'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('hits')"
        >
          <span>雷达命中</span>
          <span
            v-if="authStore.unreadCount > 0"
            class="ph-tabular rounded-full bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]"
          >
            {{ authStore.unreadCount }}
          </span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'channels'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'channels'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('channels')"
        >
          推送与订阅
        </button>
      </div>
    </header>

    <!-- Feedback Toast -->
    <div
      v-if="feedback"
      role="status"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
        feedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span>{{ feedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="feedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Tab 1: Radar Hit Inbox -->
    <section v-if="activeTab === 'hits'" class="space-y-4">
      <!-- Filters Bar -->
      <div class="ph-card flex flex-wrap items-center justify-between gap-3 rounded-xl px-4 py-3">
        <div class="flex flex-wrap items-center gap-3">
          <div
            role="tablist"
            aria-label="消息类型筛选"
            class="inline-flex items-center rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-recessed)] p-0.5 text-xs"
          >
            <button
              type="button"
              role="tab"
              :aria-selected="channelScope === 'in_app'"
              :class="[
                'rounded-md px-2.5 py-1 transition-colors',
                channelScope === 'in_app'
                  ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                  : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="switchChannelScope('in_app')"
            >
              站内收件箱
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="channelScope === 'external'"
              :class="[
                'rounded-md px-2.5 py-1 transition-colors',
                channelScope === 'external'
                  ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                  : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="switchChannelScope('external')"
            >
              外部推送异常
            </button>
          </div>

          <label class="flex items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
            <span>按雷达筛选</span>
            <select
              v-model="selectedRadarId"
              class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-2.5 py-1 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              @change="handleFilterChange"
            >
              <option value="">全部雷达</option>
              <option v-for="r in radars" :key="r.radar_id" :value="r.radar_id">
                {{ r.name }}
              </option>
            </select>
          </label>

          <label
            v-if="channelScope === 'in_app'"
            class="flex cursor-pointer items-center gap-1.5 text-xs text-[var(--ph-text-secondary)]"
          >
            <input
              v-model="unreadOnly"
              type="checkbox"
              class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
              @change="handleFilterChange"
            />
            <span>仅看未读</span>
          </label>
        </div>

        <button
          v-if="channelScope === 'in_app'"
          type="button"
          :disabled="markingAll || authStore.unreadCount === 0"
          class="rounded-lg border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
          @click="handleMarkAllRead"
        >
          {{ markingAll ? '处理中...' : '全部标为已读' }}
        </button>
      </div>

      <!-- Loading -->
      <div v-if="hitsLoading" class="space-y-3" aria-busy="true">
        <div v-for="idx in 3" :key="idx" class="ph-card h-28 animate-pulse rounded-xl p-5">
          <div class="h-4 w-2/3 rounded bg-[var(--ph-surface-subtle)]" />
          <div class="mt-3 h-3 w-full rounded bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>

      <!-- Error -->
      <div v-else-if="hitsError" class="ph-card rounded-xl p-8 text-center">
        <p class="text-sm font-medium text-[var(--ph-text)]">{{ hitsError }}</p>
        <button
          type="button"
          class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          @click="loadNotifications"
        >
          重新加载
        </button>
      </div>

      <!-- Empty -->
      <div v-else-if="notifications.length === 0" class="ph-card rounded-2xl p-10 text-center">
        <h2 class="text-base font-semibold text-[var(--ph-text)]">
          {{
            channelScope === 'external'
              ? '暂无外部推送异常记录'
              : unreadOnly
                ? '暂无未读命中消息'
                : '暂无雷达命中记录'
          }}
        </h2>
        <p class="mx-auto mt-2 max-w-md text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          {{
            channelScope === 'external'
              ? '当前所有外部通知渠道推送正常，若飞书、钉钉、企微或邮箱出现投递失败，可在此一键重试。'
              : unreadOnly
                ? '所有已收到的雷达提醒均已处理完毕，可取消“仅看未读”查看历史记录。'
                : '当有新的多源事件符合你的雷达规则时，命中消息会第一时间展示在这里。'
          }}
        </p>
      </div>

      <!-- Message List -->
      <div v-else class="space-y-2.5">
        <article
          v-for="item in notifications"
          :key="item.delivery_id"
          :class="[
            'ph-card-interactive cursor-pointer rounded-xl p-4 sm:p-5',
            channelScope === 'in_app' && !item.is_read ? 'border-l-[3px] border-l-[var(--ph-accent)]' : '',
            channelScope === 'external' ? 'border-l-[3px] border-l-[var(--ph-danger)]' : '',
          ]"
          @click="handleOpenEvent(item)"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
            <div class="flex flex-wrap items-center gap-2">
              <span
                v-if="channelScope === 'in_app' && !item.is_read"
                class="inline-flex h-2 w-2 rounded-full bg-[var(--ph-accent)]"
                aria-label="未读"
              />
              <span class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-medium text-[var(--ph-accent)]">
                {{ item.radar_name }}
              </span>
              <span
                v-if="channelScope === 'external' || (item.channel_type && item.channel_type !== 'in_app')"
                class="rounded-md bg-[var(--ph-danger-soft)] px-2 py-0.5 font-medium text-[var(--ph-danger)]"
              >
                {{ resolveDeliveryChannelLabel(item.channel_type) }}
              </span>
              <span>{{ resolveChannelLabel(item.channel_key, channels) }}</span>
              <span class="ph-tabular">匹配度 {{ Math.round(item.match_score * 100) }}%</span>
              <span
                v-if="channelScope === 'external'"
                class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[var(--ph-text-secondary)]"
              >
                尝试 {{ item.attempt_count ?? 1 }} / 3
              </span>
            </div>
            <span class="ph-tabular">{{ formatDateTime(item.created_at) }}</span>
          </div>

          <h2
            :class="[
              'mt-2 text-[15px] leading-snug text-[var(--ph-text)]',
              channelScope === 'in_app' && !item.is_read ? 'font-semibold' : 'font-medium',
            ]"
          >
            <button
              type="button"
              class="text-left hover:text-[var(--ph-accent)] focus:outline-none focus-visible:underline"
              @click.stop="handleOpenEvent(item)"
            >
              {{ item.event_title }}
            </button>
          </h2>

          <p
            v-if="channelScope === 'external' && item.error_message"
            class="mt-2 rounded-lg border border-[var(--ph-danger)]/25 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
          >
            失败原因：{{ item.error_message }}
          </p>

          <p
            v-else-if="item.event_summary_lead"
            class="mt-1.5 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
          >
            {{ stripInlineCiteTags(item.event_summary_lead) }}
          </p>

          <div class="mt-3 flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap items-center gap-1.5">
              <span
                v-for="term in item.matched_terms"
                :key="term"
                class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] text-[var(--ph-text-secondary)]"
              >
                命中：{{ term }}
              </span>
            </div>

            <div class="flex items-center gap-3 text-xs">
              <button
                v-if="channelScope === 'external' && item.status === 'failed'"
                type="button"
                :disabled="retryingDeliveryId === item.delivery_id || (item.attempt_count ?? 0) >= 3"
                class="rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-2.5 py-1 font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
                @click.stop="handleRetryDelivery(item)"
              >
                {{
                  retryingDeliveryId === item.delivery_id
                    ? '重发中…'
                    : (item.attempt_count ?? 0) >= 3
                      ? '已达重试上限'
                      : '重新发送'
                }}
              </button>
              <button
                v-if="channelScope === 'in_app' && !item.is_read"
                type="button"
                class="font-medium text-[var(--ph-text-muted)] hover:text-[var(--ph-accent)]"
                @click.stop="handleMarkRead(item)"
              >
                标为已读
              </button>
              <button
                type="button"
                class="font-medium text-[var(--ph-accent)] hover:underline"
                @click.stop="handleOpenEvent(item)"
              >
                查看详情 →
              </button>
            </div>
          </div>
        </article>

        <!-- Pagination -->
        <div
          v-if="totalPages > 1"
          class="flex items-center justify-between pt-2 text-xs text-[var(--ph-text-secondary)]"
        >
          <span class="ph-tabular">第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条</span>
          <div class="flex items-center gap-2">
            <button
              type="button"
              :disabled="page <= 1"
              class="rounded-lg border border-[var(--ph-border)] px-3 py-1.5 hover:border-[var(--ph-border-strong)] disabled:opacity-45"
              @click="goToPage(page - 1)"
            >
              上一页
            </button>
            <button
              type="button"
              :disabled="page >= totalPages"
              class="rounded-lg border border-[var(--ph-border)] px-3 py-1.5 hover:border-[var(--ph-border-strong)] disabled:opacity-45"
              @click="goToPage(page + 1)"
            >
              下一页
            </button>
          </div>
        </div>
      </div>
    </section>

    <!-- Tab 2: Personal RSS & Delivery Channels -->
    <section v-else class="space-y-6">
      <!-- Personal RSS Card -->
      <article class="ph-card rounded-xl p-5">
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 class="text-base font-semibold text-[var(--ph-text)]">个人 RSS 订阅</h2>
            <p class="mt-1 text-xs text-[var(--ph-text-secondary)]">
              汇总你关注雷达的最新事件更新，可导入任意 RSS 阅读器订阅。
            </p>
          </div>
        </div>

        <div class="mt-4 flex flex-col gap-2 sm:flex-row sm:items-center">
          <input
            type="text"
            readonly
            :value="resolvedRssUrl || '正在加载订阅地址...'"
            aria-label="个人专属 RSS 订阅链接"
            class="flex-1 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-3.5 py-2 font-mono text-xs text-[var(--ph-text-secondary)] focus:outline-none"
          />

          <div class="flex shrink-0 items-center gap-2">
            <button
              type="button"
              :disabled="!resolvedRssUrl"
              class="rounded-xl bg-[var(--ph-accent)] px-3.5 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50 dark:text-[#0f1414]"
              @click="handleCopyRss"
            >
              {{ copiedRss ? '已复制' : '复制链接' }}
            </button>

            <template v-if="confirmRotateRss">
              <button
                type="button"
                :disabled="rotatingRss"
                class="rounded-xl bg-[var(--ph-danger)] px-3 py-2 text-xs font-medium text-white hover:opacity-90 disabled:opacity-50"
                @click="handleRotateRss"
              >
                {{ rotatingRss ? '重置中' : '确认重置' }}
              </button>
              <button
                type="button"
                class="rounded-xl border border-[var(--ph-border)] px-3 py-2 text-xs text-[var(--ph-text-secondary)]"
                @click="confirmRotateRss = false"
              >
                取消
              </button>
            </template>
            <button
              v-else
              type="button"
              class="rounded-xl border border-[var(--ph-border-strong)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
              @click="confirmRotateRss = true"
            >
              重置订阅链接
            </button>
          </div>
        </div>

        <p v-if="confirmRotateRss" class="mt-2 text-[11px] text-[var(--ph-warning)]">
          重置后原有订阅链接将立即失效，请在阅读器中同步更新为新地址。
        </p>
      </article>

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
          <div v-for="idx in 2" :key="idx" class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
        </div>

        <div v-else-if="channelsError" class="mt-4 rounded-xl bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]">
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
                <span class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]">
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
                {{ ch.channel_type === 'in_app' ? '默认站内收件箱提醒（支持启停，不可删除）' : ch.target_masked }}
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
                @click="channelForm.channel_type = typeKey; channelFormError = null"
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
            <ol class="mt-2 list-decimal space-y-1 pl-4 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
              <li v-for="(step, idx) in selectedTypeMeta.setupSteps" :key="idx">
                {{ step }}
              </li>
            </ol>
          </div>

          <div class="grid gap-4 sm:grid-cols-3">
            <div class="sm:col-span-1">
              <label for="channel-label" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="channel-target" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
  </div>
</template>

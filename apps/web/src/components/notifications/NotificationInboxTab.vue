<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import PaginationBar from '@/components/common/PaginationBar.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  fetchNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  retryNotificationDelivery,
} from '@/services/notifications';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useRadarsStore } from '@/stores/radars';
import type { NotificationChannelType, NotificationItem } from '@/types/notifications';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';
import { CHANNEL_TYPE_META } from '@/utils/notificationChannels';

type ChannelScopeFilter = 'in_app' | 'external';

const PAGE_SIZE = 15;

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
}>();

const router = useRouter();
const authStore = useAuthStore();
const channelsStore = useChannelsStore();
const radarsStore = useRadarsStore();

const notifications = ref<NotificationItem[]>([]);
const radars = computed(() => radarsStore.radars);
const selectedRadarId = ref('');
const channelScope = ref<ChannelScopeFilter>('in_app');
const unreadOnly = ref(false);
const page = ref(1);
const total = ref(0);
const hitsLoading = ref(true);
const hitsError = ref<string | null>(null);
const markingAll = ref(false);
const retryingDeliveryId = ref<string | null>(null);

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

const scopeTabs: PhTabItem[] = [
  { key: 'in_app', label: '站内收件箱' },
  { key: 'external', label: '外部推送异常' },
];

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
      emit('feedback', {
        type: 'success',
        text: `已重新发送至「${resolveDeliveryChannelLabel(item.channel_type)}」`,
      });
    } else {
      emit('feedback', {
        type: 'error',
        text: updated.error_message
          ? `重新发送失败：${updated.error_message}`
          : '重新发送失败，请检查渠道配置',
      });
    }
    await loadNotifications();
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: formatApiErrorMessage(err, '重新发送失败，请稍后重试'),
    });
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
      notifications.value = notifications.value.filter(
        (entry) => entry.delivery_id !== item.delivery_id,
      );
      total.value = Math.max(0, total.value - 1);
    }
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '标记已读失败') });
  }
}

function isReportNotification(item: NotificationItem): boolean {
  return item.alert_type === 'report_ready' || item.alert_type === 'report_failed';
}

async function handleOpenEvent(item: NotificationItem): Promise<void> {
  if (!item.is_read) {
    await handleMarkRead(item);
  }
  if (isReportNotification(item)) {
    await router.push(`/reports?reportId=${encodeURIComponent(item.event_id)}`);
    return;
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
    emit('feedback', { type: 'success', text: '已将全部命中消息标为已读' });
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '全部标为已读失败') });
  } finally {
    markingAll.value = false;
  }
}

onMounted(() => {
  void loadNotifications();
});
</script>

<template>
  <section class="space-y-4">
    <!-- Filters Bar -->
    <div class="ph-card flex flex-wrap items-center justify-between gap-3 rounded-xl px-4 py-3">
      <div class="flex flex-wrap items-center gap-3">
        <PhTabs
          :model-value="channelScope"
          :tabs="scopeTabs"
          ariaLabel="消息类型筛选"
          id-prefix="inbox-scope"
          size="sm"
          @update:model-value="(key) => switchChannelScope(key as ChannelScopeFilter)"
        />

        <label class="flex items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
          <span>按雷达筛选</span>
          <select
            v-model="selectedRadarId"
            class="ph-input rounded-lg px-2.5 py-1 text-xs"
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
        {{ markingAll ? '处理中…' : '全部标为已读' }}
      </button>
    </div>

    <!-- Loading -->
    <div
      :id="`inbox-scope-panel-${channelScope}`"
      role="tabpanel"
      :aria-labelledby="`inbox-scope-tab-${channelScope}`"
    >
      <div v-if="hitsLoading" class="space-y-3" aria-busy="true">
        <div v-for="idx in 3" :key="idx" class="ph-card h-28 animate-pulse rounded-xl p-5">
          <div class="h-4 w-2/3 rounded bg-[var(--ph-surface-subtle)]" />
          <div class="mt-3 h-3 w-full rounded bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>

      <!-- Error -->
      <PhStateCard v-else-if="hitsError" variant="error" :title="hitsError">
        <template #actions>
          <button
            type="button"
            class="ph-btn ph-btn-secondary"
            @click="loadNotifications"
          >
            重新加载
          </button>
        </template>
      </PhStateCard>

      <!-- Empty -->
      <PhStateCard
        v-else-if="notifications.length === 0"
        variant="empty"
        :title="
          channelScope === 'external'
            ? '暂无外部推送异常记录'
            : unreadOnly
              ? '暂无未读命中消息'
              : '暂无雷达命中记录'
        "
        :description="
          channelScope === 'external'
            ? '当前所有外部通知渠道推送正常，若飞书、钉钉、企微或邮箱出现投递失败，可在此一键重试。'
            : unreadOnly
              ? '所有已收到的雷达提醒均已处理完毕，可取消“仅看未读”查看历史记录。'
              : '当有新的多源事件符合你的雷达规则时，命中消息会第一时间展示在这里。'
        "
      />

      <!-- Message List -->
      <div v-else class="space-y-2.5">
      <article
        v-for="item in notifications"
        :key="item.delivery_id"
        :class="[
          'ph-card-interactive cursor-pointer rounded-xl p-4 sm:p-5',
          channelScope === 'in_app' && !item.is_read
            ? 'border-l-[3px] border-l-[var(--ph-accent)]'
            : '',
          channelScope === 'external' ? 'border-l-[3px] border-l-[var(--ph-danger)]' : '',
        ]"
        @click="handleOpenEvent(item)"
      >
        <div
          class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]"
        >
          <div class="flex flex-wrap items-center gap-2">
            <span
              v-if="channelScope === 'in_app' && !item.is_read"
              class="inline-flex h-2 w-2 rounded-full bg-[var(--ph-accent)]"
              aria-label="未读"
            />
            <span
              class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-medium text-[var(--ph-accent)]"
            >
              {{ item.radar_name }}
            </span>
            <span
              v-if="
                channelScope === 'external' || (item.channel_type && item.channel_type !== 'in_app')
              "
              class="rounded-md bg-[var(--ph-danger-soft)] px-2 py-0.5 font-medium text-[var(--ph-danger)]"
            >
              {{ resolveDeliveryChannelLabel(item.channel_type) }}
            </span>
            <span
              v-if="item.alert_type === 'report_ready'"
              class="rounded-md bg-[var(--ph-success-soft)] px-2 py-0.5 font-semibold text-[var(--ph-success)]"
            >
              研报就绪
            </span>
            <span
              v-else-if="item.alert_type === 'report_failed'"
              class="rounded-md bg-[var(--ph-danger-soft)] px-2 py-0.5 font-semibold text-[var(--ph-danger)]"
            >
              研报失败
            </span>
            <span
              v-else-if="item.alert_type === 'evolution_update'"
              :title="item.alert_reason || undefined"
              class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-semibold text-[var(--ph-accent)]"
            >
              进展更新
            </span>
            <span
              v-else-if="item.alert_type === 'heat_spike'"
              :title="item.alert_reason || undefined"
              class="rounded-md bg-[var(--ph-warning-soft)] px-2 py-0.5 font-semibold text-[var(--ph-warning)]"
            >
              热度异动
            </span>
            <span v-if="!isReportNotification(item)">
              {{ channelsStore.resolveLabel(item.channel_key) }}
            </span>
            <span v-if="!isReportNotification(item)" class="ph-tabular">
              匹配度 {{ Math.round(item.match_score * 100) }}%
            </span>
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
            class="ph-focus-safe text-left hover:text-[var(--ph-accent)] focus-visible:underline"
            @click.stop="handleOpenEvent(item)"
          >
            {{ item.event_title }}
          </button>
        </h2>

        <p
          v-if="item.alert_reason && channelScope === 'in_app'"
          class="mt-1.5 text-[11px] text-[var(--ph-accent)]"
        >
          {{ item.alert_reason }}
        </p>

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
              {{ isReportNotification(item) ? '查看研报 →' : '查看详情 →' }}
            </button>
          </div>
        </div>
      </article>

      <PaginationBar
        v-if="totalPages > 1"
        :page="page"
        :total-pages="totalPages"
        :total="total"
        :loading="hitsLoading"
        @change="goToPage"
      />
      </div>
    </div>
  </section>
</template>

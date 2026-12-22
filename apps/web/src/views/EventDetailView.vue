<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CitationTimeline from '@/components/event/CitationTimeline.vue';
import CitedText from '@/components/event/CitedText.vue';
import KeyMetricsGrid from '@/components/event/KeyMetricsGrid.vue';
import SourceMosaicList from '@/components/event/SourceMosaicList.vue';
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import type { SparklinePoint } from '@/components/trends/TrendSparklineChart.vue';

const TrendSparklineChart = defineAsyncComponent(
  () => import('@/components/trends/TrendSparklineChart.vue'),
);
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { blockAdminEvent } from '@/services/admin';
import {
  downloadEventMarkdown,
  fetchChannels,
  fetchEventDetail,
  requestEventSummary,
} from '@/services/events';
import { fetchRadars, trackRadarFromEvent } from '@/services/radars';
import { fetchEventTrend } from '@/services/trends';
import { useAuthStore } from '@/stores/auth';
import {
  ADMIN_BLOCK_REASON_OPTIONS,
  type AdminBlockReason,
  type AdminEventBlockPayload,
} from '@/types/admin';
import type {
  ChannelItem,
  EventDetail,
  EventTrendPoint,
  SummaryStatus,
} from '@/types/events';
import { formatDateTime, resolveChannelLabel, SUMMARY_STATUS_META } from '@/utils/format';

const POLL_INTERVAL_MS = 3000;
const MAX_UNCLAIMED_POLLS = 20;
const MAX_TOTAL_POLLS = 40;

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const eventId = computed(() => String(route.params.id ?? '').trim());

const channels = ref<ChannelItem[]>([]);
const detail = ref<EventDetail | null>(null);
const loading = ref<boolean>(true);
const notFound = ref<boolean>(false);
const errorMessage = ref<string | null>(null);
const actionError = ref<string | null>(null);

const isRequestingSummary = ref<boolean>(false);
const isExporting = ref<boolean>(false);
const isTracking = ref<boolean>(false);
const trackedRadarId = ref<string | null>(null);
const activeCiteId = ref<string | null>(null);
const coverFailed = ref<boolean>(false);
const trendPoints = ref<EventTrendPoint[]>([]);

// Admin-only emergency block state
const showBlockModal = ref<boolean>(false);
const blockReason = ref<AdminBlockReason>('manual_block');
const blockNote = ref<string>('');
const blockingEvent = ref<boolean>(false);
const blockModalError = ref<string | null>(null);
const blockedResult = ref<AdminEventBlockPayload | null>(null);

const hasValidCover = computed<boolean>(() => {
  const raw = detail.value?.cover_image_url?.trim();
  return Boolean(raw && /^https?:\/\//i.test(raw) && !coverFailed.value);
});

const trendSparklinePoints = computed<SparklinePoint[]>(() =>
  trendPoints.value.map((pt) => {
    const label = formatDateTime(pt.ts);
    return {
      label,
      value: Number(pt.heat_score.toFixed(1)),
      tooltipTitle: label,
      tooltipLines: [
        `热度指数：${pt.heat_score.toFixed(1)}`,
        `报道速率：${pt.article_velocity} 篇/时`,
        `媒体覆盖：${pt.source_diversity} 家`,
      ],
    };
  }),
);

let pollTimer: number | null = null;
let highlightTimer: number | null = null;
let blockRedirectTimer: number | null = null;
let awaitingClaim = false;
let unclaimedPolls = 0;
let totalPolls = 0;
let dispatchedFromStatus: EventDetail['summary_status'] | null = null;
let dispatchedUpdatedAt: string | null = null;

const channelLabel = computed(() =>
  detail.value ? resolveChannelLabel(detail.value.channel_key, channels.value) : '',
);

const statusMeta = computed(() =>
  detail.value ? SUMMARY_STATUS_META[detail.value.summary_status] : null,
);

const STATUS_PILL_STYLE: Record<SummaryStatus, string> = {
  ready: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  generating: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  pending: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
  failed: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
};

const summarizeButtonLabel = computed(() => {
  const status = detail.value?.summary_status;
  if (isRequestingSummary.value) return '正在提交生成请求...';
  if (status === 'generating') return '深度摘要生成中...';
  if (!authStore.isAuthenticated) return '登录后生成深度摘要';
  if (status === 'failed') return '重新生成摘要';
  return '生成深度摘要';
});

function stopPolling(): void {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
  awaitingClaim = false;
  unclaimedPolls = 0;
  totalPolls = 0;
  dispatchedFromStatus = null;
  dispatchedUpdatedAt = null;
}

function startPolling(targetEventId: string): void {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
  totalPolls = 0;
  pollTimer = window.setInterval(async () => {
    if (eventId.value !== targetEventId) {
      stopPolling();
      return;
    }
    totalPolls += 1;
    try {
      const latest = await fetchEventDetail(targetEventId);
      if (eventId.value !== targetEventId) return;

      if (latest.summary_status === 'ready') {
        detail.value = latest;
        stopPolling();
        return;
      }

      if (latest.summary_status === 'generating') {
        awaitingClaim = false;
        unclaimedPolls = 0;
        detail.value = latest;
        if (totalPolls >= MAX_TOTAL_POLLS) {
          actionError.value = '脉络仍在后台整理中，稍后刷新即可查看。';
          stopPolling();
        }
        return;
      }

      if (awaitingClaim) {
        const newlyFailed =
          latest.summary_status === 'failed' &&
          (dispatchedFromStatus !== 'failed' || latest.updated_at !== dispatchedUpdatedAt);
        if (newlyFailed) {
          detail.value = latest;
          stopPolling();
          return;
        }

        unclaimedPolls += 1;
        if (unclaimedPolls >= MAX_UNCLAIMED_POLLS || totalPolls >= MAX_TOTAL_POLLS) {
          detail.value = latest;
          actionError.value = '脉络仍在后台整理中，稍后刷新即可查看。';
          stopPolling();
          return;
        }

        detail.value = { ...latest, summary_status: 'generating' };
        return;
      }

      detail.value = latest;
      if (latest.summary_status === 'failed' || totalPolls >= MAX_TOTAL_POLLS) {
        if (totalPolls >= MAX_TOTAL_POLLS && latest.summary_status !== 'failed') {
          actionError.value = '脉络仍在后台整理中，稍后刷新即可查看。';
        }
        stopPolling();
      }
    } catch (err) {
      if (err instanceof ApiError && err.isNotFound) {
        stopPolling();
        notFound.value = true;
        detail.value = null;
        return;
      }
      if (totalPolls >= MAX_TOTAL_POLLS) {
        actionError.value = '脉络仍在后台整理中，稍后刷新即可查看。';
        stopPolling();
      }
    }
  }, POLL_INTERVAL_MS);
}

async function loadEventTrend(targetId: string): Promise<void> {
  try {
    const trend = await fetchEventTrend(targetId, 7);
    if (eventId.value !== targetId) return;
    trendPoints.value = trend.points;
  } catch {
    if (eventId.value === targetId) {
      trendPoints.value = [];
    }
  }
}

async function loadDetail(): Promise<void> {
  const targetId = eventId.value;
  if (!targetId) {
    loading.value = false;
    notFound.value = true;
    detail.value = null;
    trendPoints.value = [];
    return;
  }

  loading.value = true;
  notFound.value = false;
  errorMessage.value = null;
  actionError.value = null;
  coverFailed.value = false;
  trackedRadarId.value = null;
  trendPoints.value = [];
  showBlockModal.value = false;
  blockModalError.value = null;
  blockedResult.value = null;
  if (blockRedirectTimer !== null) {
    window.clearTimeout(blockRedirectTimer);
    blockRedirectTimer = null;
  }

  try {
    const data = await fetchEventDetail(targetId);
    if (eventId.value !== targetId) return;
    detail.value = data;
    void loadEventTrend(targetId);
    void syncTrackedRadarState(data);
    if (data.summary_status === 'generating') {
      startPolling(targetId);
    } else {
      stopPolling();
    }
  } catch (err) {
    if (eventId.value !== targetId) return;
    detail.value = null;
    stopPolling();
    if (err instanceof ApiError && err.isNotFound) {
      notFound.value = true;
    } else {
      errorMessage.value = formatApiErrorMessage(err, '加载事件详情失败，请稍后重试');
    }
  } finally {
    if (eventId.value === targetId) {
      loading.value = false;
    }
  }
}

async function handleSummarize(): Promise<void> {
  if (!detail.value || isRequestingSummary.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }
  const targetEventId = detail.value.event_id;
  const clusterId = detail.value.cluster_id;
  const prevStatus = detail.value.summary_status;
  const prevUpdatedAt = detail.value.updated_at;

  isRequestingSummary.value = true;
  actionError.value = null;

  try {
    const result = await requestEventSummary(clusterId);
    if (eventId.value !== targetEventId) return;

    if (result.summary_status === 'ready') {
      detail.value = await fetchEventDetail(targetEventId);
      stopPolling();
    } else {
      awaitingClaim = true;
      unclaimedPolls = 0;
      dispatchedFromStatus = prevStatus;
      dispatchedUpdatedAt = prevUpdatedAt;
      detail.value = {
        ...detail.value,
        summary_status: 'generating',
      };
      startPolling(targetEventId);
    }
  } catch (err) {
    if (err instanceof ApiError && err.isRateLimited) {
      actionError.value = '请求过于频繁，请稍后再试';
    } else {
      actionError.value = formatApiErrorMessage(err, '脉络生成请求未能提交，请稍后重试');
    }
  } finally {
    isRequestingSummary.value = false;
  }
}

async function syncTrackedRadarState(targetDetail: EventDetail): Promise<void> {
  if (!authStore.isAuthenticated) {
    trackedRadarId.value = null;
    return;
  }
  try {
    const radars = await fetchRadars();
    if (eventId.value !== targetDetail.event_id) return;
    const matched = radars.find(
      (r) =>
        r.origin_cluster_id === targetDetail.cluster_id ||
        r.origin_cluster_id === targetDetail.event_id,
    );
    trackedRadarId.value = matched?.radar_id ?? null;
  } catch {
    // Silent best-effort check; button still works on click.
  }
}

async function handleTrackEvent(): Promise<void> {
  if (!detail.value || isTracking.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }

  isTracking.value = true;
  actionError.value = null;
  try {
    const payload = await trackRadarFromEvent(detail.value.event_id);
    trackedRadarId.value = payload.radar.radar_id;
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '创建持续追踪雷达失败，请稍后重试');
  } finally {
    isTracking.value = false;
  }
}

async function handleExportMarkdown(): Promise<void> {
  if (!detail.value || isExporting.value) return;
  isExporting.value = true;
  actionError.value = null;

  try {
    await downloadEventMarkdown(detail.value.event_id, detail.value.title);
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '导出简报失败，请稍后重试');
  } finally {
    isExporting.value = false;
  }
}

function openAdminBlockModal(): void {
  if (!authStore.isAdmin || !detail.value) return;
  blockReason.value = 'manual_block';
  blockNote.value = '';
  blockModalError.value = null;
  showBlockModal.value = true;
}

function closeAdminBlockModal(): void {
  if (blockingEvent.value) return;
  showBlockModal.value = false;
  blockModalError.value = null;
}

async function handleConfirmAdminBlock(): Promise<void> {
  if (!authStore.isAdmin || !detail.value || blockingEvent.value) return;
  const trimmedNote = blockNote.value.trim();
  if (trimmedNote.length > 200) {
    blockModalError.value = '备注长度不能超过 200 个字符';
    return;
  }

  const targetId = detail.value.event_id;
  blockingEvent.value = true;
  blockModalError.value = null;
  try {
    const res = await blockAdminEvent(targetId, {
      reason: blockReason.value,
      note: trimmedNote || undefined,
    });
    showBlockModal.value = false;
    stopPolling();
    detail.value = null;
    blockedResult.value = res;
    blockRedirectTimer = window.setTimeout(() => {
      blockRedirectTimer = null;
      void router.replace('/');
    }, 2200);
  } catch (err) {
    blockModalError.value = formatApiErrorMessage(err, '执行应急下架失败，请稍后重试');
  } finally {
    blockingEvent.value = false;
  }
}

function handleModalKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && showBlockModal.value && !blockingEvent.value) {
    closeAdminBlockModal();
  }
}

function findCiteIdBySourceName(sourceName: string): string | null {
  const cites = detail.value?.citations ?? [];
  const normalized = sourceName.trim().toLowerCase();
  const matched = cites.find(
    (item) => item.source_name.trim().toLowerCase() === normalized,
  );
  return matched?.cite_id ?? null;
}

function isSourcePillActive(sourceName: string): boolean {
  if (!activeCiteId.value) return false;
  const cites = detail.value?.citations ?? [];
  const active = cites.find((item) => item.cite_id === activeCiteId.value);
  if (!active) return false;
  return active.source_name.trim().toLowerCase() === sourceName.trim().toLowerCase();
}

function handleSelectCite(citeId: string): void {
  activeCiteId.value = citeId;
  const targetEl = document.getElementById(`cite-${citeId}`);
  if (targetEl) {
    const prefersReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    targetEl.scrollIntoView({
      behavior: prefersReduced ? 'auto' : 'smooth',
      block: 'nearest',
    });
  }
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
  }
  highlightTimer = window.setTimeout(() => {
    if (activeCiteId.value === citeId) {
      activeCiteId.value = null;
    }
  }, 5500);
}

onMounted(async () => {
  window.addEventListener('keydown', handleModalKeydown);
  try {
    channels.value = await fetchChannels();
  } catch {
    // Fallback channel labels remain active.
  }
});

watch(
  eventId,
  () => {
    stopPolling();
    activeCiteId.value = null;
    void loadDetail();
  },
  { immediate: true },
);

onUnmounted(() => {
  window.removeEventListener('keydown', handleModalKeydown);
  stopPolling();
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
    highlightTimer = null;
  }
  if (blockRedirectTimer !== null) {
    window.clearTimeout(blockRedirectTimer);
    blockRedirectTimer = null;
  }
});
</script>

<template>
  <div class="mx-auto max-w-[1220px]">
    <!-- Loading Skeleton -->
    <div v-if="loading" class="grid gap-10 lg:grid-cols-12" aria-busy="true" aria-label="正在加载事件脉络详情">
      <div class="animate-pulse space-y-6 lg:col-span-8">
        <div class="h-4 w-28 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="h-9 w-5/6 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="flex gap-2">
          <div class="h-7 w-24 rounded-md bg-[var(--ph-surface-subtle)]" />
          <div class="h-7 w-24 rounded-md bg-[var(--ph-surface-subtle)]" />
        </div>
        <div class="h-24 border-l-2 border-[var(--ph-border)] pl-4">
          <div class="h-4 w-full rounded bg-[var(--ph-surface-subtle)]" />
          <div class="mt-2 h-4 w-4/5 rounded bg-[var(--ph-surface-subtle)]" />
        </div>
        <div class="grid gap-3 sm:grid-cols-3">
          <div class="h-24 rounded-lg bg-[var(--ph-surface-subtle)]" />
          <div class="h-24 rounded-lg bg-[var(--ph-surface-subtle)]" />
          <div class="h-24 rounded-lg bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>
      <div class="animate-pulse space-y-4 lg:col-span-4 lg:border-l lg:border-[var(--ph-border)] lg:pl-6">
        <div class="h-6 w-32 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="h-28 rounded-lg bg-[var(--ph-surface-subtle)]" />
        <div class="h-28 rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>
    </div>

    <!-- Admin Emergency Block Completed State -->
    <section
      v-else-if="blockedResult"
      role="status"
      aria-live="polite"
      class="mx-auto max-w-lg rounded-xl border border-[var(--ph-danger)]/35 bg-[var(--ph-surface)] p-10 text-center"
    >
      <p class="font-mono text-xs font-semibold tracking-widest text-[var(--ph-danger)] uppercase">
        BLOCKED
      </p>
      <h1 class="mt-2 text-lg font-semibold text-[var(--ph-text)]">
        事件已执行不可逆应急下架
      </h1>
      <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        事件 <code class="font-mono text-[var(--ph-text)]">{{ blockedResult.event_id }}</code>
        （原因：<code class="font-mono">{{ blockedResult.safety_reason }}</code>）已拦截关联原文
        {{ blockedResult.articles_blocked }} 篇，{{
          blockedResult.qdrant_sync_queued ? '已派发向量清理同步指令，' : ''
        }}正在返回热点广场…
      </p>
      <RouterLink
        to="/"
        class="mt-6 inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        ← 立即返回热点广场
      </RouterLink>
    </section>

    <!-- Clean 404 State -->
    <section
      v-else-if="notFound"
      class="mx-auto max-w-lg rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-10 text-center"
    >
      <p class="font-mono text-xs font-semibold tracking-widest text-[var(--ph-text-muted)] uppercase">404</p>
      <h1 class="mt-2 text-lg font-semibold text-[var(--ph-text)]">
        事件不存在或暂不可展示
      </h1>
      <p class="mt-1.5 text-sm leading-relaxed text-[var(--ph-text-secondary)]">
        该事件可能已下线或暂未公开，请返回热点广场浏览其他事件。
      </p>
      <RouterLink
        to="/"
        class="mt-6 inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        ← 返回热点广场
      </RouterLink>
    </section>

    <!-- Error State -->
    <section
      v-else-if="errorMessage"
      role="alert"
      class="mx-auto max-w-lg rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] p-8 text-center"
    >
      <p class="text-sm font-medium text-[var(--ph-danger)]">
        加载事件详情失败：{{ errorMessage }}
      </p>
      <div class="mt-4 flex items-center justify-center gap-3">
        <button
          type="button"
          class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-4 py-1.5 text-xs font-medium text-[var(--ph-text)] hover:border-[var(--ph-accent)]"
          @click="loadDetail()"
        >
          重试加载
        </button>
        <RouterLink
          to="/"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-4 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
        >
          返回热点广场
        </RouterLink>
      </div>
    </section>

    <!-- Two-Column Perplexity Editorial Research Canvas -->
    <div v-else-if="detail" class="grid gap-10 xl:grid-cols-12 xl:items-start">
      <!-- Left Reading Canvas (8 cols, open borderless editorial flow) -->
      <article class="min-w-0 space-y-8 xl:col-span-8">
        <!-- Top Action Bar & Editorial Headline -->
        <header class="space-y-4 border-b border-[var(--ph-border)] pb-6">
          <div class="flex flex-wrap items-center justify-between gap-3">
            <RouterLink
              to="/"
              class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-text)]"
            >
              <span aria-hidden="true">←</span>
              <span>返回热点广场</span>
            </RouterLink>

            <div class="flex flex-wrap items-center gap-2">
              <button
                v-if="detail.summary_status !== 'ready'"
                type="button"
                :disabled="isRequestingSummary || detail.summary_status === 'generating'"
                class="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#0f1414]"
                @click="handleSummarize()"
              >
                <span
                  v-if="isRequestingSummary || detail.summary_status === 'generating'"
                  class="h-1.5 w-1.5 animate-ping rounded-full bg-current"
                  aria-hidden="true"
                />
                <span>{{ summarizeButtonLabel }}</span>
              </button>

              <RouterLink
                v-if="trackedRadarId"
                :to="`/radars/${encodeURIComponent(trackedRadarId)}`"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-3.5 py-1.5 text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
              >
                <span>已追踪 · 进入追踪台</span>
                <span aria-hidden="true">→</span>
              </RouterLink>
              <button
                v-else
                type="button"
                :disabled="isTracking"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-3.5 py-1.5 text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-55"
                @click="handleTrackEvent()"
              >
                <svg class="h-3.5 w-3.5" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                  <circle cx="12" cy="12" r="9" />
                  <circle cx="12" cy="12" r="4" />
                  <path d="M12 12l4-4" />
                </svg>
                <span>{{ isTracking ? '加入中…' : '持续追踪' }}</span>
              </button>

              <button
                type="button"
                :disabled="isExporting"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-border-strong)] hover:bg-[var(--ph-surface-subtle)] disabled:cursor-not-allowed disabled:opacity-55"
                @click="handleExportMarkdown()"
              >
                <svg class="h-3.5 w-3.5 text-[var(--ph-text-muted)]" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
                  <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
                  <polyline points="7 10 12 15 17 10" />
                  <line x1="12" y1="15" x2="12" y2="3" />
                </svg>
                <span>{{ isExporting ? '正在导出…' : '导出简报 (.md)' }}</span>
              </button>

              <button
                v-if="authStore.isAdmin"
                type="button"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)]"
                @click="openAdminBlockModal()"
              >
                <span>应急下架</span>
              </button>
            </div>
          </div>

          <div class="flex flex-wrap items-center gap-2.5 pt-1">
            <span class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-xs font-semibold text-[var(--ph-accent)]">
              {{ channelLabel }}
            </span>
            <span
              v-if="statusMeta && detail.summary_status !== 'ready'"
              :class="['rounded-md px-2 py-0.5 text-xs font-medium', STATUS_PILL_STYLE[detail.summary_status]]"
            >
              {{ statusMeta.label }}
            </span>
            <time :datetime="detail.updated_at" class="ph-tabular font-mono text-xs text-[var(--ph-text-muted)]">
              更新于 {{ formatDateTime(detail.updated_at) }}
            </time>
          </div>

          <h1 class="text-2xl font-semibold leading-snug tracking-[-0.02em] text-[var(--ph-text)] sm:text-[30px]">
            {{ detail.title }}
          </h1>

          <!-- Perplexity-Style Horizontal Source Strip -->
          <div class="pt-1">
            <p class="ph-tabular mb-2 text-[11px] font-medium tracking-wide text-[var(--ph-text-muted)]">
              共整合 {{ detail.distinct_sources }} 家媒体 · {{ detail.article_count }} 篇报道
            </p>
            <div class="flex flex-wrap items-center gap-2">
              <template v-for="src in detail.source_names" :key="src">
                <button
                  v-if="findCiteIdBySourceName(src)"
                  type="button"
                  :title="`定位 ${src} 的参考报道`"
                  :class="[
                    'inline-flex items-center gap-2 rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors duration-150',
                    isSourcePillActive(src)
                      ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                      : 'border-transparent bg-[var(--ph-surface-subtle)] text-[var(--ph-text)] hover:border-[var(--ph-accent)]/50 hover:bg-[var(--ph-accent-soft)]/70',
                  ]"
                  @click="handleSelectCite(findCiteIdBySourceName(src)!)"
                >
                  <span
                    class="inline-flex h-4 w-4 items-center justify-center rounded bg-[var(--ph-surface)] font-mono text-[10px] font-semibold text-[var(--ph-accent)]"
                    aria-hidden="true"
                  >
                    {{ src.slice(0, 1) }}
                  </span>
                  <span>{{ src }}</span>
                </button>
                <span
                  v-else
                  class="inline-flex items-center gap-2 rounded-lg bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text)]"
                >
                  <span
                    class="inline-flex h-4 w-4 items-center justify-center rounded bg-[var(--ph-surface)] font-mono text-[10px] font-semibold text-[var(--ph-accent)]"
                    aria-hidden="true"
                  >
                    {{ src.slice(0, 1) }}
                  </span>
                  <span>{{ src }}</span>
                </span>
              </template>
            </div>
          </div>

          <p
            v-if="actionError"
            role="alert"
            class="rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2 text-xs text-[var(--ph-danger)]"
          >
            {{ actionError }}
          </p>
        </header>

        <!-- Safe Cover Hero Image (Auto-hides cleanly if missing or failed) -->
        <div
          v-if="hasValidCover"
          class="overflow-hidden rounded-xl border border-[var(--ph-border)]"
        >
          <SafeCoverImage
            :src="detail.cover_image_url"
            :alt="detail.title"
            aspect-class="aspect-[16/9] max-h-[320px] w-full"
            @failed="coverFailed = true"
          />
        </div>

        <!-- Borderless Objective Summary Lead -->
        <section aria-labelledby="summary-lead-heading" class="space-y-3">
          <h2 id="summary-lead-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
            核心摘要
          </h2>
          <div
            v-if="detail.summary_lead"
            class="max-w-[68ch] border-l-2 border-[var(--ph-accent)] pl-4 text-[15px] text-[var(--ph-text)]"
          >
            <CitedText
              :text="detail.summary_lead"
              :citations="detail.citations"
              :active-cite-id="activeCiteId"
              @select-cite="handleSelectCite"
            />
          </div>
          <p
            v-else-if="statusMeta"
            class="max-w-[68ch] text-sm leading-relaxed text-[var(--ph-text-secondary)]"
          >
            {{ statusMeta.hint }}
          </p>
        </section>

        <div class="border-t border-[var(--ph-border)] pt-7">
          <KeyMetricsGrid
            :metrics="detail.key_metrics"
            :citations="detail.citations"
            :active-cite-id="activeCiteId"
            @select-cite="handleSelectCite"
          />
        </div>

        <div class="border-t border-[var(--ph-border)] pt-7">
          <SourceMosaicList
            :items="detail.source_mosaic"
            :citations="detail.citations"
            :active-cite-id="activeCiteId"
            @select-cite="handleSelectCite"
          />
        </div>

        <div class="border-t border-[var(--ph-border)] pt-7">
          <CitationTimeline
            :nodes="detail.timeline"
            :citations="detail.citations"
            :active-cite-id="activeCiteId"
            @select-cite="handleSelectCite"
          />
        </div>

        <div class="border-t border-[var(--ph-border)] pt-7">
          <QaAskPanel
            scope-type="event"
            :scope-id="detail.event_id"
            title="AI 问答"
            placeholder="针对本事件提问，例如时间节点、关键数据或各方表态…"
            :starter-questions="[
              '核心时间节点与关键数据有哪些？',
              '不同媒体的报道侧重点有什么区别？',
              '目前有哪些已披露的后续安排？',
            ]"
          />
        </div>
      </article>

      <!-- Right Sticky Citations Rail (4 cols on xl, borderless open rail) -->
      <aside class="min-w-0 xl:sticky xl:top-20 xl:col-span-4">
        <div class="ph-scroll border-t border-[var(--ph-border)] pt-6 xl:max-h-[calc(100dvh-6.5rem)] xl:overflow-y-auto xl:border-t-0 xl:border-l xl:border-[var(--ph-border)] xl:pt-0 xl:pl-6">
          <CitationSourceList
            :citations="detail.citations"
            :active-cite-id="activeCiteId"
            :current-event-id="detail.event_id"
          />

          <section
            v-if="trendSparklinePoints.length >= 2"
            aria-labelledby="event-trend-heading"
            class="mt-6 border-t border-[var(--ph-border)] pt-6"
          >
            <div class="mb-2 flex items-center justify-between gap-2">
              <h2
                id="event-trend-heading"
                class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
              >
                热度演变
              </h2>
              <span class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                近 7 天
              </span>
            </div>
            <TrendSparklineChart
              :points="trendSparklinePoints"
              :height="148"
              value-label="热度指数"
              aria-label="事件热度演变曲线"
            />
          </section>
        </div>
      </aside>
    </div>

    <!-- Admin-only Irreversible Emergency Block Modal -->
    <div
      v-if="authStore.isAdmin && showBlockModal && detail"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="event-detail-block-title"
      @click.self="closeAdminBlockModal"
    >
      <div class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl">
        <div class="flex items-start justify-between gap-3">
          <div>
            <h2 id="event-detail-block-title" class="text-base font-semibold text-[var(--ph-text)]">
              确认应急下架当前事件
            </h2>
            <p class="mt-0.5 font-mono text-xs text-[var(--ph-text-muted)]">
              {{ detail.event_id }}
            </p>
          </div>
          <button
            type="button"
            :disabled="blockingEvent"
            class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="closeAdminBlockModal"
          >
            关闭
          </button>
        </div>

        <div
          role="alert"
          class="mt-3 rounded-xl border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs leading-relaxed text-[var(--ph-danger)]"
        >
          <strong>高风险不可逆操作：</strong>执行后该事件、关联原文及向量索引将永久标记为
          <code class="font-mono font-semibold">blocked</code>
          并立即从公开广场下线，无法撤销恢复。
        </div>

        <form class="mt-4 space-y-3.5" @submit.prevent="handleConfirmAdminBlock">
          <div>
            <label for="event-detail-block-reason" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              下架原因 <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <select
              id="event-detail-block-reason"
              v-model="blockReason"
              :disabled="blockingEvent"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
            >
              <option
                v-for="opt in ADMIN_BLOCK_REASON_OPTIONS"
                :key="opt.value"
                :value="opt.value"
              >
                {{ opt.label }}
              </option>
            </select>
          </div>

          <div>
            <div class="flex items-center justify-between gap-2">
              <label for="event-detail-block-note" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                补充备注 <span class="font-normal text-[var(--ph-text-muted)]">（选填，勿填写原文标题）</span>
              </label>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ blockNote.length }} / 200
              </span>
            </div>
            <textarea
              id="event-detail-block-note"
              v-model="blockNote"
              rows="2"
              maxlength="200"
              :disabled="blockingEvent"
              placeholder="例如：详情页巡检人工应急下架（最多 200 字）"
              class="mt-1.5 w-full resize-none rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <p
            v-if="blockModalError"
            role="alert"
            class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
          >
            {{ blockModalError }}
          </p>

          <div class="flex items-center justify-end gap-2 pt-1">
            <button
              type="button"
              :disabled="blockingEvent"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
              @click="closeAdminBlockModal"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="blockingEvent"
              class="rounded-xl bg-[var(--ph-danger)] px-4 py-2 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-55"
            >
              {{ blockingEvent ? '正在执行下架...' : '确认不可逆下架' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>

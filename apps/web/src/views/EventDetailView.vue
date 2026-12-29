<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import RelatedEventsCard from '@/components/RelatedEventsCard.vue';
import AdminEventBlockModal from '@/components/admin/AdminEventBlockModal.vue';
import LibraryEditModal from '@/components/library/LibraryEditModal.vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CitationTimeline from '@/components/event/CitationTimeline.vue';
import CitedText from '@/components/event/CitedText.vue';
import KeyMetricsGrid from '@/components/event/KeyMetricsGrid.vue';
import SourceMosaicList from '@/components/event/SourceMosaicList.vue';
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import type { SparklinePoint } from '@/components/trends/TrendSparklineChart.vue';
import { useCitationHighlight } from '@/composables/useCitationHighlight';
import { useEventSummaryPolling } from '@/composables/useEventSummaryPolling';

const TrendSparklineChart = defineAsyncComponent(
  () => import('@/components/trends/TrendSparklineChart.vue'),
);
import { ApiError, formatApiErrorMessage } from '@/services/api';
import {
  downloadEventMarkdown,
  fetchEventDetail,
  fetchRelatedEvents,
  requestEventSummary,
} from '@/services/events';
import { fetchEventTrend } from '@/services/trends';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useLibraryStore } from '@/stores/library';
import { useRadarsStore } from '@/stores/radars';
import type { AdminEventBlockPayload } from '@/types/admin';
import type {
  EventDetail,
  EventTrendPoint,
  RelatedEventItem,
  SummaryStatus,
} from '@/types/events';
import type { SavedEventItem } from '@/types/library';
import { formatDateTime, SUMMARY_STATUS_META } from '@/utils/format';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const channelsStore = useChannelsStore();
const libraryStore = useLibraryStore();
const radarsStore = useRadarsStore();
const eventId = computed(() => String(route.params.id ?? '').trim());

const detail = ref<EventDetail | null>(null);
const loading = ref<boolean>(true);
const notFound = ref<boolean>(false);
const errorMessage = ref<string | null>(null);
const actionError = ref<string | null>(null);

const isRequestingSummary = ref<boolean>(false);
const isExporting = ref<boolean>(false);
const isTracking = ref<boolean>(false);
const isBookmarking = ref<boolean>(false);
const isPreparingReport = ref<boolean>(false);
const showLibraryModal = ref<boolean>(false);
const relatedEvents = ref<RelatedEventItem[]>([]);
const relatedLoading = ref<boolean>(false);
const isSaved = computed<boolean>(() =>
  authStore.isAuthenticated && detail.value ? libraryStore.isSaved(detail.value.event_id) : false,
);
const savedItem = computed<SavedEventItem | null>(() =>
  detail.value ? (libraryStore.itemsByEventId[detail.value.event_id] ?? null) : null,
);
const trackedRadarId = computed<string | null>(() => {
  if (!authStore.isAuthenticated || !detail.value) return null;
  return radarsStore.resolveTrackedRadarId(detail.value.event_id, detail.value.cluster_id);
});
const coverFailed = ref<boolean>(false);
const trendPoints = ref<EventTrendPoint[]>([]);

const {
  activeCiteId,
  selectCite: handleSelectCite,
  clearHighlight: clearCiteHighlight,
} = useCitationHighlight({ idPrefix: 'cite' });

const { startPolling, stopPolling } = useEventSummaryPolling({
  eventId,
  detail,
  notFound,
  actionError,
});

// Admin-only emergency block state
const showBlockModal = ref<boolean>(false);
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

let blockRedirectTimer: number | null = null;

const channelLabel = computed(() =>
  detail.value ? channelsStore.resolveLabel(detail.value.channel_key) : '',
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
  if (isRequestingSummary.value) return '正在提交生成请求…';
  if (status === 'generating') return '深度摘要生成中…';
  if (!authStore.isAuthenticated) return '登录后生成深度摘要';
  if (status === 'failed') return '重新生成摘要';
  return '生成深度摘要';
});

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

async function loadRelatedEvents(targetId: string): Promise<void> {
  relatedLoading.value = true;
  try {
    const res = await fetchRelatedEvents(targetId, 6);
    if (eventId.value !== targetId) return;
    relatedEvents.value = res.items;
  } catch {
    if (eventId.value === targetId) {
      relatedEvents.value = [];
    }
  } finally {
    if (eventId.value === targetId) {
      relatedLoading.value = false;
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
  trendPoints.value = [];
  showBlockModal.value = false;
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
    void loadRelatedEvents(targetId);
    if (authStore.isAuthenticated) {
      void radarsStore.ensureLoaded();
      void libraryStore.syncStatus([data.event_id]);
    }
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
      detail.value = {
        ...detail.value,
        summary_status: 'generating',
      };
      startPolling(targetEventId, {
        fromStatus: prevStatus,
        updatedAt: prevUpdatedAt,
      });
    }
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '脉络生成请求未能提交，请稍后重试', {
      rateLimited: '请求过于频繁，请稍后再试',
    });
  } finally {
    isRequestingSummary.value = false;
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
    await radarsStore.trackFromEvent(detail.value.event_id, detail.value.cluster_id);
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '创建持续追踪雷达失败，请稍后重试');
  } finally {
    isTracking.value = false;
  }
}

async function handleToggleBookmark(): Promise<void> {
  if (!detail.value || isBookmarking.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }
  isBookmarking.value = true;
  actionError.value = null;
  try {
    await libraryStore.toggleSave(detail.value.event_id);
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '更新收藏状态失败，请稍后重试');
  } finally {
    isBookmarking.value = false;
  }
}

function openQuickNoteModal(): void {
  if (!detail.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }
  showLibraryModal.value = true;
}

function handleLibrarySaved(item: SavedEventItem): void {
  libraryStore.markSaved(item);
  showLibraryModal.value = false;
}

async function handleCreateReport(): Promise<void> {
  if (!detail.value || isPreparingReport.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }

  isPreparingReport.value = true;
  actionError.value = null;
  try {
    const targetEventId = detail.value.event_id;
    if (!isSaved.value) {
      const res = await libraryStore.toggleSave(targetEventId);
      if (!res.saved) {
        actionError.value = '事件尚未收入情报库，无法生成研报，请重试';
        return;
      }
    }
    await router.push({
      path: '/reports',
      query: { create: '1', eventIds: targetEventId },
    });
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '将事件收入情报库失败，无法打开研报生成');
  } finally {
    isPreparingReport.value = false;
  }
}

async function handleCreateReportWithRelated(): Promise<void> {
  if (!detail.value || isPreparingReport.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }

  const primaryEventId = detail.value.event_id;
  const candidateIds: string[] = [primaryEventId];
  for (const rel of relatedEvents.value.slice(0, 4)) {
    if (!candidateIds.includes(rel.event_id)) {
      candidateIds.push(rel.event_id);
    }
    if (candidateIds.length >= 5) break;
  }

  isPreparingReport.value = true;
  actionError.value = null;
  try {
    if (!libraryStore.isSaved(primaryEventId)) {
      await libraryStore.save({ event_id: primaryEventId });
    }
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '将事件收入情报库失败，无法打开研报生成');
    isPreparingReport.value = false;
    return;
  }

  try {
    const savedIds: string[] = [primaryEventId];
    const relatedIds = candidateIds.slice(1);
    const unsavedRelatedIds = relatedIds.filter((id) => !libraryStore.isSaved(id));
    const alreadySavedRelatedIds = relatedIds.filter((id) => libraryStore.isSaved(id));
    savedIds.push(...alreadySavedRelatedIds);

    if (unsavedRelatedIds.length > 0) {
      const results = await Promise.allSettled(
        unsavedRelatedIds.map((id) => libraryStore.save({ event_id: id })),
      );
      let failedCount = 0;
      for (let i = 0; i < results.length; i += 1) {
        if (results[i]?.status === 'fulfilled') {
          savedIds.push(unsavedRelatedIds[i]!);
        } else {
          failedCount += 1;
        }
      }
      if (failedCount > 0) {
        actionError.value = `有 ${failedCount} 条相关事件暂未收入情报库，已携带其余 ${savedIds.length} 条进入研报创建`;
      }
    }

    await router.push({
      path: '/reports',
      query: { create: '1', eventIds: savedIds.join(',') },
    });
  } finally {
    isPreparingReport.value = false;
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
  showBlockModal.value = true;
}

function handleAdminBlocked(res: AdminEventBlockPayload): void {
  showBlockModal.value = false;
  stopPolling();
  detail.value = null;
  blockedResult.value = res;
  blockRedirectTimer = window.setTimeout(() => {
    blockRedirectTimer = null;
    void router.replace('/');
  }, 2200);
}

function findCiteIdBySourceName(sourceName: string): string | null {
  const cites = detail.value?.citations ?? [];
  const normalized = sourceName.trim().toLowerCase();
  const matched = cites.find((item) => item.source_name.trim().toLowerCase() === normalized);
  return matched?.cite_id ?? null;
}

function isSourcePillActive(sourceName: string): boolean {
  if (!activeCiteId.value) return false;
  const cites = detail.value?.citations ?? [];
  const active = cites.find((item) => item.cite_id === activeCiteId.value);
  if (!active) return false;
  return active.source_name.trim().toLowerCase() === sourceName.trim().toLowerCase();
}

onMounted(() => {
  void channelsStore.ensureLoaded();
});

watch(
  eventId,
  () => {
    stopPolling();
    clearCiteHighlight();
    void loadDetail();
  },
  { immediate: true },
);

onUnmounted(() => {
  if (blockRedirectTimer !== null) {
    window.clearTimeout(blockRedirectTimer);
    blockRedirectTimer = null;
  }
});
</script>

<template>
  <div>
    <!-- Loading Skeleton -->
    <div
      v-if="loading"
      class="grid gap-10 xl:grid-cols-12"
      aria-busy="true"
      aria-label="正在加载事件脉络详情"
    >
      <div class="animate-pulse space-y-6 xl:col-span-8">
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
      <div
        class="animate-pulse space-y-4 xl:col-span-4 xl:border-l xl:border-[var(--ph-border)] xl:pl-6"
      >
        <div class="h-6 w-32 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="h-28 rounded-lg bg-[var(--ph-surface-subtle)]" />
        <div class="h-28 rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>
    </div>

    <!-- Admin Emergency Block Completed State -->
    <PhStateCard
      v-else-if="blockedResult"
      variant="blocked"
      code="BLOCKED"
      title="事件已执行不可逆应急下架"
      class="mx-auto max-w-lg"
    >
      <p role="status" aria-live="polite" class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        事件
        <code class="font-mono text-[var(--ph-text)]">{{ blockedResult.event_id }}</code>
        （原因：<code class="font-mono">{{ blockedResult.safety_reason }}</code
        >）已拦截关联原文 {{ blockedResult.articles_blocked }} 篇，{{
          blockedResult.qdrant_sync_queued ? '已派发向量清理同步指令，' : ''
        }}正在返回热点广场…
      </p>
      <template #actions>
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
        >
          ← 立即返回热点广场
        </RouterLink>
      </template>
    </PhStateCard>

    <!-- Clean 404 State -->
    <PhStateCard
      v-else-if="notFound"
      variant="empty"
      code="404"
      title="事件不存在或暂不可展示"
      description="该事件可能已下线或暂未公开，请返回热点广场浏览其他事件。"
      class="mx-auto max-w-lg"
    >
      <template #actions>
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
        >
          ← 返回热点广场
        </RouterLink>
      </template>
    </PhStateCard>

    <!-- Error State -->
    <PhStateCard
      v-else-if="errorMessage"
      variant="error"
      :title="errorMessage"
      compact
      class="mx-auto max-w-lg"
    >
      <template #actions>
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
      </template>
    </PhStateCard>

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
                class="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60"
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
                <svg
                  class="h-3.5 w-3.5"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="2"
                  aria-hidden="true"
                >
                  <circle cx="12" cy="12" r="9" />
                  <circle cx="12" cy="12" r="4" />
                  <path d="M12 12l4-4" />
                </svg>
                <span>{{ isTracking ? '加入中…' : '持续追踪' }}</span>
              </button>

              <button
                type="button"
                :disabled="isBookmarking"
                :aria-pressed="isSaved"
                :class="[
                  'inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors disabled:opacity-55',
                  isSaved
                    ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
                ]"
                @click="handleToggleBookmark()"
              >
                <span>{{ isSaved ? '已收藏' : '收藏' }}</span>
              </button>

              <button
                v-if="authStore.isAuthenticated"
                type="button"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                @click="openQuickNoteModal()"
              >
                <span>{{ isSaved ? '备注' : '收藏并备注' }}</span>
              </button>

              <button
                type="button"
                data-testid="event-create-report-btn"
                :disabled="isPreparingReport || isBookmarking"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-3 py-1.5 text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-55"
                @click="handleCreateReport()"
              >
                <span>{{ isPreparingReport ? '准备研报…' : '生成研报' }}</span>
              </button>

              <button
                type="button"
                :disabled="isExporting"
                class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-border-strong)] hover:bg-[var(--ph-surface-subtle)] disabled:cursor-not-allowed disabled:opacity-55"
                @click="handleExportMarkdown()"
              >
                <svg
                  class="h-3.5 w-3.5 text-[var(--ph-text-muted)]"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  aria-hidden="true"
                >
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
            <span
              class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-xs font-semibold text-[var(--ph-accent)]"
            >
              {{ channelLabel }}
            </span>
            <span
              v-if="statusMeta && detail.summary_status !== 'ready'"
              :class="[
                'rounded-md px-2 py-0.5 text-xs font-medium',
                STATUS_PILL_STYLE[detail.summary_status],
              ]"
            >
              {{ statusMeta.label }}
            </span>
            <time
              :datetime="detail.updated_at"
              class="ph-tabular font-mono text-xs text-[var(--ph-text-muted)]"
            >
              更新于 {{ formatDateTime(detail.updated_at) }}
            </time>
          </div>

          <h1
            class="text-2xl font-semibold leading-snug tracking-[-0.02em] text-[var(--ph-text)] sm:text-[30px]"
          >
            {{ detail.title }}
          </h1>

          <!-- Perplexity-Style Horizontal Source Strip -->
          <div class="pt-1">
            <p
              class="ph-tabular mb-2 text-[11px] font-medium tracking-wide text-[var(--ph-text-muted)]"
            >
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
          <h2
            id="summary-lead-heading"
            class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
          >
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
      <aside class="min-w-0 xl:sticky xl:top-6 xl:col-span-4">
        <div
          class="ph-scroll border-t border-[var(--ph-border)] pt-6 xl:max-h-[calc(100dvh-3rem)] xl:overflow-y-auto xl:border-t-0 xl:border-l xl:border-[var(--ph-border)] xl:pt-0 xl:pl-6"
        >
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

          <div class="mt-6 border-t border-[var(--ph-border)] pt-6">
            <RelatedEventsCard
              :items="relatedEvents"
              :loading="relatedLoading"
              show-report-action
              @create-report-with-related="handleCreateReportWithRelated"
            />
          </div>
        </div>
      </aside>
    </div>

    <LibraryEditModal
      v-if="detail"
      :open="showLibraryModal"
      :event-id="detail.event_id"
      :event-title="detail.title"
      :item="savedItem"
      id-prefix="event-detail-library"
      @close="showLibraryModal = false"
      @saved="handleLibrarySaved"
    />

    <AdminEventBlockModal
      v-if="authStore.isAdmin && detail"
      :open="showBlockModal"
      :event-id="detail.event_id"
      :event-title="detail.title"
      title-text="确认应急下架当前事件"
      note-placeholder="例如：详情页巡检人工应急下架（最多 200 字）"
      id-prefix="event-detail-block"
      @close="showBlockModal = false"
      @blocked="handleAdminBlocked"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CitationTimeline from '@/components/event/CitationTimeline.vue';
import KeyMetricsGrid from '@/components/event/KeyMetricsGrid.vue';
import SourceMosaicList from '@/components/event/SourceMosaicList.vue';
import { ApiError } from '@/services/api';
import {
  downloadEventMarkdown,
  fetchChannels,
  fetchEventDetail,
  requestEventSummary,
} from '@/services/events';
import type { ChannelItem, EventDetail } from '@/types/events';
import { formatDateTime, resolveChannelLabel, SUMMARY_STATUS_META } from '@/utils/format';

const POLL_INTERVAL_MS = 3000;
const MAX_UNCLAIMED_POLLS = 20;
const MAX_TOTAL_POLLS = 40;

const route = useRoute();
const eventId = computed(() => String(route.params.id ?? '').trim());

const channels = ref<ChannelItem[]>([]);
const detail = ref<EventDetail | null>(null);
const loading = ref<boolean>(true);
const notFound = ref<boolean>(false);
const errorMessage = ref<string | null>(null);
const actionError = ref<string | null>(null);

const isRequestingSummary = ref<boolean>(false);
const isExporting = ref<boolean>(false);
const activeCiteId = ref<string | null>(null);

let pollTimer: number | null = null;
let highlightTimer: number | null = null;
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

const summarizeButtonLabel = computed(() => {
  const status = detail.value?.summary_status;
  if (isRequestingSummary.value) return '正在派发综述任务...';
  if (status === 'generating') return '多源综述生成中...';
  if (status === 'failed') return '重试多源综述';
  return '生成多源综述';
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
          actionError.value = '多源综述生成耗时较长，请稍后刷新页面或重试。';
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
          actionError.value = '综述任务等待超时，请确认 Worker 服务运行后重试。';
          stopPolling();
          return;
        }

        // Preserve optimistic 'generating' UI until worker-py claims the queued job.
        detail.value = { ...latest, summary_status: 'generating' };
        return;
      }

      detail.value = latest;
      if (latest.summary_status === 'failed' || totalPolls >= MAX_TOTAL_POLLS) {
        if (totalPolls >= MAX_TOTAL_POLLS && latest.summary_status !== 'failed') {
          actionError.value = '综述任务等待超时，请稍后刷新重试。';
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
        actionError.value = '轮询综述状态超时，请稍后刷新重试。';
        stopPolling();
      }
    }
  }, POLL_INTERVAL_MS);
}

async function loadDetail(): Promise<void> {
  const targetId = eventId.value;
  if (!targetId) {
    loading.value = false;
    notFound.value = true;
    detail.value = null;
    return;
  }

  loading.value = true;
  notFound.value = false;
  errorMessage.value = null;
  actionError.value = null;

  try {
    const data = await fetchEventDetail(targetId);
    if (eventId.value !== targetId) return;
    detail.value = data;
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
      errorMessage.value = err instanceof Error ? err.message : '加载事件详情失败';
    }
  } finally {
    if (eventId.value === targetId) {
      loading.value = false;
    }
  }
}

async function handleSummarize(): Promise<void> {
  if (!detail.value || isRequestingSummary.value) return;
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
    actionError.value = err instanceof Error ? err.message : '派发多源综述任务失败';
  } finally {
    isRequestingSummary.value = false;
  }
}

async function handleExportMarkdown(): Promise<void> {
  if (!detail.value || isExporting.value) return;
  isExporting.value = true;
  actionError.value = null;

  try {
    await downloadEventMarkdown(detail.value.event_id, detail.value.title);
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '导出 Markdown 简报失败';
  } finally {
    isExporting.value = false;
  }
}

function handleSelectCite(citeId: string): void {
  activeCiteId.value = citeId;
  const targetEl = document.getElementById(`cite-${citeId}`);
  if (targetEl) {
    targetEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
  }
  highlightTimer = window.setTimeout(() => {
    if (activeCiteId.value === citeId) {
      activeCiteId.value = null;
    }
  }, 5000);
}

onMounted(async () => {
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
  stopPolling();
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
    highlightTimer = null;
  }
});
</script>

<template>
  <div class="space-y-6">
    <!-- Loading Skeleton -->
    <div v-if="loading" class="space-y-4 animate-pulse" aria-busy="true" aria-label="正在加载事件脉络详情">
      <div class="rounded-xl border border-slate-200 bg-white p-6 dark:border-slate-800 dark:bg-slate-900">
        <div class="h-4 w-28 rounded bg-slate-200 dark:bg-slate-800" />
        <div class="mt-4 h-7 w-3/4 rounded bg-slate-200 dark:bg-slate-800" />
        <div class="mt-3 flex gap-2">
          <div class="h-5 w-20 rounded-full bg-slate-100 dark:bg-slate-800" />
          <div class="h-5 w-24 rounded-full bg-slate-100 dark:bg-slate-800" />
        </div>
      </div>
      <div class="h-28 rounded-xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-slate-900" />
      <div class="h-44 rounded-xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-slate-900" />
    </div>

    <!-- Clean 404 State -->
    <section
      v-else-if="notFound"
      class="rounded-xl border border-slate-200 bg-white p-10 text-center shadow-xs dark:border-slate-800 dark:bg-slate-900"
    >
      <p class="font-mono text-xs font-semibold tracking-wider text-slate-400 uppercase">404</p>
      <h1 class="mt-2 text-lg font-semibold text-slate-900 dark:text-slate-100">
        事件不存在或暂不可展示
      </h1>
      <p class="mt-1 text-sm text-slate-600 dark:text-slate-400">
        该事件可能尚未通过安全门控或已被归档，请返回公共事件广场浏览其他脉络。
      </p>
      <RouterLink
        to="/"
        class="mt-5 inline-flex items-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white hover:bg-slate-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:bg-slate-100 dark:text-slate-900 dark:hover:bg-slate-200 dark:focus-visible:outline-slate-100"
      >
        返回事件广场
      </RouterLink>
    </section>

    <!-- Error State -->
    <section
      v-else-if="errorMessage"
      role="alert"
      class="rounded-xl border border-rose-200 bg-rose-50/70 p-8 text-center dark:border-rose-900/60 dark:bg-rose-950/30"
    >
      <p class="text-sm font-medium text-rose-800 dark:text-rose-200">
        加载事件详情失败：{{ errorMessage }}
      </p>
      <div class="mt-4 flex items-center justify-center gap-3">
        <button
          type="button"
          class="rounded-lg border border-rose-300 bg-white px-4 py-1.5 text-xs font-medium text-rose-800 hover:bg-rose-50 dark:border-rose-800 dark:bg-slate-900 dark:text-rose-200 dark:hover:bg-slate-800"
          @click="loadDetail()"
        >
          重试加载
        </button>
        <RouterLink
          to="/"
          class="rounded-lg border border-slate-300 bg-white px-4 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50 dark:border-slate-700 dark:bg-slate-900 dark:text-slate-200 dark:hover:bg-slate-800"
        >
          返回事件广场
        </RouterLink>
      </div>
    </section>

    <!-- Event Detail Content -->
    <template v-else-if="detail">
      <header class="rounded-xl border border-slate-200 bg-white p-6 shadow-xs dark:border-slate-800 dark:bg-slate-900">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <RouterLink
            to="/"
            class="inline-flex items-center gap-1 text-xs font-medium text-slate-600 hover:text-slate-950 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:text-slate-400 dark:hover:text-white dark:focus-visible:outline-slate-100"
          >
            <span aria-hidden="true">←</span>
            <span>返回事件广场</span>
          </RouterLink>

          <div class="flex flex-wrap items-center gap-2">
            <button
              v-if="detail.summary_status !== 'ready'"
              type="button"
              :disabled="isRequestingSummary || detail.summary_status === 'generating'"
              class="inline-flex items-center gap-1.5 rounded-lg bg-indigo-600 px-3.5 py-1.5 text-xs font-medium text-white transition-colors hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 dark:bg-indigo-500 dark:hover:bg-indigo-400"
              @click="handleSummarize()"
            >
              <span
                v-if="isRequestingSummary || detail.summary_status === 'generating'"
                class="h-2 w-2 animate-ping rounded-full bg-white"
                aria-hidden="true"
              />
              <span>{{ summarizeButtonLabel }}</span>
            </button>

            <button
              type="button"
              :disabled="isExporting"
              class="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 bg-white px-3.5 py-1.5 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-100 dark:hover:bg-slate-700 dark:focus-visible:outline-slate-100"
              @click="handleExportMarkdown()"
            >
              <span>{{ isExporting ? '正在导出...' : '导出 Markdown 简报' }}</span>
            </button>
          </div>
        </div>

        <div class="mt-4 flex flex-wrap items-center gap-2">
          <span class="rounded-full border border-slate-200 bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-800 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200">
            {{ channelLabel }}
          </span>
          <span
            v-if="statusMeta && detail.summary_status !== 'ready'"
            :class="['rounded-full border px-2.5 py-0.5 text-xs font-medium', statusMeta.badgeClass]"
          >
            {{ statusMeta.label }}
          </span>
          <time
            :datetime="detail.updated_at"
            class="font-mono text-xs text-slate-500 dark:text-slate-400"
          >
            更新于 {{ formatDateTime(detail.updated_at) }}
          </time>
        </div>

        <h1 class="mt-3 text-xl font-bold leading-snug text-slate-900 sm:text-2xl dark:text-slate-100">
          {{ detail.title }}
        </h1>

        <div class="mt-4 flex flex-wrap items-center gap-2 text-xs text-slate-600 dark:text-slate-400">
          <span class="rounded-md bg-slate-100 px-2 py-0.5 font-medium text-slate-700 dark:bg-slate-800 dark:text-slate-300">
            覆盖 {{ detail.distinct_sources }} 个信源 · {{ detail.article_count }} 篇报道
          </span>
          <span
            v-for="src in detail.source_names"
            :key="src"
            class="rounded-full border border-slate-200 bg-white px-2.5 py-0.5 text-slate-700 dark:border-slate-700 dark:bg-slate-800/70 dark:text-slate-300"
          >
            {{ src }}
          </span>
        </div>

        <p
          v-if="actionError"
          role="alert"
          class="mt-3 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800 dark:border-rose-900/60 dark:bg-rose-950/40 dark:text-rose-200"
        >
          {{ actionError }}
        </p>
      </header>

      <!-- Objective Summary Lead -->
      <section
        aria-labelledby="summary-lead-heading"
        class="rounded-xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900"
      >
        <h2 id="summary-lead-heading" class="text-xs font-semibold tracking-wider text-slate-500 uppercase dark:text-slate-400">
          客观综述导语
        </h2>

        <p
          v-if="detail.summary_lead"
          class="mt-2 text-sm leading-relaxed text-slate-800 sm:text-base dark:text-slate-200"
        >
          {{ detail.summary_lead }}
        </p>

        <p
          v-else-if="statusMeta"
          class="mt-2 text-sm text-slate-600 dark:text-slate-400"
        >
          {{ statusMeta.hint }}
        </p>
      </section>

      <KeyMetricsGrid
        :metrics="detail.key_metrics"
        :active-cite-id="activeCiteId"
        @select-cite="handleSelectCite"
      />

      <SourceMosaicList
        :items="detail.source_mosaic"
        :active-cite-id="activeCiteId"
        @select-cite="handleSelectCite"
      />

      <CitationTimeline
        :nodes="detail.timeline"
        :active-cite-id="activeCiteId"
        @select-cite="handleSelectCite"
      />

      <CitationSourceList
        :citations="detail.citations"
        :active-cite-id="activeCiteId"
      />
    </template>
  </div>
</template>

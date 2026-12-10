<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import type { SparklinePoint } from '@/components/trends/TrendSparklineChart.vue';

const TrendSparklineChart = defineAsyncComponent(
  () => import('@/components/trends/TrendSparklineChart.vue'),
);
import { formatApiErrorMessage } from '@/services/api';
import { fetchChannels, fetchEvents } from '@/services/events';
import { fetchRadars, trackRadarFromEvent } from '@/services/radars';
import { fetchTrendOverview } from '@/services/trends';
import { useAuthStore } from '@/stores/auth';
import type {
  ChannelItem,
  EventListItem,
  EventSortOrder,
  HotKeywordItem,
  TrendOverview,
} from '@/types/events';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

const PAGE_SIZE = 12;
const ONBOARDING_STORAGE_KEY = 'pulsehub-onboarding-dismissed';

function readOnboardingDismissed(): boolean {
  if (typeof window === 'undefined') return false;
  try {
    return window.localStorage.getItem(ONBOARDING_STORAGE_KEY) === '1';
  } catch {
    return false;
  }
}

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const heroMode = ref<'search' | 'qa'>('search');
const channels = ref<ChannelItem[]>([]);
const selectedChannel = ref<string>('');
const searchInput = ref<string>('');
const activeQuery = ref<string>('');
const sortOrder = ref<EventSortOrder>('heat');
const page = ref<number>(1);
const total = ref<number>(0);
const items = ref<EventListItem[]>([]);

const loading = ref<boolean>(true);
const errorMessage = ref<string | null>(null);
const searchInputEl = ref<HTMLInputElement | null>(null);

const trendOverview = ref<TrendOverview | null>(null);
const trendLoading = ref<boolean>(true);
const failedCovers = ref<Record<string, boolean>>({});
const trackedRadarByCluster = ref<Record<string, string>>({});
const trackingEventId = ref<string | null>(null);
const trackFeedback = ref<{ type: 'success' | 'error'; text: string; radarId?: string } | null>(null);
const onboardingDismissed = ref<boolean>(readOnboardingDismissed());

function setOnboardingDismissed(dismissed: boolean): void {
  onboardingDismissed.value = dismissed;
  if (typeof window === 'undefined') return;
  try {
    if (dismissed) {
      window.localStorage.setItem(ONBOARDING_STORAGE_KEY, '1');
    } else {
      window.localStorage.removeItem(ONBOARDING_STORAGE_KEY);
    }
  } catch {
    // Ignore storage errors in restricted browsing contexts
  }
}

let searchTimer: number | null = null;
let latestRequestId = 0;
let latestTrendRequestId = 0;

const channelTabs = computed(() => [
  { channel_key: '', display_name: '全部', description: '全部频道' },
  ...channels.value,
]);

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

const hasActiveFilter = computed(
  () => selectedChannel.value !== '' || activeQuery.value !== '',
);

const readyItems = computed<EventListItem[]>(() =>
  items.value.filter((item) => item.summary_status === 'ready'),
);

const featuredItem = computed<EventListItem | null>(() => {
  if (page.value !== 1 || activeQuery.value !== '' || readyItems.value.length === 0) return null;
  return readyItems.value[0] ?? null;
});

const secondaryReadyItems = computed<EventListItem[]>(() => {
  if (!featuredItem.value) return readyItems.value;
  return readyItems.value.slice(1);
});

const hotKeywords = computed<HotKeywordItem[]>(() =>
  (trendOverview.value?.hot_keywords ?? []).slice(0, 12),
);

const selectedChannelLabel = computed<string>(() =>
  selectedChannel.value ? resolveChannelLabel(selectedChannel.value, channels.value) : '全站',
);

const trendSparklinePoints = computed<SparklinePoint[]>(() =>
  (trendOverview.value?.series ?? []).map((pt) => ({
    label: pt.bucket.length >= 10 ? pt.bucket.slice(5) : pt.bucket,
    value: pt.event_count,
    tooltipTitle: pt.bucket,
    tooltipLines: [
      `活跃事件：${pt.event_count} 起`,
      `相关报道：${pt.article_count} 篇`,
      `平均热度：${pt.avg_heat.toFixed(1)}`,
    ],
  })),
);

function coverKey(item: EventListItem): string {
  return `${item.event_id}:${item.cover_image_url ?? ''}`;
}

function hasValidCover(item: EventListItem): boolean {
  const raw = item.cover_image_url?.trim();
  if (!raw || !/^https?:\/\//i.test(raw)) return false;
  return !failedCovers.value[coverKey(item)];
}

function markCoverFailed(item: EventListItem): void {
  failedCovers.value[coverKey(item)] = true;
}

async function loadChannels(): Promise<void> {
  try {
    channels.value = await fetchChannels();
  } catch {
    // Fallback labels remain active.
  }
}

async function loadTrends(): Promise<void> {
  const requestId = ++latestTrendRequestId;
  trendLoading.value = true;
  try {
    const data = await fetchTrendOverview(selectedChannel.value || undefined, 7);
    if (requestId !== latestTrendRequestId) return;
    trendOverview.value = data;
  } catch {
    if (requestId !== latestTrendRequestId) return;
    trendOverview.value = null;
  } finally {
    if (requestId === latestTrendRequestId) {
      trendLoading.value = false;
    }
  }
}

async function loadEvents(): Promise<void> {
  const requestId = ++latestRequestId;
  loading.value = true;
  errorMessage.value = null;

  try {
    const payload = await fetchEvents({
      channel_key: selectedChannel.value || undefined,
      q: activeQuery.value || undefined,
      sort: sortOrder.value,
      page: page.value,
      page_size: PAGE_SIZE,
    });
    if (requestId !== latestRequestId) return;
    items.value = payload.items;
    total.value = payload.total;
  } catch (err) {
    if (requestId !== latestRequestId) return;
    items.value = [];
    errorMessage.value = formatApiErrorMessage(err, '加载事件列表失败，请稍后重试');
  } finally {
    if (requestId === latestRequestId) {
      loading.value = false;
    }
  }
}

function selectChannel(channelKey: string): void {
  if (selectedChannel.value === channelKey) return;
  selectedChannel.value = channelKey;
  page.value = 1;
  void loadEvents();
  void loadTrends();
}

function selectSort(nextSort: EventSortOrder): void {
  if (sortOrder.value === nextSort) return;
  sortOrder.value = nextSort;
  page.value = 1;
  void loadEvents();
}

function handleSearchInput(): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
  }
  searchTimer = window.setTimeout(() => {
    const normalized = searchInput.value.trim();
    if (normalized === activeQuery.value) return;
    activeQuery.value = normalized;
    page.value = 1;
    void loadEvents();
  }, 300);
}

function handleSearchSubmit(): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  activeQuery.value = searchInput.value.trim();
  page.value = 1;
  void loadEvents();
}

function clearSearch(): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  searchInput.value = '';
  if (activeQuery.value !== '') {
    activeQuery.value = '';
    page.value = 1;
    void loadEvents();
  }
}

function toggleHotKeyword(keyword: string): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  if (activeQuery.value === keyword) {
    searchInput.value = '';
    activeQuery.value = '';
  } else {
    searchInput.value = keyword;
    activeQuery.value = keyword;
  }
  page.value = 1;
  void loadEvents();
}

function resetFilters(): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  const channelChanged = selectedChannel.value !== '';
  selectedChannel.value = '';
  searchInput.value = '';
  activeQuery.value = '';
  page.value = 1;
  void loadEvents();
  if (channelChanged) {
    void loadTrends();
  }
}

function goToPage(nextPage: number): void {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) return;
  page.value = nextPage;
  void loadEvents();
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

function visibleSources(sourceNames: string[], maxShown = 3): { shown: string[]; extra: number } {
  return {
    shown: sourceNames.slice(0, maxShown),
    extra: Math.max(0, sourceNames.length - maxShown),
  };
}

function resolveTrackedRadarId(item: EventListItem): string | null {
  return (
    trackedRadarByCluster.value[item.event_id] ??
    trackedRadarByCluster.value[item.cluster_id] ??
    null
  );
}

async function syncUserRadars(): Promise<void> {
  if (!authStore.isAuthenticated) {
    trackedRadarByCluster.value = {};
    return;
  }
  try {
    const list = await fetchRadars();
    const map: Record<string, string> = {};
    for (const r of list) {
      if (r.origin_cluster_id) {
        map[r.origin_cluster_id] = r.radar_id;
      }
    }
    trackedRadarByCluster.value = map;
  } catch {
    // Silent fallback; click still triggers idempotent track API.
  }
}

async function handleTrackEvent(item: EventListItem): Promise<void> {
  if (trackingEventId.value) return;
  if (!authStore.isAuthenticated) {
    void router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }

  trackingEventId.value = item.event_id;
  trackFeedback.value = null;
  try {
    const payload = await trackRadarFromEvent(item.event_id);
    trackedRadarByCluster.value = {
      ...trackedRadarByCluster.value,
      [item.event_id]: payload.radar.radar_id,
      [item.cluster_id]: payload.radar.radar_id,
    };
    trackFeedback.value = {
      type: 'success',
      text: payload.already_tracked
        ? `「${payload.radar.name}」已在持续追踪列表中`
        : `已为「${payload.radar.name}」创建持续追踪雷达`,
      radarId: payload.radar.radar_id,
    };
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    trackFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '加入持续追踪失败，请稍后重试'),
    };
  } finally {
    trackingEventId.value = null;
  }
}

watch(
  () => authStore.isAuthenticated,
  () => {
    void syncUserRadars();
  },
  { immediate: true },
);

function handleGlobalKeydown(ev: KeyboardEvent): void {
  if (ev.key === '/' && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
    const target = ev.target as HTMLElement | null;
    const isTyping =
      target?.tagName === 'INPUT' ||
      target?.tagName === 'TEXTAREA' ||
      target?.isContentEditable;
    if (!isTyping) {
      ev.preventDefault();
      searchInputEl.value?.focus();
    }
  } else if (ev.key === 'Escape' && document.activeElement === searchInputEl.value) {
    searchInputEl.value?.blur();
  }
}

onMounted(() => {
  void loadChannels();
  void loadEvents();
  void loadTrends();
  window.addEventListener('keydown', handleGlobalKeydown);
});

onUnmounted(() => {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  window.removeEventListener('keydown', handleGlobalKeydown);
});
</script>

<template>
  <div class="mx-auto min-w-0 max-w-[1140px] space-y-8">
    <!-- Dismissible 3-Step Onboarding Card -->
    <section
      v-if="!onboardingDismissed"
      aria-label="快速上手 PulseHub"
      class="ph-card rounded-2xl p-4 sm:p-5"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="min-w-0">
          <div class="flex items-center gap-2">
            <span class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]">
              新手指引
            </span>
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">
              快速上手 PulseHub
            </h2>
          </div>
          <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
            三步建立你的多源资讯追踪与每日定时简报工作流
          </p>
        </div>

        <button
          type="button"
          class="shrink-0 rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
          @click="setOnboardingDismissed(true)"
        >
          收起指引
        </button>
      </div>

      <div class="mt-3.5 grid gap-3 sm:grid-cols-3">
        <div class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5">
          <div class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)]">
            <span class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]">
              1
            </span>
            <span>浏览热点与 AI 问答</span>
          </div>
          <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
            在下方广场检索多源聚合事件、查看时间线与原文出处，或切换至「AI 问答」针对感兴趣的话题直接提问。
          </p>
        </div>

        <RouterLink
          to="/radars"
          class="group rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5 transition-colors hover:border-[var(--ph-accent)]/50"
        >
          <div class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]">
            <span class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]">
              2
            </span>
            <span>创建个人关注雷达 →</span>
          </div>
          <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
            点击任意事件卡片的「追踪此话题」，或在「我的雷达」中自定义语义方向与关键词，持续追踪后续进展。
          </p>
        </RouterLink>

        <RouterLink
          to="/notifications"
          class="group rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5 transition-colors hover:border-[var(--ph-accent)]/50"
        >
          <div class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]">
            <span class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]">
              3
            </span>
            <span>配置推送与定时简报 →</span>
          </div>
          <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
            在消息中心绑定飞书、钉钉、企微或邮箱，并在雷达工作台开启每日定时简报，重要变化自动送达。
          </p>
        </RouterLink>
      </div>
    </section>

    <div v-else class="flex justify-end">
      <button
        type="button"
        class="inline-flex items-center gap-1.5 rounded-full border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-accent)]/50 hover:text-[var(--ph-accent)]"
        @click="setOnboardingDismissed(false)"
      >
        <span>使用指引</span>
      </button>
    </div>

    <!-- Centered Perplexity-Style Hero Search Box (Clean Solid Surfaces, Zero Glow) -->
    <section class="mx-auto max-w-[740px] space-y-5 pt-2 text-center sm:pt-4">
      <div class="space-y-2">
        <p class="text-xs font-medium tracking-wide text-[var(--ph-accent)]">
          PulseHub 脉络智汇
        </p>
        <h1 class="text-3xl font-semibold tracking-[-0.025em] text-[var(--ph-text)] sm:text-[34px]">
          追踪每起热点的来龙去脉
        </h1>
      </div>

      <div class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div
            role="tablist"
            aria-label="首页模式切换"
            class="inline-flex items-center rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-recessed)] p-1"
          >
            <button
              type="button"
              role="tab"
              :aria-selected="heroMode === 'search'"
              :class="[
                'rounded-lg px-3.5 py-1.5 text-xs transition-colors',
                heroMode === 'search'
                  ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                  : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="heroMode = 'search'"
            >
              检索事件
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="heroMode === 'qa'"
              :class="[
                'rounded-lg px-3.5 py-1.5 text-xs transition-colors',
                heroMode === 'qa'
                  ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                  : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="heroMode = 'qa'"
            >
              AI 问答
            </button>
          </div>

          <span v-if="heroMode === 'qa'" class="text-[11px] text-[var(--ph-text-muted)]">
            提问范围：{{ selectedChannel ? `${selectedChannelLabel}频道` : '全站资讯' }}
          </span>
        </div>

        <form v-if="heroMode === 'search'" class="ph-hero-box rounded-2xl p-2 text-left" @submit.prevent="handleSearchSubmit">
          <div class="flex items-center gap-2 px-2">
            <svg
              class="h-4 w-4 shrink-0 text-[var(--ph-text-muted)]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              aria-hidden="true"
            >
              <circle cx="11" cy="11" r="7" />
              <path d="m20 20-3.5-3.5" />
            </svg>
            <label for="plaza-search" class="sr-only">搜索公开事件标题或关键词</label>
            <input
              id="plaza-search"
              ref="searchInputEl"
              v-model="searchInput"
              type="search"
              maxlength="80"
              placeholder="检索事件标题、政策议题、公司或技术关键词..."
              class="w-full bg-transparent py-2.5 text-[15px] text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:outline-none"
              @input="handleSearchInput"
            />
            <button
              v-if="searchInput"
              type="button"
              aria-label="清空搜索关键词"
              class="shrink-0 rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
              @click="clearSearch"
            >
              清空
            </button>
            <kbd
              v-else
              aria-hidden="true"
              class="hidden shrink-0 rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ph-text-muted)] sm:inline-block"
            >
              /
            </kbd>
            <button
              type="submit"
              aria-label="执行检索"
              class="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--ph-accent)] text-white transition-colors hover:bg-[var(--ph-accent-hover)]"
            >
              <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" aria-hidden="true">
                <path d="M5 12h14" />
                <path d="m13 5 7 7-7 7" />
              </svg>
            </button>
          </div>

          <div class="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] px-2 pt-2">
            <div role="group" aria-label="频道筛选" class="flex flex-wrap items-center gap-1">
              <button
                v-for="tab in channelTabs"
                :key="tab.channel_key || 'all'"
                type="button"
                :aria-pressed="selectedChannel === tab.channel_key"
                :title="tab.description"
                :class="[
                  'rounded-lg px-2.5 py-1 text-xs transition-colors',
                  selectedChannel === tab.channel_key
                    ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'font-medium text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                ]"
                @click="selectChannel(tab.channel_key)"
              >
                {{ tab.display_name }}
              </button>
            </div>

            <div
              role="group"
              aria-label="事件排序方式"
              class="inline-flex items-center rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-recessed)] p-0.5"
            >
              <button
                type="button"
                :aria-pressed="sortOrder === 'heat'"
                :class="[
                  'rounded-md px-2.5 py-1 text-[11px] transition-colors',
                  sortOrder === 'heat'
                    ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                    : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="selectSort('heat')"
              >
                热度
              </button>
              <button
                type="button"
                :aria-pressed="sortOrder === 'latest'"
                :class="[
                  'rounded-md px-2.5 py-1 text-[11px] transition-colors',
                  sortOrder === 'latest'
                    ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-text)] ring-1 ring-[var(--ph-border-strong)]'
                    : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="selectSort('latest')"
              >
                最新
              </button>
            </div>
          </div>
        </form>

        <!-- Inline In-Corpus QA Panel Mode -->
        <div v-else class="space-y-3 text-left">
          <div role="group" aria-label="追问频道范围" class="flex flex-wrap items-center gap-1">
            <button
              v-for="tab in channelTabs"
              :key="`qa-${tab.channel_key || 'all'}`"
              type="button"
              :aria-pressed="selectedChannel === tab.channel_key"
              :class="[
                'rounded-lg px-2.5 py-1 text-xs transition-colors',
                selectedChannel === tab.channel_key
                  ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                  : 'font-medium text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
              ]"
              @click="selectChannel(tab.channel_key)"
            >
              {{ tab.display_name }}
            </button>
          </div>

          <QaAskPanel
            :scope-type="selectedChannel ? 'channel' : 'global'"
            :scope-id="selectedChannel || null"
            title="AI 问答"
            placeholder="问问近期热点进展，每条回答均附原文出处…"
            :starter-questions="[
              '近期有哪些值得关注的重要政策或宏观动态？',
              '最近 AI 与科技领域有哪些实质性新进展？',
            ]"
            compact
          />
        </div>
      </div>
    </section>

    <!-- Compact Wrapped Hot Keywords Strip for Split-Pane / Mobile (< xl) -->
    <div
      v-if="hotKeywords.length > 0"
      role="region"
      aria-label="热门话题快速筛选"
      class="flex min-w-0 flex-wrap items-center gap-1.5 xl:hidden"
    >
      <span class="shrink-0 text-[11px] font-medium text-[var(--ph-text-muted)]">
        热门话题
      </span>
      <button
        v-for="kw in hotKeywords"
        :key="kw.keyword"
        type="button"
        :aria-pressed="activeQuery === kw.keyword"
        :class="[
          'inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full border px-2.5 py-1 text-xs transition-colors',
          activeQuery === kw.keyword
            ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
            : 'border-[var(--ph-border)] bg-[var(--ph-surface)] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
        ]"
        @click="toggleHotKeyword(kw.keyword)"
      >
        <span
          v-if="kw.burst_ratio >= 1.5"
          class="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
          aria-hidden="true"
        />
        <span>{{ kw.keyword }}</span>
      </button>
    </div>

    <!-- Main Layout: Feed Column + Right Sticky Pulse Sidebar (xl+) -->
    <div class="xl:grid xl:grid-cols-[minmax(0,1fr)_300px] xl:items-start xl:gap-6">
      <!-- Primary Editorial News Stream -->
      <div class="min-w-0 space-y-7">
        <!-- Track Feedback Banner -->
        <div
          v-if="trackFeedback"
          role="status"
          :class="[
            'flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
            trackFeedback.type === 'success'
              ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
              : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
          ]"
        >
          <span>{{ trackFeedback.text }}</span>
          <div class="flex items-center gap-3">
            <RouterLink
              v-if="trackFeedback.radarId"
              :to="`/radars/${encodeURIComponent(trackFeedback.radarId)}`"
              class="font-semibold underline underline-offset-2"
            >
              进入追踪台 →
            </RouterLink>
            <button type="button" class="opacity-80 hover:opacity-100" @click="trackFeedback = null">
              关闭
            </button>
          </div>
        </div>

        <!-- Loading Skeleton -->
        <div v-if="loading" class="space-y-4" aria-busy="true" aria-label="正在加载事件列表">
          <div class="ph-card animate-pulse rounded-2xl p-6">
            <div class="h-4 w-28 rounded bg-[var(--ph-surface-subtle)]" />
            <div class="mt-4 h-7 w-3/4 rounded bg-[var(--ph-surface-subtle)]" />
            <div class="mt-3 h-4 w-full rounded bg-[var(--ph-surface-subtle)]" />
          </div>
          <div class="space-y-3.5">
            <div v-for="n in 4" :key="n" class="ph-card animate-pulse rounded-2xl p-5">
              <div class="h-4 w-20 rounded bg-[var(--ph-surface-subtle)]" />
              <div class="mt-3 h-5 w-5/6 rounded bg-[var(--ph-surface-subtle)]" />
              <div class="mt-2.5 h-4 w-full rounded bg-[var(--ph-surface-subtle)]" />
            </div>
          </div>
        </div>

        <!-- Error State -->
        <section
          v-else-if="errorMessage"
          role="alert"
          class="rounded-2xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] p-6 text-center"
        >
          <p class="text-sm font-medium text-[var(--ph-danger)]">
            事件列表加载失败：{{ errorMessage }}
          </p>
          <button
            type="button"
            class="mt-3.5 rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-4 py-1.5 text-xs font-medium text-[var(--ph-text)] hover:border-[var(--ph-accent)]"
            @click="loadEvents()"
          >
            重试加载
          </button>
        </section>

        <!-- Empty State -->
        <section
          v-else-if="readyItems.length === 0"
          class="ph-card rounded-2xl px-6 py-14 text-center"
        >
          <p class="text-sm font-medium text-[var(--ph-text)]">
            {{ hasActiveFilter ? '当前筛选条件下暂无相关内容' : '暂无最新热点内容' }}
          </p>
          <p class="mt-1.5 text-xs text-[var(--ph-text-muted)]">
            {{ hasActiveFilter ? '可尝试切换频道或清空关键词后重试。' : '请稍后刷新查看最新更新。' }}
          </p>
          <div v-if="hasActiveFilter" class="mt-5 flex items-center justify-center">
            <button
              type="button"
              class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white hover:bg-[var(--ph-accent-hover)]"
              @click="resetFilters()"
            >
              重置筛选
            </button>
          </div>
        </section>

        <!-- Clean Ready-Only Story Feed -->
        <div v-else class="space-y-7">
          <!-- Featured Lead Story Card -->
          <article
            v-if="featuredItem"
            class="ph-card-interactive group rounded-2xl p-6 sm:p-7"
          >
            <RouterLink
              :to="`/events/${encodeURIComponent(featuredItem.event_id)}`"
              class="block"
            >
              <div
                :class="
                  hasValidCover(featuredItem)
                    ? 'grid gap-5 md:grid-cols-[minmax(0,1fr)_272px] md:items-center'
                    : ''
                "
              >
                <div class="min-w-0">
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <div class="flex items-center gap-2">
                      <span class="inline-flex items-center rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]">
                        头条聚焦
                      </span>
                      <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
                        {{ resolveChannelLabel(featuredItem.channel_key, channels) }}
                      </span>
                    </div>
                    <time :datetime="featuredItem.updated_at" class="ph-tabular font-mono text-xs text-[var(--ph-text-muted)]">
                      {{ formatDateTime(featuredItem.updated_at) }}
                    </time>
                  </div>

                  <h2 class="mt-3.5 text-xl font-semibold leading-snug tracking-[-0.015em] text-[var(--ph-text)] transition-colors group-hover:text-[var(--ph-accent)] sm:text-2xl">
                    {{ featuredItem.title }}
                  </h2>

                  <p
                    v-if="featuredItem.summary_lead"
                    class="mt-3 max-w-[74ch] line-clamp-3 text-[15px] leading-[1.75] text-[var(--ph-text-secondary)]"
                  >
                    {{ stripInlineCiteTags(featuredItem.summary_lead) }}
                  </p>
                </div>

                <SafeCoverImage
                  v-if="hasValidCover(featuredItem)"
                  :src="featuredItem.cover_image_url"
                  :alt="featuredItem.title"
                  aspect-class="order-first md:order-last aspect-[16/10] w-full rounded-xl"
                  img-class="transition-transform duration-300 group-hover:scale-[1.02]"
                  @failed="markCoverFailed(featuredItem)"
                />
              </div>
            </RouterLink>

            <div class="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ph-border)] pt-4">
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  v-for="src in visibleSources(featuredItem.source_names, 5).shown"
                  :key="src"
                  class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text)]"
                >
                  <span class="inline-flex h-4 w-4 items-center justify-center rounded bg-[var(--ph-surface)] font-mono text-[10px] font-bold text-[var(--ph-accent)]" aria-hidden="true">
                    {{ src.slice(0, 1) }}
                  </span>
                  <span>{{ src }}</span>
                </span>
                <span
                  v-if="visibleSources(featuredItem.source_names, 5).extra > 0"
                  class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
                >
                  +{{ visibleSources(featuredItem.source_names, 5).extra }}
                </span>
              </div>

              <div class="ph-tabular flex flex-wrap items-center gap-3 text-xs">
                <span class="text-[var(--ph-text-muted)]">{{ featuredItem.distinct_sources }} 家媒体 · {{ featuredItem.article_count }} 篇报道</span>
                <RouterLink
                  v-if="resolveTrackedRadarId(featuredItem)"
                  :to="`/radars/${encodeURIComponent(resolveTrackedRadarId(featuredItem)!)}`"
                  class="inline-flex items-center gap-1 rounded-lg bg-[var(--ph-accent-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--ph-accent)] hover:underline"
                >
                  已追踪 · 追踪台 →
                </RouterLink>
                <button
                  v-else
                  type="button"
                  :disabled="trackingEventId === featuredItem.event_id"
                  class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                  @click="handleTrackEvent(featuredItem)"
                >
                  {{ trackingEventId === featuredItem.event_id ? '加入中…' : '+ 持续追踪' }}
                </button>
                <RouterLink
                  :to="`/events/${encodeURIComponent(featuredItem.event_id)}`"
                  class="font-semibold text-[var(--ph-accent)] hover:underline"
                >
                  查看详情 →
                </RouterLink>
              </div>
            </div>
          </article>

          <!-- Clean Editorial News Feed (Left Text + Right Thumbnail when valid cover exists) -->
          <section v-if="secondaryReadyItems.length > 0" aria-labelledby="ready-feed-heading" class="space-y-4">
            <div class="flex items-center justify-between">
              <h2 id="ready-feed-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
                今日精选
              </h2>
              <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
                {{ secondaryReadyItems.length }} 篇
              </span>
            </div>

            <div class="space-y-3.5">
              <article
                v-for="item in secondaryReadyItems"
                :key="item.event_id"
                class="ph-card-interactive group rounded-2xl p-5"
              >
                <RouterLink
                  :to="`/events/${encodeURIComponent(item.event_id)}`"
                  class="block"
                >
                  <div class="flex items-start justify-between gap-4 sm:gap-5">
                    <div class="min-w-0 flex-1">
                      <div class="flex items-center justify-between gap-2">
                        <span class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)]">
                          <span class="h-1.5 w-1.5 rounded-full bg-[var(--ph-success)]" aria-hidden="true" />
                          <span>{{ resolveChannelLabel(item.channel_key, channels) }}</span>
                        </span>
                        <time :datetime="item.updated_at" class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                          {{ formatDateTime(item.updated_at) }}
                        </time>
                      </div>

                      <h3 class="mt-2 text-[16px] font-semibold leading-snug tracking-[-0.01em] text-[var(--ph-text)] transition-colors group-hover:text-[var(--ph-accent)]">
                        {{ item.title }}
                      </h3>

                      <p
                        v-if="item.summary_lead"
                        class="mt-2 line-clamp-2 text-[13.5px] leading-[1.68] text-[var(--ph-text-secondary)]"
                      >
                        {{ stripInlineCiteTags(item.summary_lead) }}
                      </p>
                    </div>

                    <SafeCoverImage
                      v-if="hasValidCover(item)"
                      :src="item.cover_image_url"
                      :alt="item.title"
                      aspect-class="w-28 h-20 sm:w-36 sm:h-24 rounded-lg shrink-0"
                      img-class="transition-transform duration-300 group-hover:scale-[1.03]"
                      @failed="markCoverFailed(item)"
                    />
                  </div>
                </RouterLink>

                <div class="mt-3.5 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span
                      v-for="src in visibleSources(item.source_names, 3).shown"
                      :key="src"
                      class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                    >
                      {{ src }}
                    </span>
                    <span
                      v-if="visibleSources(item.source_names, 3).extra > 0"
                      class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
                    >
                      +{{ visibleSources(item.source_names, 3).extra }}
                    </span>
                  </div>

                  <div class="flex items-center gap-2.5">
                    <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                      {{ item.distinct_sources }} 家媒体 · {{ item.article_count }} 篇
                    </span>
                    <RouterLink
                      v-if="resolveTrackedRadarId(item)"
                      :to="`/radars/${encodeURIComponent(resolveTrackedRadarId(item)!)}`"
                      class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)] hover:underline"
                    >
                      已追踪 →
                    </RouterLink>
                    <button
                      v-else
                      type="button"
                      :disabled="trackingEventId === item.event_id"
                      class="rounded-md border border-[var(--ph-border)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                      @click="handleTrackEvent(item)"
                    >
                      {{ trackingEventId === item.event_id ? '加入中…' : '+ 持续追踪' }}
                    </button>
                  </div>
                </div>
              </article>
            </div>
          </section>
        </div>

        <!-- Clean Pagination -->
        <nav
          v-if="!loading && !errorMessage && totalPages > 1"
          aria-label="列表分页"
          class="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ph-border)] pt-5 text-xs"
        >
          <span class="ph-tabular text-[var(--ph-text-muted)]">
            第 {{ page }} / {{ totalPages }} 页
          </span>

          <div class="flex items-center gap-2">
            <button
              type="button"
              :disabled="page <= 1"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-1.5 font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:cursor-not-allowed disabled:opacity-40"
              @click="goToPage(page - 1)"
            >
              上一页
            </button>
            <button
              type="button"
              :disabled="page >= totalPages"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-1.5 font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:cursor-not-allowed disabled:opacity-40"
              @click="goToPage(page + 1)"
            >
              下一页
            </button>
          </div>
        </nav>
      </div>

      <!-- Right Sticky "热点脉搏" Sidebar (Wide Desktop xl+) -->
      <aside aria-label="热点脉搏" class="hidden space-y-4 xl:sticky xl:top-6 xl:block">
        <!-- Block 1: Hot Keywords -->
        <section class="ph-card rounded-2xl p-4.5">
          <div class="flex items-center justify-between gap-2">
            <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
              热门话题
            </h2>
            <button
              v-if="activeQuery"
              type="button"
              class="text-[11px] font-medium text-[var(--ph-accent)] hover:underline"
              @click="clearSearch"
            >
              清除筛选
            </button>
          </div>

          <div v-if="trendLoading && hotKeywords.length === 0" class="mt-3 flex flex-wrap gap-1.5" aria-busy="true">
            <span v-for="n in 6" :key="n" class="h-6 w-14 animate-pulse rounded-full bg-[var(--ph-surface-subtle)]" />
          </div>

          <div v-else-if="hotKeywords.length > 0" class="mt-3 flex flex-wrap gap-1.5">
            <button
              v-for="kw in hotKeywords"
              :key="kw.keyword"
              type="button"
              :aria-pressed="activeQuery === kw.keyword"
              :class="[
                'inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs transition-colors',
                activeQuery === kw.keyword
                  ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
              ]"
              @click="toggleHotKeyword(kw.keyword)"
            >
              <span
                v-if="kw.burst_ratio >= 1.5"
                class="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
                aria-hidden="true"
              />
              <span>{{ kw.keyword }}</span>
            </button>
          </div>

          <p v-else class="mt-3 text-xs text-[var(--ph-text-muted)]">
            暂无近期突发热词
          </p>
        </section>

        <!-- Block 2: 7-Day Heat Trend Sparkline -->
        <section class="ph-card rounded-2xl p-4.5">
          <div class="flex items-center justify-between gap-2">
            <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
              近 7 天热度趋势
            </h2>
            <span class="text-[11px] font-medium text-[var(--ph-text-secondary)]">
              {{ selectedChannelLabel }}
            </span>
          </div>

          <div class="mt-3">
            <div
              v-if="trendLoading && trendSparklinePoints.length === 0"
              class="h-[156px] animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]"
              aria-busy="true"
            />
            <TrendSparklineChart
              v-else-if="trendSparklinePoints.length >= 2"
              :points="trendSparklinePoints"
              :height="156"
              value-label="活跃事件"
              aria-label="近 7 天热度趋势曲线"
            />
            <p v-else class="py-10 text-center text-xs text-[var(--ph-text-muted)]">
              暂无近期趋势曲线
            </p>
          </div>

          <p
            v-if="trendOverview"
            class="ph-tabular mt-3 border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]"
          >
            覆盖 {{ trendOverview.active_sources_count }} 家媒体 · 收录 {{ trendOverview.total_passed_events }} 起事件
          </p>
        </section>
      </aside>
    </div>
  </div>
</template>

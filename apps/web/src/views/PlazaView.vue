<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import EventFeedCard from '@/components/plaza/EventFeedCard.vue';
import PlazaOnboardingCard from '@/components/plaza/PlazaOnboardingCard.vue';
import PlazaTrendsSidebar from '@/components/plaza/PlazaTrendsSidebar.vue';
import type { SparklinePoint } from '@/components/trends/TrendSparklineChart.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchEvents } from '@/services/events';
import { fetchTrendOverview } from '@/services/trends';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useRadarsStore } from '@/stores/radars';
import type { EventListItem, EventSortOrder, HotKeywordItem, TrendOverview } from '@/types/events';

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
const channelsStore = useChannelsStore();
const radarsStore = useRadarsStore();

const heroMode = ref<'search' | 'qa'>('search');
const channels = computed(() => channelsStore.channels);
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
const trackingEventId = ref<string | null>(null);
const trackFeedback = ref<{ type: 'success' | 'error'; text: string; radarId?: string } | null>(
  null,
);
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

const hasActiveFilter = computed(() => selectedChannel.value !== '' || activeQuery.value !== '');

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
  selectedChannel.value ? channelsStore.resolveLabel(selectedChannel.value) : '全站',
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

function resolveTrackedRadarId(item: EventListItem): string | null {
  return radarsStore.resolveTrackedRadarId(item.event_id, item.cluster_id);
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
    const payload = await radarsStore.trackFromEvent(item.event_id, item.cluster_id);
    trackFeedback.value = {
      type: 'success',
      text: payload.already_tracked
        ? `「${payload.radar.name}」已在持续追踪列表中`
        : `已为「${payload.radar.name}」创建持续追踪雷达`,
      radarId: payload.radar.radar_id,
    };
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
  (authed) => {
    if (authed) {
      void radarsStore.ensureLoaded();
    }
  },
  { immediate: true },
);

function handleGlobalKeydown(ev: KeyboardEvent): void {
  if (ev.key === '/' && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
    const target = ev.target as HTMLElement | null;
    const isTyping =
      target?.tagName === 'INPUT' || target?.tagName === 'TEXTAREA' || target?.isContentEditable;
    if (!isTyping) {
      ev.preventDefault();
      searchInputEl.value?.focus();
    }
  } else if (ev.key === 'Escape' && document.activeElement === searchInputEl.value) {
    searchInputEl.value?.blur();
  }
}

onMounted(() => {
  void channelsStore.ensureLoaded();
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
    <PlazaOnboardingCard
      :dismissed="onboardingDismissed"
      @update-dismissed="setOnboardingDismissed"
    />

    <!-- Centered Perplexity-Style Hero Search Box -->
    <section class="mx-auto max-w-[740px] space-y-5 pt-2 text-center sm:pt-4">
      <div class="space-y-2">
        <p class="text-xs font-medium tracking-wide text-[var(--ph-accent)]">PulseHub 脉络智汇</p>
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

        <form
          v-if="heroMode === 'search'"
          class="ph-hero-box rounded-2xl p-2 text-left"
          @submit.prevent="handleSearchSubmit"
        >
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
              <svg
                class="h-4 w-4"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2.2"
                aria-hidden="true"
              >
                <path d="M5 12h14" />
                <path d="m13 5 7 7-7 7" />
              </svg>
            </button>
          </div>

          <div
            class="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] px-2 pt-2"
          >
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
      <span class="shrink-0 text-[11px] font-medium text-[var(--ph-text-muted)]"> 热门话题 </span>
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
      <div class="min-w-0 space-y-7">
        <FeedbackBanner
          v-if="trackFeedback"
          :type="trackFeedback.type"
          :text="trackFeedback.text"
          @dismiss="trackFeedback = null"
        >
          <template #actions>
            <RouterLink
              v-if="trackFeedback.radarId"
              :to="`/radars/${encodeURIComponent(trackFeedback.radarId)}`"
              class="font-semibold underline underline-offset-2"
            >
              进入追踪台 →
            </RouterLink>
          </template>
        </FeedbackBanner>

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
            {{ errorMessage }}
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
            {{
              hasActiveFilter ? '可尝试切换频道或清空关键词后重试。' : '请稍后刷新查看最新更新。'
            }}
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

        <!-- Ready-Only Story Feed -->
        <div v-else class="space-y-7">
          <EventFeedCard
            v-if="featuredItem"
            :item="featuredItem"
            featured
            :has-cover="hasValidCover(featuredItem)"
            :tracked-radar-id="resolveTrackedRadarId(featuredItem)"
            :tracking="trackingEventId === featuredItem.event_id"
            @cover-failed="markCoverFailed"
            @track="handleTrackEvent"
          />

          <section
            v-if="secondaryReadyItems.length > 0"
            aria-labelledby="ready-feed-heading"
            class="space-y-4"
          >
            <div class="flex items-center justify-between">
              <h2
                id="ready-feed-heading"
                class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
              >
                今日精选
              </h2>
              <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
                {{ secondaryReadyItems.length }} 篇
              </span>
            </div>

            <div class="space-y-3.5">
              <EventFeedCard
                v-for="item in secondaryReadyItems"
                :key="item.event_id"
                :item="item"
                :has-cover="hasValidCover(item)"
                :tracked-radar-id="resolveTrackedRadarId(item)"
                :tracking="trackingEventId === item.event_id"
                @cover-failed="markCoverFailed"
                @track="handleTrackEvent"
              />
            </div>
          </section>
        </div>

        <PaginationBar
          v-if="!loading && !errorMessage && totalPages > 1"
          :page="page"
          :total-pages="totalPages"
          :show-total="false"
          bordered
          @change="goToPage"
        />
      </div>

      <PlazaTrendsSidebar
        :hot-keywords="hotKeywords"
        :active-query="activeQuery"
        :selected-channel-label="selectedChannelLabel"
        :trend-loading="trendLoading"
        :trend-overview="trendOverview"
        :trend-sparkline-points="trendSparklinePoints"
        @toggle-keyword="toggleHotKeyword"
        @clear-search="clearSearch"
      />
    </div>
  </div>
</template>

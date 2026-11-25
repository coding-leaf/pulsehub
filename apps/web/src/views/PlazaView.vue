<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { fetchChannels, fetchEvents } from '@/services/events';
import type { ChannelItem, EventListItem, EventSortOrder } from '@/types/events';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

const PAGE_SIZE = 12;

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

let searchTimer: number | null = null;
let latestRequestId = 0;

const channelTabs = computed(() => [
  { channel_key: '', display_name: '全部', description: '全部合规频道' },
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

async function loadChannels(): Promise<void> {
  try {
    channels.value = await fetchChannels();
  } catch {
    // Fallback labels remain active.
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
    errorMessage.value = err instanceof Error ? err.message : '加载事件列表失败';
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

function resetFilters(): void {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
  selectedChannel.value = '';
  searchInput.value = '';
  activeQuery.value = '';
  page.value = 1;
  void loadEvents();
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
  <div class="mx-auto max-w-[920px] space-y-10">
    <!-- Centered Perplexity-Style Hero Search Box (Clean Solid Surfaces, Zero Glow) -->
    <section class="mx-auto max-w-[720px] space-y-5 pt-2 text-center sm:pt-5">
      <div class="space-y-2">
        <p class="text-xs font-medium tracking-wide text-[var(--ph-accent)]">
          PulseHub 脉络智汇
        </p>
        <h1 class="text-3xl font-semibold tracking-[-0.025em] text-[var(--ph-text)] sm:text-[34px]">
          追踪每起热点的来龙去脉
        </h1>
      </div>

      <form class="ph-hero-box rounded-2xl p-2 text-left" @submit.prevent="handleSearchSubmit">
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
    </section>

    <!-- Loading Skeleton -->
    <div v-if="loading" class="space-y-5" aria-busy="true" aria-label="正在加载事件列表">
      <div class="ph-card animate-pulse rounded-2xl p-6">
        <div class="h-4 w-28 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-4 h-7 w-3/4 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-3 h-4 w-full rounded bg-[var(--ph-surface-subtle)]" />
      </div>
      <div class="grid gap-4 sm:grid-cols-2">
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
    <div v-else class="space-y-8">
      <!-- Featured Lead Story Card -->
      <RouterLink
        v-if="featuredItem"
        :to="`/events/${encodeURIComponent(featuredItem.event_id)}`"
        class="ph-card-interactive group block rounded-2xl p-6 sm:p-7"
      >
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
          {{ featuredItem.summary_lead }}
        </p>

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

          <div class="ph-tabular flex items-center gap-3 text-xs">
            <span class="text-[var(--ph-text-muted)]">{{ featuredItem.distinct_sources }} 家媒体 · {{ featuredItem.article_count }} 篇报道</span>
            <span class="font-semibold text-[var(--ph-accent)]">
              查看详情 →
            </span>
          </div>
        </div>
      </RouterLink>

      <!-- Summarized 2-Column Editorial Card Grid -->
      <section v-if="secondaryReadyItems.length > 0" aria-labelledby="ready-feed-heading" class="space-y-4">
        <div class="flex items-center justify-between">
          <h2 id="ready-feed-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
            今日精选
          </h2>
          <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
            {{ secondaryReadyItems.length }} 篇
          </span>
        </div>

        <div class="grid gap-4 sm:grid-cols-2">
          <RouterLink
            v-for="item in secondaryReadyItems"
            :key="item.event_id"
            :to="`/events/${encodeURIComponent(item.event_id)}`"
            class="ph-card-interactive group flex flex-col justify-between rounded-2xl p-5"
          >
            <div>
              <div class="flex items-center justify-between gap-2">
                <span class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)]">
                  <span class="h-1.5 w-1.5 rounded-full bg-[var(--ph-success)]" aria-hidden="true" />
                  <span>{{ resolveChannelLabel(item.channel_key, channels) }}</span>
                </span>
                <time :datetime="item.updated_at" class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                  {{ formatDateTime(item.updated_at) }}
                </time>
              </div>

              <h3 class="mt-2.5 text-[16px] font-semibold leading-snug tracking-[-0.01em] text-[var(--ph-text)] transition-colors group-hover:text-[var(--ph-accent)]">
                {{ item.title }}
              </h3>

              <p
                v-if="item.summary_lead"
                class="mt-2 line-clamp-3 text-[13.5px] leading-[1.68] text-[var(--ph-text-secondary)]"
              >
                {{ item.summary_lead }}
              </p>
            </div>

            <div class="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3">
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

              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ item.distinct_sources }} 家媒体 · {{ item.article_count }} 篇
              </span>
            </div>
          </RouterLink>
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
</template>

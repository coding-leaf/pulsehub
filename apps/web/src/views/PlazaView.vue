<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { fetchChannels, fetchEvents } from '@/services/events';
import type { ChannelItem, EventListItem, EventSortOrder } from '@/types/events';
import { formatDateTime, resolveChannelLabel, SUMMARY_STATUS_META } from '@/utils/format';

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

async function loadChannels(): Promise<void> {
  try {
    channels.value = await fetchChannels();
  } catch {
    // Keep "全部" tab and static fallback labels if channel metadata fails to load.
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
}

function visibleSources(sourceNames: string[]): { shown: string[]; extra: number } {
  const maxShown = 4;
  return {
    shown: sourceNames.slice(0, maxShown),
    extra: Math.max(0, sourceNames.length - maxShown),
  };
}

onMounted(() => {
  void loadChannels();
  void loadEvents();
});

onUnmounted(() => {
  if (searchTimer !== null) {
    window.clearTimeout(searchTimer);
    searchTimer = null;
  }
});
</script>

<template>
  <div class="space-y-6">
    <section class="rounded-xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
      <div class="flex flex-col gap-4 lg:flex-row lg:items-end lg:justify-between">
        <div>
          <h1 class="text-xl font-semibold text-slate-900 dark:text-slate-100">
            公共事件广场
          </h1>
          <p class="mt-1 text-sm text-slate-600 dark:text-slate-400">
            聚合国内外多源报道，呈现客观时间线、关键数据与可溯源原句索引。
          </p>
        </div>

        <div class="flex flex-col gap-2 sm:flex-row sm:items-center">
          <form class="relative flex-1 sm:w-64" @submit.prevent="handleSearchSubmit">
            <label for="plaza-search" class="sr-only">搜索事件标题或导语</label>
            <input
              id="plaza-search"
              v-model="searchInput"
              type="search"
              maxlength="80"
              placeholder="搜索标题或导语关键词..."
              class="w-full rounded-lg border border-slate-200 bg-slate-50 py-1.5 pr-8 pl-3 text-sm text-slate-900 placeholder:text-slate-400 focus:border-slate-500 focus:bg-white focus:outline-none dark:border-slate-700 dark:bg-slate-800 dark:text-slate-100 dark:placeholder:text-slate-500 dark:focus:border-slate-400 dark:focus:bg-slate-900"
              @input="handleSearchInput"
            />
            <button
              v-if="searchInput"
              type="button"
              aria-label="清空搜索关键词"
              class="absolute right-2 top-1/2 -translate-y-1/2 rounded px-1 text-xs text-slate-400 hover:text-slate-700 dark:hover:text-slate-200"
              @click="clearSearch"
            >
              ✕
            </button>
          </form>

          <div
            role="group"
            aria-label="事件排序方式"
            class="inline-flex rounded-lg border border-slate-200 bg-slate-50 p-0.5 dark:border-slate-700 dark:bg-slate-800"
          >
            <button
              type="button"
              :aria-pressed="sortOrder === 'heat'"
              :class="[
                'rounded-md px-3 py-1 text-xs transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:focus-visible:outline-slate-100',
                sortOrder === 'heat'
                  ? 'border border-slate-300 bg-white font-semibold text-slate-950 shadow-2xs dark:border-slate-600 dark:bg-slate-900 dark:text-white'
                  : 'border border-transparent font-medium text-slate-600 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-200',
              ]"
              @click="selectSort('heat')"
            >
              热度优先
            </button>
            <button
              type="button"
              :aria-pressed="sortOrder === 'latest'"
              :class="[
                'rounded-md px-3 py-1 text-xs transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:focus-visible:outline-slate-100',
                sortOrder === 'latest'
                  ? 'border border-slate-300 bg-white font-semibold text-slate-950 shadow-2xs dark:border-slate-600 dark:bg-slate-900 dark:text-white'
                  : 'border border-transparent font-medium text-slate-600 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-200',
              ]"
              @click="selectSort('latest')"
            >
              最新发布
            </button>
          </div>
        </div>
      </div>

      <div
        role="group"
        aria-label="频道筛选"
        class="mt-4 flex flex-wrap items-center gap-2 border-t border-slate-100 pt-4 dark:border-slate-800"
      >
        <button
          v-for="tab in channelTabs"
          :key="tab.channel_key || 'all'"
          type="button"
          :aria-pressed="selectedChannel === tab.channel_key"
          :title="tab.description"
          :class="[
            'inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:focus-visible:outline-slate-100',
            selectedChannel === tab.channel_key
              ? 'border-slate-900 bg-slate-900 font-semibold text-white dark:border-slate-100 dark:bg-slate-100 dark:text-slate-950'
              : 'border-slate-200 bg-slate-50 font-medium text-slate-700 hover:border-slate-300 hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-800/80 dark:text-slate-300 dark:hover:border-slate-600 dark:hover:bg-slate-800',
          ]"
          @click="selectChannel(tab.channel_key)"
        >
          <span
            v-if="selectedChannel === tab.channel_key"
            class="h-1.5 w-1.5 rounded-full bg-current"
            aria-hidden="true"
          />
          <span>{{ tab.display_name }}</span>
        </button>
      </div>
    </section>

    <!-- Loading Skeleton -->
    <div v-if="loading" class="grid gap-4 md:grid-cols-2" aria-busy="true" aria-label="正在加载事件列表">
      <div
        v-for="n in 4"
        :key="n"
        class="animate-pulse rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900"
      >
        <div class="flex items-center justify-between">
          <div class="h-5 w-20 rounded-full bg-slate-200 dark:bg-slate-800" />
          <div class="h-4 w-24 rounded bg-slate-200 dark:bg-slate-800" />
        </div>
        <div class="mt-3 h-5 w-4/5 rounded bg-slate-200 dark:bg-slate-800" />
        <div class="mt-2 h-4 w-full rounded bg-slate-100 dark:bg-slate-800/70" />
        <div class="mt-1.5 h-4 w-2/3 rounded bg-slate-100 dark:bg-slate-800/70" />
        <div class="mt-4 flex gap-2">
          <div class="h-5 w-16 rounded-full bg-slate-100 dark:bg-slate-800" />
          <div class="h-5 w-16 rounded-full bg-slate-100 dark:bg-slate-800" />
        </div>
      </div>
    </div>

    <!-- Error State -->
    <section
      v-else-if="errorMessage"
      role="alert"
      class="rounded-xl border border-rose-200 bg-rose-50/70 p-6 text-center dark:border-rose-900/60 dark:bg-rose-950/30"
    >
      <p class="text-sm font-medium text-rose-800 dark:text-rose-200">
        事件列表加载失败：{{ errorMessage }}
      </p>
      <button
        type="button"
        class="mt-3 rounded-lg border border-rose-300 bg-white px-4 py-1.5 text-xs font-medium text-rose-800 hover:bg-rose-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-rose-600 dark:border-rose-800 dark:bg-slate-900 dark:text-rose-200 dark:hover:bg-slate-800"
        @click="loadEvents()"
      >
        重试加载
      </button>
    </section>

    <!-- Empty State -->
    <section
      v-else-if="items.length === 0"
      class="rounded-xl border border-dashed border-slate-300 bg-white p-10 text-center dark:border-slate-700 dark:bg-slate-900"
    >
      <p class="text-sm font-medium text-slate-700 dark:text-slate-200">
        {{ hasActiveFilter ? '当前筛选条件下暂无匹配的公开事件' : '暂无已发布的公开事件' }}
      </p>
      <p class="mt-1 text-xs text-slate-500 dark:text-slate-400">
        {{ hasActiveFilter ? '可尝试切换频道或清空关键词后重试。' : '请稍后刷新查看最新采集与聚簇脉络。' }}
      </p>
      <button
        v-if="hasActiveFilter"
        type="button"
        class="mt-4 rounded-lg border border-slate-300 bg-slate-50 px-4 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200 dark:hover:bg-slate-700"
        @click="resetFilters()"
      >
        重置筛选
      </button>
    </section>

    <!-- Event Cards -->
    <div v-else class="grid gap-4 md:grid-cols-2">
      <RouterLink
        v-for="item in items"
        :key="item.event_id"
        :to="`/events/${encodeURIComponent(item.event_id)}`"
        class="group flex flex-col justify-between rounded-xl border border-slate-200 bg-white p-5 shadow-xs transition-all hover:border-slate-300 hover:shadow-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:border-slate-800 dark:bg-slate-900 dark:hover:border-slate-700 dark:focus-visible:outline-slate-100"
      >
        <div>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="rounded-full border border-slate-200 bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300">
              {{ resolveChannelLabel(item.channel_key, channels) }}
            </span>
            <time
              :datetime="item.updated_at"
              class="font-mono text-xs text-slate-500 dark:text-slate-400"
            >
              更新于 {{ formatDateTime(item.updated_at) }}
            </time>
          </div>

          <h2 class="mt-3 text-base font-semibold leading-snug text-slate-900 group-hover:text-indigo-700 dark:text-slate-100 dark:group-hover:text-indigo-300">
            {{ item.title }}
          </h2>

          <p
            v-if="item.summary_status === 'ready' && item.summary_lead"
            class="mt-2 line-clamp-2 text-sm leading-relaxed text-slate-600 dark:text-slate-400"
          >
            {{ item.summary_lead }}
          </p>

          <div v-else class="mt-2.5 flex flex-wrap items-center gap-2">
            <span
              :class="[
                'inline-flex items-center rounded-full border px-2.5 py-0.5 text-xs font-medium',
                SUMMARY_STATUS_META[item.summary_status].badgeClass,
              ]"
            >
              {{ SUMMARY_STATUS_META[item.summary_status].label }}
            </span>
            <span
              v-if="item.summary_lead"
              class="line-clamp-1 text-xs text-slate-500 dark:text-slate-400"
            >
              {{ item.summary_lead }}
            </span>
          </div>
        </div>

        <div class="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-slate-100 pt-3 dark:border-slate-800">
          <div class="flex flex-wrap items-center gap-1.5">
            <span
              v-for="src in visibleSources(item.source_names).shown"
              :key="src"
              class="rounded bg-slate-100 px-2 py-0.5 text-[11px] font-medium text-slate-700 dark:bg-slate-800 dark:text-slate-300"
            >
              {{ src }}
            </span>
            <span
              v-if="visibleSources(item.source_names).extra > 0"
              class="rounded bg-slate-100 px-2 py-0.5 text-[11px] text-slate-500 dark:bg-slate-800 dark:text-slate-400"
            >
              +{{ visibleSources(item.source_names).extra }}
            </span>
          </div>

          <div class="flex items-center gap-3 text-xs text-slate-500 dark:text-slate-400">
            <span>{{ item.distinct_sources }} 个信源</span>
            <span>{{ item.article_count }} 篇报道</span>
          </div>
        </div>
      </RouterLink>
    </div>

    <!-- Pagination -->
    <nav
      v-if="!loading && !errorMessage && total > 0"
      aria-label="事件列表分页"
      class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200 bg-white px-4 py-3 text-xs dark:border-slate-800 dark:bg-slate-900"
    >
      <span class="text-slate-600 dark:text-slate-400">
        第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条事件
      </span>

      <div class="flex items-center gap-2">
        <button
          type="button"
          :disabled="page <= 1"
          class="rounded-lg border border-slate-200 bg-slate-50 px-3 py-1.5 font-medium text-slate-700 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-45 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200 dark:hover:bg-slate-700"
          @click="goToPage(page - 1)"
        >
          上一页
        </button>
        <button
          type="button"
          :disabled="page >= totalPages"
          class="rounded-lg border border-slate-200 bg-slate-50 px-3 py-1.5 font-medium text-slate-700 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-45 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200 dark:hover:bg-slate-700"
          @click="goToPage(page + 1)"
        >
          下一页
        </button>
      </div>
    </nav>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import AdminEventBlockModal from '@/components/admin/AdminEventBlockModal.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchEvents } from '@/services/events';
import type { AdminEventBlockPayload } from '@/types/admin';
import type { EventListItem } from '@/types/events';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

const emit = defineEmits<{
  (e: 'updated'): void;
}>();

const PAGE_SIZE = 15;

const searchInput = ref('');
const activeQuery = ref('');
const directEventId = ref('');

const page = ref(1);
const total = ref(0);
const items = ref<EventListItem[]>([]);
const loading = ref(false);
const loaded = ref(false);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const modalOpen = ref(false);
const targetEventId = ref('');
const targetEventTitle = ref<string | null>(null);

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

async function loadEvents(targetPage = page.value): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchEvents({
      q: activeQuery.value || undefined,
      sort: 'latest',
      page: targetPage,
      page_size: PAGE_SIZE,
    });
    page.value = res.page;
    total.value = res.total;
    items.value = res.items;
    loaded.value = true;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载已放行事件列表失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  await loadEvents(page.value);
}

function handleSearch(): void {
  activeQuery.value = searchInput.value.trim();
  page.value = 1;
  void loadEvents(1);
}

function handleResetSearch(): void {
  searchInput.value = '';
  activeQuery.value = '';
  page.value = 1;
  void loadEvents(1);
}

function goToPage(nextPage: number): void {
  if (loading.value || nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) {
    return;
  }
  void loadEvents(nextPage);
}

function openBlockModal(eventId: string, title: string | null = null): void {
  const normalized = eventId.trim();
  if (!normalized) {
    feedback.value = { type: 'error', text: '请输入有效的事件 ID（如 evt_...）' };
    return;
  }
  targetEventId.value = normalized;
  targetEventTitle.value = title;
  modalOpen.value = true;
}

function handleDirectBlock(): void {
  const id = directEventId.value.trim();
  if (!id) {
    feedback.value = { type: 'error', text: '请先输入要应急下架的事件 ID' };
    return;
  }
  openBlockModal(id, null);
}

async function handleEventBlocked(res: AdminEventBlockPayload): Promise<void> {
  modalOpen.value = false;
  if (directEventId.value.trim() === res.event_id) {
    directEventId.value = '';
  }
  const syncText = res.qdrant_sync_queued
    ? `已派发向量清理指令${res.command_id ? `（${res.command_id}）` : ''}`
    : 'MongoDB 已同步置为 blocked';
  feedback.value = {
    type: 'success',
    text: res.already_blocked
      ? `事件 ${res.event_id} 已处于不可逆拦截状态（同步关联原文 ${res.articles_blocked} 篇，${syncText}）`
      : `已不可逆下架事件 ${res.event_id}（原因：${res.safety_reason}，拦截关联原文 ${res.articles_blocked} 篇，${syncText}）`,
  };
  emit('updated');
  await loadEvents(page.value);
}

onMounted(() => {
  void loadEvents(1);
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <FeedbackBanner v-if="loadError && loaded" type="error" :text="loadError" :dismissible="false">
      <template #actions>
        <button
          type="button"
          class="shrink-0 font-medium underline hover:opacity-80"
          @click="loadEvents(page)"
        >
          重试
        </button>
      </template>
    </FeedbackBanner>

    <!-- Direct Event ID Emergency Block Card -->
    <section class="ph-card rounded-xl p-5">
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="min-w-0">
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">按事件 ID 快捷应急下架</h2>
          <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
            直接输入事件或事件簇 ID（如
            <code class="font-mono text-[var(--ph-text-secondary)]">evt_...</code
            >）立即执行四端联动不可逆拦截
          </p>
        </div>
      </div>

      <form class="mt-3.5 flex flex-wrap items-center gap-2.5" @submit.prevent="handleDirectBlock">
        <label for="moderation-direct-event-id" class="sr-only">事件 ID</label>
        <input
          id="moderation-direct-event-id"
          v-model="directEventId"
          type="text"
          spellcheck="false"
          placeholder="输入事件 ID（如 evt_123456）"
          class="min-w-[220px] flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 font-mono text-xs text-[var(--ph-text)] placeholder:font-sans placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-danger)] focus:outline-none"
        />
        <button
          type="submit"
          class="shrink-0 rounded-xl border border-[var(--ph-danger)]/45 bg-[var(--ph-danger-soft)] px-4 py-2 text-xs font-semibold text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)]"
        >
          应急下架
        </button>
      </form>
    </section>

    <!-- Search Passed Events Bar -->
    <section class="ph-card rounded-xl p-5 space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="min-w-0">
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">已放行事件检索与管控</h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            共 {{ total }} 条公开事件，下架后立即从广场、事件详情、原文集合与向量索引不可逆移除
          </p>
        </div>

        <form class="flex flex-wrap items-center gap-2" @submit.prevent="handleSearch">
          <label for="moderation-search-q" class="sr-only">搜索已放行事件关键词</label>
          <input
            id="moderation-search-q"
            v-model="searchInput"
            type="search"
            placeholder="按标题或关键词检索..."
            class="w-56 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
          <button
            type="submit"
            :disabled="loading"
            class="rounded-xl bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-medium text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50 dark:text-[#0f1414]"
          >
            检索
          </button>
          <button
            v-if="activeQuery || searchInput"
            type="button"
            :disabled="loading"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
            @click="handleResetSearch"
          >
            重置
          </button>
        </form>
      </div>

      <!-- Loading Skeleton -->
      <div v-if="loading && !loaded" class="space-y-2" aria-busy="true">
        <div
          v-for="idx in 6"
          :key="idx"
          class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <!-- Initial Error -->
      <div
        v-else-if="loadError && !loaded"
        class="rounded-xl border border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm text-[var(--ph-text)]">{{ loadError }}</p>
        <button
          type="button"
          class="mt-3 rounded-xl border border-[var(--ph-border-strong)] px-4 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadEvents(1)"
        >
          重试
        </button>
      </div>

      <!-- Empty State -->
      <div
        v-else-if="items.length === 0"
        class="rounded-xl border border-dashed border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm font-medium text-[var(--ph-text)]">未检索到符合条件的公开事件</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          可更换关键词重试，或使用上方「按事件 ID 快捷应急下架」直接处理指定事件
        </p>
      </div>

      <!-- Table -->
      <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[740px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-3">事件标题 / ID</th>
                <th class="px-3 py-3">频道</th>
                <th class="px-3 py-3 text-right">媒体 / 报道</th>
                <th class="px-3 py-3 whitespace-nowrap">更新时间</th>
                <th class="px-4 py-3 text-right">管控操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="item in items"
                :key="item.event_id"
                class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
              >
                <td class="max-w-[360px] px-4 py-3">
                  <RouterLink
                    :to="`/events/${encodeURIComponent(item.event_id)}`"
                    class="line-clamp-2 font-medium text-[var(--ph-text)] transition-colors hover:text-[var(--ph-accent)]"
                  >
                    {{ item.title }}
                  </RouterLink>
                  <p class="mt-0.5 font-mono text-[11px] text-[var(--ph-text-muted)]">
                    {{ item.event_id }}
                  </p>
                </td>
                <td class="px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ resolveChannelLabel(item.channel_key) }}
                </td>
                <td
                  class="ph-tabular px-3 py-3 text-right whitespace-nowrap text-[var(--ph-text-secondary)]"
                >
                  {{ item.distinct_sources }} 家 / {{ item.article_count }} 篇
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.updated_at) }}
                </td>
                <td class="px-4 py-3 text-right whitespace-nowrap">
                  <button
                    type="button"
                    class="rounded-lg border border-[var(--ph-danger)]/45 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)]"
                    @click="openBlockModal(item.event_id, item.title)"
                  >
                    应急下架
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <PaginationBar
        v-if="loaded && total > 0"
        :page="page"
        :total-pages="totalPages"
        :total="total"
        :loading="loading"
        @change="goToPage"
      />
    </section>

    <AdminEventBlockModal
      :open="modalOpen"
      :event-id="targetEventId"
      :event-title="targetEventTitle"
      id-prefix="admin-block"
      @close="modalOpen = false"
      @blocked="handleEventBlocked"
    />
  </div>
</template>

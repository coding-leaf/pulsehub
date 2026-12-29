<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import EventCompareModal from '@/components/library/EventCompareModal.vue';
import LibraryEditModal from '@/components/library/LibraryEditModal.vue';
import LibraryGroupsPanel from '@/components/library/LibraryGroupsPanel.vue';
import QaAskPanel from '@/components/QaAskPanel.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  deleteLibraryItem,
  exportLibraryMarkdown,
  fetchLibraryItems,
  updateLibraryItem,
} from '@/services/library';
import { useChannelsStore } from '@/stores/channels';
import { useLibraryStore } from '@/stores/library';
import type { LibraryFolderCount, SavedEventItem } from '@/types/library';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const PAGE_SIZE = 20;
const MAX_REPORT_EVENTS = 12;

const router = useRouter();
const channelsStore = useChannelsStore();
const libraryStore = useLibraryStore();

const items = ref<SavedEventItem[]>([]);
const total = ref(0);
const folders = ref<LibraryFolderCount[]>([]);
const allTags = ref<string[]>([]);
const page = ref(1);

const loading = ref(true);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const selectedFolder = ref('');
const selectedTag = ref('');
const pinnedOnly = ref(false);
const searchInput = ref('');
const activeQuery = ref('');

const selectedIds = ref<Set<string>>(new Set());
const exporting = ref(false);
const busyItemIds = ref<Record<string, boolean>>({});
const confirmingDeleteId = ref<string | null>(null);

const editModalOpen = ref(false);
const editingItem = ref<SavedEventItem | null>(null);
const compareModalOpen = ref(false);
const compareTarget = ref<{ eventIds: string[]; titles: string[] } | null>(null);
const qaOpen = ref(false);
const viewMode = ref<'list' | 'groups'>('list');
const groupsPanelRef = ref<InstanceType<typeof LibraryGroupsPanel> | null>(null);

const selectedEventIds = computed(() =>
  items.value.filter((item) => selectedIds.value.has(item.saved_id)).map((item) => item.event_id),
);

const selectedEventTitles = computed(() =>
  items.value
    .filter((item) => selectedIds.value.has(item.saved_id))
    .map((item) => item.event.title),
);

const activeCompareEventIds = computed(
  () => compareTarget.value?.eventIds ?? selectedEventIds.value,
);

const activeCompareEventTitles = computed(
  () => compareTarget.value?.titles ?? selectedEventTitles.value,
);

const canCompare = computed(
  () => selectedEventIds.value.length >= 2 && selectedEventIds.value.length <= 5,
);

const canGenerateReport = computed(
  () => selectedEventIds.value.length >= 1 && selectedEventIds.value.length <= MAX_REPORT_EVENTS,
);

const qaScopeId = computed(() => selectedFolder.value || 'all');

const qaPlaceholder = computed(() =>
  qaScopeId.value === 'all'
    ? '针对收藏夹里的事件提问，例如：主要涉及哪些主题？'
    : '针对当前分组事件提问，例如：这些事件有哪些共性进展？',
);

const qaStarterQuestions = computed(() =>
  qaScopeId.value === 'all'
    ? [
        '帮我梳理收藏夹里有哪些主要主题？',
        '目前披露了哪些关键数据或时间节点？',
        '有哪些值得持续跟踪的后续进展？',
      ]
    : [
        '这些收藏事件有哪些共性进展？',
        '目前披露了哪些关键数据或时间节点？',
        '有哪些值得持续跟踪的后续进展？',
      ],
);

const exportButtonLabel = computed(() => {
  if (exporting.value) return '导出中…';
  if (selectedCount.value > 0) return `导出专题简报 (${selectedCount.value})`;
  if (selectedFolder.value !== '') return '导出专题简报 (.md)';
  return '导出情报汇编 (.md)';
});

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

const folderNames = computed(() => folders.value.map((f) => f.name));

const selectedCount = computed(() => selectedIds.value.size);

const totalSavedCount = computed(() =>
  folders.value.reduce((sum, f) => sum + f.count, 0) || total.value,
);

const hasActiveFilter = computed(
  () =>
    selectedFolder.value !== '' ||
    selectedTag.value !== '' ||
    pinnedOnly.value ||
    activeQuery.value !== '',
);

async function loadLibrary(targetPage = page.value): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchLibraryItems({
      folder: selectedFolder.value || undefined,
      tag: selectedTag.value || undefined,
      q: activeQuery.value || undefined,
      pinned_only: pinnedOnly.value || undefined,
      page: targetPage,
      page_size: PAGE_SIZE,
    });
    items.value = res.items;
    total.value = res.total;
    folders.value = res.folders;
    allTags.value = res.all_tags;
    page.value = targetPage;
    for (const saved of res.items) {
      libraryStore.markSaved(saved);
    }
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载情报库失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

function selectFolder(folder: string): void {
  if (selectedFolder.value === folder) return;
  selectedFolder.value = folder;
  selectedIds.value = new Set();
  void loadLibrary(1);
}

function selectTag(tag: string): void {
  selectedTag.value = selectedTag.value === tag ? '' : tag;
  selectedIds.value = new Set();
  void loadLibrary(1);
}

function togglePinnedOnly(): void {
  pinnedOnly.value = !pinnedOnly.value;
  selectedIds.value = new Set();
  void loadLibrary(1);
}

function handleSearch(): void {
  activeQuery.value = searchInput.value.trim();
  selectedIds.value = new Set();
  void loadLibrary(1);
}

function resetFilters(): void {
  selectedFolder.value = '';
  selectedTag.value = '';
  pinnedOnly.value = false;
  searchInput.value = '';
  activeQuery.value = '';
  selectedIds.value = new Set();
  void loadLibrary(1);
}

function toggleSelect(savedId: string): void {
  const next = new Set(selectedIds.value);
  if (next.has(savedId)) next.delete(savedId);
  else next.add(savedId);
  selectedIds.value = next;
}

function clearSelection(): void {
  selectedIds.value = new Set();
}

function handleGenerateReport(): void {
  if (!canGenerateReport.value) return;
  void router.push({
    path: '/reports',
    query: {
      create: '1',
      eventIds: selectedEventIds.value.join(','),
    },
  });
}

function openEditModal(item: SavedEventItem): void {
  editingItem.value = item;
  editModalOpen.value = true;
}

function handleItemSaved(updated: SavedEventItem): void {
  editModalOpen.value = false;
  editingItem.value = null;
  libraryStore.markSaved(updated);
  feedback.value = { type: 'success', text: `已更新「${updated.event.title}」的收藏信息` };
  void loadLibrary(page.value);
}

async function handleTogglePin(item: SavedEventItem): Promise<void> {
  if (busyItemIds.value[item.saved_id]) return;
  busyItemIds.value = { ...busyItemIds.value, [item.saved_id]: true };
  try {
    const updated = await updateLibraryItem(item.saved_id, { pinned: !item.pinned });
    libraryStore.markSaved(updated);
    feedback.value = {
      type: 'success',
      text: updated.pinned ? '已置顶该条收藏' : '已取消置顶',
    };
    await loadLibrary(page.value);
  } catch (err) {
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '更新置顶状态失败') };
  } finally {
    const next = { ...busyItemIds.value };
    delete next[item.saved_id];
    busyItemIds.value = next;
  }
}

async function confirmRemoveItem(item: SavedEventItem): Promise<void> {
  if (busyItemIds.value[item.saved_id]) return;
  busyItemIds.value = { ...busyItemIds.value, [item.saved_id]: true };
  try {
    await deleteLibraryItem(item.saved_id);
    libraryStore.unmarkEvent(item.event_id);
    confirmingDeleteId.value = null;
    const nextSelected = new Set(selectedIds.value);
    nextSelected.delete(item.saved_id);
    selectedIds.value = nextSelected;
    feedback.value = { type: 'success', text: `已移除「${item.event.title}」` };
    await loadLibrary(page.value);
  } catch (err) {
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '移除收藏失败') };
  } finally {
    const next = { ...busyItemIds.value };
    delete next[item.saved_id];
    busyItemIds.value = next;
  }
}

function openBatchCompare(): void {
  if (!canCompare.value) return;
  compareTarget.value = null;
  compareModalOpen.value = true;
}

function handleGroupCompare(eventIds: string[], titles: string[]): void {
  compareTarget.value = { eventIds, titles };
  compareModalOpen.value = true;
}

function closeCompareModal(): void {
  compareModalOpen.value = false;
  compareTarget.value = null;
}

async function handleExportGroup(savedIds: string[], suggestedLabel: string): Promise<void> {
  if (exporting.value || savedIds.length === 0) return;
  exporting.value = true;
  feedback.value = null;
  try {
    await exportLibraryMarkdown({ saved_ids: savedIds, title: suggestedLabel }, suggestedLabel);
    feedback.value = {
      type: 'success',
      text: `已导出「${suggestedLabel}」（${savedIds.length} 条）`,
    };
  } catch (err) {
    feedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '导出本组简报失败，请稍后重试', {
        quotaExceeded: '今日导出次数已达上限，请明天再试',
      }),
    };
  } finally {
    exporting.value = false;
  }
}

function handleRelatedSaved(): void {
  void loadLibrary(page.value);
  void groupsPanelRef.value?.reload();
}

async function handleExportBrief(): Promise<void> {
  if (exporting.value || items.value.length === 0) return;
  exporting.value = true;
  feedback.value = null;
  try {
    const ids = Array.from(selectedIds.value);
    const isFullAnthology = ids.length === 0 && !selectedFolder.value;
    const displayTitle = isFullAnthology
      ? '个人情报库汇编'
      : selectedFolder.value
        ? `${selectedFolder.value}专题简报`
        : '专题情报简报';
    const requestPayload =
      ids.length > 0
        ? { saved_ids: ids, title: displayTitle }
        : isFullAnthology
          ? {}
          : { folder: selectedFolder.value, title: displayTitle };
    await exportLibraryMarkdown(requestPayload, displayTitle);
    feedback.value = {
      type: 'success',
      text: ids.length > 0 ? `已导出所选 ${ids.length} 条情报简报` : `已导出「${displayTitle}」`,
    };
  } catch (err) {
    feedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '导出专题简报失败，请稍后重试', {
        quotaExceeded: '今日导出次数已达上限，请明天再试',
      }),
    };
  } finally {
    exporting.value = false;
  }
}

onMounted(() => {
  void channelsStore.ensureLoaded();
  void loadLibrary(1);
});
</script>

<template>
  <div class="mx-auto max-w-[960px] space-y-6">
    <!-- Header -->
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">情报库</h1>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          data-testid="library-qa-toggle-btn"
          :aria-expanded="qaOpen"
          :class="[
            'rounded-xl border px-3.5 py-2 text-xs font-medium transition-colors',
            qaOpen
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border-strong)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
          ]"
          @click="qaOpen = !qaOpen"
        >
          情报库 AI 问答
        </button>

        <RouterLink
          to="/reports"
          data-testid="goto-reports-link"
          class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
        >
          前往研报工坊
        </RouterLink>

        <button
          type="button"
          data-testid="export-library-btn"
          :disabled="exporting || items.length === 0"
          class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-50"
          @click="handleExportBrief"
        >
          {{ exportButtonLabel }}
        </button>
      </div>
    </header>

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <!-- Filter Controls -->
    <section class="ph-card space-y-3 rounded-xl p-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <!-- Folder Pills -->
        <div role="group" aria-label="分组筛选" class="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            data-testid="folder-pill-all"
            :aria-pressed="selectedFolder === ''"
            :class="[
              'rounded-lg border px-2.5 py-1 text-xs transition-colors',
              selectedFolder === ''
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="selectFolder('')"
          >
            全部 ({{ totalSavedCount }})
          </button>
          <button
            v-for="folder in folders"
            :key="folder.name"
            type="button"
            :data-testid="`folder-pill-${folder.name}`"
            :aria-pressed="selectedFolder === folder.name"
            :class="[
              'rounded-lg border px-2.5 py-1 text-xs transition-colors',
              selectedFolder === folder.name
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="selectFolder(folder.name)"
          >
            {{ folder.name }} ({{ folder.count }})
          </button>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <div
            role="group"
            aria-label="视图切换"
            class="inline-flex rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] p-0.5"
          >
            <button
              type="button"
              data-testid="library-view-list"
              :aria-pressed="viewMode === 'list'"
              :class="[
                'rounded-md px-2.5 py-1 text-xs font-medium transition-colors',
                viewMode === 'list'
                  ? 'bg-[var(--ph-surface)] text-[var(--ph-accent)] shadow-xs'
                  : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="viewMode = 'list'"
            >
              列表视图
            </button>
            <button
              type="button"
              data-testid="library-view-groups"
              :aria-pressed="viewMode === 'groups'"
              :class="[
                'rounded-md px-2.5 py-1 text-xs font-medium transition-colors',
                viewMode === 'groups'
                  ? 'bg-[var(--ph-surface)] text-[var(--ph-accent)] shadow-xs'
                  : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="viewMode = 'groups'"
            >
              关联聚组
            </button>
          </div>

          <button
            v-if="viewMode === 'list'"
            type="button"
            role="switch"
            :aria-checked="pinnedOnly"
            data-testid="pinned-only-toggle"
            :class="[
              'rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors',
              pinnedOnly
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="togglePinnedOnly"
          >
            仅看置顶
          </button>
        </div>
      </div>

      <div
        v-if="viewMode === 'list'"
        class="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3"
      >
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            v-for="tag in allTags"
            :key="tag"
            type="button"
            :aria-pressed="selectedTag === tag"
            :class="[
              'rounded-md px-2 py-0.5 text-xs font-medium transition-colors',
              selectedTag === tag
                ? 'bg-[var(--ph-accent)] text-[var(--ph-on-accent)]'
                : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
            ]"
            @click="selectTag(tag)"
          >
            # {{ tag }}
          </button>
        </div>

        <form class="flex flex-wrap items-center gap-2" @submit.prevent="handleSearch">
          <label for="library-search" class="sr-only">搜索情报库</label>
          <input
            id="library-search"
            v-model="searchInput"
            type="search"
            placeholder="搜索标题、标签或备注…"
            class="ph-input w-48 rounded-lg px-3 py-1.5 text-xs"
          />
          <button
            type="submit"
            class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          >
            搜索
          </button>
          <button
            v-if="hasActiveFilter"
            type="button"
            class="rounded-lg px-2 py-1.5 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
            @click="resetFilters"
          >
            重置
          </button>
        </form>
      </div>
    </section>

    <!-- Batch Selection Bar -->
    <div
      v-if="viewMode === 'list' && selectedCount > 0"
      data-testid="library-batch-bar"
      class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-accent)]/35 bg-[var(--ph-accent-soft)] px-4 py-2.5 text-xs"
    >
      <div class="flex flex-wrap items-center gap-2">
        <span class="font-medium text-[var(--ph-accent)]">已选择 {{ selectedCount }} 条情报</span>
        <span
          v-if="selectedEventIds.length > MAX_REPORT_EVENTS"
          class="text-[var(--ph-warning)]"
        >
          单份研报最多选择 {{ MAX_REPORT_EVENTS }} 起事件
        </span>
        <span
          v-else-if="selectedCount >= 2"
          data-testid="library-batch-cohesion-hint"
          class="text-[var(--ph-text-secondary)]"
        >
          不确定所选是否相关？可切至
          <button
            type="button"
            class="font-medium text-[var(--ph-accent)] underline underline-offset-2"
            @click="viewMode = 'groups'"
          >
            「关联聚组」
          </button>
          查看
        </span>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          data-testid="library-generate-report-btn"
          :disabled="!canGenerateReport"
          :title="
            selectedEventIds.length > MAX_REPORT_EVENTS
              ? `单份研报最多选择 ${MAX_REPORT_EVENTS} 起事件`
              : undefined
          "
          class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-surface)] px-3 py-1 font-semibold text-[var(--ph-accent)] hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
          @click="handleGenerateReport"
        >
          生成专题研报 ({{ selectedEventIds.length }}/{{ MAX_REPORT_EVENTS }})
        </button>
        <button
          type="button"
          data-testid="open-compare-btn"
          :disabled="!canCompare"
          class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-surface)] px-3 py-1 font-semibold text-[var(--ph-accent)] hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
          @click="openBatchCompare"
        >
          AI 横向对比 ({{ selectedEventIds.length }}/5)
        </button>
        <button
          type="button"
          :disabled="exporting"
          class="rounded-lg bg-[var(--ph-accent)] px-3 py-1 font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
          @click="handleExportBrief"
        >
          导出专题简报 (.md)
        </button>
        <button
          type="button"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="clearSelection"
        >
          取消选择
        </button>
      </div>
    </div>

    <!-- Collapsible Library AI Q&A Panel -->
    <QaAskPanel
      v-if="qaOpen"
      data-testid="library-qa-panel"
      scope-type="library"
      :scope-id="qaScopeId"
      title="情报库 AI 问答"
      :placeholder="qaPlaceholder"
      :starter-questions="qaStarterQuestions"
      compact
    />

    <!-- Groups View -->
    <LibraryGroupsPanel
      v-if="viewMode === 'groups'"
      ref="groupsPanelRef"
      :folder="selectedFolder"
      :exporting="exporting"
      @compare="handleGroupCompare"
      @export-group="handleExportGroup"
      @saved="handleRelatedSaved"
    />

    <!-- Loading Skeleton -->
    <div v-else-if="loading" class="space-y-3" aria-busy="true">
      <div v-for="idx in 3" :key="idx" class="ph-card h-32 animate-pulse rounded-xl p-5" />
    </div>

    <!-- Error -->
    <PhStateCard v-else-if="loadError" variant="error" :title="loadError">
      <template #actions>
        <button type="button" class="ph-btn ph-btn-secondary" @click="loadLibrary(page)">
          重新加载
        </button>
      </template>
    </PhStateCard>

    <!-- Empty State -->
    <PhStateCard
      v-else-if="items.length === 0"
      data-testid="library-empty-state"
      variant="empty"
      :title="hasActiveFilter ? '当前筛选条件下暂无收藏' : '情报库还是空的'"
      :description="
        hasActiveFilter
          ? '可切换分组或清空关键词后重试'
          : '在热点广场或事件详情页点击「收藏」，即可归档事件并记录个人批注'
      "
    >
      <template #actions>
        <button
          v-if="hasActiveFilter"
          type="button"
          class="ph-btn ph-btn-secondary"
          @click="resetFilters"
        >
          重置筛选
        </button>
        <RouterLink
          v-else
          to="/"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
        >
          前往热点广场
        </RouterLink>
      </template>
    </PhStateCard>

    <!-- Saved Event Cards -->
    <div v-else class="space-y-3" data-testid="library-items-list">
      <article
        v-for="item in items"
        :key="item.saved_id"
        :data-testid="`library-item-${item.saved_id}`"
        class="ph-card-interactive rounded-xl p-5"
      >
        <div class="flex items-start gap-3">
          <input
            type="checkbox"
            :checked="selectedIds.has(item.saved_id)"
            :aria-label="`选择 ${item.event.title}`"
            :data-testid="`select-item-${item.saved_id}`"
            class="mt-1 h-4 w-4 shrink-0 accent-[var(--ph-accent)]"
            @change="toggleSelect(item.saved_id)"
          />

          <div class="min-w-0 flex-1 space-y-2">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-2 text-[11px]">
                <span
                  v-if="item.pinned"
                  class="rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-semibold text-[var(--ph-accent)]"
                >
                  置顶
                </span>
                <span class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]">
                  {{ item.folder }}
                </span>
                <span class="font-medium text-[var(--ph-accent)]">
                  {{ channelsStore.resolveLabel(item.event.channel_key) }}
                </span>
                <span class="ph-tabular text-[var(--ph-text-muted)]">
                  {{ item.event.source_count }} 家媒体 · 热度 {{ item.event.heat_score.toFixed(0) }}
                </span>
              </div>

              <time class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                {{ formatDateTime(item.updated_at) }}
              </time>
            </div>

            <RouterLink
              :to="`/events/${encodeURIComponent(item.event_id)}`"
              class="block text-base font-semibold leading-snug text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
            >
              {{ item.event.title }}
            </RouterLink>

            <p
              v-if="item.event.summary_lead"
              class="line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
            >
              {{ stripInlineCiteTags(item.event.summary_lead) }}
            </p>

            <p
              v-if="item.note"
              data-testid="library-item-note"
              class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3 py-2 text-xs leading-relaxed text-[var(--ph-text)]"
            >
              {{ item.note }}
            </p>

            <div class="flex flex-wrap items-center justify-between gap-2 pt-1">
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  v-for="tag in item.tags"
                  :key="tag"
                  class="rounded bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
                >
                  # {{ tag }}
                </span>
              </div>

              <div class="flex items-center gap-1.5">
                <button
                  type="button"
                  :disabled="Boolean(busyItemIds[item.saved_id])"
                  class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                  @click="handleTogglePin(item)"
                >
                  {{ item.pinned ? '取消置顶' : '置顶' }}
                </button>
                <button
                  type="button"
                  :data-testid="`edit-item-${item.saved_id}`"
                  class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                  @click="openEditModal(item)"
                >
                  编辑
                </button>

                <template v-if="confirmingDeleteId === item.saved_id">
                  <button
                    type="button"
                    :disabled="Boolean(busyItemIds[item.saved_id])"
                    class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-xs font-semibold text-[var(--ph-on-danger)] hover:opacity-90 disabled:opacity-50"
                    @click="confirmRemoveItem(item)"
                  >
                    确认移除
                  </button>
                  <button
                    type="button"
                    class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-xs text-[var(--ph-text-muted)]"
                    @click="confirmingDeleteId = null"
                  >
                    取消
                  </button>
                </template>
                <button
                  v-else
                  type="button"
                  class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-muted)] hover:border-[var(--ph-danger)]/40 hover:text-[var(--ph-danger)]"
                  @click="confirmingDeleteId = item.saved_id"
                >
                  移除
                </button>
              </div>
            </div>
          </div>
        </div>
      </article>
    </div>

    <PaginationBar
      v-if="viewMode === 'list' && !loading && !loadError && totalPages > 1"
      :page="page"
      :total-pages="totalPages"
      :total="total"
      @change="loadLibrary"
    />

    <EventCompareModal
      :open="compareModalOpen"
      :event-ids="activeCompareEventIds"
      :event-titles="activeCompareEventTitles"
      @close="closeCompareModal"
    />

    <LibraryEditModal
      v-if="editingItem"
      :open="editModalOpen"
      :event-id="editingItem.event_id"
      :event-title="editingItem.event.title"
      :item="editingItem"
      :folders="folderNames"
      @close="
        editModalOpen = false;
        editingItem = null;
      "
      @saved="handleItemSaved"
    />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { useChannelsStore } from '@/stores/channels';
import type { LibraryGroupItem, LibraryGroupsPayload, LibraryTopicGroup, SavedEventItem } from '@/types/library';

const props = withDefaults(
  defineProps<{
    groupsPayload: LibraryGroupsPayload | null;
    savedEvents: SavedEventItem[];
    selectedIds: ReadonlySet<string>;
    extraPreselectedIds: readonly string[];
    disabled?: boolean;
    maxSelected?: number;
  }>(),
  {
    disabled: false,
    maxSelected: 12,
  },
);

const emit = defineEmits<{
  'toggle-event': [eventId: string];
  'toggle-group': [eventIds: string[]];
}>();

const channelsStore = useChannelsStore();

const hasGroupedData = computed(() => {
  if (!props.groupsPayload) return false;
  const groups = Array.isArray(props.groupsPayload.groups) ? props.groupsPayload.groups : [];
  const outliers = Array.isArray(props.groupsPayload.outliers) ? props.groupsPayload.outliers : [];
  return groups.length > 0 || outliers.length > 0;
});

const isEmpty = computed(
  () =>
    !hasGroupedData.value &&
    props.savedEvents.length === 0 &&
    props.extraPreselectedIds.length === 0,
);

function formatSimilarityPercent(score: number): string {
  const clamped = Math.max(0, Math.min(1, Number.isFinite(score) ? score : 0));
  return `${Math.round(clamped * 100)}%`;
}

function isGroupAllSelected(group: LibraryTopicGroup): boolean {
  if (group.items.length === 0) return false;
  return group.items.every((item) => props.selectedIds.has(item.event_id));
}

function isEventDisabled(eventId: string): boolean {
  return props.disabled || (!props.selectedIds.has(eventId) && props.selectedIds.size >= props.maxSelected);
}

function handleToggleGroup(group: LibraryTopicGroup): void {
  if (props.disabled || group.items.length === 0) return;
  emit(
    'toggle-group',
    group.items.map((item) => item.event_id),
  );
}

function formatMetaTags(item: LibraryGroupItem | SavedEventItem): string[] {
  return Array.isArray(item.tags) ? item.tags.slice(0, 4) : [];
}
</script>

<template>
  <div class="space-y-2.5" data-testid="report-event-source-picker">
    <!-- Preserved overflow preselected IDs (outside first 50 loaded items) -->
    <div
      v-if="extraPreselectedIds.length > 0"
      data-testid="report-extra-preselected-notice"
      class="rounded-xl border border-[var(--ph-accent)]/35 bg-[var(--ph-accent-soft)] px-3 py-2 text-xs text-[var(--ph-text)]"
    >
      <p class="font-medium text-[var(--ph-accent)]">
        已保留 {{ extraPreselectedIds.length }} 条未在前 50 条显示的预选事件
      </p>
      <div class="mt-1.5 flex flex-wrap gap-1.5">
        <span
          v-for="id in extraPreselectedIds"
          :key="id"
          class="inline-flex items-center gap-1 rounded-md bg-[var(--ph-surface)] px-2 py-0.5 font-mono text-[11px] text-[var(--ph-text-secondary)]"
        >
          <span>{{ id }}</span>
          <button
            type="button"
            :disabled="disabled"
            :aria-label="`取消预选事件 ${id}`"
            class="opacity-70 hover:text-[var(--ph-danger)] hover:opacity-100 disabled:opacity-40"
            @click="emit('toggle-event', id)"
          >
            ×
          </button>
        </span>
      </div>
    </div>

    <!-- Empty -->
    <div
      v-if="isEmpty"
      class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-5 text-center text-xs text-[var(--ph-text-muted)]"
    >
      情报库暂无收藏事件。可先前往热点广场收藏事件，或切换为「从主题雷达生成」。
    </div>

    <!-- Grouped Picker -->
    <div
      v-else-if="hasGroupedData && groupsPayload"
      class="ph-scroll max-h-64 space-y-3 overflow-y-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-2.5"
    >
      <!-- Topic Groups -->
      <section v-if="groupsPayload.groups.length > 0" class="space-y-2" aria-label="关联专题组">
        <p class="px-1 text-[11px] font-semibold text-[var(--ph-text-secondary)]">关联专题组</p>
        <div
          v-for="group in groupsPayload.groups"
          :key="group.group_id"
          :data-testid="`report-group-${group.group_id}`"
          class="space-y-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] p-2.5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex min-w-0 flex-wrap items-center gap-1.5">
              <span class="text-xs font-semibold text-[var(--ph-text)]">
                {{ group.suggested_label }}
              </span>
              <span class="ph-tabular rounded bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]">
                {{ formatSimilarityPercent(group.avg_similarity) }}
              </span>
              <span
                v-for="kw in group.shared_keywords.slice(0, 4)"
                :key="kw"
                class="rounded bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[10px] text-[var(--ph-text-secondary)]"
              >
                {{ kw }}
              </span>
            </div>
            <button
              type="button"
              :data-testid="`report-group-toggle-${group.group_id}`"
              :disabled="
                disabled ||
                (!isGroupAllSelected(group) &&
                  selectedIds.size >= maxSelected &&
                  !group.items.some((item) => selectedIds.has(item.event_id)))
              "
              class="shrink-0 rounded-md border border-[var(--ph-accent)]/40 bg-[var(--ph-surface)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)] hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
              @click="handleToggleGroup(group)"
            >
              {{ isGroupAllSelected(group) ? '取消本组' : '全选本组' }}
            </button>
          </div>

          <div class="space-y-1 pt-0.5">
            <label
              v-for="item in group.items"
              :key="item.saved_id"
              :class="[
                'flex cursor-pointer items-start gap-2 rounded-lg border px-2.5 py-1.5 text-xs transition-colors',
                selectedIds.has(item.event_id)
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-transparent hover:border-[var(--ph-border-strong)]',
              ]"
            >
              <input
                type="checkbox"
                :data-testid="`report-source-event-${item.event_id}`"
                :checked="selectedIds.has(item.event_id)"
                :disabled="isEventDisabled(item.event_id)"
                class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
                @change="emit('toggle-event', item.event_id)"
              />
              <div class="min-w-0 flex-1">
                <p class="truncate font-medium text-[var(--ph-text)]">{{ item.title }}</p>
                <div class="mt-0.5 flex flex-wrap items-center gap-1.5 text-[10px] text-[var(--ph-text-muted)]">
                  <span class="rounded bg-[var(--ph-surface-subtle)] px-1 py-0.5 text-[var(--ph-text-secondary)]">
                    {{ item.folder }}
                  </span>
                  <span>{{ channelsStore.resolveLabel(item.channel_key) }}</span>
                  <span class="ph-tabular">{{ item.source_count }} 家媒体</span>
                  <span
                    v-for="tag in formatMetaTags(item)"
                    :key="tag"
                    class="rounded bg-[var(--ph-accent-soft)] px-1 py-0.5 text-[var(--ph-accent)]"
                  >
                    # {{ tag }}
                  </span>
                </div>
              </div>
            </label>
          </div>
        </div>
      </section>

      <!-- Outliers -->
      <section
        v-if="groupsPayload.outliers.length > 0"
        data-testid="report-outliers-section"
        class="space-y-1.5"
        aria-label="独立事件（暂无明显关联）"
      >
        <div class="flex flex-wrap items-baseline justify-between gap-1 px-1">
          <p class="text-[11px] font-semibold text-[var(--ph-text-secondary)]">
            独立事件（暂无明显关联）
          </p>
          <span class="text-[10px] text-[var(--ph-text-muted)]">
            与库内其他收藏暂无明显共性
          </span>
        </div>

        <div class="space-y-1">
          <label
            v-for="item in groupsPayload.outliers"
            :key="item.saved_id"
            :class="[
              'flex cursor-pointer items-start gap-2.5 rounded-lg border px-3 py-2 text-xs transition-colors',
              selectedIds.has(item.event_id)
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                : 'border-transparent bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)]',
            ]"
          >
            <input
              type="checkbox"
              :data-testid="`report-source-event-${item.event_id}`"
              :checked="selectedIds.has(item.event_id)"
              :disabled="isEventDisabled(item.event_id)"
              class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
              @change="emit('toggle-event', item.event_id)"
            />
            <div class="min-w-0 flex-1">
              <p class="truncate font-medium text-[var(--ph-text)]">{{ item.title }}</p>
              <div class="mt-0.5 flex flex-wrap items-center gap-1.5 text-[10px] text-[var(--ph-text-muted)]">
                <span class="rounded bg-[var(--ph-surface-subtle)] px-1 py-0.5 text-[var(--ph-text-secondary)]">
                  {{ item.folder }}
                </span>
                <span>{{ channelsStore.resolveLabel(item.channel_key) }}</span>
                <span class="ph-tabular">{{ item.source_count }} 家媒体</span>
                <span
                  v-for="tag in formatMetaTags(item)"
                  :key="tag"
                  class="rounded bg-[var(--ph-accent-soft)] px-1 py-0.5 text-[var(--ph-accent)]"
                >
                  # {{ tag }}
                </span>
              </div>
            </div>
          </label>
        </div>
      </section>
    </div>

    <!-- Flat Fallback when groups API is unavailable -->
    <div
      v-else
      data-testid="report-flat-fallback-list"
      class="ph-scroll max-h-56 space-y-1.5 overflow-y-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-2"
    >
      <label
        v-for="item in savedEvents"
        :key="item.saved_id"
        :class="[
          'flex cursor-pointer items-start gap-2.5 rounded-lg border px-3 py-2 text-xs transition-colors',
          selectedIds.has(item.event_id)
            ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : 'border-transparent bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)]',
        ]"
      >
        <input
          type="checkbox"
          :data-testid="`report-source-event-${item.event_id}`"
          :checked="selectedIds.has(item.event_id)"
          :disabled="isEventDisabled(item.event_id)"
          class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
          @change="emit('toggle-event', item.event_id)"
        />
        <div class="min-w-0 flex-1">
          <p class="truncate font-medium text-[var(--ph-text)]">
            {{ item.event.title }}
          </p>
          <div class="mt-0.5 flex flex-wrap items-center gap-1.5 text-[10px] text-[var(--ph-text-muted)]">
            <span
              v-if="item.folder"
              class="rounded bg-[var(--ph-surface-subtle)] px-1 py-0.5 text-[var(--ph-text-secondary)]"
            >
              {{ item.folder }}
            </span>
            <span>{{ channelsStore.resolveLabel(item.event.channel_key) }}</span>
            <span class="ph-tabular">{{ item.event.source_count }} 家媒体</span>
            <span
              v-for="tag in formatMetaTags(item)"
              :key="tag"
              class="rounded bg-[var(--ph-accent-soft)] px-1 py-0.5 text-[var(--ph-accent)]"
            >
              # {{ tag }}
            </span>
          </div>
        </div>
      </label>
    </div>
  </div>
</template>

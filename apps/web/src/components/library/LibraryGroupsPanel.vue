<script setup lang="ts">
import { ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import PhStateCard from '@/components/common/PhStateCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchRelatedEvents } from '@/services/events';
import { fetchLibraryGroups } from '@/services/library';
import { useChannelsStore } from '@/stores/channels';
import { useLibraryStore } from '@/stores/library';
import type { RelatedEventItem } from '@/types/events';
import type { LibraryGroupItem, LibraryGroupsPayload, LibraryTopicGroup } from '@/types/library';
import { formatDateTime } from '@/utils/format';

const MAX_REPORT_EVENTS = 12;
const MAX_COMPARE_EVENTS = 5;

const props = withDefaults(
  defineProps<{
    folder?: string;
    exporting?: boolean;
  }>(),
  {
    folder: '',
    exporting: false,
  },
);

const emit = defineEmits<{
  compare: [eventIds: string[], titles: string[]];
  'export-group': [savedIds: string[], suggestedLabel: string];
  saved: [];
}>();

const router = useRouter();
const channelsStore = useChannelsStore();
const libraryStore = useLibraryStore();

const payload = ref<LibraryGroupsPayload | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);
let groupsRequestSeq = 0;

interface RelatedLookupState {
  open: boolean;
  loading: boolean;
  loaded: boolean;
  error: string | null;
  items: RelatedEventItem[];
}

const relatedByEventId = ref<Record<string, RelatedLookupState>>({});
const savingRelatedEventIds = ref<Record<string, boolean>>({});
const saveErrors = ref<Record<string, string>>({});

function formatSimilarityPercent(score: number): string {
  const clamped = Math.max(0, Math.min(1, Number.isFinite(score) ? score : 0));
  return `${Math.round(clamped * 100)}%`;
}

function unaddedSuggestedTags(item: LibraryGroupItem): string[] {
  const existing = new Set(item.tags);
  return item.suggested_tags.filter((tag) => !existing.has(tag));
}

async function loadGroups(): Promise<void> {
  const seq = ++groupsRequestSeq;
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchLibraryGroups(props.folder || undefined);
    if (seq !== groupsRequestSeq) return;
    payload.value = res;
    const eventIds: string[] = [];
    for (const group of res.groups) {
      for (const item of group.items) eventIds.push(item.event_id);
    }
    for (const item of res.outliers) {
      eventIds.push(item.event_id);
    }
    libraryStore.markSavedEventIds(eventIds);
  } catch (err) {
    if (seq !== groupsRequestSeq) return;
    loadError.value = formatApiErrorMessage(err, '加载关联聚组失败，请稍后重试');
  } finally {
    if (seq === groupsRequestSeq) {
      loading.value = false;
    }
  }
}

function handleGenerateGroupReport(group: LibraryTopicGroup): void {
  const eventIds = group.items.slice(0, MAX_REPORT_EVENTS).map((item) => item.event_id);
  if (eventIds.length === 0) return;
  void router.push({
    path: '/reports',
    query: {
      create: '1',
      eventIds: eventIds.join(','),
    },
  });
}

function handleCompareGroup(group: LibraryTopicGroup): void {
  if (group.items.length < 2 || group.items.length > MAX_COMPARE_EVENTS) return;
  emit(
    'compare',
    group.items.map((item) => item.event_id),
    group.items.map((item) => item.title),
  );
}

function handleExportGroup(group: LibraryTopicGroup): void {
  if (props.exporting || group.items.length === 0) return;
  emit(
    'export-group',
    group.items.map((item) => item.saved_id),
    group.suggested_label,
  );
}

function ensureRelatedState(eventId: string): RelatedLookupState {
  return (
    relatedByEventId.value[eventId] ?? {
      open: false,
      loading: false,
      loaded: false,
      error: null,
      items: [],
    }
  );
}

async function fetchOutlierRelated(eventId: string): Promise<void> {
  relatedByEventId.value = {
    ...relatedByEventId.value,
    [eventId]: {
      ...ensureRelatedState(eventId),
      open: true,
      loading: true,
      error: null,
    },
  };
  try {
    const res = await fetchRelatedEvents(eventId, 5);
    relatedByEventId.value = {
      ...relatedByEventId.value,
      [eventId]: {
        open: true,
        loading: false,
        loaded: true,
        error: null,
        items: res.items,
      },
    };
  } catch (err) {
    relatedByEventId.value = {
      ...relatedByEventId.value,
      [eventId]: {
        open: true,
        loading: false,
        loaded: false,
        error: formatApiErrorMessage(err, '查找相关事件失败，请稍后重试'),
        items: [],
      },
    };
  }
}

function toggleOutlierRelated(eventId: string): void {
  const current = ensureRelatedState(eventId);
  if (current.open) {
    relatedByEventId.value = {
      ...relatedByEventId.value,
      [eventId]: {
        ...current,
        open: false,
      },
    };
    return;
  }
  if (current.loaded) {
    relatedByEventId.value = {
      ...relatedByEventId.value,
      [eventId]: {
        ...current,
        open: true,
      },
    };
    return;
  }
  void fetchOutlierRelated(eventId);
}

async function handleSaveRelated(outlier: LibraryGroupItem, related: RelatedEventItem): Promise<void> {
  if (savingRelatedEventIds.value[related.event_id] || libraryStore.isSaved(related.event_id)) {
    return;
  }
  savingRelatedEventIds.value = { ...savingRelatedEventIds.value, [related.event_id]: true };
  const nextErrors = { ...saveErrors.value };
  delete nextErrors[related.event_id];
  saveErrors.value = nextErrors;

  try {
    const targetFolder = outlier.folder?.trim();
    await libraryStore.save({
      event_id: related.event_id,
      ...(targetFolder && targetFolder !== '默认收藏' ? { folder: targetFolder } : {}),
    });
    emit('saved');
  } catch (err) {
    saveErrors.value = {
      ...saveErrors.value,
      [related.event_id]: formatApiErrorMessage(err, '收藏失败，请稍后重试'),
    };
  } finally {
    const nextBusy = { ...savingRelatedEventIds.value };
    delete nextBusy[related.event_id];
    savingRelatedEventIds.value = nextBusy;
  }
}

watch(
  () => props.folder,
  () => {
    void loadGroups();
  },
  { immediate: true },
);

defineExpose({
  reload: loadGroups,
});
</script>

<template>
  <div class="space-y-6" data-testid="library-groups-panel">
    <!-- Loading -->
    <div v-if="loading" class="space-y-3" aria-busy="true" aria-label="正在分析关联聚组">
      <div v-for="idx in 2" :key="idx" class="ph-card h-40 animate-pulse rounded-xl p-5" />
    </div>

    <!-- Error -->
    <PhStateCard v-else-if="loadError" variant="error" :title="loadError">
      <template #actions>
        <button type="button" class="ph-btn ph-btn-secondary" @click="loadGroups()">
          重新加载
        </button>
      </template>
    </PhStateCard>

    <!-- Empty -->
    <PhStateCard
      v-else-if="!payload || payload.summary.total_events === 0"
      data-testid="library-groups-empty"
      variant="empty"
      title="当前范围内暂无可聚组的收藏"
      description="切换分组或前往热点广场收藏更多事件后再查看关联专题。"
    />

    <template v-else>
      <!-- Summary strip -->
      <p
        data-testid="library-groups-summary"
        class="ph-tabular text-xs text-[var(--ph-text-secondary)]"
      >
        共 {{ payload.summary.total_events }} 条已放行收藏 ·
        {{ payload.summary.group_count }} 个关联专题组（{{ payload.summary.grouped_events }} 条）·
        {{ payload.summary.outlier_count }} 条独立事件
      </p>

      <!-- Topic Groups -->
      <section v-if="payload.groups.length > 0" class="space-y-4" aria-label="关联专题组">
        <h2 class="text-sm font-semibold text-[var(--ph-text)]">关联专题组</h2>

        <article
          v-for="group in payload.groups"
          :key="group.group_id"
          :data-testid="`library-topic-group-${group.group_id}`"
          class="ph-card rounded-xl p-5 space-y-4"
        >
          <div class="flex flex-wrap items-start justify-between gap-3">
            <div class="min-w-0 space-y-2">
              <div class="flex flex-wrap items-center gap-2">
                <h3 class="text-base font-semibold text-[var(--ph-text)]">
                  {{ group.suggested_label }}
                </h3>
                <span class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]">
                  {{ group.items.length }} 条
                </span>
                <span
                  data-testid="group-avg-similarity"
                  class="ph-tabular rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
                >
                  关联度 {{ formatSimilarityPercent(group.avg_similarity) }}
                </span>
              </div>

              <div v-if="group.shared_keywords.length > 0" class="flex flex-wrap gap-1.5">
                <span
                  v-for="kw in group.shared_keywords"
                  :key="kw"
                  class="rounded bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                >
                  {{ kw }}
                </span>
              </div>
            </div>

            <div class="flex flex-wrap items-center gap-2">
              <button
                type="button"
                :data-testid="`group-report-btn-${group.group_id}`"
                class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-semibold text-[var(--ph-accent)] hover:border-[var(--ph-accent)]"
                @click="handleGenerateGroupReport(group)"
              >
                生成专题研报
              </button>
              <button
                type="button"
                :data-testid="`group-compare-btn-${group.group_id}`"
                :disabled="group.items.length < 2 || group.items.length > MAX_COMPARE_EVENTS"
                :title="
                  group.items.length > MAX_COMPARE_EVENTS
                    ? `AI 横向对比最多支持 ${MAX_COMPARE_EVENTS} 条事件`
                    : undefined
                "
                class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
                @click="handleCompareGroup(group)"
              >
                AI 横向对比
              </button>
              <button
                type="button"
                :data-testid="`group-export-btn-${group.group_id}`"
                :disabled="exporting"
                class="rounded-lg bg-[var(--ph-accent)] px-3 py-1.5 text-xs font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
                @click="handleExportGroup(group)"
              >
                导出本组
              </button>
            </div>
          </div>

          <ul class="divide-y divide-[var(--ph-border)] border-t border-[var(--ph-border)]">
            <li
              v-for="item in group.items"
              :key="item.saved_id"
              class="py-3 first:pt-3 last:pb-0 space-y-1.5"
            >
              <div class="flex flex-wrap items-baseline justify-between gap-2">
                <RouterLink
                  :to="`/events/${encodeURIComponent(item.event_id)}`"
                  class="min-w-0 text-sm font-medium text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
                >
                  {{ item.title }}
                </RouterLink>
                <time class="ph-tabular shrink-0 font-mono text-[11px] text-[var(--ph-text-muted)]">
                  {{ formatDateTime(item.updated_at) }}
                </time>
              </div>

              <div class="flex flex-wrap items-center gap-1.5 text-[11px]">
                <span class="rounded bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[var(--ph-text-secondary)]">
                  {{ item.folder }}
                </span>
                <span class="font-medium text-[var(--ph-accent)]">
                  {{ channelsStore.resolveLabel(item.channel_key) }}
                </span>
                <span class="ph-tabular text-[var(--ph-text-muted)]">
                  {{ item.source_count }} 家媒体
                </span>
                <span
                  v-for="tag in item.tags"
                  :key="tag"
                  class="rounded bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-medium text-[var(--ph-accent)]"
                >
                  # {{ tag }}
                </span>
                <span
                  v-for="stag in unaddedSuggestedTags(item)"
                  :key="`s-${stag}`"
                  class="rounded border border-dashed border-[var(--ph-border-strong)] px-1.5 py-0.5 text-[var(--ph-text-muted)]"
                >
                  建议: {{ stag }}
                </span>
              </div>
            </li>
          </ul>
        </article>
      </section>

      <!-- Outliers -->
      <section
        v-if="payload.outliers.length > 0"
        class="space-y-3"
        aria-label="独立事件（暂无明显关联）"
        data-testid="library-outliers-section"
      >
        <div class="flex flex-wrap items-baseline justify-between gap-2">
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">独立事件（暂无明显关联）</h2>
          <p class="text-xs text-[var(--ph-text-muted)]">
            以下事件与当前视图内其他收藏暂无明显共性，未强行归组。
          </p>
        </div>

        <div class="space-y-3">
          <article
            v-for="item in payload.outliers"
            :key="item.saved_id"
            :data-testid="`library-outlier-${item.event_id}`"
            class="ph-card rounded-xl p-4 space-y-3"
          >
            <div class="flex flex-wrap items-start justify-between gap-3">
              <div class="min-w-0 flex-1 space-y-1.5">
                <RouterLink
                  :to="`/events/${encodeURIComponent(item.event_id)}`"
                  class="block text-sm font-semibold text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
                >
                  {{ item.title }}
                </RouterLink>
                <div class="flex flex-wrap items-center gap-1.5 text-[11px]">
                  <span class="rounded bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[var(--ph-text-secondary)]">
                    {{ item.folder }}
                  </span>
                  <span class="font-medium text-[var(--ph-accent)]">
                    {{ channelsStore.resolveLabel(item.channel_key) }}
                  </span>
                  <span class="ph-tabular text-[var(--ph-text-muted)]">
                    {{ item.source_count }} 家媒体
                  </span>
                  <time class="ph-tabular font-mono text-[var(--ph-text-muted)]">
                    {{ formatDateTime(item.updated_at) }}
                  </time>
                  <span
                    v-for="tag in item.tags"
                    :key="tag"
                    class="rounded bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-medium text-[var(--ph-accent)]"
                  >
                    # {{ tag }}
                  </span>
                  <span
                    v-for="stag in unaddedSuggestedTags(item)"
                    :key="`os-${stag}`"
                    class="rounded border border-dashed border-[var(--ph-border-strong)] px-1.5 py-0.5 text-[var(--ph-text-muted)]"
                  >
                    建议: {{ stag }}
                  </span>
                </div>
              </div>

              <button
                type="button"
                :data-testid="`outlier-related-btn-${item.event_id}`"
                :aria-expanded="ensureRelatedState(item.event_id).open"
                class="shrink-0 rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                @click="toggleOutlierRelated(item.event_id)"
              >
                {{ ensureRelatedState(item.event_id).open ? '收起相关事件' : '查找相关事件' }}
              </button>
            </div>

            <!-- Lazy related events expansion -->
            <div
              v-if="ensureRelatedState(item.event_id).open"
              :data-testid="`outlier-related-panel-${item.event_id}`"
              class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3 text-xs"
            >
              <p
                v-if="ensureRelatedState(item.event_id).loading"
                class="text-[var(--ph-text-muted)]"
              >
                正在查找高相关事件…
              </p>

              <div
                v-else-if="ensureRelatedState(item.event_id).error"
                class="flex flex-wrap items-center justify-between gap-2 text-[var(--ph-danger)]"
              >
                <span>{{ ensureRelatedState(item.event_id).error }}</span>
                <button
                  type="button"
                  class="rounded border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text)]"
                  @click="fetchOutlierRelated(item.event_id)"
                >
                  重试
                </button>
              </div>

              <p
                v-else-if="ensureRelatedState(item.event_id).items.length === 0"
                class="text-[var(--ph-text-muted)]"
              >
                暂无高相关延伸事件
              </p>

              <ul v-else class="divide-y divide-[var(--ph-border)]">
                <li
                  v-for="rel in ensureRelatedState(item.event_id).items"
                  :key="rel.event_id"
                  class="flex flex-wrap items-start justify-between gap-3 py-2.5 first:pt-0 last:pb-0"
                >
                  <div class="min-w-0 flex-1 space-y-1">
                    <div class="flex flex-wrap items-center gap-2">
                      <RouterLink
                        :to="`/events/${encodeURIComponent(rel.event_id)}`"
                        class="font-medium text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
                      >
                        {{ rel.title }}
                      </RouterLink>
                      <span class="ph-tabular rounded bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]">
                        {{ formatSimilarityPercent(rel.similarity_score) }}
                      </span>
                    </div>
                    <div class="flex flex-wrap items-center gap-2 text-[11px] text-[var(--ph-text-muted)]">
                      <span>{{ rel.relation_reason }}</span>
                      <span>{{ channelsStore.resolveLabel(rel.channel_key) }}</span>
                      <span class="ph-tabular">{{ rel.source_count }} 家媒体</span>
                    </div>
                    <p
                      v-if="saveErrors[rel.event_id]"
                      class="text-[11px] text-[var(--ph-danger)]"
                    >
                      {{ saveErrors[rel.event_id] }}
                    </p>
                  </div>

                  <button
                    type="button"
                    :disabled="
                      libraryStore.isSaved(rel.event_id) ||
                      Boolean(savingRelatedEventIds[rel.event_id])
                    "
                    :class="[
                      'shrink-0 rounded-lg border px-2.5 py-1 text-[11px] font-medium transition-colors',
                      libraryStore.isSaved(rel.event_id)
                        ? 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)] cursor-default'
                        : 'border-[var(--ph-accent)]/50 bg-[var(--ph-surface)] text-[var(--ph-accent)] hover:border-[var(--ph-accent)] disabled:opacity-50',
                    ]"
                    @click="handleSaveRelated(item, rel)"
                  >
                    {{
                      libraryStore.isSaved(rel.event_id)
                        ? '已收藏'
                        : savingRelatedEventIds[rel.event_id]
                          ? '收藏中…'
                          : '收藏'
                    }}
                  </button>
                </li>
              </ul>
            </div>
          </article>
        </div>
      </section>
    </template>
  </div>
</template>

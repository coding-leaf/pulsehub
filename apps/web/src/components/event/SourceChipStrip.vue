<script setup lang="ts">
import { computed, ref } from 'vue';
import { RouterLink } from 'vue-router';

import type { CitationItem } from '@/types/events';
import {
  groupCitationsByArticle,
  isSafeHttpUrl,
  type ArticleCitationGroup,
} from '@/utils/citations';

const props = withDefaults(
  defineProps<{
    citations: CitationItem[];
    activeCiteId?: string | null;
    currentEventId?: string | null;
    maxVisible?: number;
    label?: string;
  }>(),
  {
    activeCiteId: null,
    currentEventId: null,
    maxVisible: 5,
    label: '参考来源',
  },
);

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();

const expanded = ref(false);

const groupedSources = computed(() => groupCitationsByArticle(props.citations));
const totalCitationsCount = computed(() =>
  groupedSources.value.reduce((sum, group) => sum + group.indices.length, 0),
);

const visibleSources = computed(() => {
  if (expanded.value || groupedSources.value.length <= props.maxVisible) {
    return groupedSources.value;
  }
  return groupedSources.value.slice(0, props.maxVisible);
});

const hiddenCount = computed(() =>
  Math.max(0, groupedSources.value.length - visibleSources.value.length),
);

function canLinkEvent(eventId?: string | null): eventId is string {
  const trimmed = (eventId ?? '').trim();
  if (!trimmed) return false;
  if (props.currentEventId && props.currentEventId.trim() === trimmed) return false;
  return true;
}

function isGroupActive(group: ArticleCitationGroup): boolean {
  const active = (props.activeCiteId ?? '').trim().toUpperCase();
  if (!active) return false;
  return group.citeIds.some((id) => id.trim().toUpperCase() === active);
}

function resolveTargetCiteId(group: ArticleCitationGroup): string {
  const active = (props.activeCiteId ?? '').trim().toUpperCase();
  if (active) {
    const matched = group.citeIds.find((id) => id.trim().toUpperCase() === active);
    if (matched) return matched;
  }
  return group.primary.cite_id;
}

function buildSourceTooltip(group: ArticleCitationGroup): string {
  const base = `${group.primary.source_name} · ${group.primary.title}`;
  if (group.indices.length > 1) {
    return `${base}（引用 ${group.rangeLabel}）`;
  }
  return base;
}
</script>

<template>
  <div v-if="groupedSources.length > 0" class="space-y-2">
    <div class="flex items-center justify-between gap-2">
      <div class="flex min-w-0 flex-wrap items-baseline gap-x-2 gap-y-0.5">
        <span class="text-[11px] font-semibold tracking-wider text-[var(--ph-text-muted)]">
          {{ label }} · {{ groupedSources.length }}
        </span>
        <span
          v-if="totalCitationsCount > groupedSources.length"
          class="text-[11px] text-[var(--ph-text-muted)]/80"
        >
          共 {{ totalCitationsCount }} 处引用
        </span>
      </div>
      <button
        v-if="groupedSources.length > maxVisible"
        type="button"
        :aria-expanded="expanded"
        class="shrink-0 rounded text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ph-accent)]"
        @click="expanded = !expanded"
      >
        {{ expanded ? '收起' : `展开全部 (+${hiddenCount})` }}
      </button>
    </div>

    <ul class="m-0 flex list-none flex-wrap items-stretch gap-2 p-0">
      <li
        v-for="group in visibleSources"
        :key="group.key"
        :class="[
          'group flex max-w-[230px] min-w-[148px] flex-1 flex-col justify-between rounded-lg border px-2.5 py-2 transition-colors duration-150 sm:max-w-[240px]',
          isGroupActive(group)
            ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : 'border-[var(--ph-border)] bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)] hover:bg-[var(--ph-surface-subtle)]/55',
        ]"
      >
        <a
          v-if="isSafeHttpUrl(group.primary.url)"
          :href="group.primary.url"
          target="_blank"
          rel="noopener noreferrer"
          :title="buildSourceTooltip(group)"
          class="block min-w-0 rounded focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ph-accent)]"
          @click="emit('selectCite', resolveTargetCiteId(group))"
        >
          <div class="flex min-w-0 items-center gap-1.5">
            <span
              :class="[
                'ph-tabular inline-flex h-4 max-w-[5.5rem] min-w-4 shrink-0 items-center justify-center truncate rounded px-1.5 font-mono text-[10px] font-semibold whitespace-nowrap',
                isGroupActive(group)
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
              ]"
            >
              {{ group.rangeLabel }}
            </span>
            <span class="min-w-0 truncate text-[11px] font-medium text-[var(--ph-text-secondary)]">
              {{ group.primary.source_name }}
            </span>
            <span
              class="ml-auto shrink-0 text-[10px] text-[var(--ph-text-muted)] transition-colors group-hover:text-[var(--ph-accent)]"
              aria-hidden="true"
            >
              ↗
            </span>
          </div>
          <p
            class="mt-1 truncate text-xs font-medium text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]"
          >
            {{ group.primary.title }}
          </p>
        </a>

        <button
          v-else
          type="button"
          :title="buildSourceTooltip(group)"
          class="block w-full min-w-0 rounded text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ph-accent)]"
          @click="emit('selectCite', resolveTargetCiteId(group))"
        >
          <div class="flex min-w-0 items-center gap-1.5">
            <span
              :class="[
                'ph-tabular inline-flex h-4 max-w-[5.5rem] min-w-4 shrink-0 items-center justify-center truncate rounded px-1.5 font-mono text-[10px] font-semibold whitespace-nowrap',
                isGroupActive(group)
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
              ]"
            >
              {{ group.rangeLabel }}
            </span>
            <span class="min-w-0 truncate text-[11px] font-medium text-[var(--ph-text-secondary)]">
              {{ group.primary.source_name }}
            </span>
          </div>
          <p class="mt-1 truncate text-xs font-medium text-[var(--ph-text)]">
            {{ group.primary.title }}
          </p>
        </button>

        <div
          v-if="canLinkEvent(group.eventId)"
          class="mt-1.5 flex items-center justify-end border-t border-[var(--ph-border)]/70 pt-1"
        >
          <RouterLink
            :to="`/events/${encodeURIComponent(group.eventId)}`"
            class="inline-flex items-center gap-0.5 rounded text-[10px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ph-accent)]"
          >
            <span>事件脉络</span>
            <span aria-hidden="true">→</span>
          </RouterLink>
        </div>
      </li>
    </ul>
  </div>
</template>

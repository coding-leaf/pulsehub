<script setup lang="ts">
import { computed, ref } from 'vue';
import { RouterLink } from 'vue-router';

import type { CitationItem } from '@/types/events';
import { buildCitationIndex, isSafeHttpUrl } from '@/utils/citations';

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

const orderedCitations = computed(() => buildCitationIndex(props.citations).ordered);

const visibleCitations = computed(() => {
  if (expanded.value || orderedCitations.value.length <= props.maxVisible) {
    return orderedCitations.value;
  }
  return orderedCitations.value.slice(0, props.maxVisible);
});

const hiddenCount = computed(() =>
  Math.max(0, orderedCitations.value.length - visibleCitations.value.length),
);

function canLinkEvent(eventId?: string | null): eventId is string {
  const trimmed = (eventId ?? '').trim();
  if (!trimmed) return false;
  if (props.currentEventId && props.currentEventId.trim() === trimmed) return false;
  return true;
}
</script>

<template>
  <div v-if="orderedCitations.length > 0" class="space-y-2">
    <div class="flex items-center justify-between gap-2">
      <span class="text-[11px] font-semibold tracking-wider text-[var(--ph-text-muted)]">
        {{ label }} · {{ orderedCitations.length }}
      </span>
      <button
        v-if="orderedCitations.length > maxVisible"
        type="button"
        class="text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
        @click="expanded = !expanded"
      >
        {{ expanded ? '收起' : `展开全部 (+${hiddenCount})` }}
      </button>
    </div>

    <div class="flex flex-wrap items-stretch gap-2">
      <div
        v-for="entry in visibleCitations"
        :key="entry.item.cite_id"
        :class="[
          'group flex max-w-[230px] min-w-[148px] flex-1 flex-col justify-between rounded-lg border px-2.5 py-2 transition-colors duration-150 sm:max-w-[240px]',
          activeCiteId === entry.item.cite_id
            ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : 'border-[var(--ph-border)] bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)] hover:bg-[var(--ph-surface-subtle)]/55',
        ]"
      >
        <a
          v-if="isSafeHttpUrl(entry.item.url)"
          :href="entry.item.url"
          target="_blank"
          rel="noopener noreferrer"
          :title="`${entry.item.source_name} · ${entry.item.title}`"
          class="block min-w-0 focus:outline-none"
          @click="emit('selectCite', entry.item.cite_id)"
        >
          <div class="flex items-center gap-1.5">
            <span
              :class="[
                'ph-tabular inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded px-1 font-mono text-[10px] font-semibold',
                activeCiteId === entry.item.cite_id
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
              ]"
            >
              {{ entry.index }}
            </span>
            <span class="truncate text-[11px] font-medium text-[var(--ph-text-secondary)]">
              {{ entry.item.source_name }}
            </span>
            <span
              class="ml-auto shrink-0 text-[10px] text-[var(--ph-text-muted)] transition-colors group-hover:text-[var(--ph-accent)]"
              aria-hidden="true"
            >
              ↗
            </span>
          </div>
          <p class="mt-1 truncate text-xs font-medium text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]">
            {{ entry.item.title }}
          </p>
        </a>

        <button
          v-else
          type="button"
          :title="`${entry.item.source_name} · ${entry.item.title}`"
          class="block w-full min-w-0 text-left focus:outline-none"
          @click="emit('selectCite', entry.item.cite_id)"
        >
          <div class="flex items-center gap-1.5">
            <span
              :class="[
                'ph-tabular inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded px-1 font-mono text-[10px] font-semibold',
                activeCiteId === entry.item.cite_id
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
              ]"
            >
              {{ entry.index }}
            </span>
            <span class="truncate text-[11px] font-medium text-[var(--ph-text-secondary)]">
              {{ entry.item.source_name }}
            </span>
          </div>
          <p class="mt-1 truncate text-xs font-medium text-[var(--ph-text)]">
            {{ entry.item.title }}
          </p>
        </button>

        <div
          v-if="canLinkEvent(entry.item.event_id)"
          class="mt-1.5 flex items-center justify-end border-t border-[var(--ph-border)]/70 pt-1"
        >
          <RouterLink
            :to="`/events/${encodeURIComponent(entry.item.event_id)}`"
            class="inline-flex items-center gap-0.5 text-[10px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
          >
            <span>事件脉络</span>
            <span aria-hidden="true">→</span>
          </RouterLink>
        </div>
      </div>
    </div>
  </div>
</template>

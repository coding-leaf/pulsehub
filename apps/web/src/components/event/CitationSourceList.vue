<script setup lang="ts">
import { computed } from 'vue';
import { RouterLink } from 'vue-router';

import type { CitationItem } from '@/types/events';
import { buildCitationIndex, isSafeHttpUrl } from '@/utils/citations';

const props = withDefaults(
  defineProps<{
    citations: CitationItem[];
    activeCiteId: string | null;
    idPrefix?: string;
    currentEventId?: string | null;
  }>(),
  {
    idPrefix: 'cite',
    currentEventId: null,
  },
);

const headingId = computed(() => `${props.idPrefix}-heading`);
const orderedCitations = computed(() => buildCitationIndex(props.citations).ordered);

function canLinkEvent(eventId?: string | null): eventId is string {
  const trimmed = (eventId ?? '').trim();
  if (!trimmed) return false;
  if (props.currentEventId && props.currentEventId.trim() === trimmed) return false;
  return true;
}
</script>

<template>
  <section :aria-labelledby="headingId" class="space-y-3">
    <div class="flex items-center justify-between gap-2 border-b border-[var(--ph-border)] pb-3">
      <div>
        <h2
          :id="headingId"
          class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
        >
          参考来源
        </h2>
        <p
          v-if="orderedCitations.length > 0"
          class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]"
        >
          点击正文中的数字角标可定位对应原文
        </p>
      </div>
      <span
        class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-mono text-[11px] text-[var(--ph-text-secondary)]"
      >
        {{ orderedCitations.length }}
      </span>
    </div>

    <div
      v-if="orderedCitations.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-xs text-[var(--ph-text-muted)]"
    >
      暂无参考来源。
    </div>

    <ul v-else class="divide-y divide-[var(--ph-border)]">
      <li
        v-for="entry in orderedCitations"
        :id="`${props.idPrefix}-${entry.item.cite_id}`"
        :key="entry.item.cite_id"
        :class="[
          'scroll-mt-6 border-l-2 py-4 pr-2 pl-3 transition-colors duration-200',
          activeCiteId === entry.item.cite_id
            ? 'rounded-r-lg border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : 'border-transparent hover:bg-[var(--ph-surface-subtle)]/45',
        ]"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <span
              :class="[
                'ph-tabular inline-flex min-w-5 items-center justify-center rounded-md px-1.5 py-0.5 font-mono text-[11px] font-semibold',
                activeCiteId === entry.item.cite_id
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text)]',
              ]"
            >
              {{ entry.index }}
            </span>
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
              {{ entry.item.source_name }}
            </span>
          </div>

          <div class="flex flex-wrap items-center gap-2.5">
            <RouterLink
              v-if="canLinkEvent(entry.item.event_id)"
              :to="`/events/${encodeURIComponent(entry.item.event_id)}`"
              class="inline-flex items-center gap-0.5 text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
            >
              <span>查看事件脉络</span>
              <span aria-hidden="true">→</span>
            </RouterLink>

            <a
              v-if="isSafeHttpUrl(entry.item.url)"
              :href="entry.item.url"
              target="_blank"
              rel="noopener noreferrer"
              class="inline-flex items-center gap-0.5 text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
            >
              <span>打开原文</span>
              <span aria-hidden="true">↗</span>
            </a>
          </div>
        </div>

        <h3 class="mt-2 text-xs font-semibold leading-snug text-[var(--ph-text)]">
          <a
            v-if="isSafeHttpUrl(entry.item.url)"
            :href="entry.item.url"
            target="_blank"
            rel="noopener noreferrer"
            class="underline-offset-2 transition-colors hover:text-[var(--ph-accent)] hover:underline"
          >
            {{ entry.item.title }}
          </a>
          <span v-else>{{ entry.item.title }}</span>
        </h3>

        <blockquote
          class="mt-2 border-l border-[var(--ph-border-strong)] pl-2.5 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
        >
          {{ entry.item.verbatim_quote }}
        </blockquote>
      </li>
    </ul>
  </section>
</template>

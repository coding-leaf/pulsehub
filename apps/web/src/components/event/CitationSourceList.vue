<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { RouterLink } from 'vue-router';

import type { CitationItem } from '@/types/events';
import {
  citeIdsMatch,
  groupCitationsByArticle,
  isSafeHttpUrl,
  normalizeCiteId,
  type ArticleCitationGroup,
  type IndexedCitation,
} from '@/utils/citations';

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
const groupedSources = computed(() => groupCitationsByArticle(props.citations));
const totalExcerptCount = computed(() =>
  groupedSources.value.reduce((sum, group) => sum + group.entries.length, 0),
);

const countSummary = computed(() => {
  const articles = groupedSources.value.length;
  const excerpts = totalExcerptCount.value;
  if (articles < excerpts) {
    return `${articles} 篇来源 · ${excerpts} 条摘录`;
  }
  return `${articles} 篇来源`;
});

const expandedGroupKeys = ref<Set<string>>(new Set());

function isGroupExpanded(groupKey: string): boolean {
  return expandedGroupKeys.value.has(groupKey);
}

function toggleGroup(groupKey: string): void {
  const next = new Set(expandedGroupKeys.value);
  if (next.has(groupKey)) {
    next.delete(groupKey);
  } else {
    next.add(groupKey);
  }
  expandedGroupKeys.value = next;
}

function isActiveCite(citeId?: string | null): boolean {
  return citeIdsMatch(props.activeCiteId, citeId);
}

function isGroupActive(group: ArticleCitationGroup): boolean {
  const active = normalizeCiteId(props.activeCiteId);
  if (!active) return false;
  return group.citeIds.some((id) => normalizeCiteId(id) === active);
}

function visibleEntries(group: ArticleCitationGroup): IndexedCitation[] {
  if (group.entries.length <= 1 || isGroupExpanded(group.key)) {
    return group.entries;
  }
  return group.entries.slice(0, 1);
}

function hasQuote(item: CitationItem): boolean {
  return (item.verbatim_quote ?? '').trim().length > 0;
}

function canLinkEvent(eventId?: string | null): eventId is string {
  const trimmed = (eventId ?? '').trim();
  if (!trimmed) return false;
  if (props.currentEventId && props.currentEventId.trim() === trimmed) return false;
  return true;
}

watch(
  () => [props.activeCiteId, groupedSources.value] as const,
  ([nextActiveId, groups]) => {
    const active = normalizeCiteId(nextActiveId);
    if (!active) return;

    const matchedGroup = groups.find(
      (group) =>
        group.entries.length > 1 &&
        group.citeIds.some((id) => normalizeCiteId(id) === active),
    );
    if (!matchedGroup || expandedGroupKeys.value.has(matchedGroup.key)) return;

    const next = new Set(expandedGroupKeys.value);
    next.add(matchedGroup.key);
    expandedGroupKeys.value = next;
  },
  { immediate: true, flush: 'sync' },
);
</script>

<template>
  <section :aria-labelledby="headingId" class="space-y-3">
    <div class="flex items-center justify-between gap-2 border-b border-[var(--ph-border)] pb-3">
      <h2
        :id="headingId"
        class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
      >
        参考来源
      </h2>
      <span
        v-if="groupedSources.length > 0"
        data-testid="citation-count-summary"
        class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-mono text-[11px] text-[var(--ph-text-secondary)]"
      >
        {{ countSummary }}
      </span>
    </div>

    <div
      v-if="groupedSources.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-xs text-[var(--ph-text-muted)]"
    >
      暂无参考来源。
    </div>

    <ul v-else class="space-y-3">
      <li
        v-for="group in groupedSources"
        :id="group.entries.length === 1 ? `${props.idPrefix}-${group.entries[0]!.item.cite_id}` : undefined"
        :key="group.key"
        data-testid="citation-article-card"
        :class="[
          'scroll-mt-6 rounded-xl border px-3.5 py-3 transition-colors duration-200',
          group.entries.length === 1 && isGroupActive(group)
            ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : isGroupActive(group)
              ? 'border-[var(--ph-accent)]/60 bg-[var(--ph-surface)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface)]',
        ]"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex min-w-0 flex-wrap items-center gap-2">
            <span
              data-testid="citation-range-badge"
              :class="[
                'ph-tabular inline-flex min-w-5 items-center justify-center rounded-md px-1.5 py-0.5 font-mono text-[11px] font-semibold',
                isGroupActive(group)
                  ? 'bg-[var(--ph-accent)] text-[var(--ph-on-accent)]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text)]',
              ]"
            >
              {{ group.rangeLabel }}
            </span>
            <span class="truncate text-xs font-medium text-[var(--ph-text-secondary)]">
              {{ group.primary.source_name }}
            </span>
          </div>

          <div class="flex flex-wrap items-center gap-2.5">
            <RouterLink
              v-if="canLinkEvent(group.eventId)"
              :to="`/events/${encodeURIComponent(group.eventId)}`"
              class="inline-flex items-center gap-0.5 text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
            >
              <span>查看事件脉络</span>
              <span aria-hidden="true">→</span>
            </RouterLink>

            <a
              v-if="isSafeHttpUrl(group.primary.url)"
              :href="group.primary.url"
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
            v-if="isSafeHttpUrl(group.primary.url)"
            :href="group.primary.url"
            target="_blank"
            rel="noopener noreferrer"
            class="underline-offset-2 transition-colors hover:text-[var(--ph-accent)] hover:underline"
          >
            {{ group.primary.title }}
          </a>
          <span v-else>{{ group.primary.title }}</span>
        </h3>

        <!-- Single excerpt: render quote directly when non-blank -->
        <blockquote
          v-if="group.entries.length === 1 && hasQuote(group.entries[0]!.item)"
          data-testid="citation-excerpt-quote"
          class="mt-2 border-l border-[var(--ph-border-strong)] pl-2.5 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
        >
          {{ group.entries[0]!.item.verbatim_quote }}
        </blockquote>

        <!-- Multiple excerpts from the same article -->
        <template v-else-if="group.entries.length > 1">
          <ul class="mt-2.5 space-y-1.5">
            <li
              v-for="entry in visibleEntries(group)"
              :id="`${props.idPrefix}-${entry.item.cite_id}`"
              :key="entry.item.cite_id"
              data-testid="citation-excerpt"
              :class="[
                'scroll-mt-6 rounded-r-lg border-l-2 py-1 pr-2 pl-2.5 transition-colors duration-200',
                isActiveCite(entry.item.cite_id)
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-[var(--ph-border-strong)] hover:bg-[var(--ph-surface-subtle)]/45',
              ]"
            >
              <div class="flex items-start gap-2">
                <span
                  :class="[
                    'ph-tabular mt-0.5 inline-flex shrink-0 items-center justify-center rounded px-1 py-0.5 font-mono text-[10px] font-semibold leading-none',
                    isActiveCite(entry.item.cite_id)
                      ? 'bg-[var(--ph-accent)] text-[var(--ph-on-accent)]'
                      : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
                  ]"
                >
                  [{{ entry.index }}]
                </span>
                <blockquote
                  v-if="hasQuote(entry.item)"
                  data-testid="citation-excerpt-quote"
                  class="min-w-0 flex-1 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
                >
                  {{ entry.item.verbatim_quote }}
                </blockquote>
              </div>
            </li>
          </ul>

          <button
            type="button"
            data-testid="citation-group-toggle"
            :aria-expanded="isGroupExpanded(group.key)"
            class="mt-2 inline-flex items-center rounded text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ph-accent)]"
            @click="toggleGroup(group.key)"
          >
            {{
              isGroupExpanded(group.key)
                ? '收起摘录'
                : `展开全部 ${group.entries.length} 条摘录`
            }}
          </button>
        </template>
      </li>
    </ul>
  </section>
</template>

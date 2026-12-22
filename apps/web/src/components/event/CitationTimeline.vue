<script setup lang="ts">
import { computed } from 'vue';

import CiteChip from '@/components/event/CiteChip.vue';
import CitedText from '@/components/event/CitedText.vue';
import type { CitationItem, TimelineNodeItem, TimelineNodeType } from '@/types/events';
import { buildCitationIndex, lookupCitation } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const props = withDefaults(
  defineProps<{
    nodes: TimelineNodeItem[];
    citations?: CitationItem[];
    activeCiteId: string | null;
  }>(),
  {
    citations: () => [],
  },
);

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();

const citationIndex = computed(() => buildCitationIndex(props.citations));

function resolveCite(citeId?: string | null) {
  return lookupCitation(citationIndex.value, citeId);
}

const NODE_TYPE_STYLE: Record<TimelineNodeType, string> = {
  首发: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  权威发布: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  跟进: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
  补充细节: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text)]',
};
</script>

<template>
  <section aria-labelledby="timeline-heading" class="space-y-4">
    <div class="flex items-center justify-between">
      <h2
        id="timeline-heading"
        class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
      >
        事件进展
      </h2>
      <span v-if="nodes.length > 0" class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        {{ nodes.length }} 个节点
      </span>
    </div>

    <div
      v-if="nodes.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-sm text-[var(--ph-text-muted)]"
    >
      暂无进展时间线。
    </div>

    <ol v-else class="relative ml-1.5 space-y-6 border-l border-[var(--ph-border)] pl-5">
      <li v-for="(node, idx) in nodes" :key="`${node.ts}-${node.cite_id}-${idx}`" class="relative">
        <span
          class="absolute -left-[25px] top-1.5 h-2 w-2 rounded-full border-2 border-[var(--ph-accent)] bg-[var(--ph-bg)]"
          aria-hidden="true"
        />

        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <time
              :datetime="node.ts"
              class="ph-tabular font-mono text-xs text-[var(--ph-text-muted)]"
            >
              {{ formatDateTime(node.ts) }}
            </time>
            <span
              :class="[
                'rounded-md px-2 py-0.5 text-[11px] font-medium',
                NODE_TYPE_STYLE[node.node_type] ?? NODE_TYPE_STYLE['跟进'],
              ]"
            >
              {{ node.node_type }}
            </span>
          </div>

          <CiteChip
            v-if="resolveCite(node.cite_id)"
            :cite-id="resolveCite(node.cite_id)!.item.cite_id"
            :display-number="resolveCite(node.cite_id)!.index"
            :source-name="resolveCite(node.cite_id)!.item.source_name"
            :source-title="resolveCite(node.cite_id)!.item.title"
            :active="activeCiteId === resolveCite(node.cite_id)!.item.cite_id"
            @select="emit('selectCite', $event)"
          />
        </div>

        <p class="mt-2 max-w-[68ch] text-sm leading-[1.7] text-[var(--ph-text)]">
          <CitedText
            :text="node.fact"
            :citations="citations"
            :active-cite-id="activeCiteId"
            inline
            @select-cite="emit('selectCite', $event)"
          />
        </p>
      </li>
    </ol>
  </section>
</template>

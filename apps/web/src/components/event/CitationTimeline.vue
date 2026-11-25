<script setup lang="ts">
import CiteChip from '@/components/event/CiteChip.vue';
import type { TimelineNodeItem, TimelineNodeType } from '@/types/events';
import { formatDateTime } from '@/utils/format';

defineProps<{
  nodes: TimelineNodeItem[];
  activeCiteId: string | null;
}>();

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();

const NODE_TYPE_STYLE: Record<TimelineNodeType, string> = {
  首发: 'border-sky-200 bg-sky-50 text-sky-800 dark:border-sky-800/70 dark:bg-sky-950/60 dark:text-sky-300',
  权威发布: 'border-indigo-200 bg-indigo-50 text-indigo-800 dark:border-indigo-800/70 dark:bg-indigo-950/60 dark:text-indigo-300',
  跟进: 'border-slate-200 bg-slate-100 text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300',
  补充细节: 'border-teal-200 bg-teal-50 text-teal-800 dark:border-teal-800/70 dark:bg-teal-950/60 dark:text-teal-300',
};
</script>

<template>
  <section aria-labelledby="timeline-heading" class="space-y-3">
    <h2 id="timeline-heading" class="text-base font-semibold text-slate-900 dark:text-slate-100">
      逐句溯源时间线
    </h2>

    <div
      v-if="nodes.length === 0"
      class="rounded-xl border border-dashed border-slate-200 bg-slate-50 px-4 py-5 text-sm text-slate-500 dark:border-slate-800 dark:bg-slate-900/50 dark:text-slate-400"
    >
      暂无按时间排序的事件脉络节点。
    </div>

    <ol v-else class="relative space-y-4 border-l-2 border-slate-200 pl-5 dark:border-slate-800">
      <li
        v-for="(node, idx) in nodes"
        :key="`${node.ts}-${node.cite_id}-${idx}`"
        class="relative rounded-xl border border-slate-200 bg-white p-4 shadow-xs dark:border-slate-800 dark:bg-slate-900"
      >
        <span
          class="absolute -left-[27px] top-5 h-2.5 w-2.5 rounded-full border-2 border-white bg-slate-400 dark:border-slate-950 dark:bg-slate-500"
          aria-hidden="true"
        />

        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <time :datetime="node.ts" class="font-mono text-xs text-slate-500 dark:text-slate-400">
              {{ formatDateTime(node.ts) }}
            </time>
            <span
              :class="[
                'rounded-full border px-2 py-0.5 text-xs font-medium',
                NODE_TYPE_STYLE[node.node_type] ?? NODE_TYPE_STYLE['跟进'],
              ]"
            >
              {{ node.node_type }}
            </span>
          </div>

          <CiteChip
            :cite-id="node.cite_id"
            :active="activeCiteId === node.cite_id"
            @select="emit('selectCite', $event)"
          />
        </div>

        <p class="mt-2 text-sm leading-relaxed text-slate-800 dark:text-slate-200">
          {{ node.fact }}
        </p>
      </li>
    </ol>
  </section>
</template>

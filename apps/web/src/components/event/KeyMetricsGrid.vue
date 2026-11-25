<script setup lang="ts">
import CiteChip from '@/components/event/CiteChip.vue';
import type { KeyMetricItem } from '@/types/events';

defineProps<{
  metrics: KeyMetricItem[];
  activeCiteId: string | null;
}>();

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();
</script>

<template>
  <section aria-labelledby="key-metrics-heading" class="space-y-3">
    <h2 id="key-metrics-heading" class="text-base font-semibold text-slate-900 dark:text-slate-100">
      关键数据指标
    </h2>

    <div
      v-if="metrics.length === 0"
      class="rounded-xl border border-dashed border-slate-200 bg-slate-50 px-4 py-5 text-sm text-slate-500 dark:border-slate-800 dark:bg-slate-900/50 dark:text-slate-400"
    >
      暂未提取到结构化量化指标。
    </div>

    <div v-else class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <article
        v-for="(metric, idx) in metrics"
        :key="`${metric.label}-${metric.cite_id}-${idx}`"
        class="flex flex-col justify-between rounded-xl border border-slate-200 bg-white p-4 shadow-xs dark:border-slate-800 dark:bg-slate-900"
      >
        <div>
          <div class="flex items-start justify-between gap-2">
            <span class="text-xs font-medium text-slate-500 dark:text-slate-400">
              {{ metric.label }}
            </span>
            <CiteChip
              :cite-id="metric.cite_id"
              :active="activeCiteId === metric.cite_id"
              @select="emit('selectCite', $event)"
            />
          </div>
          <p class="mt-2 text-lg font-semibold tracking-tight text-slate-900 dark:text-slate-100">
            {{ metric.value }}
          </p>
        </div>

        <p v-if="metric.context" class="mt-2 text-xs text-slate-600 dark:text-slate-400">
          {{ metric.context }}
        </p>
      </article>
    </div>
  </section>
</template>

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

function metricValueClass(rawValue: string): string {
  const value = rawValue.trim();
  const hasLongPunctuation = /[，。、；：,;!?]/.test(value);
  if (value.length <= 10 && !hasLongPunctuation) {
    return 'ph-tabular mt-2.5 text-2xl font-semibold tracking-tight text-[var(--ph-text)]';
  }
  if (value.length <= 20) {
    return 'ph-tabular mt-2.5 text-base font-semibold leading-snug text-[var(--ph-text)]';
  }
  return 'mt-2.5 text-sm font-medium leading-relaxed text-[var(--ph-text)]';
}
</script>

<template>
  <section aria-labelledby="key-metrics-heading" class="space-y-4">
    <div class="flex items-center justify-between">
      <h2 id="key-metrics-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
        关键数据
      </h2>
      <span v-if="metrics.length > 0" class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        {{ metrics.length }} 项指标
      </span>
    </div>

    <div
      v-if="metrics.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-sm text-[var(--ph-text-muted)]"
    >
      暂未提取到结构化量化指标。
    </div>

    <div v-else class="grid gap-3 sm:grid-cols-2 xl:grid-cols-3">
      <article
        v-for="(metric, idx) in metrics"
        :key="`${metric.label}-${metric.cite_id}-${idx}`"
        class="flex flex-col justify-between rounded-lg bg-[var(--ph-surface-subtle)]/75 p-4 transition-colors duration-150 hover:bg-[var(--ph-surface-subtle)]"
      >
        <div>
          <div class="flex items-start justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
              {{ metric.label }}
            </span>
            <CiteChip
              :cite-id="metric.cite_id"
              :active="activeCiteId === metric.cite_id"
              @select="emit('selectCite', $event)"
            />
          </div>
          <p :class="metricValueClass(metric.value)">
            {{ metric.value }}
          </p>
        </div>

        <p v-if="metric.context" class="mt-2.5 text-xs leading-relaxed text-[var(--ph-text-muted)]">
          {{ metric.context }}
        </p>
      </article>
    </div>
  </section>
</template>

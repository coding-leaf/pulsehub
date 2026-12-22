<script setup lang="ts">
import { computed } from 'vue';
import type { RadarActivityPoint } from '@/types/radars';

const props = defineProps<{
  activity: readonly RadarActivityPoint[];
  totalMatchedCount: number;
}>();

const maxActivityCount = computed(() => Math.max(1, ...props.activity.map((pt) => pt.count)));

function formatShortDay(dateStr: string): string {
  if (dateStr.length >= 10) return dateStr.slice(5, 10);
  return dateStr;
}

function activityBarHeightPercent(count: number): number {
  if (count <= 0) return 6;
  return Math.max(14, Math.round((count / maxActivityCount.value) * 100));
}
</script>

<template>
  <section class="ph-card min-w-0 rounded-2xl p-5" aria-labelledby="activity-7d-heading">
    <div class="flex items-center justify-between gap-2">
      <h2
        id="activity-7d-heading"
        class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
      >
        近 7 日追踪活跃度
      </h2>
      <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        累计 {{ totalMatchedCount }} 条命中
      </span>
    </div>

    <div v-if="activity.length > 0" class="mt-4 grid grid-cols-7 items-end gap-2 pt-2">
      <div
        v-for="pt in activity"
        :key="pt.date"
        :title="`${pt.date}：命中 ${pt.count} 条`"
        class="flex min-w-0 flex-col items-center gap-1.5"
      >
        <span class="ph-tabular font-mono text-[10px] text-[var(--ph-text-muted)]">
          {{ pt.count }}
        </span>
        <div
          class="flex h-16 w-full max-w-[32px] items-end rounded-md bg-[var(--ph-surface-subtle)] p-1"
        >
          <div
            :style="{ height: `${activityBarHeightPercent(pt.count)}%` }"
            :class="[
              'w-full rounded-sm transition-all',
              pt.count > 0 ? 'bg-[var(--ph-accent)]' : 'bg-[var(--ph-border-strong)]/40',
            ]"
          />
        </div>
        <span class="ph-tabular font-mono text-[10px] text-[var(--ph-text-muted)]">
          {{ formatShortDay(pt.date) }}
        </span>
      </div>
    </div>
    <p v-else class="mt-3 text-xs text-[var(--ph-text-muted)]">暂无近 7 日追踪统计。</p>
  </section>
</template>

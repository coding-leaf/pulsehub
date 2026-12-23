<script setup lang="ts">
import { defineAsyncComponent } from 'vue';
import type { SparklinePoint } from '@/components/trends/TrendSparklineChart.vue';
import type { HotKeywordItem, TrendOverview } from '@/types/events';

const TrendSparklineChart = defineAsyncComponent(
  () => import('@/components/trends/TrendSparklineChart.vue'),
);

defineProps<{
  hotKeywords: readonly HotKeywordItem[];
  activeQuery: string;
  selectedChannelLabel: string;
  trendLoading: boolean;
  trendOverview: TrendOverview | null;
  trendSparklinePoints: SparklinePoint[];
}>();

const emit = defineEmits<{
  toggleKeyword: [keyword: string];
  clearSearch: [];
}>();
</script>

<template>
  <aside aria-label="热点脉搏" class="hidden space-y-4 xl:sticky xl:top-6 xl:block">
    <!-- Block 1: Hot Keywords -->
    <section class="ph-card rounded-2xl p-4.5">
      <div class="flex items-center justify-between gap-2">
        <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
          热门话题
        </h2>
        <button
          v-if="activeQuery"
          type="button"
          class="text-[11px] font-medium text-[var(--ph-accent)] hover:underline"
          @click="emit('clearSearch')"
        >
          清除筛选
        </button>
      </div>

      <div
        v-if="trendLoading && hotKeywords.length === 0"
        class="mt-3 flex flex-wrap gap-1.5"
        aria-busy="true"
      >
        <span
          v-for="n in 6"
          :key="n"
          class="h-6 w-14 animate-pulse rounded-full bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <div v-else-if="hotKeywords.length > 0" class="mt-3 flex flex-wrap gap-1.5">
        <div
          v-for="kw in hotKeywords"
          :key="kw.keyword"
          :class="[
            'inline-flex items-center rounded-full border text-xs transition-colors',
            activeQuery === kw.keyword
              ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
          ]"
        >
          <button
            type="button"
            :aria-pressed="activeQuery === kw.keyword"
            class="inline-flex items-center gap-1.5 py-1 pl-2.5 pr-1.5"
            @click="emit('toggleKeyword', kw.keyword)"
          >
            <span
              v-if="kw.burst_ratio >= 1.5"
              class="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
              aria-hidden="true"
            />
            <span>{{ kw.keyword }}</span>
          </button>
          <RouterLink
            :to="`/topics/${encodeURIComponent(kw.keyword)}`"
            :aria-label="`进入「${kw.keyword}」主题页`"
            :title="`查看「${kw.keyword}」主题页`"
            class="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-r-full text-xs opacity-70 transition-colors hover:text-[var(--ph-accent)] hover:opacity-100"
          >
            ↗
          </RouterLink>
        </div>
      </div>

      <p v-else class="mt-3 text-xs text-[var(--ph-text-muted)]">暂无近期突发热词</p>
    </section>

    <!-- Block 2: 7-Day Heat Trend Sparkline -->
    <section class="ph-card rounded-2xl p-4.5">
      <div class="flex items-center justify-between gap-2">
        <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
          近 7 天热度趋势
        </h2>
        <span class="text-[11px] font-medium text-[var(--ph-text-secondary)]">
          {{ selectedChannelLabel }}
        </span>
      </div>

      <div class="mt-3">
        <div
          v-if="trendLoading && trendSparklinePoints.length === 0"
          class="h-[156px] animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]"
          aria-busy="true"
        />
        <TrendSparklineChart
          v-else-if="trendSparklinePoints.length >= 2"
          :points="trendSparklinePoints"
          :height="156"
          value-label="活跃事件"
          aria-label="近 7 天热度趋势曲线"
        />
        <p v-else class="py-10 text-center text-xs text-[var(--ph-text-muted)]">暂无近期趋势曲线</p>
      </div>

      <p
        v-if="trendOverview"
        class="ph-tabular mt-3 border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]"
      >
        覆盖 {{ trendOverview.active_sources_count }} 家媒体 · 收录
        {{ trendOverview.total_passed_events }} 起事件
      </p>
    </section>
  </aside>
</template>

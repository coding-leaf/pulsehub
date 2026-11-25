<script setup lang="ts">
import CiteChip from '@/components/event/CiteChip.vue';
import type { SourceMosaicItem } from '@/types/events';

defineProps<{
  items: SourceMosaicItem[];
  activeCiteId: string | null;
}>();

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();
</script>

<template>
  <section aria-labelledby="source-mosaic-heading" class="space-y-3">
    <h2 id="source-mosaic-heading" class="text-base font-semibold text-slate-900 dark:text-slate-100">
      多源互补拼图
    </h2>

    <div
      v-if="items.length === 0"
      class="rounded-xl border border-dashed border-slate-200 bg-slate-50 px-4 py-5 text-sm text-slate-500 dark:border-slate-800 dark:bg-slate-900/50 dark:text-slate-400"
    >
      暂无多源视角对比数据。
    </div>

    <div v-else class="grid gap-3 md:grid-cols-2">
      <article
        v-for="(item, idx) in items"
        :key="`${item.source_id}-${item.cite_id}-${idx}`"
        class="rounded-xl border border-slate-200 bg-white p-4 shadow-xs dark:border-slate-800 dark:bg-slate-900"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="inline-flex items-center rounded-full border border-slate-200 bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-800 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200">
            {{ item.source_name }}
          </span>
          <CiteChip
            :cite-id="item.cite_id"
            :active="activeCiteId === item.cite_id"
            @select="emit('selectCite', $event)"
          />
        </div>
        <p class="mt-2.5 text-sm leading-relaxed text-slate-700 dark:text-slate-300">
          {{ item.angle }}
        </p>
      </article>
    </div>
  </section>
</template>

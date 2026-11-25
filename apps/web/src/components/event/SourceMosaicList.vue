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
  <section aria-labelledby="source-mosaic-heading" class="space-y-3.5">
    <div class="flex items-center justify-between">
      <h2 id="source-mosaic-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
        各方报道视角
      </h2>
      <span v-if="items.length > 0" class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        {{ items.length }} 个信源视角
      </span>
    </div>

    <div
      v-if="items.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-sm text-[var(--ph-text-muted)]"
    >
      暂无多方视角补充。
    </div>

    <ul v-else class="divide-y divide-[var(--ph-border)]">
      <li
        v-for="(item, idx) in items"
        :key="`${item.source_id}-${item.cite_id}-${idx}`"
        class="py-3.5 first:pt-1 last:pb-1"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--ph-text)]">
            <span class="h-1.5 w-1.5 rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
            <span>{{ item.source_name }}</span>
          </span>
          <CiteChip
            :cite-id="item.cite_id"
            :active="activeCiteId === item.cite_id"
            @select="emit('selectCite', $event)"
          />
        </div>
        <p class="mt-2 max-w-[68ch] text-sm leading-[1.7] text-[var(--ph-text-secondary)]">
          {{ item.angle }}
        </p>
      </li>
    </ul>
  </section>
</template>

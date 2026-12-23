<script setup lang="ts">
import { useChannelsStore } from '@/stores/channels';
import type { RelatedEventItem } from '@/types/events';
import { formatDateTime } from '@/utils/format';

withDefaults(
  defineProps<{
    items: readonly RelatedEventItem[];
    loading?: boolean;
  }>(),
  {
    loading: false,
  },
);

const channelsStore = useChannelsStore();
</script>

<template>
  <section aria-labelledby="related-events-heading" class="space-y-3">
    <div class="flex items-center justify-between gap-2">
      <h2
        id="related-events-heading"
        class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
      >
        相关事件
      </h2>
      <span v-if="!loading && items.length > 0" class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        {{ items.length }} 起
      </span>
    </div>

    <div v-if="loading" class="space-y-2.5" aria-busy="true">
      <div
        v-for="idx in 3"
        :key="idx"
        class="h-18 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]"
      />
    </div>

    <p
      v-else-if="items.length === 0"
      data-testid="related-events-empty"
      class="rounded-xl border border-dashed border-[var(--ph-border)] px-3.5 py-4 text-center text-xs text-[var(--ph-text-muted)]"
    >
      暂无高相关度延伸事件
    </p>

    <div v-else class="space-y-2.5" data-testid="related-events-list">
      <RouterLink
        v-for="item in items"
        :key="item.event_id"
        :to="`/events/${encodeURIComponent(item.event_id)}`"
        class="ph-card-interactive block space-y-1.5 rounded-xl p-3.5"
      >
        <div class="flex items-start justify-between gap-2">
          <h3 class="line-clamp-2 text-xs font-semibold leading-snug text-[var(--ph-text)]">
            {{ item.title }}
          </h3>
          <span
            data-testid="related-similarity-badge"
            class="ph-tabular shrink-0 rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-mono text-[10px] font-semibold text-[var(--ph-accent)]"
          >
            {{ Math.round(item.similarity_score * 100) }}%
          </span>
        </div>

        <p
          v-if="item.relation_reason"
          class="line-clamp-1 text-[11px] text-[var(--ph-text-secondary)]"
        >
          {{ item.relation_reason }}
        </p>

        <div class="flex flex-wrap items-center gap-1.5 text-[10px] text-[var(--ph-text-muted)]">
          <span>{{ channelsStore.resolveLabel(item.channel_key) }}</span>
          <span>·</span>
          <span class="ph-tabular">{{ item.source_count }} 家媒体</span>
          <span>·</span>
          <span class="ph-tabular">{{ formatDateTime(item.updated_at) }}</span>
        </div>
      </RouterLink>
    </div>
  </section>
</template>

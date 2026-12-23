<script setup lang="ts">
import { computed } from 'vue';
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import { useChannelsStore } from '@/stores/channels';
import type { EventListItem } from '@/types/events';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const props = withDefaults(
  defineProps<{
    item: EventListItem;
    featured?: boolean;
    hasCover: boolean;
    trackedRadarId?: string | null;
    tracking?: boolean;
    saved?: boolean;
    savingBookmark?: boolean;
  }>(),
  {
    featured: false,
    trackedRadarId: null,
    tracking: false,
    saved: false,
    savingBookmark: false,
  },
);

const emit = defineEmits<{
  coverFailed: [item: EventListItem];
  track: [item: EventListItem];
  toggleSave: [item: EventListItem];
}>();

const channelsStore = useChannelsStore();

const eventPath = computed(() => `/events/${encodeURIComponent(props.item.event_id)}`);

const sourceSlice = computed(() => {
  const maxShown = props.featured ? 5 : 3;
  return {
    shown: props.item.source_names.slice(0, maxShown),
    extra: Math.max(0, props.item.source_names.length - maxShown),
  };
});
</script>

<template>
  <!-- Featured Lead Story Card -->
  <article v-if="featured" class="ph-card-interactive group rounded-2xl p-6 sm:p-7">
    <RouterLink :to="eventPath" class="block">
      <div :class="hasCover ? 'grid gap-5 md:grid-cols-[minmax(0,1fr)_272px] md:items-center' : ''">
        <div class="min-w-0">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <span
                class="inline-flex items-center rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
              >
                头条聚焦
              </span>
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
                {{ channelsStore.resolveLabel(item.channel_key) }}
              </span>
            </div>
            <time
              :datetime="item.updated_at"
              class="ph-tabular font-mono text-xs text-[var(--ph-text-muted)]"
            >
              {{ formatDateTime(item.updated_at) }}
            </time>
          </div>

          <h2
            class="mt-3.5 text-xl font-semibold leading-snug tracking-[-0.015em] text-[var(--ph-text)] transition-colors group-hover:text-[var(--ph-accent)] sm:text-2xl"
          >
            {{ item.title }}
          </h2>

          <p
            v-if="item.summary_lead"
            class="mt-3 max-w-[74ch] line-clamp-3 text-[15px] leading-[1.75] text-[var(--ph-text-secondary)]"
          >
            {{ stripInlineCiteTags(item.summary_lead) }}
          </p>
        </div>

        <SafeCoverImage
          v-if="hasCover"
          :src="item.cover_image_url"
          :alt="item.title"
          aspect-class="order-first md:order-last aspect-[16/10] w-full rounded-xl"
          img-class="transition-transform duration-300 group-hover:scale-[1.02]"
          @failed="emit('coverFailed', item)"
        />
      </div>
    </RouterLink>

    <div
      class="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ph-border)] pt-4"
    >
      <div class="flex flex-wrap items-center gap-1.5">
        <span
          v-for="src in sourceSlice.shown"
          :key="src"
          class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text)]"
        >
          <span
            class="inline-flex h-4 w-4 items-center justify-center rounded bg-[var(--ph-surface)] font-mono text-[10px] font-bold text-[var(--ph-accent)]"
            aria-hidden="true"
          >
            {{ src.slice(0, 1) }}
          </span>
          <span>{{ src }}</span>
        </span>
        <span
          v-if="sourceSlice.extra > 0"
          class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
        >
          +{{ sourceSlice.extra }}
        </span>
      </div>

      <div class="ph-tabular flex flex-wrap items-center gap-3 text-xs">
        <span class="text-[var(--ph-text-muted)]"
          >{{ item.distinct_sources }} 家媒体 · {{ item.article_count }} 篇报道</span
        >
        <button
          type="button"
          :disabled="savingBookmark"
          :aria-pressed="saved"
          :data-testid="`bookmark-btn-${item.event_id}`"
          :class="[
            'inline-flex min-h-[28px] items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors disabled:opacity-50',
            saved
              ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
          ]"
          @click="emit('toggleSave', item)"
        >
          {{ saved ? '已收藏' : '收藏' }}
        </button>
        <RouterLink
          v-if="trackedRadarId"
          :to="`/radars/${encodeURIComponent(trackedRadarId)}`"
          class="inline-flex min-h-[28px] items-center gap-1 rounded-lg bg-[var(--ph-accent-soft)] px-2.5 py-1 text-xs font-semibold text-[var(--ph-accent)] hover:underline"
        >
          已追踪 · 追踪台 →
        </RouterLink>
        <button
          v-else
          type="button"
          :disabled="tracking"
          class="inline-flex min-h-[28px] items-center gap-1 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="emit('track', item)"
        >
          {{ tracking ? '加入中…' : '+ 持续追踪' }}
        </button>
        <RouterLink :to="eventPath" class="font-semibold text-[var(--ph-accent)] hover:underline">
          查看详情 →
        </RouterLink>
      </div>
    </div>
  </article>

  <!-- Secondary Editorial News Card -->
  <article v-else class="ph-card-interactive group rounded-2xl p-5">
    <RouterLink :to="eventPath" class="block">
      <div class="flex items-start justify-between gap-4 sm:gap-5">
        <div class="min-w-0 flex-1">
          <div class="flex items-center justify-between gap-2">
            <span
              class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)]"
            >
              <span class="h-1.5 w-1.5 rounded-full bg-[var(--ph-success)]" aria-hidden="true" />
              <span>{{ channelsStore.resolveLabel(item.channel_key) }}</span>
            </span>
            <time
              :datetime="item.updated_at"
              class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]"
            >
              {{ formatDateTime(item.updated_at) }}
            </time>
          </div>

          <h3
            class="mt-2 text-[16px] font-semibold leading-snug tracking-[-0.01em] text-[var(--ph-text)] transition-colors group-hover:text-[var(--ph-accent)]"
          >
            {{ item.title }}
          </h3>

          <p
            v-if="item.summary_lead"
            class="mt-2 line-clamp-2 text-[13.5px] leading-[1.68] text-[var(--ph-text-secondary)]"
          >
            {{ stripInlineCiteTags(item.summary_lead) }}
          </p>
        </div>

        <SafeCoverImage
          v-if="hasCover"
          :src="item.cover_image_url"
          :alt="item.title"
          aspect-class="w-28 h-20 sm:w-36 sm:h-24 rounded-lg shrink-0"
          img-class="transition-transform duration-300 group-hover:scale-[1.03]"
          @failed="emit('coverFailed', item)"
        />
      </div>
    </RouterLink>

    <div
      class="mt-3.5 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3"
    >
      <div class="flex flex-wrap items-center gap-1.5">
        <span
          v-for="src in sourceSlice.shown"
          :key="src"
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
        >
          {{ src }}
        </span>
        <span
          v-if="sourceSlice.extra > 0"
          class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
        >
          +{{ sourceSlice.extra }}
        </span>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
          {{ item.distinct_sources }} 家媒体 · {{ item.article_count }} 篇
        </span>
        <button
          type="button"
          :disabled="savingBookmark"
          :aria-pressed="saved"
          :data-testid="`bookmark-btn-${item.event_id}`"
          :class="[
            'inline-flex min-h-[28px] items-center rounded-md border px-2.5 py-1 text-xs font-medium transition-colors disabled:opacity-50',
            saved
              ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
          ]"
          @click="emit('toggleSave', item)"
        >
          {{ saved ? '已收藏' : '收藏' }}
        </button>
        <RouterLink
          v-if="trackedRadarId"
          :to="`/radars/${encodeURIComponent(trackedRadarId)}`"
          class="inline-flex min-h-[28px] items-center rounded-md bg-[var(--ph-accent-soft)] px-2.5 py-1 text-xs font-semibold text-[var(--ph-accent)] hover:underline"
        >
          已追踪 →
        </RouterLink>
        <button
          v-else
          type="button"
          :disabled="tracking"
          class="inline-flex min-h-[28px] items-center rounded-md border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="emit('track', item)"
        >
          {{ tracking ? '加入中…' : '+ 持续追踪' }}
        </button>
      </div>
    </div>
  </article>
</template>

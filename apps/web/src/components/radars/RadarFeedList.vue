<script setup lang="ts">
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import { useChannelsStore } from '@/stores/channels';
import type { RadarFeedItem } from '@/types/radars';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  items: readonly RadarFeedItem[];
  isSaved?: (eventId: string) => boolean;
  savingEventId?: string | null;
}>();

const emit = defineEmits<{
  toggleSave: [item: RadarFeedItem];
}>();

const channelsStore = useChannelsStore();
</script>

<template>
  <section class="min-w-0 space-y-3.5" aria-labelledby="radar-feed-heading">
    <div class="flex items-center justify-between gap-2">
      <h2
        id="radar-feed-heading"
        class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase"
      >
        进展事件时间流
      </h2>
      <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
        {{ items.length }} 条记录
      </span>
    </div>

    <div v-if="items.length === 0" class="ph-card rounded-2xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">暂未匹配到新的相关动态</p>
      <p class="mt-1.5 text-xs text-[var(--ph-text-muted)]">
        当有匹配该主题的新事件更新时，会按时间倒序自动汇总到这里。
      </p>
    </div>

    <article
      v-for="item in items"
      :key="item.delivery_id"
      class="ph-card-interactive min-w-0 rounded-2xl p-5"
    >
      <div class="flex items-start justify-between gap-4">
        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-center gap-2 text-xs">
            <span
              v-if="item.alert_type === 'evolution_update'"
              :title="item.alert_reason || undefined"
              class="rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]"
            >
              进展更新
            </span>
            <span
              v-else-if="item.alert_type === 'heat_spike'"
              :title="item.alert_reason || undefined"
              class="rounded-md bg-[var(--ph-warning-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
            >
              热度异动
            </span>
            <span
              v-if="item.is_new"
              class="rounded-md bg-[var(--ph-accent)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-on-accent)]"
            >
              新进展
            </span>
            <span class="font-medium text-[var(--ph-accent)]">
              {{ channelsStore.resolveLabel(item.channel_key) }}
            </span>
            <span class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
              匹配度 {{ Math.round(item.match_score * 100) }}%
            </span>
            <time
              :datetime="item.matched_at"
              class="ph-tabular ml-auto font-mono text-[11px] text-[var(--ph-text-muted)]"
            >
              {{ formatDateTime(item.matched_at) }}
            </time>
          </div>

          <RouterLink
            :to="`/events/${encodeURIComponent(item.event_id)}`"
            class="mt-2 block text-base font-semibold leading-snug text-[var(--ph-text)] transition-colors hover:text-[var(--ph-accent)]"
          >
            {{ item.title }}
          </RouterLink>

          <p
            v-if="item.alert_reason"
            class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]"
          >
            {{ item.alert_reason }}
          </p>

          <p
            v-if="item.summary_lead"
            class="mt-2 line-clamp-2 text-[13.5px] leading-[1.68] text-[var(--ph-text-secondary)]"
          >
            {{ stripInlineCiteTags(item.summary_lead) }}
          </p>
        </div>

        <SafeCoverImage
          v-if="item.cover_image_url"
          :src="item.cover_image_url"
          :alt="item.title"
          aspect-class="w-24 h-18 sm:w-32 sm:h-22 rounded-lg shrink-0"
        />
      </div>

      <div
        class="mt-3.5 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3"
      >
        <div class="flex flex-wrap items-center gap-1.5">
          <span
            v-for="src in (item.source_names ?? []).slice(0, 3)"
            :key="src"
            class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            {{ src }}
          </span>
          <span
            v-for="term in item.matched_terms.slice(0, 3)"
            :key="`term-${term}`"
            class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
          >
            # {{ term }}
          </span>
        </div>

        <div class="flex shrink-0 items-center gap-2.5">
          <button
            v-if="props.isSaved"
            type="button"
            :data-testid="`radar-feed-save-${item.event_id}`"
            :disabled="props.savingEventId === item.event_id"
            :aria-pressed="props.isSaved(item.event_id)"
            :class="[
              'ph-focus-safe inline-flex items-center rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors disabled:opacity-55',
              props.isSaved(item.event_id)
                ? 'border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
            ]"
            @click="emit('toggleSave', item)"
          >
            {{
              props.savingEventId === item.event_id
                ? '保存中…'
                : props.isSaved(item.event_id)
                  ? '已入库'
                  : '收入情报库'
            }}
          </button>

          <RouterLink
            :to="`/events/${encodeURIComponent(item.event_id)}`"
            class="shrink-0 text-xs font-medium text-[var(--ph-accent)] hover:underline"
          >
            查看详情 →
          </RouterLink>
        </div>
      </div>
    </article>
  </section>
</template>

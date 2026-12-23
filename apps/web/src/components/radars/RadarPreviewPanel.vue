<script setup lang="ts">
import { useChannelsStore } from '@/stores/channels';
import type { RadarPreviewPayload } from '@/types/radars';
import { formatDateTime } from '@/utils/format';

defineProps<{
  preview: RadarPreviewPayload | null;
  loading: boolean;
  error: string | null;
  canPreview: boolean;
}>();

const emit = defineEmits<{
  run: [];
}>();

const channelsStore = useChannelsStore();
</script>

<template>
  <section
    class="space-y-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5"
    aria-label="试跑匹配预览"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-center gap-2">
        <span class="text-xs font-semibold text-[var(--ph-text)]">试跑匹配预览</span>
        <span
          v-if="preview"
          data-testid="preview-summary-counts"
          class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
        >
          评估 {{ preview.evaluated_event_count }} 起 · 命中 {{ preview.matched_count }} 起
        </span>
      </div>

      <button
        type="button"
        data-testid="run-radar-preview-btn"
        :disabled="!canPreview || loading"
        class="rounded-lg border border-[var(--ph-accent)]/45 bg-[var(--ph-accent-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
        @click="emit('run')"
      >
        {{ loading ? '试跑中…' : '试跑近 7 天事件' }}
      </button>
    </div>

    <p
      v-if="error"
      role="alert"
      class="rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-2.5 py-1.5 text-[11px] text-[var(--ph-danger)]"
    >
      {{ error }}
    </p>

    <div v-else-if="loading && !preview" class="space-y-2" aria-busy="true">
      <div class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
      <div class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
    </div>

    <template v-else-if="preview">
      <div
        v-if="preview.warnings.length > 0"
        class="space-y-1 rounded-lg border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] px-2.5 py-2 text-[11px] text-[var(--ph-warning)]"
      >
        <p v-for="(warning, idx) in preview.warnings" :key="`warn-${idx}`">
          {{ warning }}
        </p>
      </div>

      <div v-if="preview.ignored_terms.length > 0" class="space-y-1.5">
        <p class="text-[11px] font-medium text-[var(--ph-warning)]">已忽略词条</p>
        <div class="flex flex-wrap gap-1.5">
          <span
            v-for="item in preview.ignored_terms"
            :key="`${item.term}-${item.reason}`"
            data-testid="ignored-term-pill"
            class="inline-flex items-center gap-1 rounded-md border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] px-2 py-0.5 text-[11px] text-[var(--ph-warning)]"
          >
            <strong class="font-semibold">{{ item.term }}</strong>
            <span class="opacity-85">{{ item.message }}</span>
          </span>
        </div>
      </div>

      <div v-if="preview.matches.length > 0" class="space-y-2" data-testid="preview-match-list">
        <article
          v-for="match in preview.matches"
          :key="match.event_id"
          class="space-y-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-2.5"
        >
          <div class="flex items-start justify-between gap-2">
            <p class="line-clamp-2 text-xs font-medium leading-snug text-[var(--ph-text)]">
              {{ match.title }}
            </p>
            <span
              class="ph-tabular shrink-0 rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-mono text-[10px] font-semibold text-[var(--ph-accent)]"
            >
              {{ Math.round(match.match_score * 100) }}%
            </span>
          </div>

          <div class="flex flex-wrap items-center gap-1.5 text-[10px] text-[var(--ph-text-muted)]">
            <span>{{ channelsStore.resolveLabel(match.channel_key) }}</span>
            <span>·</span>
            <span class="ph-tabular">{{ formatDateTime(match.updated_at) }}</span>
            <span v-if="match.match_reason" class="text-[var(--ph-text-secondary)]">
              · {{ match.match_reason }}
            </span>
          </div>

          <div v-if="match.matched_terms.length > 0" class="flex flex-wrap gap-1">
            <span
              v-for="term in match.matched_terms.slice(0, 5)"
              :key="`${match.event_id}-${term}`"
              class="rounded bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ph-text-secondary)]"
            >
              {{ term }}
            </span>
          </div>
        </article>
      </div>

      <p
        v-else
        class="rounded-lg border border-dashed border-[var(--ph-border)] px-3 py-3 text-center text-[11px] text-[var(--ph-text-muted)]"
      >
        当前阈值下暂未命中近 7 天事件，可适当调低阈值或补充关键词后重试
      </p>
    </template>
  </section>
</template>

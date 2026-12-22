<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import CitedText from '@/components/event/CitedText.vue';
import SourceChipStrip from '@/components/event/SourceChipStrip.vue';
import PushChannelsSummaryBanner from '@/components/notifications/PushChannelsSummaryBanner.vue';
import { useCitationHighlight } from '@/composables/useCitationHighlight';
import type { RadarDigestPayload, RadarItem } from '@/types/radars';
import { buildCitationIndex, extractCitedIds, lookupCitation } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  radar: RadarItem;
  digest: RadarDigestPayload | null;
  digestLoading: boolean;
  deliveringDigest: boolean;
  savingSchedule: boolean;
  digestError: string | null;
}>();

const emit = defineEmits<{
  generate: [force: boolean];
  deliver: [];
  saveSchedule: [payload: { enabled: boolean; time: string }];
}>();

const digestCitationsOpen = ref(true);
const digestScheduleEnabled = ref(Boolean(props.radar.digest_schedule_enabled));
const digestScheduleTime = ref(props.radar.digest_schedule_time || '08:00');

const {
  activeCiteId: activeDigestCiteId,
  selectCite: handleSelectDigestCite,
  clearHighlight: clearDigestHighlight,
} = useCitationHighlight({
  idPrefix: 'digest-cite',
  onBeforeScroll: () => {
    digestCitationsOpen.value = true;
  },
});

const digestCitationIndex = computed(() => buildCitationIndex(props.digest?.citations));

function resolveKeyChangeCite(fact: string, citeId?: string | null) {
  const entry = lookupCitation(digestCitationIndex.value, citeId);
  if (!entry) return null;
  if (extractCitedIds(fact).has(entry.item.cite_id.toUpperCase())) {
    return null;
  }
  return entry;
}

watch(
  () =>
    [
      props.radar.radar_id,
      props.radar.digest_schedule_enabled,
      props.radar.digest_schedule_time,
    ] as const,
  ([, enabled, time]) => {
    digestScheduleEnabled.value = Boolean(enabled);
    digestScheduleTime.value = time || '08:00';
  },
);

watch(
  () => props.digest,
  (next) => {
    clearDigestHighlight();
    digestCitationsOpen.value = (next?.citations.length ?? 0) > 0;
  },
  { immediate: true },
);

function emitScheduleSave(): void {
  emit('saveSchedule', {
    enabled: digestScheduleEnabled.value,
    time: digestScheduleTime.value,
  });
}
</script>

<template>
  <section class="ph-card min-w-0 rounded-2xl p-5 sm:p-6" aria-labelledby="digest-heading">
    <div
      class="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ph-border)] pb-3.5"
    >
      <div>
        <h2 id="digest-heading" class="text-sm font-semibold text-[var(--ph-text)]">主题简报</h2>
        <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
          汇总近期相关事件的核心变化，每条要点均附原文出处
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2 text-[11px]">
        <span v-if="digest" class="ph-tabular text-[var(--ph-text-muted)]">
          覆盖 {{ digest.covered_event_count }} 起事件 · 更新于
          {{ formatDateTime(digest.generated_at) }}
        </span>
        <button
          v-if="digest"
          type="button"
          :disabled="digestLoading"
          class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="emit('generate', true)"
        >
          重新生成
        </button>
        <button
          type="button"
          :disabled="deliveringDigest || digestLoading"
          class="rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-2.5 py-1 font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-50"
          @click="emit('deliver')"
        >
          {{ deliveringDigest ? '推送中…' : '推送简报到通知渠道' }}
        </button>
      </div>
    </div>

    <!-- Daily Scheduled Digest Settings Bar -->
    <div
      class="mt-3.5 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/60 px-3.5 py-2.5 text-xs"
    >
      <div class="flex flex-wrap items-center gap-3">
        <label
          class="inline-flex cursor-pointer items-center gap-2 font-medium text-[var(--ph-text)]"
        >
          <input
            v-model="digestScheduleEnabled"
            type="checkbox"
            :disabled="savingSchedule"
            class="h-3.5 w-3.5 rounded accent-[var(--ph-accent)]"
            @change="emitScheduleSave"
          />
          <span>每日定时推送简报</span>
        </label>

        <div class="flex items-center gap-2">
          <label for="digest-schedule-time" class="sr-only">每日推送时间（北京时间）</label>
          <input
            id="digest-schedule-time"
            v-model="digestScheduleTime"
            type="time"
            :disabled="savingSchedule || !digestScheduleEnabled"
            class="ph-tabular rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2 py-1 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none disabled:opacity-50"
          />
          <span class="text-[11px] text-[var(--ph-text-muted)]">北京时间（默认 08:00）</span>
          <button
            v-if="digestScheduleEnabled"
            type="button"
            :disabled="savingSchedule"
            class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
            @click="emitScheduleSave"
          >
            {{ savingSchedule ? '保存中…' : '保存时间' }}
          </button>
        </div>
      </div>

      <span
        v-if="radar.last_scheduled_digest_day"
        class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
      >
        最近定时推送：{{ radar.last_scheduled_digest_day }}
      </span>
    </div>

    <!-- Bound External Push Channels & Trigger Info -->
    <PushChannelsSummaryBanner class="mt-3" variant="inline" show-trigger-hint />

    <div
      v-if="digestError"
      role="alert"
      class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
    >
      {{ digestError }}
    </div>

    <div
      v-if="digestLoading"
      aria-live="polite"
      class="mt-4 space-y-2.5 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/60 p-4"
    >
      <div class="flex items-center gap-2 text-xs font-medium text-[var(--ph-text-secondary)]">
        <span class="h-2 w-2 animate-pulse rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
        <span>正在汇总近期相关报道并核对原文出处…</span>
      </div>
      <div class="animate-pulse space-y-2">
        <div class="h-3.5 w-full rounded bg-[var(--ph-border)]" />
        <div class="h-3.5 w-4/5 rounded bg-[var(--ph-border)]" />
      </div>
    </div>

    <div v-else-if="digest" class="mt-4 space-y-4">
      <SourceChipStrip
        v-if="digest.citations.length > 0"
        :citations="digest.citations"
        :active-cite-id="activeDigestCiteId"
        @select-cite="handleSelectDigestCite"
      />

      <div class="border-l-2 border-[var(--ph-accent)] pl-4 text-sm text-[var(--ph-text)]">
        <CitedText
          :text="digest.summary"
          :citations="digest.citations"
          :active-cite-id="activeDigestCiteId"
          @select-cite="handleSelectDigestCite"
        />
      </div>

      <ul
        v-if="digest.key_changes.length > 0"
        class="space-y-2.5 rounded-xl bg-[var(--ph-surface-subtle)]/55 p-4"
      >
        <li
          v-for="(kc, idx) in digest.key_changes"
          :key="`${idx}-${kc.cite_id ?? 'kc'}`"
          class="flex flex-wrap items-start justify-between gap-2 text-xs leading-relaxed"
        >
          <div class="flex min-w-0 flex-1 items-start gap-2">
            <span
              class="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
              aria-hidden="true"
            />
            <span class="min-w-0 flex-1 text-[var(--ph-text)]">
              <CitedText
                :text="kc.fact"
                :citations="digest.citations"
                :active-cite-id="activeDigestCiteId"
                inline
                @select-cite="handleSelectDigestCite"
              />
            </span>
          </div>
          <div class="flex shrink-0 items-center gap-2">
            <RouterLink
              v-if="kc.event_id"
              :to="`/events/${encodeURIComponent(kc.event_id)}`"
              class="text-[11px] font-medium text-[var(--ph-accent)] hover:underline"
            >
              关联事件 →
            </RouterLink>
            <CiteChip
              v-if="resolveKeyChangeCite(kc.fact, kc.cite_id)"
              :cite-id="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.cite_id"
              :display-number="resolveKeyChangeCite(kc.fact, kc.cite_id)!.index"
              :source-name="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.source_name"
              :source-title="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.title"
              :active="
                activeDigestCiteId === resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.cite_id
              "
              @select="handleSelectDigestCite"
            />
          </div>
        </li>
      </ul>

      <div v-if="digest.citations.length > 0" class="border-t border-[var(--ph-border)] pt-3">
        <button
          type="button"
          :aria-expanded="digestCitationsOpen"
          class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)] hover:underline"
          @click="digestCitationsOpen = !digestCitationsOpen"
        >
          <span>{{ digestCitationsOpen ? '收起参考来源' : '展开参考来源' }}</span>
          <span class="ph-tabular font-mono">({{ digest.citations.length }})</span>
        </button>
        <div v-show="digestCitationsOpen" class="mt-3">
          <CitationSourceList
            :citations="digest.citations"
            :active-cite-id="activeDigestCiteId"
            id-prefix="digest-cite"
          />
        </div>
      </div>
    </div>

    <div
      v-else
      class="mt-4 flex flex-wrap items-center justify-between gap-4 rounded-xl bg-[var(--ph-surface-subtle)]/60 px-4 py-4"
    >
      <p class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        还没有生成该雷达的主题简报。点击右侧按钮，即可快速梳理近期最新变化与关键依据。
      </p>
      <button
        type="button"
        :disabled="digestLoading"
        class="shrink-0 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
        @click="emit('generate', false)"
      >
        生成主题简报
      </button>
    </div>
  </section>
</template>

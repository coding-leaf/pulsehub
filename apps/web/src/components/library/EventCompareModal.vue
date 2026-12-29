<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import { checkEventsCohesion } from '@/services/library';
import { compareEvents } from '@/services/qa';
import { useChannelsStore } from '@/stores/channels';
import type { CohesionCheckPayload } from '@/types/library';
import type { EventComparePayload } from '@/types/qa';
import { buildCitationIndex, lookupCitation } from '@/utils/citations';

const props = defineProps<{
  open: boolean;
  eventIds: readonly string[];
  eventTitles?: readonly string[];
}>();

const emit = defineEmits<{
  close: [];
}>();

const channelsStore = useChannelsStore();

const focusInput = ref('');
const loading = ref(false);
const error = ref<string | null>(null);
const result = ref<EventComparePayload | null>(null);
const activeCiteId = ref<string | null>(null);
const cohesion = ref<CohesionCheckPayload | null>(null);
let cohesionRequestSeq = 0;

const cohesionWarningText = computed(() => {
  if (!cohesion.value) return null;
  if (cohesion.value.cohesion_level !== 'low' && cohesion.value.cohesion_level !== 'partial') {
    return null;
  }
  return (
    cohesion.value.warning?.trim() ||
    (cohesion.value.cohesion_level === 'low'
      ? '所选事件关联度较低，对比将按独立议题客观呈现，不会强行归纳共性脉络。'
      : '所选事件中存在部分弱相关内容，对比结果可能无法归纳统一共性脉络。')
  );
});

async function loadCohesionCheck(eventIds: readonly string[]): Promise<void> {
  if (eventIds.length < 2 || eventIds.length > 5) {
    cohesion.value = null;
    return;
  }
  const seq = ++cohesionRequestSeq;
  try {
    const res = await checkEventsCohesion(eventIds);
    if (seq !== cohesionRequestSeq) return;
    cohesion.value = res;
  } catch {
    if (seq !== cohesionRequestSeq) return;
    cohesion.value = null;
  }
}

watch(
  [() => props.open, () => props.eventIds.join(',')],
  ([isOpen]) => {
    if (isOpen) {
      focusInput.value = '';
      error.value = null;
      result.value = null;
      activeCiteId.value = null;
      cohesion.value = null;
      void loadCohesionCheck([...props.eventIds]);
    } else {
      cohesionRequestSeq += 1;
      cohesion.value = null;
    }
  },
  { immediate: true },
);

function closeModal(): void {
  if (loading.value) return;
  emit('close');
}

function getCitationMeta(citeId: string) {
  if (!result.value) return null;
  return lookupCitation(buildCitationIndex(result.value.citations), citeId);
}

async function runComparison(): Promise<void> {
  if (loading.value) return;
  if (props.eventIds.length < 2 || props.eventIds.length > 5) {
    error.value = '请选择 2 至 5 起事件进行横向对比';
    return;
  }

  loading.value = true;
  error.value = null;
  result.value = null;
  try {
    const payload = await compareEvents({
      event_ids: [...props.eventIds],
      focus: focusInput.value.trim() || undefined,
    });
    if (payload.safety_status === 'refused' || payload.status === 'refused') {
      error.value = '当前对比请求超出资讯客观整理范围，暂不支持生成。';
      return;
    }
    if (payload.status === 'error') {
      error.value = 'AI 对比服务暂时不可用，请稍后重试。';
      return;
    }
    result.value = payload;
  } catch (err) {
    error.value = formatApiErrorMessage(err, '生成横向对比失败，请稍后重试', {
      quotaExceeded: '今日 AI 问答/对比次数已达上限，请明天再试。',
      unavailable: 'AI 对比服务当前繁忙，请稍后再试。',
    });
  } finally {
    loading.value = false;
  }
}

</script>

<template>
  <PhDialog
    :open="open"
    mode="modal"
    labelled-by="event-compare-title"
    :disabled-close="loading"
    panel-class="ph-card ph-scroll flex max-h-[88dvh] w-full max-w-3xl flex-col overflow-y-auto rounded-2xl p-6 shadow-xl"
    @close="closeModal"
  >
      <div class="flex items-start justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
        <div>
          <h2 id="event-compare-title" class="text-base font-semibold text-[var(--ph-text)]">
            AI 横向对比
          </h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            已选择 {{ eventIds.length }} 起事件
          </p>
        </div>
        <button
          type="button"
          :disabled="loading"
          class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="closeModal"
        >
          关闭
        </button>
      </div>

      <div v-if="eventTitles && eventTitles.length > 0" class="mt-3 flex flex-wrap gap-1.5">
        <span
          v-for="(t, idx) in eventTitles"
          :key="`${t}-${idx}`"
          class="max-w-[260px] truncate rounded-md bg-[var(--ph-surface-subtle)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)]"
        >
          {{ t }}
        </span>
      </div>

      <p
        v-if="cohesionWarningText"
        data-testid="compare-cohesion-warning"
        role="status"
        class="mt-3 rounded-xl border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] px-3.5 py-2 text-xs leading-relaxed text-[var(--ph-warning)]"
      >
        {{ cohesionWarningText }}
      </p>

      <form class="mt-4 flex flex-wrap items-center gap-2" @submit.prevent="runComparison">
        <label for="event-compare-focus" class="sr-only">对比关注维度</label>
        <input
          id="event-compare-focus"
          v-model="focusInput"
          type="text"
          maxlength="200"
          :disabled="loading"
          placeholder="可选：重点对比各方影响、政策路径或时间线差异"
          class="ph-input min-w-[220px] flex-1 rounded-xl px-3.5 py-2 text-xs placeholder:text-[var(--ph-text-muted)] disabled:opacity-60"
        />
        <button
          type="submit"
          data-testid="run-event-compare-btn"
          :disabled="loading || eventIds.length < 2 || eventIds.length > 5"
          class="shrink-0 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
        >
          {{ loading ? '正在对比…' : result ? '重新对比' : '开始对比' }}
        </button>
      </form>

      <div
        v-if="error"
        role="alert"
        data-testid="event-compare-error"
        class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
      >
        {{ error }}
      </div>

      <div v-if="loading" class="mt-5 space-y-3" aria-busy="true">
        <div class="h-20 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
        <div class="h-28 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
      </div>

      <div v-else-if="result" class="mt-5 space-y-5" data-testid="event-compare-result">
        <section class="space-y-2">
          <h3 class="text-sm font-semibold text-[var(--ph-text)]">{{ result.title }}</h3>
          <p
            data-testid="compare-executive-summary"
            class="border-l-2 border-[var(--ph-accent)] pl-3.5 text-sm leading-relaxed text-[var(--ph-text-secondary)]"
          >
            {{ result.executive_summary }}
          </p>
        </section>

        <section v-if="result.common_threads.length > 0" class="space-y-2">
          <h4 class="text-xs font-semibold text-[var(--ph-text-muted)] uppercase">共性脉络</h4>
          <ul class="space-y-1.5 rounded-xl bg-[var(--ph-surface-subtle)]/60 p-3.5 text-xs text-[var(--ph-text)]">
            <li
              v-for="(item, idx) in result.common_threads"
              :key="`ct-${idx}`"
              class="flex items-start gap-2"
            >
              <span class="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]" />
              <span>{{ item }}</span>
            </li>
          </ul>
        </section>
        <p
          v-else
          data-testid="compare-no-common-threads"
          class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5 text-xs text-[var(--ph-text-muted)]"
        >
          所选事件分属不同议题，未提炼出强共性脉络
        </p>

        <section v-if="result.key_differences.length > 0" class="space-y-2">
          <h4 class="text-xs font-semibold text-[var(--ph-text-muted)] uppercase">关键差异维度</h4>
          <div class="grid gap-2.5 sm:grid-cols-2" data-testid="compare-differences">
            <article
              v-for="(diff, idx) in result.key_differences"
              :key="`diff-${idx}`"
              class="space-y-1.5 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5"
            >
              <h5 class="text-xs font-semibold text-[var(--ph-text)]">{{ diff.dimension }}</h5>
              <p class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
                {{ diff.summary }}
              </p>
              <div v-if="diff.cite_ids.length > 0" class="flex flex-wrap gap-1 pt-0.5">
                <template v-for="cid in diff.cite_ids" :key="cid">
                  <CiteChip
                    v-if="getCitationMeta(cid)"
                    :cite-id="getCitationMeta(cid)!.item.cite_id"
                    :display-number="getCitationMeta(cid)!.index"
                    :source-name="getCitationMeta(cid)!.item.source_name"
                    :source-title="getCitationMeta(cid)!.item.title"
                    :active="activeCiteId === getCitationMeta(cid)!.item.cite_id"
                    @select="activeCiteId = $event"
                  />
                </template>
              </div>
            </article>
          </div>
        </section>

        <section v-if="result.event_matrix.length > 0" class="space-y-2">
          <h4 class="text-xs font-semibold text-[var(--ph-text-muted)] uppercase">事件对照矩阵</h4>
          <div class="overflow-x-auto rounded-xl border border-[var(--ph-border)]">
            <table
              class="w-full min-w-[520px] border-collapse text-left text-xs"
              data-testid="compare-matrix-table"
            >
              <thead>
                <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] text-[var(--ph-text-muted)]">
                  <th class="px-3.5 py-2.5">事件</th>
                  <th class="px-3 py-2.5 whitespace-nowrap">频道</th>
                  <th class="px-3 py-2.5 text-right whitespace-nowrap">热度</th>
                  <th class="px-3.5 py-2.5">核心要点</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-[var(--ph-border)]">
                <tr v-for="row in result.event_matrix" :key="row.event_id">
                  <td class="px-3.5 py-2.5 font-medium text-[var(--ph-text)]">
                    <RouterLink
                      :to="`/events/${encodeURIComponent(row.event_id)}`"
                      class="hover:text-[var(--ph-accent)]"
                    >
                      {{ row.title }}
                    </RouterLink>
                  </td>
                  <td class="px-3 py-2.5 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ channelsStore.resolveLabel(row.channel_key) }}
                  </td>
                  <td class="ph-tabular px-3 py-2.5 text-right whitespace-nowrap font-mono text-[var(--ph-text-secondary)]">
                    {{ row.heat_score.toFixed(0) }}
                  </td>
                  <td class="px-3.5 py-2.5 text-[var(--ph-text-secondary)]">
                    {{ row.core_takeaway }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section v-if="result.citations.length > 0" class="border-t border-[var(--ph-border)] pt-4">
          <CitationSourceList
            :citations="result.citations"
            :active-cite-id="activeCiteId"
            id-prefix="compare-cite"
          />
        </section>
      </div>
  </PhDialog>
</template>

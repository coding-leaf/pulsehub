<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchLibraryItems } from '@/services/library';
import { fetchRadars } from '@/services/radars';
import { fetchReportTemplates, generateReport } from '@/services/reports';
import { useChannelsStore } from '@/stores/channels';
import type { SavedEventItem } from '@/types/library';
import type { RadarItem } from '@/types/radars';
import {
  MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH,
  MAX_REPORT_FOCUS_NOTE_LENGTH,
  REPORT_LENGTH_TIER_OPTIONS,
  REPORT_TEMPLATE_OPTIONS,
  REPORT_WRITING_STYLE_OPTIONS,
  type ReportDetailResponse,
  type ReportLengthTier,
  type ReportSourceMode,
  type ReportTemplateItem,
  type ReportTemplateType,
  type ReportWritingStyle,
} from '@/types/reports';

const MAX_SELECTED_EVENTS = 12;

const props = withDefaults(
  defineProps<{
    open: boolean;
    initialEventIds?: string[];
    initialRadarId?: string | null;
  }>(),
  {
    initialEventIds: () => [],
    initialRadarId: null,
  },
);

const emit = defineEmits<{
  close: [];
  created: [report: ReportDetailResponse];
}>();

function normalizeInitialEventIds(ids?: string[]): string[] {
  if (!ids || ids.length === 0) return [];
  const seen = new Set<string>();
  const result: string[] = [];
  for (const raw of ids) {
    const trimmed = raw.trim();
    if (!trimmed || seen.has(trimmed)) continue;
    seen.add(trimmed);
    result.push(trimmed);
    if (result.length >= MAX_SELECTED_EVENTS) break;
  }
  return result;
}

const channelsStore = useChannelsStore();

const sourceMode = ref<ReportSourceMode>('events');
const templateType = ref<ReportTemplateType>('weekly_brief');
const customTemplateId = ref<string | null>(null);
const customTemplates = ref<ReportTemplateItem[]>([]);
const focusNote = ref('');
const writingStyle = ref<ReportWritingStyle>('executive');
const lengthTier = ref<ReportLengthTier>('standard');
const customStyleNote = ref('');

const loadingSources = ref(false);
const sourcesError = ref<string | null>(null);
const savedEvents = ref<SavedEventItem[]>([]);
const radars = ref<RadarItem[]>([]);

const selectedEventIds = ref<Set<string>>(new Set());
const selectedRadarId = ref('');

const generating = ref(false);
const submitError = ref<string | null>(null);

const sourceTabs: PhTabItem[] = [
  { key: 'events', label: '从情报库选事件' },
  { key: 'radar', label: '从主题雷达生成' },
];

const selectedCount = computed(() => selectedEventIds.value.size);

const selectedCustomTemplate = computed(() => {
  if (templateType.value !== 'custom' || !customTemplateId.value) return null;
  return customTemplates.value.find((tpl) => tpl.template_id === customTemplateId.value) ?? null;
});

const focusNotePlaceholder = computed(() => {
  const tplDefault = selectedCustomTemplate.value?.default_focus_note?.trim();
  if (tplDefault) return tplDefault;
  return '例如：重点关注产业链供给端变化与监管时间节点';
});

const canSubmit = computed(() => {
  if (generating.value) return false;
  if (templateType.value === 'custom' && !customTemplateId.value) return false;
  if (sourceMode.value === 'events') {
    return selectedCount.value >= 1 && selectedCount.value <= MAX_SELECTED_EVENTS;
  }
  return Boolean(selectedRadarId.value);
});

function selectBuiltInTemplate(type: ReportTemplateType): void {
  templateType.value = type;
  customTemplateId.value = null;
}

function selectCustomTemplate(tpl: ReportTemplateItem): void {
  templateType.value = 'custom';
  customTemplateId.value = tpl.template_id;
}

async function loadSources(): Promise<void> {
  loadingSources.value = true;
  sourcesError.value = null;
  try {
    await channelsStore.ensureLoaded();
    const [libraryRes, radarList, templateRes] = await Promise.all([
      fetchLibraryItems({ page: 1, page_size: 50 }),
      fetchRadars(),
      fetchReportTemplates().catch(() => ({ items: [] as ReportTemplateItem[] })),
    ]);
    savedEvents.value = libraryRes.items;
    radars.value = radarList;
    customTemplates.value = templateRes.items ?? [];
    if (!selectedRadarId.value && radarList.length > 0) {
      selectedRadarId.value = radarList[0]!.radar_id;
    }
    const preselected = normalizeInitialEventIds(props.initialEventIds);
    const preferredRadarId = props.initialRadarId?.trim() || '';
    const matchedRadar = preferredRadarId
      ? radarList.find((item) => item.radar_id === preferredRadarId)
      : undefined;
    if (preselected.length > 0) {
      const savedIdSet = new Set(libraryRes.items.map((item) => item.event_id));
      const matched = preselected.filter((id) => savedIdSet.has(id)).slice(0, MAX_SELECTED_EVENTS);
      selectedEventIds.value = new Set(matched);
      sourceMode.value = 'events';
    } else if (matchedRadar) {
      selectedRadarId.value = matchedRadar.radar_id;
      sourceMode.value = 'radar';
    } else if (libraryRes.items.length === 0 && radarList.length > 0) {
      sourceMode.value = 'radar';
    }
  } catch (err) {
    sourcesError.value = formatApiErrorMessage(err, '加载情报库与雷达列表失败，请稍后重试');
  } finally {
    loadingSources.value = false;
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      sourceMode.value = 'events';
      templateType.value = 'weekly_brief';
      customTemplateId.value = null;
      focusNote.value = '';
      writingStyle.value = 'executive';
      lengthTier.value = 'standard';
      customStyleNote.value = '';
      selectedEventIds.value = new Set();
      selectedRadarId.value = '';
      submitError.value = null;
      void loadSources();
    }
  },
  { immediate: true },
);

function handleModeChange(nextKey: string): void {
  sourceMode.value = nextKey === 'radar' ? 'radar' : 'events';
  submitError.value = null;
}

function toggleEventSelection(eventId: string): void {
  const next = new Set(selectedEventIds.value);
  if (next.has(eventId)) {
    next.delete(eventId);
  } else if (next.size < MAX_SELECTED_EVENTS) {
    next.add(eventId);
  }
  selectedEventIds.value = next;
  submitError.value = null;
}

function handleClose(): void {
  if (generating.value) return;
  emit('close');
}

async function handleSubmit(): Promise<void> {
  if (!canSubmit.value) return;
  generating.value = true;
  submitError.value = null;
  try {
    const trimmedFocus = focusNote.value.trim();
    const trimmedCustomStyle = customStyleNote.value.trim();
    const report = await generateReport({
      template_type: templateType.value,
      ...(templateType.value === 'custom' && customTemplateId.value
        ? { custom_template_id: customTemplateId.value }
        : {}),
      source_mode: sourceMode.value,
      event_ids: sourceMode.value === 'events' ? Array.from(selectedEventIds.value) : [],
      radar_id: sourceMode.value === 'radar' ? selectedRadarId.value : null,
      focus_note: trimmedFocus || null,
      writing_style: writingStyle.value,
      length_tier: lengthTier.value,
      custom_style_note: trimmedCustomStyle || null,
    });
    emit('created', report);
  } catch (err) {
    submitError.value = formatApiErrorMessage(err, '提交研报生成任务失败，请稍后重试', {
      quotaExceeded: '今日研报/简报生成次数已达上限，请明天再试',
      rateLimited: '研报生成过于频繁，请稍后再试',
      unavailable: 'AI 研报任务队列暂时不可用，请稍后再试',
      timeout: '提交研报请求超时，请稍后在列表查看或重试',
    });
  } finally {
    generating.value = false;
  }
}
</script>

<template>
  <PhDialog
    :open="open"
    mode="modal"
    labelled-by="report-create-title"
    :disabled-close="generating"
    panel-class="ph-card ph-scroll flex max-h-[88dvh] w-full max-w-2xl flex-col overflow-y-auto rounded-2xl p-6 shadow-xl"
    @close="handleClose"
  >
    <div class="flex items-start justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
      <div>
        <h2 id="report-create-title" class="text-base font-semibold text-[var(--ph-text)]">
          新建 AI 专题研报
        </h2>
        <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
          基于已通过合规审核的多源报道生成带逐句溯源的结构化研报
        </p>
      </div>
      <button
        type="button"
        :disabled="generating"
        class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
        @click="handleClose"
      >
        关闭
      </button>
    </div>

    <form class="mt-4 space-y-5" @submit.prevent="handleSubmit">
      <FeedbackBanner
        v-if="submitError"
        type="error"
        :text="submitError"
        @dismiss="submitError = null"
      />

      <!-- 1. Source Selection -->
      <section class="space-y-3">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <span class="text-xs font-semibold text-[var(--ph-text)]">选择素材来源</span>
          <PhTabs
            :model-value="sourceMode"
            :tabs="sourceTabs"
            ariaLabel="研报素材来源"
            id-prefix="report-source"
            size="sm"
            @update:model-value="handleModeChange"
          />
        </div>

        <div v-if="loadingSources" class="space-y-2" aria-busy="true">
          <div class="h-12 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
          <div class="h-12 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
        </div>

        <FeedbackBanner
          v-else-if="sourcesError"
          type="error"
          :text="sourcesError"
          :dismissible="false"
        />

        <!-- Events Source Panel -->
        <div
          v-else-if="sourceMode === 'events'"
          id="report-source-panel-events"
          role="tabpanel"
          aria-labelledby="report-source-tab-events"
          class="space-y-2"
        >
          <div class="flex items-center justify-between text-[11px] text-[var(--ph-text-muted)]">
            <span>请勾选 1–{{ MAX_SELECTED_EVENTS }} 起已收藏事件</span>
            <span class="ph-tabular font-medium text-[var(--ph-accent)]">
              已选 {{ selectedCount }} / {{ MAX_SELECTED_EVENTS }}
            </span>
          </div>

          <div
            v-if="savedEvents.length === 0"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-5 text-center text-xs text-[var(--ph-text-muted)]"
          >
            情报库暂无收藏事件。可先前往热点广场收藏事件，或切换为「从主题雷达生成」。
          </div>

          <div
            v-else
            class="ph-scroll max-h-52 space-y-1.5 overflow-y-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-2"
          >
            <label
              v-for="item in savedEvents"
              :key="item.saved_id"
              :class="[
                'flex cursor-pointer items-start gap-2.5 rounded-lg border px-3 py-2 text-xs transition-colors',
                selectedEventIds.has(item.event_id)
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-transparent bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)]',
              ]"
            >
              <input
                type="checkbox"
                :data-testid="`report-source-event-${item.event_id}`"
                :checked="selectedEventIds.has(item.event_id)"
                :disabled="
                  generating ||
                  (!selectedEventIds.has(item.event_id) && selectedCount >= MAX_SELECTED_EVENTS)
                "
                class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
                @change="toggleEventSelection(item.event_id)"
              />
              <div class="min-w-0 flex-1">
                <p class="truncate font-medium text-[var(--ph-text)]">
                  {{ item.event.title }}
                </p>
                <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
                  {{ channelsStore.resolveLabel(item.event.channel_key) }} ·
                  {{ item.event.source_count }} 家媒体
                </p>
              </div>
            </label>
          </div>
        </div>

        <!-- Radar Source Panel -->
        <div
          v-else
          id="report-source-panel-radar"
          role="tabpanel"
          aria-labelledby="report-source-tab-radar"
          class="space-y-2"
        >
          <div
            v-if="radars.length === 0"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-5 text-center text-xs text-[var(--ph-text-muted)]"
          >
            暂无主题雷达。请先前往雷达页创建追踪主题，或切换为「从情报库选事件」。
          </div>

          <div
            v-else
            class="ph-scroll max-h-52 space-y-1.5 overflow-y-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-2"
          >
            <label
              v-for="radar in radars"
              :key="radar.radar_id"
              :class="[
                'flex cursor-pointer items-start gap-2.5 rounded-lg border px-3 py-2 text-xs transition-colors',
                selectedRadarId === radar.radar_id
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-transparent bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)]',
              ]"
            >
              <input
                v-model="selectedRadarId"
                type="radio"
                name="report-radar-id"
                :value="radar.radar_id"
                :disabled="generating"
                class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
              />
              <div class="min-w-0 flex-1">
                <p class="truncate font-medium text-[var(--ph-text)]">
                  {{ radar.name }}
                </p>
                <p class="mt-0.5 truncate text-[11px] text-[var(--ph-text-muted)]">
                  {{
                    radar.keywords.length > 0
                      ? radar.keywords.slice(0, 5).join(' · ')
                      : radar.semantic_query || '已启用主题追踪'
                  }}
                </p>
              </div>
            </label>
          </div>
        </div>
      </section>

      <!-- 2. Business Template Selection -->
      <section class="space-y-2.5">
        <span class="block text-xs font-semibold text-[var(--ph-text)]">选择研报模板</span>
        <div class="grid gap-2.5 sm:grid-cols-2">
          <button
            v-for="tpl in REPORT_TEMPLATE_OPTIONS"
            :key="tpl.value"
            type="button"
            :disabled="generating"
            :aria-pressed="templateType === tpl.value && !customTemplateId"
            :data-testid="`report-template-option-${tpl.value}`"
            :class="[
              'rounded-xl border p-3 text-left transition-colors',
              templateType === tpl.value && !customTemplateId
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="selectBuiltInTemplate(tpl.value)"
          >
            <p class="text-xs font-semibold text-[var(--ph-text)]">{{ tpl.label }}</p>
            <p class="mt-1 text-[11px] leading-relaxed text-[var(--ph-text-muted)]">
              {{ tpl.description }}
            </p>
          </button>
          <button
            v-for="tpl in customTemplates"
            :key="tpl.template_id"
            type="button"
            :disabled="generating"
            :aria-pressed="templateType === 'custom' && customTemplateId === tpl.template_id"
            :data-testid="`report-custom-template-option-${tpl.template_id}`"
            :class="[
              'rounded-xl border p-3 text-left transition-colors',
              templateType === 'custom' && customTemplateId === tpl.template_id
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="selectCustomTemplate(tpl)"
          >
            <div class="flex items-center gap-1.5">
              <p class="truncate text-xs font-semibold text-[var(--ph-text)]">{{ tpl.name }}</p>
              <span class="shrink-0 rounded bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ph-text-secondary)]">
                自定义
              </span>
            </div>
            <p class="mt-1 line-clamp-2 text-[11px] leading-relaxed text-[var(--ph-text-muted)]">
              {{ tpl.description || tpl.sections.join(' · ') }}
            </p>
          </button>
        </div>
      </section>

      <!-- 3. Focus Note & Personalization -->
      <section class="space-y-4">
        <div class="space-y-1.5">
          <div class="flex items-center justify-between gap-2">
            <label for="report-focus-note" class="block text-xs font-semibold text-[var(--ph-text)]">
              关注侧重点（可选）
            </label>
            <span
              data-testid="report-focus-note-count"
              class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
            >
              {{ focusNote.length }} / {{ MAX_REPORT_FOCUS_NOTE_LENGTH }}
            </span>
          </div>
          <textarea
            id="report-focus-note"
            v-model="focusNote"
            rows="2"
            :maxlength="MAX_REPORT_FOCUS_NOTE_LENGTH"
            :disabled="generating"
            :placeholder="focusNotePlaceholder"
            class="ph-input w-full rounded-xl px-3.5 py-2 text-xs"
          />
        </div>

        <!-- Writing Style -->
        <div class="space-y-2">
          <span class="block text-xs font-semibold text-[var(--ph-text)]">写作风格</span>
          <div class="grid gap-2 sm:grid-cols-2">
            <button
              v-for="opt in REPORT_WRITING_STYLE_OPTIONS"
              :key="opt.value"
              type="button"
              :disabled="generating"
              :aria-pressed="writingStyle === opt.value"
              :data-testid="`report-writing-style-${opt.value}`"
              :class="[
                'rounded-xl border px-3 py-2 text-left transition-colors disabled:opacity-50',
                writingStyle === opt.value
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="writingStyle = opt.value"
            >
              <p class="text-xs font-semibold text-[var(--ph-text)]">{{ opt.label }}</p>
              <p class="mt-0.5 text-[11px] leading-snug text-[var(--ph-text-muted)]">
                {{ opt.hint }}
              </p>
            </button>
          </div>
        </div>

        <!-- Length Tier -->
        <div class="space-y-2">
          <span class="block text-xs font-semibold text-[var(--ph-text)]">篇幅深度</span>
          <div
            class="grid grid-cols-3 gap-1 rounded-xl bg-[var(--ph-surface-recessed)] p-1"
            role="group"
            aria-label="篇幅深度"
          >
            <button
              v-for="tier in REPORT_LENGTH_TIER_OPTIONS"
              :key="tier.value"
              type="button"
              :disabled="generating"
              :aria-pressed="lengthTier === tier.value"
              :data-testid="`report-length-tier-${tier.value}`"
              :class="[
                'rounded-lg px-3 py-1.5 text-xs font-medium transition-colors disabled:opacity-50',
                lengthTier === tier.value
                  ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-accent)] shadow-xs'
                  : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="lengthTier = tier.value"
            >
              {{ tier.label }}
            </button>
          </div>
        </div>

        <!-- Custom Style Note -->
        <div class="space-y-1.5">
          <div class="flex items-center justify-between gap-2">
            <label
              for="report-custom-style-note"
              class="block text-xs font-semibold text-[var(--ph-text)]"
            >
              补充风格要求（可选）
            </label>
            <span
              data-testid="report-custom-style-note-count"
              class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
            >
              {{ customStyleNote.length }} / {{ MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH }}
            </span>
          </div>
          <textarea
            id="report-custom-style-note"
            v-model="customStyleNote"
            rows="2"
            :maxlength="MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH"
            :disabled="generating"
            data-testid="report-custom-style-note"
            placeholder="例如：面向技术负责人，多谈架构取舍与落地成本"
            class="ph-input w-full rounded-xl px-3.5 py-2 text-xs"
          />
        </div>
      </section>

      <!-- Footer Actions -->
      <div class="flex flex-wrap items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4">
        <button
          type="button"
          :disabled="generating"
          class="ph-btn ph-btn-secondary"
          @click="handleClose"
        >
          取消
        </button>
        <button
          type="submit"
          data-testid="submit-generate-report-btn"
          :disabled="!canSubmit"
          class="ph-btn ph-btn-primary"
        >
          {{ generating ? '提交中…' : '生成专题研报' }}
        </button>
      </div>
    </form>
  </PhDialog>
</template>

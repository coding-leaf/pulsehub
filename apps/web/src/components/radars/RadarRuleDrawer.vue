<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import PhDialog from '@/components/common/PhDialog.vue';
import RadarNoiseFilterSection from '@/components/radars/RadarNoiseFilterSection.vue';
import RadarPreviewPanel from '@/components/radars/RadarPreviewPanel.vue';
import RadarReportScheduleSection from '@/components/radars/RadarReportScheduleSection.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchSourcesDirectory } from '@/services/discovery';
import { fetchNotificationChannels } from '@/services/notifications';
import {
  createRadar,
  deleteRadar,
  fetchRadarTemplates,
  previewRadarRule,
  updateRadar,
} from '@/services/radars';
import { fetchReportTemplates } from '@/services/reports';
import { useChannelsStore } from '@/stores/channels';
import type { SourceDirectoryItem } from '@/types/discovery';
import type { NotificationChannelItem } from '@/types/notifications';
import type {
  RadarItem,
  RadarPreviewPayload,
  RadarReportScheduleFrequency,
  RadarTemplate,
} from '@/types/radars';
import {
  MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH,
  type ReportLengthTier,
  type ReportTemplateItem,
  type ReportTemplateType,
  type ReportWritingStyle,
} from '@/types/reports';
import { RADAR_SCORE_PRESETS, resolveMatchStrategyLabel } from '@/utils/radarStrategy';

const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/;

const props = withDefaults(
  defineProps<{
    open: boolean;
    radar?: RadarItem | null;
    initialTemplate?: RadarTemplate | null;
    initialTopic?: string | null;
    initialChannelKeys?: string[];
    allowDelete?: boolean;
    titleCreate?: string;
    titleEdit?: string;
    idPrefix?: string;
  }>(),
  {
    radar: null,
    initialTemplate: null,
    initialTopic: null,
    initialChannelKeys: () => [],
    allowDelete: false,
    titleCreate: '新建主题雷达',
    titleEdit: '编辑雷达规则',
    idPrefix: 'radar-drawer',
  },
);

const emit = defineEmits<{
  close: [];
  saved: [payload: { radar: RadarItem; isNew: boolean }];
  deleted: [radar: RadarItem];
}>();

const channelsStore = useChannelsStore();
const channels = computed(() => channelsStore.channels);

const saving = ref(false);
const deleting = ref(false);
const confirmDelete = ref(false);
const formError = ref<string | null>(null);
const keywordInput = ref('');
const entityInput = ref('');

const templates = ref<RadarTemplate[]>([]);
const templatesLoaded = ref(false);
const activeTemplateId = ref<string | null>(null);

const customReportTemplates = ref<ReportTemplateItem[]>([]);
const customReportTemplatesLoaded = ref(false);

const notificationChannels = ref<NotificationChannelItem[]>([]);
const channelsLoaded = ref(false);
const allChannelsMode = ref(true);

const directorySources = ref<SourceDirectoryItem[]>([]);
const sourcesLoaded = ref(false);
const sourcesLoading = ref(false);
const noiseFilterRef = ref<InstanceType<typeof RadarNoiseFilterSection> | null>(null);

const previewResult = ref<RadarPreviewPayload | null>(null);
const previewLoading = ref(false);
const previewError = ref<string | null>(null);

const form = reactive({
  name: '',
  semantic_query: '',
  keywords: [] as string[],
  entities: [] as string[],
  exclude_keywords: [] as string[],
  channel_keys: [] as string[],
  include_sources: [] as string[],
  exclude_sources: [] as string[],
  notification_channel_ids: [] as string[],
  min_match_score: 0.62,
  enabled: true,
  digest_schedule_enabled: false,
  digest_schedule_time: '08:00',
  report_schedule_enabled: false,
  report_schedule_frequency: 'weekly_monday' as RadarReportScheduleFrequency,
  report_schedule_time: '09:00',
  report_schedule_template_type: 'weekly_brief' as ReportTemplateType,
  report_schedule_custom_template_id: null as string | null,
  report_schedule_writing_style: 'executive' as ReportWritingStyle,
  report_schedule_length_tier: 'standard' as ReportLengthTier,
  report_schedule_custom_style_note: '',
  report_schedule_notify_external: false,
});

const isEditing = computed(() => Boolean(props.radar));

const externalChannels = computed(() =>
  notificationChannels.value.filter(
    (ch) => ch.channel_type !== 'in_app' && ch.channel_type !== 'rss',
  ),
);

const hasRuleSignal = computed(() => {
  return (
    form.semantic_query.trim().length > 0 ||
    form.keywords.length > 0 ||
    form.entities.length > 0 ||
    keywordInput.value.trim().length > 0 ||
    entityInput.value.trim().length > 0
  );
});

function parseTokens(rawInput: string): string[] {
  return rawInput
    .split(/[,，\n]/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0 && item.length <= 32);
}

function appendTokens(target: string[], rawInput: string): void {
  for (const token of parseTokens(rawInput)) {
    if (!target.includes(token) && target.length < 20) {
      target.push(token);
    }
  }
}

function mergePendingTokens(base: string[], rawInput: string): string[] {
  const merged = [...base];
  appendTokens(merged, rawInput);
  return merged;
}

function commitKeywordInput(): void {
  if (!keywordInput.value.trim()) return;
  appendTokens(form.keywords, keywordInput.value);
  keywordInput.value = '';
}

function commitEntityInput(): void {
  if (!entityInput.value.trim()) return;
  appendTokens(form.entities, entityInput.value);
  entityInput.value = '';
}

function handleTagKeydown(ev: KeyboardEvent, kind: 'keywords' | 'entities'): void {
  if (ev.key === 'Enter' || ev.key === ',' || ev.key === '，') {
    ev.preventDefault();
    if (kind === 'keywords') commitKeywordInput();
    else commitEntityInput();
  }
}

function removeToken(list: string[], index: number): void {
  list.splice(index, 1);
}

function toggleChannelKey(channelKey: string): void {
  const idx = form.channel_keys.indexOf(channelKey);
  if (idx >= 0) form.channel_keys.splice(idx, 1);
  else form.channel_keys.push(channelKey);
}

function selectAllExternalChannels(): void {
  allChannelsMode.value = true;
  form.notification_channel_ids = [];
}

function toggleNotificationChannel(channelConfigId: string): void {
  allChannelsMode.value = false;
  const idx = form.notification_channel_ids.indexOf(channelConfigId);
  if (idx >= 0) {
    form.notification_channel_ids.splice(idx, 1);
  } else {
    form.notification_channel_ids.push(channelConfigId);
  }
}

function applyTemplate(tpl: RadarTemplate, autoPreview = true): void {
  activeTemplateId.value = tpl.template_id;
  form.name = tpl.name;
  form.semantic_query = tpl.semantic_query || '';
  form.keywords = [...tpl.keywords];
  form.entities = [...tpl.entities];
  form.exclude_keywords = [];
  form.channel_keys = [...tpl.channel_keys];
  form.include_sources = [];
  form.exclude_sources = [];
  form.min_match_score = Number(tpl.min_match_score.toFixed(2));
  form.digest_schedule_enabled = Boolean(tpl.digest_schedule_enabled);
  form.digest_schedule_time = tpl.digest_schedule_time || '08:00';
  keywordInput.value = '';
  entityInput.value = '';
  formError.value = null;
  if (autoPreview) {
    void runPreview();
  }
}

function syncFromProps(): void {
  const r = props.radar;
  previewResult.value = null;
  previewError.value = null;
  formError.value = null;
  confirmDelete.value = false;
  keywordInput.value = '';
  entityInput.value = '';

  if (r) {
    activeTemplateId.value = null;
    form.name = r.name;
    form.semantic_query = r.semantic_query || '';
    form.keywords = [...r.keywords];
    form.entities = [...r.entities];
    form.exclude_keywords = [...(r.exclude_keywords ?? [])];
    form.channel_keys = [...r.channel_keys];
    form.include_sources = [...(r.include_sources ?? [])];
    form.exclude_sources = [...(r.exclude_sources ?? [])];
    form.notification_channel_ids = [...(r.notification_channel_ids ?? [])];
    allChannelsMode.value = form.notification_channel_ids.length === 0;
    form.min_match_score = r.min_match_score;
    form.enabled = r.enabled;
    form.digest_schedule_enabled = Boolean(r.digest_schedule_enabled);
    form.digest_schedule_time = r.digest_schedule_time || '08:00';
    form.report_schedule_enabled = Boolean(r.report_schedule_enabled);
    form.report_schedule_frequency = r.report_schedule_frequency || 'weekly_monday';
    form.report_schedule_time = r.report_schedule_time || '09:00';
    form.report_schedule_template_type = r.report_schedule_template_type || 'weekly_brief';
    form.report_schedule_custom_template_id = r.report_schedule_custom_template_id ?? null;
    form.report_schedule_writing_style = r.report_schedule_writing_style || 'executive';
    form.report_schedule_length_tier = r.report_schedule_length_tier || 'standard';
    form.report_schedule_custom_style_note = r.report_schedule_custom_style_note ?? '';
    form.report_schedule_notify_external = Boolean(r.report_schedule_notify_external);
  } else if (props.initialTemplate) {
    form.notification_channel_ids = [];
    allChannelsMode.value = true;
    form.enabled = true;
    form.report_schedule_enabled = false;
    form.report_schedule_frequency = 'weekly_monday';
    form.report_schedule_time = '09:00';
    form.report_schedule_template_type = 'weekly_brief';
    form.report_schedule_custom_template_id = null;
    form.report_schedule_writing_style = 'executive';
    form.report_schedule_length_tier = 'standard';
    form.report_schedule_custom_style_note = '';
    form.report_schedule_notify_external = false;
    applyTemplate(props.initialTemplate, true);
  } else {
    const topic = props.initialTopic?.trim() || '';
    activeTemplateId.value = null;
    form.name = topic ? topic.slice(0, 60) : '';
    form.semantic_query = topic
      ? `持续追踪「${topic}」相关的最新进展与多源报道`.slice(0, 300)
      : '';
    form.keywords = topic ? [topic.slice(0, 32)] : [];
    form.entities = [];
    form.exclude_keywords = [];
    form.channel_keys = props.initialChannelKeys?.length ? [...props.initialChannelKeys] : [];
    form.include_sources = [];
    form.exclude_sources = [];
    form.notification_channel_ids = [];
    allChannelsMode.value = true;
    form.min_match_score = 0.62;
    form.enabled = true;
    form.digest_schedule_enabled = false;
    form.digest_schedule_time = '08:00';
    form.report_schedule_enabled = false;
    form.report_schedule_frequency = 'weekly_monday';
    form.report_schedule_time = '09:00';
    form.report_schedule_template_type = 'weekly_brief';
    form.report_schedule_custom_template_id = null;
    form.report_schedule_writing_style = 'executive';
    form.report_schedule_length_tier = 'standard';
    form.report_schedule_custom_style_note = '';
    form.report_schedule_notify_external = false;
  }
}

async function loadDrawerExtras(): Promise<void> {
  const tasks: Promise<void>[] = [];
  if (!isEditing.value && !templatesLoaded.value) {
    tasks.push(
      fetchRadarTemplates()
        .then((res) => {
          templates.value = res.items;
          templatesLoaded.value = true;
        })
        .catch(() => {
          templates.value = [];
        }),
    );
  }
  if (!channelsLoaded.value) {
    tasks.push(
      fetchNotificationChannels()
        .then((items) => {
          notificationChannels.value = items;
          channelsLoaded.value = true;
        })
        .catch(() => {
          notificationChannels.value = [];
        }),
    );
  }
  if (!customReportTemplatesLoaded.value) {
    tasks.push(
      fetchReportTemplates()
        .then((res) => {
          customReportTemplates.value = res.items ?? [];
          customReportTemplatesLoaded.value = true;
        })
        .catch(() => {
          customReportTemplates.value = [];
        }),
    );
  }
  if (!sourcesLoaded.value) {
    sourcesLoading.value = true;
    tasks.push(
      fetchSourcesDirectory()
        .then((res) => {
          directorySources.value = res.items;
          sourcesLoaded.value = true;
        })
        .catch(() => {
          directorySources.value = [];
        })
        .finally(() => {
          sourcesLoading.value = false;
        }),
    );
  }
  await Promise.allSettled(tasks);
}

async function runPreview(): Promise<void> {
  if (previewLoading.value) return;
  const keywords = mergePendingTokens(form.keywords, keywordInput.value);
  const entities = mergePendingTokens(form.entities, entityInput.value);
  const excludeKeywords =
    noiseFilterRef.value?.getPendingExcludeKeywords() ?? [...form.exclude_keywords];
  const semanticQuery = form.semantic_query.trim();

  if (!semanticQuery && keywords.length === 0 && entities.length === 0) {
    previewError.value = '请先填写关注对象、关键词或关注方向后再试跑';
    return;
  }

  previewLoading.value = true;
  previewError.value = null;
  try {
    previewResult.value = await previewRadarRule({
      name: form.name.trim() || undefined,
      semantic_query: semanticQuery || undefined,
      keywords,
      entities,
      exclude_keywords: excludeKeywords,
      channel_keys: [...form.channel_keys],
      include_sources: [...form.include_sources],
      exclude_sources: [...form.exclude_sources],
      min_match_score: Number(form.min_match_score.toFixed(2)),
      hours: 168,
      limit: 12,
    });
  } catch (err) {
    previewError.value = formatApiErrorMessage(err, '试跑匹配失败，请稍后重试');
  } finally {
    previewLoading.value = false;
  }
}

watch(
  () =>
    [
      props.open,
      props.radar?.radar_id,
      props.initialTemplate?.template_id,
      props.initialTopic,
      props.initialChannelKeys?.join(',') ?? '',
    ] as const,
  ([isOpen]) => {
    if (isOpen) {
      syncFromProps();
      void loadDrawerExtras();
    }
  },
  { immediate: true },
);

function closeDrawer(): void {
  if (saving.value || deleting.value) return;
  emit('close');
}

async function handleSave(): Promise<void> {
  if (saving.value) return;
  formError.value = null;
  commitKeywordInput();
  commitEntityInput();
  const excludeKeywords =
    noiseFilterRef.value?.getPendingExcludeKeywords() ?? [...form.exclude_keywords];
  noiseFilterRef.value?.commitPending();

  const name = form.name.trim();
  const semanticQuery = form.semantic_query.trim();
  const scheduleTime = form.digest_schedule_time.trim() || '08:00';

  if (!name) {
    formError.value = '请填写雷达名称';
    return;
  }
  if (name.length > 60) {
    formError.value = '雷达名称不能超过 60 个字符';
    return;
  }
  if (semanticQuery.length > 300) {
    formError.value = '关注方向描述不能超过 300 个字符';
    return;
  }
  if (!semanticQuery && form.keywords.length === 0 && form.entities.length === 0) {
    formError.value = '请至少填写关注对象、关键词或关注方向之一';
    return;
  }
  if (form.digest_schedule_enabled && !TIME_PATTERN.test(scheduleTime)) {
    formError.value = '请输入有效的每日简报时间（HH:mm）';
    return;
  }
  const reportScheduleTime = form.report_schedule_time.trim() || '09:00';
  if (form.report_schedule_enabled && !TIME_PATTERN.test(reportScheduleTime)) {
    formError.value = '请输入有效的定时研报时间（HH:mm）';
    return;
  }
  if (
    form.report_schedule_enabled &&
    form.report_schedule_template_type === 'custom' &&
    !form.report_schedule_custom_template_id
  ) {
    formError.value = '请选择定时研报使用的自定义模板';
    return;
  }
  const reportScheduleCustomStyleNote = form.report_schedule_custom_style_note.trim();
  if (
    form.report_schedule_enabled &&
    reportScheduleCustomStyleNote.length > MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH
  ) {
    formError.value = `补充风格要求不能超过 ${MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH} 个字符`;
    return;
  }

  saving.value = true;
  try {
    const payload = {
      name,
      semantic_query: semanticQuery,
      keywords: [...form.keywords],
      entities: [...form.entities],
      exclude_keywords: excludeKeywords,
      channel_keys: [...form.channel_keys],
      include_sources: [...form.include_sources],
      exclude_sources: [...form.exclude_sources],
      notification_channel_ids: allChannelsMode.value ? [] : [...form.notification_channel_ids],
      min_match_score: Number(form.min_match_score.toFixed(2)),
      enabled: form.enabled,
      digest_schedule_enabled: form.digest_schedule_enabled,
      digest_schedule_time: scheduleTime,
      report_schedule_enabled: form.report_schedule_enabled,
      report_schedule_frequency: form.report_schedule_frequency,
      report_schedule_time: reportScheduleTime,
      report_schedule_template_type: form.report_schedule_template_type,
      report_schedule_custom_template_id:
        form.report_schedule_template_type === 'custom'
          ? form.report_schedule_custom_template_id
          : null,
      report_schedule_writing_style: form.report_schedule_writing_style,
      report_schedule_length_tier: form.report_schedule_length_tier,
      report_schedule_custom_style_note: reportScheduleCustomStyleNote || null,
      report_schedule_notify_external: form.report_schedule_notify_external,
    };

    if (props.radar) {
      const updated = await updateRadar(props.radar.radar_id, payload);
      emit('saved', { radar: updated, isNew: false });
    } else {
      const created = await createRadar(payload);
      emit('saved', { radar: created, isNew: true });
    }
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '保存雷达失败，请稍后重试');
  } finally {
    saving.value = false;
  }
}

async function handleDelete(): Promise<void> {
  if (!props.radar || deleting.value) return;
  deleting.value = true;
  try {
    await deleteRadar(props.radar.radar_id);
    emit('deleted', props.radar);
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '删除雷达失败，请稍后重试');
  } finally {
    deleting.value = false;
  }
}

</script>

<template>
  <PhDialog
    :open="open"
    mode="drawer"
    :labelled-by="`${idPrefix}-title`"
    :disabled-close="saving || deleting"
    panel-class="ph-scroll flex h-full w-full max-w-[520px] flex-col overflow-y-auto border-l border-[var(--ph-border)] bg-[var(--ph-surface)] p-6"
    @close="closeDrawer"
  >
      <div class="flex items-center justify-between border-b border-[var(--ph-border)] pb-4">
        <h2 :id="`${idPrefix}-title`" class="text-base font-semibold text-[var(--ph-text)]">
          {{ isEditing ? titleEdit : titleCreate }}
        </h2>
        <button
          type="button"
          aria-label="关闭面板"
          class="rounded-lg p-1.5 text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
          @click="closeDrawer"
        >
          <svg
            class="h-4 w-4"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            aria-hidden="true"
          >
            <path d="M18 6L6 18M6 6l12 12" />
          </svg>
        </button>
      </div>

      <div
        v-if="formError"
        role="alert"
        class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs text-[var(--ph-danger)]"
      >
        {{ formError }}
      </div>

      <!-- Quick Templates Strip (Create Mode) -->
      <div
        v-if="!isEditing && templates.length > 0"
        data-testid="drawer-template-strip"
        class="mt-4 space-y-2 border-b border-[var(--ph-border)] pb-4"
      >
        <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">快捷模板</p>
        <div class="flex flex-wrap gap-1.5">
          <button
            v-for="tpl in templates"
            :key="tpl.template_id"
            type="button"
            :data-testid="`drawer-template-${tpl.template_id}`"
            :class="[
              'rounded-lg border px-2.5 py-1 text-xs transition-colors',
              activeTemplateId === tpl.template_id
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
            ]"
            @click="applyTemplate(tpl, true)"
          >
            {{ tpl.name }}
          </button>
        </div>
      </div>

      <form class="mt-5 flex flex-1 flex-col gap-5" @submit.prevent="handleSave">
        <!-- 1. Name -->
        <div>
          <label
            :for="`${idPrefix}-name`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            雷达名称 <span class="text-[var(--ph-danger)]">*</span>
          </label>
          <input
            :id="`${idPrefix}-name`"
            v-model="form.name"
            type="text"
            maxlength="60"
            required
            placeholder="例如：AI 大模型与算力前沿"
            class="ph-input mt-1.5 w-full rounded-xl px-3.5 py-2 text-sm placeholder:text-[var(--ph-text-muted)]"
          />
        </div>

        <!-- 2. Entities (higher weight) -->
        <div>
          <label
            :for="`${idPrefix}-entities`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            关注对象
            <span class="font-normal text-[var(--ph-text-muted)]">（专有名词命中权重更高）</span>
          </label>
          <div class="mt-1.5 flex gap-2">
            <input
              :id="`${idPrefix}-entities`"
              v-model="entityInput"
              type="text"
              maxlength="32"
              placeholder="如 DeepSeek、英伟达、C919 — 专有名词命中权重更高"
              class="ph-input flex-1 rounded-xl px-3 py-1.5 text-sm placeholder:text-[var(--ph-text-muted)]"
              @keydown="handleTagKeydown($event, 'entities')"
              @blur="commitEntityInput"
            />
            <button
              type="button"
              class="rounded-xl border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
              @click="commitEntityInput"
            >
              添加
            </button>
          </div>
          <div v-if="form.entities.length > 0" class="mt-2 flex flex-wrap gap-1.5">
            <span
              v-for="(entity, idx) in form.entities"
              :key="entity"
              class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              <span>@ {{ entity }}</span>
              <button
                type="button"
                :aria-label="`移除关注对象 ${entity}`"
                class="opacity-70 hover:opacity-100"
                @click="removeToken(form.entities, idx)"
              >
                ×
              </button>
            </span>
          </div>
        </div>

        <!-- 3. Keywords -->
        <div>
          <label
            :for="`${idPrefix}-keywords`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            补充关键词
            <span class="font-normal text-[var(--ph-text-muted)]">（按回车或逗号添加）</span>
          </label>
          <div class="mt-1.5 flex gap-2">
            <input
              :id="`${idPrefix}-keywords`"
              v-model="keywordInput"
              type="text"
              maxlength="32"
              placeholder="如 算力、开源模型、降价"
              class="ph-input flex-1 rounded-xl px-3 py-1.5 text-sm placeholder:text-[var(--ph-text-muted)]"
              @keydown="handleTagKeydown($event, 'keywords')"
              @blur="commitKeywordInput"
            />
            <button
              type="button"
              class="rounded-xl border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
              @click="commitKeywordInput"
            >
              添加
            </button>
          </div>
          <div v-if="form.keywords.length > 0" class="mt-2 flex flex-wrap gap-1.5">
            <span
              v-for="(kw, idx) in form.keywords"
              :key="kw"
              class="inline-flex items-center gap-1 rounded-lg bg-[var(--ph-accent-soft)] px-2.5 py-1 text-xs font-medium text-[var(--ph-accent)]"
            >
              <span># {{ kw }}</span>
              <button
                type="button"
                :aria-label="`移除关键词 ${kw}`"
                class="opacity-70 hover:opacity-100"
                @click="removeToken(form.keywords, idx)"
              >
                ×
              </button>
            </span>
          </div>
        </div>

        <!-- 4. Semantic Query -->
        <div>
          <div class="flex items-center justify-between">
            <label
              :for="`${idPrefix}-semantic`"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              关注方向
            </label>
            <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
              {{ form.semantic_query.length }} / 300
            </span>
          </div>
          <textarea
            :id="`${idPrefix}-semantic`"
            v-model="form.semantic_query"
            rows="2"
            maxlength="300"
            placeholder="用一句话描述你想追踪的话题，支持中英文智能匹配"
            class="ph-input mt-1.5 w-full rounded-xl px-3.5 py-2 text-sm placeholder:text-[var(--ph-text-muted)]"
          />
        </div>

        <p
          v-if="!hasRuleSignal"
          data-testid="empty-rule-warning"
          class="text-[11px] text-[var(--ph-warning)]"
        >
          请至少填写关注对象、补充关键词或关注方向之一。
        </p>

        <!-- 5. Channel Multi-select -->
        <div>
          <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            关注频道
            <span class="font-normal text-[var(--ph-text-muted)]">（不选则覆盖全部频道）</span>
          </span>
          <div class="mt-2 flex flex-wrap gap-1.5">
            <button
              type="button"
              :class="[
                'rounded-lg border px-2.5 py-1 text-xs transition-colors',
                form.channel_keys.length === 0
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="form.channel_keys = []"
            >
              全部频道
            </button>
            <button
              v-for="ch in channels"
              :key="ch.channel_key"
              type="button"
              :class="[
                'rounded-lg border px-2.5 py-1 text-xs transition-colors',
                form.channel_keys.includes(ch.channel_key)
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="toggleChannelKey(ch.channel_key)"
            >
              {{ ch.display_name }}
            </button>
          </div>
        </div>

        <!-- 5.5 Noise Filters (Exclude Keywords & Source Allow/Deny Lists) -->
        <RadarNoiseFilterSection
          ref="noiseFilterRef"
          v-model:exclude-keywords="form.exclude_keywords"
          v-model:include-sources="form.include_sources"
          v-model:exclude-sources="form.exclude_sources"
          :id-prefix="idPrefix"
          :sources="directorySources"
          :sources-loading="sourcesLoading"
        />

        <!-- 6. Match Strategy -->
        <div>
          <div class="flex items-center justify-between">
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">匹配策略</span>
            <span class="ph-tabular text-xs font-semibold text-[var(--ph-accent)]">
              {{ resolveMatchStrategyLabel(form.min_match_score) }}
              <span class="ml-1 font-normal text-[var(--ph-text-muted)]">
                ({{ form.min_match_score.toFixed(2) }})
              </span>
            </span>
          </div>

          <div class="mt-2 grid grid-cols-3 gap-2">
            <button
              v-for="preset in RADAR_SCORE_PRESETS"
              :key="preset.value"
              type="button"
              :class="[
                'rounded-xl border px-2.5 py-2 text-left transition-colors',
                Math.abs(form.min_match_score - preset.value) < 0.02
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="form.min_match_score = preset.value"
            >
              <div class="text-xs font-semibold">{{ preset.label }}</div>
              <div class="mt-0.5 text-[10px] opacity-80">{{ preset.hint }}</div>
            </button>
          </div>

          <input
            v-model.number="form.min_match_score"
            type="range"
            min="0.4"
            max="0.95"
            step="0.01"
            aria-label="微调匹配阈值"
            class="mt-3 w-full accent-[var(--ph-accent)]"
          />
        </div>

        <!-- 7. Live Preview Panel -->
        <RadarPreviewPanel
          :preview="previewResult"
          :loading="previewLoading"
          :error="previewError"
          :can-preview="hasRuleSignal"
          @run="runPreview"
        />

        <!-- 8. Push Channels & Daily Digest -->
        <section class="space-y-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5">
          <span class="block text-xs font-semibold text-[var(--ph-text)]">推送与定时简报</span>

          <div class="space-y-2">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="text-[11px] font-medium text-[var(--ph-text-secondary)]">外部通知渠道</span>
              <RouterLink
                v-if="externalChannels.length === 0"
                to="/notifications?tab=channels"
                class="text-[11px] font-medium text-[var(--ph-accent)] hover:underline"
              >
                去绑定外部渠道 →
              </RouterLink>
            </div>

            <div class="flex flex-wrap gap-1.5">
              <button
                type="button"
                data-testid="channel-mode-all"
                :class="[
                  'rounded-lg border px-2.5 py-1 text-xs transition-colors',
                  allChannelsMode
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
                @click="selectAllExternalChannels"
              >
                全部已启用外部渠道
              </button>

              <label
                v-for="ch in externalChannels"
                :key="ch.channel_config_id"
                :class="[
                  'inline-flex cursor-pointer items-center gap-1.5 rounded-lg border px-2.5 py-1 text-xs transition-colors',
                  !allChannelsMode && form.notification_channel_ids.includes(ch.channel_config_id)
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
              >
                <input
                  type="checkbox"
                  :checked="
                    !allChannelsMode && form.notification_channel_ids.includes(ch.channel_config_id)
                  "
                  :data-testid="`notify-channel-${ch.channel_config_id}`"
                  class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
                  @change="toggleNotificationChannel(ch.channel_config_id)"
                />
                <span>{{ ch.label || ch.channel_type }}</span>
              </label>
            </div>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3"
          >
            <label class="inline-flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
              <input
                v-model="form.digest_schedule_enabled"
                type="checkbox"
                data-testid="digest-schedule-toggle"
                class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
              />
              <span>每日定时推送简报</span>
            </label>

            <div class="flex items-center gap-2">
              <label :for="`${idPrefix}-digest-time`" class="sr-only">
                每日简报时间（北京时间）
              </label>
              <input
                :id="`${idPrefix}-digest-time`"
                v-model="form.digest_schedule_time"
                type="time"
                :disabled="!form.digest_schedule_enabled"
                data-testid="digest-schedule-time"
                class="ph-input ph-tabular rounded-lg bg-[var(--ph-surface)] px-2 py-1 text-xs disabled:opacity-50"
              />
              <span class="text-[11px] text-[var(--ph-text-muted)]">北京时间</span>
            </div>
          </div>

          <RadarReportScheduleSection
            v-model:enabled="form.report_schedule_enabled"
            v-model:frequency="form.report_schedule_frequency"
            v-model:schedule-time="form.report_schedule_time"
            v-model:template-type="form.report_schedule_template_type"
            v-model:custom-template-id="form.report_schedule_custom_template_id"
            v-model:writing-style="form.report_schedule_writing_style"
            v-model:length-tier="form.report_schedule_length_tier"
            v-model:custom-style-note="form.report_schedule_custom_style_note"
            v-model:notify-external="form.report_schedule_notify_external"
            :id-prefix="idPrefix"
            :custom-templates="customReportTemplates"
          />
        </section>

        <!-- Enable Toggle -->
        <label
          class="flex cursor-pointer items-center justify-between rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5"
        >
          <span class="text-xs font-medium text-[var(--ph-text)]">
            {{ isEditing ? '启用该雷达' : '保存后立即启用' }}
          </span>
          <input v-model="form.enabled" type="checkbox" class="h-4 w-4 accent-[var(--ph-accent)]" />
        </label>

        <!-- Optional Delete Radar Zone -->
        <div
          v-if="allowDelete && isEditing"
          class="rounded-xl border border-[var(--ph-danger)]/25 bg-[var(--ph-danger-soft)]/50 p-3.5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-danger)]">删除此追踪雷达</span>
            <div v-if="confirmDelete" class="flex items-center gap-2">
              <button
                type="button"
                :disabled="deleting"
                class="rounded-lg bg-[var(--ph-danger)] px-3 py-1 text-xs font-semibold text-[var(--ph-on-danger)] hover:opacity-90 disabled:opacity-50"
                @click="handleDelete"
              >
                {{ deleting ? '删除中…' : '确认删除' }}
              </button>
              <button
                type="button"
                class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)]"
                @click="confirmDelete = false"
              >
                取消
              </button>
            </div>
            <button
              v-else
              type="button"
              class="rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-surface)] px-3 py-1 text-xs font-medium text-[var(--ph-danger)] hover:bg-[var(--ph-danger-soft)]"
              @click="confirmDelete = true"
            >
              删除雷达
            </button>
          </div>
        </div>

        <!-- Footer Actions -->
        <div
          class="mt-auto flex items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4"
        >
          <button
            type="button"
            :disabled="saving || deleting"
            class="rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
            @click="closeDrawer"
          >
            取消
          </button>
          <button
            type="submit"
            data-testid="save-radar-btn"
            :disabled="saving || deleting || !hasRuleSignal"
            class="rounded-xl bg-[var(--ph-accent)] px-5 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-50"
          >
            {{ saving ? '正在保存…' : isEditing ? '保存修改' : '创建雷达' }}
          </button>
        </div>
      </form>
  </PhDialog>
</template>

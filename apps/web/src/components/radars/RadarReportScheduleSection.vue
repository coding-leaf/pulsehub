<script setup lang="ts">
import { computed } from 'vue';
import type { RadarReportScheduleFrequency } from '@/types/radars';
import {
  MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH,
  REPORT_LENGTH_TIER_OPTIONS,
  REPORT_TEMPLATE_OPTIONS,
  REPORT_WRITING_STYLE_OPTIONS,
  type ReportLengthTier,
  type ReportTemplateItem,
  type ReportTemplateType,
  type ReportWritingStyle,
} from '@/types/reports';

const CUSTOM_PREFIX = 'custom:';

const props = defineProps<{
  idPrefix: string;
  enabled: boolean;
  frequency: RadarReportScheduleFrequency;
  scheduleTime: string;
  templateType: ReportTemplateType;
  customTemplateId: string | null;
  writingStyle: ReportWritingStyle;
  lengthTier: ReportLengthTier;
  customStyleNote: string;
  notifyExternal: boolean;
  customTemplates: ReportTemplateItem[];
}>();

const emit = defineEmits<{
  'update:enabled': [value: boolean];
  'update:frequency': [value: RadarReportScheduleFrequency];
  'update:scheduleTime': [value: string];
  'update:templateType': [value: ReportTemplateType];
  'update:customTemplateId': [value: string | null];
  'update:writingStyle': [value: ReportWritingStyle];
  'update:lengthTier': [value: ReportLengthTier];
  'update:customStyleNote': [value: string];
  'update:notifyExternal': [value: boolean];
}>();

const selectedTemplateValue = computed(() => {
  if (props.templateType === 'custom' && props.customTemplateId) {
    return `${CUSTOM_PREFIX}${props.customTemplateId}`;
  }
  return props.templateType;
});

const missingCustomTemplate = computed(() => {
  if (props.templateType !== 'custom' || !props.customTemplateId) return false;
  return !props.customTemplates.some((tpl) => tpl.template_id === props.customTemplateId);
});

function handleToggle(ev: Event): void {
  const checked = (ev.target as HTMLInputElement).checked;
  emit('update:enabled', checked);
}

function handleFrequencyChange(ev: Event): void {
  const raw = (ev.target as HTMLSelectElement).value;
  emit('update:frequency', raw === 'daily' ? 'daily' : 'weekly_monday');
}

function handleTimeInput(ev: Event): void {
  emit('update:scheduleTime', (ev.target as HTMLInputElement).value);
}

function handleTemplateChange(ev: Event): void {
  const raw = (ev.target as HTMLSelectElement).value;
  if (raw.startsWith(CUSTOM_PREFIX)) {
    const id = raw.slice(CUSTOM_PREFIX.length).trim();
    emit('update:templateType', 'custom');
    emit('update:customTemplateId', id || null);
    return;
  }
  emit('update:templateType', raw as ReportTemplateType);
  emit('update:customTemplateId', null);
}

function handleNotifyChange(ev: Event): void {
  emit('update:notifyExternal', (ev.target as HTMLInputElement).checked);
}

function handleCustomStyleNoteInput(ev: Event): void {
  emit('update:customStyleNote', (ev.target as HTMLTextAreaElement).value);
}
</script>

<template>
  <div
    data-testid="radar-report-schedule-section"
    class="space-y-3 border-t border-[var(--ph-border)] pt-3"
  >
    <label class="inline-flex cursor-pointer items-center gap-2 text-xs font-medium text-[var(--ph-text)]">
      <input
        :checked="enabled"
        type="checkbox"
        data-testid="report-schedule-toggle"
        class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
        @change="handleToggle"
      />
      <span>定时自动生成 AI 专题研报</span>
    </label>

    <div v-if="enabled" class="space-y-2.5 pl-5">
      <div class="flex flex-wrap items-center gap-2">
        <label :for="`${idPrefix}-report-frequency`" class="sr-only">
          定时研报频率
        </label>
        <select
          :id="`${idPrefix}-report-frequency`"
          :value="frequency"
          data-testid="report-schedule-frequency"
          class="ph-input rounded-lg bg-[var(--ph-surface)] px-2.5 py-1 text-xs"
          @change="handleFrequencyChange"
        >
          <option value="weekly_monday">每周一（省配额推荐）</option>
          <option value="daily">每天</option>
        </select>

        <div class="flex items-center gap-1.5">
          <label :for="`${idPrefix}-report-time`" class="sr-only">
            定时研报时间（北京时间）
          </label>
          <input
            :id="`${idPrefix}-report-time`"
            :value="scheduleTime"
            type="time"
            data-testid="report-schedule-time"
            class="ph-input ph-tabular rounded-lg bg-[var(--ph-surface)] px-2 py-1 text-xs"
            @input="handleTimeInput"
          />
          <span class="text-[11px] text-[var(--ph-text-muted)]">北京时间</span>
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <label
          :for="`${idPrefix}-report-template`"
          class="text-[11px] font-medium text-[var(--ph-text-secondary)]"
        >
          研报模板
        </label>
        <select
          :id="`${idPrefix}-report-template`"
          :value="selectedTemplateValue"
          data-testid="report-schedule-template"
          class="ph-input min-w-[180px] flex-1 rounded-lg bg-[var(--ph-surface)] px-2.5 py-1 text-xs"
          @change="handleTemplateChange"
        >
          <option
            v-for="tpl in REPORT_TEMPLATE_OPTIONS"
            :key="tpl.value"
            :value="tpl.value"
          >
            {{ tpl.label }}
          </option>
          <option
            v-for="tpl in customTemplates"
            :key="tpl.template_id"
            :value="`${CUSTOM_PREFIX}${tpl.template_id}`"
          >
            自定义 · {{ tpl.name }}
          </option>
          <option
            v-if="missingCustomTemplate && customTemplateId"
            :value="`${CUSTOM_PREFIX}${customTemplateId}`"
          >
            已删除的自定义模板
          </option>
        </select>
      </div>

      <p
        v-if="missingCustomTemplate"
        class="text-[11px] text-[var(--ph-warning)]"
      >
        原自定义模板已删除，未更换时将按行业周报生成
      </p>

      <div class="space-y-1.5">
        <span class="block text-[11px] font-medium text-[var(--ph-text-secondary)]">写作风格</span>
        <div class="grid grid-cols-2 gap-1.5">
          <button
            v-for="opt in REPORT_WRITING_STYLE_OPTIONS"
            :key="opt.value"
            type="button"
            :aria-pressed="writingStyle === opt.value"
            :data-testid="`report-schedule-writing-style-${opt.value}`"
            :class="[
              'rounded-lg border px-2.5 py-1.5 text-left text-xs transition-colors',
              writingStyle === opt.value
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="emit('update:writingStyle', opt.value)"
          >
            {{ opt.label }}
          </button>
        </div>
      </div>

      <div class="space-y-1.5">
        <span class="block text-[11px] font-medium text-[var(--ph-text-secondary)]">篇幅深度</span>
        <div
          class="grid grid-cols-3 gap-1 rounded-lg bg-[var(--ph-surface-recessed)] p-0.5"
          role="group"
          aria-label="定时研报篇幅深度"
        >
          <button
            v-for="tier in REPORT_LENGTH_TIER_OPTIONS"
            :key="tier.value"
            type="button"
            :aria-pressed="lengthTier === tier.value"
            :data-testid="`report-schedule-length-tier-${tier.value}`"
            :class="[
              'rounded-md px-2 py-1 text-xs font-medium transition-colors',
              lengthTier === tier.value
                ? 'bg-[var(--ph-surface-elevated)] font-semibold text-[var(--ph-accent)] shadow-xs'
                : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
            ]"
            @click="emit('update:lengthTier', tier.value)"
          >
            {{ tier.label }}
          </button>
        </div>
      </div>

      <div class="space-y-1">
        <div class="flex items-center justify-between gap-2">
          <label
            :for="`${idPrefix}-report-custom-style-note`"
            class="text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            补充风格要求（可选）
          </label>
          <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
            {{ customStyleNote.length }} / {{ MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH }}
          </span>
        </div>
        <textarea
          :id="`${idPrefix}-report-custom-style-note`"
          :value="customStyleNote"
          rows="2"
          :maxlength="MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH"
          data-testid="report-schedule-custom-style-note"
          placeholder="例如：面向产品团队，精简背景，直给动作建议"
          class="ph-input w-full rounded-lg bg-[var(--ph-surface)] px-2.5 py-1.5 text-xs"
          @input="handleCustomStyleNoteInput"
        />
      </div>

      <label class="inline-flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
        <input
          :checked="notifyExternal"
          type="checkbox"
          data-testid="report-schedule-notify-external"
          class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
          @change="handleNotifyChange"
        />
        <span>生成完成后推送摘要与链接到已绑定的外部渠道</span>
      </label>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import ReportBody from '@/components/reports/ReportBody.vue';
import { formatApiErrorMessage } from '@/services/api';
import { deleteReport, exportReportMarkdown, updateReport } from '@/services/reports';
import {
  resolveLengthTierLabel,
  resolveReportStatus,
  resolveReportTemplateLabel,
  resolveWritingStyleLabel,
  type ReportDetailResponse,
} from '@/types/reports';
import { formatDateTime } from '@/utils/format';

const props = withDefaults(
  defineProps<{
    report: ReportDetailResponse;
    retrying?: boolean;
  }>(),
  {
    retrying: false,
  },
);

const emit = defineEmits<{
  updated: [report: ReportDetailResponse];
  deleted: [reportId: string];
  retry: [reportId: string];
  openShare: [];
  back: [];
}>();

const editingTitle = ref(false);
const titleDraft = ref('');
const savingTitle = ref(false);

const notesDraft = ref('');
const savingNotes = ref(false);

const exporting = ref(false);
const deleteDialogOpen = ref(false);
const deleting = ref(false);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const effectiveStatus = computed(() => resolveReportStatus(props.report.status));
const isInProgress = computed(
  () => effectiveStatus.value === 'queued' || effectiveStatus.value === 'generating',
);
const isFailed = computed(() => effectiveStatus.value === 'failed');
const isCompleted = computed(() => effectiveStatus.value === 'completed');
const writingStyleLabel = computed(() => resolveWritingStyleLabel(props.report.writing_style));
const lengthTierLabel = computed(() => resolveLengthTierLabel(props.report.length_tier));

watch(
  () => props.report.report_id,
  () => {
    editingTitle.value = false;
    titleDraft.value = props.report.title;
    notesDraft.value = props.report.user_notes ?? '';
    feedback.value = null;
  },
  { immediate: true },
);

watch(
  () => [props.report.title, props.report.user_notes] as const,
  ([nextTitle, nextNotes]) => {
    if (!editingTitle.value) {
      titleDraft.value = nextTitle;
    }
    notesDraft.value = nextNotes ?? '';
  },
);

const isNotesDirty = computed(() => notesDraft.value !== (props.report.user_notes ?? ''));

const formattedCostCny = computed(() => {
  const value = props.report.cost_cny ?? 0;
  if (value > 0 && value < 0.01) return `¥${value.toFixed(4)}`;
  return `¥${value.toFixed(2)}`;
});

const costTooltip = computed(() => {
  const r = props.report;
  const usd = r.cost_usd > 0 && r.cost_usd < 0.01 ? `$${r.cost_usd.toFixed(4)}` : `$${r.cost_usd.toFixed(2)}`;
  return `模型 ${r.model || '—'} · 输入 ${r.prompt_tokens.toLocaleString('zh-CN')} / 输出 ${r.completion_tokens.toLocaleString('zh-CN')} · ${usd}`;
});

function startEditTitle(): void {
  titleDraft.value = props.report.title;
  editingTitle.value = true;
}

async function saveTitle(): Promise<void> {
  const trimmed = titleDraft.value.trim();
  if (!trimmed || savingTitle.value) return;
  if (trimmed === props.report.title) {
    editingTitle.value = false;
    return;
  }
  savingTitle.value = true;
  feedback.value = null;
  try {
    const updated = await updateReport(props.report.report_id, { title: trimmed });
    editingTitle.value = false;
    emit('updated', updated);
    feedback.value = { type: 'success', text: '研报标题已更新' };
  } catch (err) {
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '更新标题失败') };
  } finally {
    savingTitle.value = false;
  }
}

async function saveNotes(): Promise<void> {
  if (savingNotes.value || !isNotesDirty.value) return;
  savingNotes.value = true;
  feedback.value = null;
  try {
    const updated = await updateReport(props.report.report_id, { user_notes: notesDraft.value });
    emit('updated', updated);
    feedback.value = { type: 'success', text: '个人批注已保存' };
  } catch (err) {
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '保存批注失败') };
  } finally {
    savingNotes.value = false;
  }
}

async function handleExport(): Promise<void> {
  if (exporting.value) return;
  exporting.value = true;
  feedback.value = null;
  try {
    await exportReportMarkdown(props.report.report_id, props.report.title);
    feedback.value = { type: 'success', text: 'Markdown 研报已开始下载' };
  } catch (err) {
    feedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '导出 Markdown 失败，请稍后重试', {
        quotaExceeded: '今日导出次数已达上限，请明天再试',
      }),
    };
  } finally {
    exporting.value = false;
  }
}

function handlePrint(): void {
  if (typeof window !== 'undefined' && typeof window.print === 'function') {
    window.print();
  }
}

async function confirmDelete(): Promise<void> {
  if (deleting.value) return;
  deleting.value = true;
  try {
    await deleteReport(props.report.report_id);
    deleteDialogOpen.value = false;
    emit('deleted', props.report.report_id);
  } catch (err) {
    deleteDialogOpen.value = false;
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '删除研报失败') };
  } finally {
    deleting.value = false;
  }
}
</script>

<template>
  <article class="ph-card ph-print-surface min-w-0 space-y-6 rounded-2xl p-6 sm:p-7">
    <!-- Mobile Back Button -->
    <div class="ph-no-print lg:hidden">
      <button
        type="button"
        class="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
        @click="emit('back')"
      >
        <span aria-hidden="true">←</span>
        <span>返回研报列表</span>
      </button>
    </div>

    <FeedbackBanner
      v-if="feedback"
      class="ph-no-print"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <!-- Redaction Compliance Banner -->
    <FeedbackBanner
      v-if="report.redacted_event_count > 0"
      type="warning"
      :dismissible="false"
      :text="
        report.redacted_notice ||
        `部分关联报道已调整或下架（共 ${report.redacted_event_count} 起），对应引用与表述已按合规要求自动脱敏。`
      "
    />

    <!-- Header -->
    <header class="space-y-3 border-b border-[var(--ph-border)] pb-5">
      <div class="flex flex-wrap items-center gap-2 text-[11px]">
        <span
          class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-semibold text-[var(--ph-accent)]"
        >
          {{ resolveReportTemplateLabel(report.template_type, report.template_name) }}
        </span>
        <span
          v-if="report.trigger_type === 'scheduled'"
          data-testid="report-trigger-badge"
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]"
        >
          定时生成
        </span>
        <span
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]"
        >
          {{ report.source_mode === 'radar' ? '雷达生成' : '情报库选篇' }}
        </span>
        <span
          v-if="writingStyleLabel"
          data-testid="report-writing-style-badge"
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]"
        >
          {{ writingStyleLabel }}
        </span>
        <span
          v-if="lengthTierLabel"
          data-testid="report-length-tier-badge"
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]"
        >
          {{ lengthTierLabel }}
        </span>
        <span
          v-if="effectiveStatus === 'queued'"
          data-testid="report-status-pill"
          class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-semibold text-[var(--ph-text-secondary)]"
        >
          排队中
        </span>
        <span
          v-else-if="effectiveStatus === 'generating'"
          data-testid="report-status-pill"
          class="inline-flex items-center gap-1 rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-semibold text-[var(--ph-accent)]"
        >
          <span class="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
          AI 撰写中…
        </span>
        <span
          v-else-if="isFailed"
          data-testid="report-status-pill"
          class="rounded-md bg-[var(--ph-danger-soft)] px-2 py-0.5 font-semibold text-[var(--ph-danger)]"
        >
          生成失败
        </span>
        <span
          v-if="isCompleted"
          data-testid="report-cost-badge"
          :title="costTooltip"
          class="ph-tabular rounded-md border border-[var(--ph-border)] bg-[var(--ph-bg)] px-2 py-0.5 font-mono text-[var(--ph-text-secondary)]"
        >
          {{ report.total_tokens.toLocaleString('zh-CN') }} Tokens · {{ formattedCostCny }}
        </span>
        <time class="ph-tabular ml-auto font-mono text-[var(--ph-text-muted)]">
          {{ formatDateTime(report.updated_at) }}
        </time>
      </div>

      <!-- Inline Title Editor -->
      <form
        v-if="isCompleted && editingTitle"
        class="ph-no-print flex flex-wrap items-center gap-2"
        @submit.prevent="saveTitle"
      >
        <label for="report-title-edit" class="sr-only">编辑研报标题</label>
        <input
          id="report-title-edit"
          v-model="titleDraft"
          type="text"
          maxlength="120"
          required
          class="ph-input min-w-0 flex-1 rounded-xl px-3 py-1.5 text-base font-semibold"
        />
        <button type="submit" :disabled="savingTitle" class="ph-btn ph-btn-primary">
          {{ savingTitle ? '保存中…' : '保存' }}
        </button>
        <button
          type="button"
          :disabled="savingTitle"
          class="ph-btn ph-btn-secondary"
          @click="editingTitle = false"
        >
          取消
        </button>
      </form>

      <div v-else class="flex flex-wrap items-start justify-between gap-3">
        <h1 class="min-w-0 flex-1 text-xl font-semibold tracking-tight text-[var(--ph-text)] sm:text-2xl">
          {{ report.title }}
        </h1>
        <button
          v-if="isCompleted"
          type="button"
          class="ph-no-print shrink-0 rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          @click="startEditTitle"
        >
          编辑标题
        </button>
      </div>

      <!-- Action Bar (Completed only) -->
      <div v-if="isCompleted" class="ph-no-print flex flex-wrap items-center gap-2 pt-1">
        <button
          type="button"
          data-testid="export-report-md-btn"
          :disabled="exporting"
          class="ph-btn ph-btn-secondary"
          @click="handleExport"
        >
          {{ exporting ? '导出中…' : '导出 Markdown' }}
        </button>
        <button
          type="button"
          data-testid="print-report-btn"
          class="ph-btn ph-btn-secondary"
          @click="handlePrint"
        >
          打印 / 保存 PDF
        </button>
        <button
          type="button"
          data-testid="open-share-dialog-btn"
          class="ph-btn ph-btn-primary"
          @click="emit('openShare')"
        >
          外部分享链接
        </button>
        <button
          type="button"
          data-testid="delete-report-btn"
          class="ml-auto rounded-lg border border-[var(--ph-danger)]/30 px-3 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:bg-[var(--ph-danger-soft)]"
          @click="deleteDialogOpen = true"
        >
          删除研报
        </button>
      </div>
    </header>

    <!-- In-Progress Async State -->
    <section
      v-if="isInProgress"
      data-testid="report-progress-card"
      class="flex flex-col items-center justify-center gap-4 rounded-2xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-6 py-12 text-center"
      aria-live="polite"
      aria-busy="true"
    >
      <div
        class="inline-flex h-12 w-12 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]"
        aria-hidden="true"
      >
        <svg class="h-6 w-6 animate-spin" viewBox="0 0 24 24" fill="none">
          <circle
            class="opacity-25"
            cx="12"
            cy="12"
            r="10"
            stroke="currentColor"
            stroke-width="3"
          />
          <path
            class="opacity-90"
            fill="currentColor"
            d="M4 12a8 8 0 0 1 8-8V1C5.925 1 1 5.925 1 12h3z"
          />
        </svg>
      </div>

      <div class="space-y-1.5">
        <p class="text-base font-semibold text-[var(--ph-text)]">
          {{ effectiveStatus === 'queued' ? '研报已进入生成队列' : 'AI 正在撰写专题研报…' }}
        </p>
        <p class="mx-auto max-w-md text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          后台正在生成专题研报，您可以自由切换页面，完成后将通过站内消息通知您
        </p>
      </div>

      <div class="flex flex-wrap items-center justify-center gap-2 text-[11px] text-[var(--ph-text-muted)]">
        <span class="rounded-md bg-[var(--ph-surface)] px-2 py-0.5 font-medium text-[var(--ph-accent)]">
          {{ resolveReportTemplateLabel(report.template_type, report.template_name) }}
        </span>
        <span class="ph-tabular rounded-md bg-[var(--ph-surface)] px-2 py-0.5">
          {{ report.source_event_ids.length }} 起关联事件
        </span>
      </div>
    </section>

    <!-- Failed Async State -->
    <section
      v-else-if="isFailed"
      data-testid="report-error-card"
      role="alert"
      class="space-y-4 rounded-2xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-6 py-8"
    >
      <div class="space-y-1.5">
        <h2 class="text-base font-semibold text-[var(--ph-danger)]">研报生成未能完成</h2>
        <p class="text-sm leading-relaxed text-[var(--ph-text)]">
          {{ report.error_message || '研报生成未能完成，请重试' }}
        </p>
        <p class="text-xs text-[var(--ph-text-secondary)]">本次失败未消耗您的每日额度</p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5 pt-1">
        <button
          type="button"
          data-testid="retry-report-btn"
          :disabled="retrying"
          class="ph-btn ph-btn-primary"
          @click="emit('retry', report.report_id)"
        >
          {{ retrying ? '提交中…' : '重新生成' }}
        </button>
        <button
          type="button"
          data-testid="delete-report-btn"
          :disabled="retrying"
          class="rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
          @click="deleteDialogOpen = true"
        >
          删除
        </button>
      </div>
    </section>

    <!-- Completed Report Content -->
    <template v-else>
      <!-- Main Structured Body -->
      <ReportBody
        :report-id="report.report_id"
        :executive-summary="report.executive_summary"
        :sections="report.sections"
        :key-takeaways="report.key_takeaways"
        :citations="report.citations"
        id-prefix="report-cite"
      />

      <!-- User Notes -->
      <section
        :class="[
          'ph-print-avoid-break space-y-2.5 border-t border-[var(--ph-border)] pt-5',
          !report.user_notes ? 'ph-no-print' : '',
        ]"
      >
        <div class="flex items-center justify-between gap-2">
          <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
            研究批注
          </h2>
          <button
            v-if="isNotesDirty"
            type="button"
            :disabled="savingNotes"
            class="ph-no-print ph-btn ph-btn-primary px-3 py-1 text-xs"
            @click="saveNotes"
          >
            {{ savingNotes ? '保存中…' : '保存批注' }}
          </button>
        </div>

        <textarea
          v-model="notesDraft"
          rows="3"
          maxlength="2000"
          aria-label="研究批注"
          placeholder="记录个人研判、内部会议要点或后续跟进事项…"
          class="ph-no-print ph-input w-full rounded-xl px-3.5 py-2.5 text-xs leading-relaxed"
        />
        <p
          v-if="report.user_notes"
          class="hidden whitespace-pre-wrap text-xs leading-relaxed text-[var(--ph-text-secondary)] print:block"
        >
          {{ report.user_notes }}
        </p>
      </section>

      <p class="border-t border-[var(--ph-border)] pt-4 text-[11px] text-[var(--ph-text-muted)]">
        基于公开报道整理并保留原始出处，仅供参考，不构成投资建议。
      </p>
    </template>

    <!-- Delete Confirmation Dialog -->
    <PhDialog
      :open="deleteDialogOpen"
      mode="modal"
      labelled-by="delete-report-dialog-title"
      :disabled-close="deleting"
      panel-class="ph-card w-full max-w-sm rounded-2xl p-6 shadow-xl"
      @close="deleteDialogOpen = false"
    >
      <h2 id="delete-report-dialog-title" class="text-base font-semibold text-[var(--ph-text)]">
        确认删除研报？
      </h2>
      <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        删除后无法恢复，且该研报关联的所有外部分享链接将同步失效。
      </p>
      <div class="mt-5 flex justify-end gap-2">
        <button
          type="button"
          :disabled="deleting"
          class="ph-btn ph-btn-secondary"
          @click="deleteDialogOpen = false"
        >
          取消
        </button>
        <button
          type="button"
          :disabled="deleting"
          class="ph-btn ph-btn-danger"
          @click="confirmDelete"
        >
          {{ deleting ? '删除中…' : '确认删除' }}
        </button>
      </div>
    </PhDialog>
  </article>
</template>

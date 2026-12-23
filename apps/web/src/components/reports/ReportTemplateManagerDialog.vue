<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  createReportTemplate,
  deleteReportTemplate,
  fetchReportTemplates,
  updateReportTemplate,
} from '@/services/reports';
import { MAX_REPORT_FOCUS_NOTE_LENGTH, type ReportTemplateItem } from '@/types/reports';

const MAX_TEMPLATES = 20;
const MIN_SECTIONS = 2;
const MAX_SECTIONS = 6;
const SECTION_PLACEHOLDERS = [
  '例如：核心背景与现状',
  '例如：关键事件脉络',
  '例如：影响与格局变化',
  '例如：后续观察要点',
  '例如：风险与合规关注',
  '例如：结论与跟进方向',
];

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  close: [];
  changed: [];
}>();

const templates = ref<ReportTemplateItem[]>([]);
const loading = ref(false);
const loadError = ref<string | null>(null);

const editingTemplateId = ref<string | null>(null);
const name = ref('');
const description = ref('');
const sections = ref<string[]>(['', '', '', '']);
const toneGuide = ref('');
const defaultFocusNote = ref('');

const saving = ref(false);
const deletingId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const formError = ref<string | null>(null);

const isEditing = computed(() => Boolean(editingTemplateId.value));
const atTemplateLimit = computed(() => !isEditing.value && templates.value.length >= MAX_TEMPLATES);

const cleanedSections = computed(() => {
  const seen = new Set<string>();
  const result: string[] = [];
  for (const raw of sections.value) {
    const trimmed = raw.trim();
    if (!trimmed || seen.has(trimmed)) continue;
    seen.add(trimmed);
    result.push(trimmed);
  }
  return result;
});

function resetForm(): void {
  editingTemplateId.value = null;
  name.value = '';
  description.value = '';
  sections.value = ['', '', '', ''];
  toneGuide.value = '';
  defaultFocusNote.value = '';
  formError.value = null;
  confirmDeleteId.value = null;
}

function startEdit(tpl: ReportTemplateItem): void {
  editingTemplateId.value = tpl.template_id;
  name.value = tpl.name;
  description.value = tpl.description ?? '';
  sections.value = tpl.sections.length > 0 ? [...tpl.sections] : ['', '', '', ''];
  toneGuide.value = tpl.tone_guide ?? '';
  defaultFocusNote.value = tpl.default_focus_note ?? '';
  formError.value = null;
  feedback.value = null;
  confirmDeleteId.value = null;
}

function addSectionRow(): void {
  if (sections.value.length >= MAX_SECTIONS) {
    formError.value = `章节骨架最多支持 ${MAX_SECTIONS} 个章节`;
    return;
  }
  sections.value.push('');
  formError.value = null;
}

function removeSectionRow(index: number): void {
  sections.value.splice(index, 1);
  if (sections.value.length < MIN_SECTIONS) {
    formError.value = `请至少保留 ${MIN_SECTIONS} 个章节标题`;
  } else {
    formError.value = null;
  }
}

async function loadTemplates(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchReportTemplates();
    templates.value = res.items;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载自定义模板失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      feedback.value = null;
      resetForm();
      void loadTemplates();
    }
  },
  { immediate: true },
);

function validateForm(): string | null {
  const trimmedName = name.value.trim();
  if (trimmedName.length < 2 || trimmedName.length > 40) {
    return '模板名称长度需在 2–40 个字符之间';
  }
  if (description.value.trim().length > 120) {
    return '简短说明不能超过 120 个字符';
  }
  if (sections.value.length > MAX_SECTIONS || cleanedSections.value.length > MAX_SECTIONS) {
    return `章节骨架最多支持 ${MAX_SECTIONS} 个章节`;
  }
  if (cleanedSections.value.length < MIN_SECTIONS) {
    return `请至少填写 ${MIN_SECTIONS} 个不重复的章节标题`;
  }
  for (const heading of cleanedSections.value) {
    if (heading.length < 2 || heading.length > 30) {
      return `章节标题「${heading}」长度需在 2–30 个字符之间`;
    }
  }
  if (toneGuide.value.trim().length > 200) {
    return '写作口径不能超过 200 个字符';
  }
  if (defaultFocusNote.value.trim().length > MAX_REPORT_FOCUS_NOTE_LENGTH) {
    return `默认关注重点不能超过 ${MAX_REPORT_FOCUS_NOTE_LENGTH} 个字符`;
  }
  return null;
}

async function handleSave(): Promise<void> {
  if (saving.value || atTemplateLimit.value) return;
  feedback.value = null;
  const validationError = validateForm();
  if (validationError) {
    formError.value = validationError;
    return;
  }

  formError.value = null;
  saving.value = true;
  const payload = {
    name: name.value.trim(),
    description: description.value.trim() || null,
    sections: [...cleanedSections.value],
    tone_guide: toneGuide.value.trim() || null,
    default_focus_note: defaultFocusNote.value.trim() || null,
  };

  try {
    if (editingTemplateId.value) {
      const updated = await updateReportTemplate(editingTemplateId.value, payload);
      templates.value = templates.value.map((item) =>
        item.template_id === updated.template_id ? updated : item,
      );
      feedback.value = { type: 'success', text: `已更新模板「${updated.name}」` };
    } else {
      const created = await createReportTemplate(payload);
      templates.value = [created, ...templates.value];
      feedback.value = { type: 'success', text: `已创建模板「${created.name}」` };
    }
    resetForm();
    emit('changed');
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '保存模板失败，请稍后重试');
  } finally {
    saving.value = false;
  }
}

async function handleDelete(tpl: ReportTemplateItem): Promise<void> {
  if (deletingId.value) return;
  deletingId.value = tpl.template_id;
  feedback.value = null;
  formError.value = null;
  try {
    await deleteReportTemplate(tpl.template_id);
    templates.value = templates.value.filter((item) => item.template_id !== tpl.template_id);
    confirmDeleteId.value = null;
    if (editingTemplateId.value === tpl.template_id) {
      resetForm();
    }
    feedback.value = { type: 'success', text: `已删除模板「${tpl.name}」` };
    emit('changed');
  } catch (err) {
    feedback.value = { type: 'error', text: formatApiErrorMessage(err, '删除模板失败，请稍后重试') };
  } finally {
    deletingId.value = null;
  }
}

function handleClose(): void {
  if (saving.value || deletingId.value) return;
  emit('close');
}
</script>

<template>
  <PhDialog
    :open="open"
    mode="modal"
    labelled-by="report-template-manager-title"
    :disabled-close="saving || Boolean(deletingId)"
    panel-class="ph-card ph-scroll flex max-h-[90dvh] w-full max-w-4xl flex-col overflow-y-auto rounded-2xl p-6 shadow-xl"
    @close="handleClose"
  >
    <div
      data-testid="template-manager-dialog"
      class="flex flex-1 flex-col gap-4"
    >
      <!-- Header -->
      <div class="flex items-start justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
        <div>
          <h2 id="report-template-manager-title" class="text-base font-semibold text-[var(--ph-text)]">
            自定义研报模板
          </h2>
          <p class="ph-tabular mt-0.5 text-xs text-[var(--ph-text-muted)]">
            已创建 {{ templates.length }} / {{ MAX_TEMPLATES }} 套
          </p>
        </div>
        <button
          type="button"
          :disabled="saving || Boolean(deletingId)"
          class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="handleClose"
        >
          关闭
        </button>
      </div>

      <FeedbackBanner
        v-if="feedback"
        :type="feedback.type"
        :text="feedback.text"
        @dismiss="feedback = null"
      />

      <div class="grid gap-6 md:grid-cols-[260px_1fr]">
        <!-- Left: Template List -->
        <aside class="space-y-3">
          <div class="flex items-center justify-between gap-2">
            <span class="text-xs font-semibold text-[var(--ph-text)]">我的模板</span>
            <button
              v-if="isEditing"
              type="button"
              data-testid="new-template-btn"
              class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-accent)] hover:border-[var(--ph-accent)]"
              @click="resetForm"
            >
              + 新建
            </button>
          </div>

          <div v-if="loading" class="space-y-2" aria-busy="true">
            <div class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
            <div class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
          </div>

          <FeedbackBanner
            v-else-if="loadError"
            type="error"
            :text="loadError"
            :dismissible="false"
          />

          <div
            v-else-if="templates.length === 0"
            data-testid="template-empty-state"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-6 text-center text-xs text-[var(--ph-text-muted)]"
          >
            暂无自定义模板，可在右侧创建
          </div>

          <ul v-else data-testid="template-list" class="space-y-2">
            <li
              v-for="tpl in templates"
              :key="tpl.template_id"
              :data-testid="`template-item-${tpl.template_id}`"
              :class="[
                'rounded-xl border p-3 transition-colors',
                editingTemplateId === tpl.template_id
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-bg)]',
              ]"
            >
              <p class="truncate text-xs font-semibold text-[var(--ph-text)]">{{ tpl.name }}</p>
              <p
                v-if="tpl.description"
                class="mt-1 line-clamp-2 text-[11px] leading-relaxed text-[var(--ph-text-muted)]"
              >
                {{ tpl.description }}
              </p>
              <p class="ph-tabular mt-1.5 text-[11px] text-[var(--ph-text-secondary)]">
                {{ tpl.sections.length }} 个章节
              </p>

              <div class="mt-2.5 flex flex-wrap items-center gap-1.5">
                <button
                  type="button"
                  :data-testid="`edit-template-btn-${tpl.template_id}`"
                  :disabled="saving || Boolean(deletingId)"
                  class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-0.5 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                  @click="startEdit(tpl)"
                >
                  编辑
                </button>

                <template v-if="confirmDeleteId === tpl.template_id">
                  <button
                    type="button"
                    :data-testid="`confirm-delete-template-btn-${tpl.template_id}`"
                    :disabled="deletingId === tpl.template_id"
                    class="rounded-lg bg-[var(--ph-danger)] px-2 py-0.5 text-xs font-medium text-[var(--ph-on-danger)] hover:opacity-90 disabled:opacity-50"
                    @click="handleDelete(tpl)"
                  >
                    {{ deletingId === tpl.template_id ? '删除中…' : '确认' }}
                  </button>
                  <button
                    type="button"
                    :disabled="deletingId === tpl.template_id"
                    class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-0.5 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
                    @click="confirmDeleteId = null"
                  >
                    取消
                  </button>
                </template>
                <button
                  v-else
                  type="button"
                  :data-testid="`delete-template-btn-${tpl.template_id}`"
                  :disabled="saving || Boolean(deletingId)"
                  class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-0.5 text-xs text-[var(--ph-text-muted)] hover:border-[var(--ph-danger)]/40 hover:text-[var(--ph-danger)] disabled:opacity-50"
                  @click="confirmDeleteId = tpl.template_id"
                >
                  删除
                </button>
              </div>
            </li>
          </ul>
        </aside>

        <!-- Right: Create / Edit Form -->
        <form class="space-y-4 md:border-l md:border-[var(--ph-border)] md:pl-6" @submit.prevent="handleSave">
          <div class="flex items-center justify-between">
            <h3 class="text-xs font-semibold text-[var(--ph-text)]">
              {{ isEditing ? '编辑模板' : '新建模板' }}
            </h3>
            <span v-if="atTemplateLimit" class="text-[11px] font-medium text-[var(--ph-warning)]">
              已达上限
            </span>
          </div>

          <FeedbackBanner
            v-if="formError"
            data-testid="template-form-error"
            type="error"
            :text="formError"
            @dismiss="formError = null"
          />

          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1">
              <label for="template-name-input" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                模板名称 <span class="text-[var(--ph-danger)]">*</span>
              </label>
              <input
                id="template-name-input"
                v-model="name"
                type="text"
                maxlength="40"
                :disabled="saving || atTemplateLimit"
                data-testid="template-name-input"
                placeholder="例如：季度战略观察"
                class="ph-input w-full rounded-xl px-3 py-1.5 text-xs"
              />
            </div>

            <div class="space-y-1">
              <label for="template-description-input" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                简短说明（可选）
              </label>
              <input
                id="template-description-input"
                v-model="description"
                type="text"
                maxlength="120"
                :disabled="saving || atTemplateLimit"
                data-testid="template-description-input"
                placeholder="例如：供内部复盘与管理层同步使用"
                class="ph-input w-full rounded-xl px-3 py-1.5 text-xs"
              />
            </div>
          </div>

          <!-- Sections -->
          <div class="space-y-2">
            <div class="flex items-center justify-between gap-2">
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
                章节骨架 <span class="text-[var(--ph-danger)]">*</span>
                <span class="ph-tabular ml-1 font-normal text-[var(--ph-text-muted)]">
                  （{{ sections.length }} / {{ MAX_SECTIONS }}，需 {{ MIN_SECTIONS }}–{{ MAX_SECTIONS }} 个）
                </span>
              </span>
              <button
                type="button"
                data-testid="add-template-section-btn"
                :disabled="saving || atTemplateLimit || sections.length >= MAX_SECTIONS"
                class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-accent)] hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
                @click="addSectionRow"
              >
                + 添加章节
              </button>
            </div>

            <div class="space-y-2">
              <div
                v-for="(_, idx) in sections"
                :key="idx"
                class="flex items-center gap-2"
              >
                <span class="ph-tabular w-5 shrink-0 text-right font-mono text-[11px] text-[var(--ph-text-muted)]">
                  {{ idx + 1 }}.
                </span>
                <input
                  v-model="sections[idx]"
                  type="text"
                  maxlength="30"
                  :aria-label="`第 ${idx + 1} 个章节标题`"
                  :data-testid="`template-section-input-${idx}`"
                  :disabled="saving || atTemplateLimit"
                  :placeholder="SECTION_PLACEHOLDERS[idx] || '输入章节标题'"
                  class="ph-input min-w-0 flex-1 rounded-xl px-3 py-1.5 text-xs"
                />
                <button
                  type="button"
                  :aria-label="`移除第 ${idx + 1} 个章节`"
                  :data-testid="`remove-template-section-btn-${idx}`"
                  :disabled="saving || atTemplateLimit"
                  class="shrink-0 rounded-lg border border-[var(--ph-border)] px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:border-[var(--ph-danger)]/40 hover:text-[var(--ph-danger)] disabled:opacity-50"
                  @click="removeSectionRow(idx)"
                >
                  移除
                </button>
              </div>
            </div>
          </div>

          <div class="space-y-1">
            <label for="template-tone-input" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              写作口径（可选）
            </label>
            <textarea
              id="template-tone-input"
              v-model="toneGuide"
              rows="2"
              maxlength="200"
              :disabled="saving || atTemplateLimit"
              data-testid="template-tone-input"
              placeholder="例如：客观克制、结论前置、量化引用优先，不作主观推断"
              class="ph-input w-full rounded-xl px-3 py-2 text-xs"
            />
          </div>

          <div class="space-y-1">
            <div class="flex items-center justify-between gap-2">
              <label for="template-focus-input" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                默认关注重点（可选）
              </label>
              <span
                data-testid="template-focus-count"
                class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
              >
                {{ defaultFocusNote.length }} / {{ MAX_REPORT_FOCUS_NOTE_LENGTH }}
              </span>
            </div>
            <textarea
              id="template-focus-input"
              v-model="defaultFocusNote"
              rows="2"
              :maxlength="MAX_REPORT_FOCUS_NOTE_LENGTH"
              :disabled="saving || atTemplateLimit"
              data-testid="template-focus-input"
              placeholder="例如：优先提炼供给侧变化、监管节点与头部机构动作"
              class="ph-input w-full rounded-xl px-3 py-2 text-xs"
            />
          </div>

          <div class="flex flex-wrap items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4">
            <button
              v-if="isEditing"
              type="button"
              :disabled="saving"
              class="ph-btn ph-btn-secondary"
              @click="resetForm"
            >
              取消编辑
            </button>
            <button
              type="submit"
              data-testid="save-template-btn"
              :disabled="saving || atTemplateLimit"
              class="ph-btn ph-btn-primary"
            >
              {{ saving ? '保存中…' : isEditing ? '保存修改' : '创建模板' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </PhDialog>
</template>

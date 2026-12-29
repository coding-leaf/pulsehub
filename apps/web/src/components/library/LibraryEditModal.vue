<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import PhDialog from '@/components/common/PhDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchLibrarySuggestions, saveLibraryItem, updateLibraryItem } from '@/services/library';
import type { LibrarySuggestionsPayload, SavedEventItem } from '@/types/library';

const props = withDefaults(
  defineProps<{
    open: boolean;
    eventId: string;
    eventTitle: string;
    item?: SavedEventItem | null;
    folders?: readonly string[];
    idPrefix?: string;
  }>(),
  {
    item: null,
    folders: () => [],
    idPrefix: 'library-edit',
  },
);

const emit = defineEmits<{
  close: [];
  saved: [item: SavedEventItem];
}>();

const submitting = ref(false);
const error = ref<string | null>(null);
const tagInput = ref('');
const suggestions = ref<LibrarySuggestionsPayload | null>(null);
let suggestionsRequestSeq = 0;

const form = reactive({
  folder: '默认收藏',
  tags: [] as string[],
  note: '',
  pinned: false,
});

const suggestedFolder = computed(() => {
  const candidate = suggestions.value?.suggested_folder?.trim();
  if (!candidate) return null;
  if (candidate === form.folder.trim()) return null;
  return candidate;
});

const availableSuggestedTags = computed(() => {
  const existing = new Set(form.tags);
  return (suggestions.value?.suggested_tags ?? []).filter(
    (tag) => tag.trim().length > 0 && tag.trim().length <= 24 && !existing.has(tag.trim()),
  );
});

async function loadSuggestions(eventId: string): Promise<void> {
  const trimmed = eventId.trim();
  if (!trimmed) {
    suggestions.value = null;
    return;
  }
  const seq = ++suggestionsRequestSeq;
  try {
    const res = await fetchLibrarySuggestions(trimmed);
    if (seq !== suggestionsRequestSeq) return;
    suggestions.value = res;
  } catch {
    if (seq !== suggestionsRequestSeq) return;
    suggestions.value = null;
  }
}

function applySuggestedFolder(): void {
  if (!suggestedFolder.value) return;
  form.folder = suggestedFolder.value;
}

function applySuggestedTag(tag: string): void {
  const clean = tag.trim();
  if (!clean || clean.length > 24) return;
  if (!form.tags.includes(clean) && form.tags.length < 10) {
    form.tags.push(clean);
  }
}

function syncFromProps(): void {
  if (props.item) {
    form.folder = props.item.folder || '默认收藏';
    form.tags = [...props.item.tags];
    form.note = props.item.note ?? '';
    form.pinned = props.item.pinned;
  } else {
    form.folder = '默认收藏';
    form.tags = [];
    form.note = '';
    form.pinned = false;
  }
  tagInput.value = '';
  error.value = null;
}

watch(
  () => [props.open, props.item?.saved_id, props.eventId] as const,
  ([isOpen, , eventId]) => {
    if (isOpen) {
      syncFromProps();
      void loadSuggestions(eventId);
    } else {
      suggestionsRequestSeq += 1;
      suggestions.value = null;
    }
  },
  { immediate: true },
);

function commitTagInput(): void {
  const parts = tagInput.value
    .split(/[,，\n]/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0 && s.length <= 24);
  for (const tag of parts) {
    if (!form.tags.includes(tag) && form.tags.length < 10) {
      form.tags.push(tag);
    }
  }
  tagInput.value = '';
}

function handleTagKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Enter' || ev.key === ',' || ev.key === '，') {
    ev.preventDefault();
    commitTagInput();
  }
}

function removeTag(index: number): void {
  form.tags.splice(index, 1);
}

function closeModal(): void {
  if (submitting.value) return;
  emit('close');
}

async function handleSubmit(): Promise<void> {
  if (submitting.value) return;
  commitTagInput();
  const folder = form.folder.trim() || '默认收藏';
  const note = form.note.trim();

  if (folder.length > 32) {
    error.value = '分组名称不能超过 32 个字符';
    return;
  }
  if (note.length > 1000) {
    error.value = '个人备注不能超过 1000 个字符';
    return;
  }

  submitting.value = true;
  error.value = null;
  try {
    const saved = props.item
      ? await updateLibraryItem(props.item.saved_id, {
          folder,
          tags: [...form.tags],
          note,
          pinned: form.pinned,
        })
      : await saveLibraryItem({
          event_id: props.eventId,
          folder,
          tags: [...form.tags],
          note,
          pinned: form.pinned,
        });
    emit('saved', saved);
  } catch (err) {
    error.value = formatApiErrorMessage(err, '保存收藏信息失败，请稍后重试');
  } finally {
    submitting.value = false;
  }
}

</script>

<template>
  <PhDialog
    :open="open"
    mode="modal"
    :labelled-by="`${idPrefix}-title`"
    :disabled-close="submitting"
    panel-class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl"
    @close="closeModal"
  >
      <div class="flex items-start justify-between gap-3">
        <div class="min-w-0">
          <h3 :id="`${idPrefix}-title`" class="text-base font-semibold text-[var(--ph-text)]">
            {{ item ? '编辑情报收藏' : '收藏到情报库' }}
          </h3>
          <p class="mt-1 line-clamp-2 text-xs text-[var(--ph-text-secondary)]">
            {{ eventTitle }}
          </p>
        </div>
        <button
          type="button"
          :disabled="submitting"
          class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="closeModal"
        >
          关闭
        </button>
      </div>

      <form class="mt-4 space-y-4" @submit.prevent="handleSubmit">
        <div>
          <label
            :for="`${idPrefix}-folder`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            分组
          </label>
          <input
            :id="`${idPrefix}-folder`"
            v-model="form.folder"
            type="text"
            maxlength="32"
            :list="`${idPrefix}-folder-list`"
            placeholder="默认收藏"
            class="ph-input mt-1.5 w-full rounded-xl px-3 py-2 text-xs"
          />
          <datalist :id="`${idPrefix}-folder-list`">
            <option value="默认收藏" />
            <option v-for="folderName in folders" :key="folderName" :value="folderName" />
          </datalist>
          <button
            v-if="suggestedFolder"
            type="button"
            data-testid="apply-suggested-folder-btn"
            :title="suggestions?.suggested_folder_reason ?? undefined"
            class="mt-1.5 inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-accent)]/35 bg-[var(--ph-accent-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-accent)] hover:border-[var(--ph-accent)]"
            @click="applySuggestedFolder"
          >
            <span>推荐分组：{{ suggestedFolder }}</span>
            <span aria-hidden="true">·</span>
            <span class="font-semibold">应用</span>
          </button>
        </div>

        <div>
          <label
            :for="`${idPrefix}-tags`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            标签 <span class="font-normal text-[var(--ph-text-muted)]">（回车或逗号添加，最多 10 个）</span>
          </label>
          <div class="mt-1.5 flex gap-2">
            <input
              :id="`${idPrefix}-tags`"
              v-model="tagInput"
              type="text"
              maxlength="24"
              placeholder="如 芯片、政策研判"
              class="ph-input flex-1 rounded-xl px-3 py-1.5 text-xs"
              @keydown="handleTagKeydown"
              @blur="commitTagInput"
            />
            <button
              type="button"
              class="rounded-xl border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
              @click="commitTagInput"
            >
              添加
            </button>
          </div>
          <div v-if="form.tags.length > 0" class="mt-2 flex flex-wrap gap-1.5">
            <span
              v-for="(tag, idx) in form.tags"
              :key="tag"
              class="inline-flex items-center gap-1 rounded-lg bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
            >
              <span>{{ tag }}</span>
              <button
                type="button"
                :aria-label="`移除标签 ${tag}`"
                class="opacity-70 hover:opacity-100"
                @click="removeTag(idx)"
              >
                ×
              </button>
            </span>
          </div>
          <div
            v-if="availableSuggestedTags.length > 0"
            data-testid="suggested-tags-row"
            class="mt-2 flex flex-wrap items-center gap-1.5"
          >
            <span class="text-[11px] text-[var(--ph-text-muted)]">推荐标签</span>
            <button
              v-for="stag in availableSuggestedTags"
              :key="stag"
              type="button"
              :data-testid="`suggested-tag-${stag}`"
              :disabled="form.tags.length >= 10"
              class="rounded-md border border-dashed border-[var(--ph-border-strong)] px-2 py-0.5 text-[11px] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
              @click="applySuggestedTag(stag)"
            >
              + {{ stag }}
            </button>
          </div>
        </div>

        <div>
          <div class="flex items-center justify-between">
            <label
              :for="`${idPrefix}-note`"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              个人备注
            </label>
            <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
              {{ form.note.length }} / 1000
            </span>
          </div>
          <textarea
            :id="`${idPrefix}-note`"
            v-model="form.note"
            rows="3"
            maxlength="1000"
            placeholder="记录关注点、后续验证事项或业务关联…"
            class="ph-input mt-1.5 w-full resize-y rounded-xl px-3 py-2 text-xs placeholder:text-[var(--ph-text-muted)]"
          />
        </div>

        <label class="inline-flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
          <input
            v-model="form.pinned"
            type="checkbox"
            data-testid="library-edit-pinned"
            class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
          />
          <span>置顶显示</span>
        </label>

        <p
          v-if="error"
          role="alert"
          class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
        >
          {{ error }}
        </p>

        <div class="flex items-center justify-end gap-2 pt-1">
          <button
            type="button"
            :disabled="submitting"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="closeModal"
          >
            取消
          </button>
          <button
            type="submit"
            :disabled="submitting"
            data-testid="library-edit-submit"
            class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
          >
            {{ submitting ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
  </PhDialog>
</template>

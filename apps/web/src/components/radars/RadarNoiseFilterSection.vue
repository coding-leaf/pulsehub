<script setup lang="ts">
import { computed, ref } from 'vue';
import type { SourceDirectoryItem } from '@/types/discovery';

const MAX_EXCLUDE_KEYWORDS = 20;
const MAX_SOURCE_ITEMS = 30;

const props = withDefaults(
  defineProps<{
    idPrefix: string;
    excludeKeywords: string[];
    includeSources: string[];
    excludeSources: string[];
    sources: SourceDirectoryItem[];
    sourcesLoading?: boolean;
  }>(),
  {
    sourcesLoading: false,
  },
);

const emit = defineEmits<{
  'update:excludeKeywords': [value: string[]];
  'update:includeSources': [value: string[]];
  'update:excludeSources': [value: string[]];
}>();

const excludeInput = ref('');
const sourceSearch = ref('');

const activeFilterCount = computed(
  () => props.excludeKeywords.length + props.includeSources.length + props.excludeSources.length,
);

function parseTokens(raw: string): string[] {
  return raw
    .split(/[,，\n]/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0 && item.length <= 40);
}

function commitExcludeKeyword(): void {
  const raw = excludeInput.value.trim();
  if (!raw) return;
  const next = [...props.excludeKeywords];
  for (const token of parseTokens(raw)) {
    if (!next.includes(token) && next.length < MAX_EXCLUDE_KEYWORDS) {
      next.push(token);
    }
  }
  emit('update:excludeKeywords', next);
  excludeInput.value = '';
}

function handleExcludeKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Enter' || ev.key === ',' || ev.key === '，') {
    ev.preventDefault();
    commitExcludeKeyword();
  }
}

function removeExcludeKeyword(index: number): void {
  const next = [...props.excludeKeywords];
  next.splice(index, 1);
  emit('update:excludeKeywords', next);
}

function matchesSourceEntry(entry: string, src: SourceDirectoryItem): boolean {
  const norm = entry.trim().toLowerCase();
  return (
    norm === src.source_id.trim().toLowerCase() || norm === src.name.trim().toLowerCase()
  );
}

function isSourceSelected(list: string[], src: SourceDirectoryItem): boolean {
  return list.some((entry) => matchesSourceEntry(entry, src));
}

function resolveSourceLabel(entry: string): string {
  const found = props.sources.find((src) => matchesSourceEntry(entry, src));
  return found ? found.name : entry;
}

const filteredSources = computed(() => {
  const q = sourceSearch.value.trim().toLowerCase();
  if (!q) return props.sources;
  return props.sources.filter(
    (src) =>
      src.name.toLowerCase().includes(q) ||
      src.source_id.toLowerCase().includes(q) ||
      src.channel_key.toLowerCase().includes(q),
  );
});

const unmatchedIncludeEntries = computed(() =>
  props.includeSources.filter((entry) => !props.sources.some((s) => matchesSourceEntry(entry, s))),
);

const unmatchedExcludeEntries = computed(() =>
  props.excludeSources.filter((entry) => !props.sources.some((s) => matchesSourceEntry(entry, s))),
);

function toggleSource(kind: 'include' | 'exclude', src: SourceDirectoryItem): void {
  const target = kind === 'include' ? props.includeSources : props.excludeSources;
  const opposite = kind === 'include' ? props.excludeSources : props.includeSources;
  const emitTarget =
    kind === 'include'
      ? (val: string[]) => emit('update:includeSources', val)
      : (val: string[]) => emit('update:excludeSources', val);
  const emitOpposite =
    kind === 'include'
      ? (val: string[]) => emit('update:excludeSources', val)
      : (val: string[]) => emit('update:includeSources', val);

  if (isSourceSelected(target, src)) {
    emitTarget(target.filter((entry) => !matchesSourceEntry(entry, src)));
    return;
  }

  if (target.length >= MAX_SOURCE_ITEMS) return;

  emitTarget([...target, src.source_id]);
  if (isSourceSelected(opposite, src)) {
    emitOpposite(opposite.filter((entry) => !matchesSourceEntry(entry, src)));
  }
}

function removeSourceEntry(kind: 'include' | 'exclude', entry: string): void {
  if (kind === 'include') {
    emit(
      'update:includeSources',
      props.includeSources.filter((item) => item !== entry),
    );
  } else {
    emit(
      'update:excludeSources',
      props.excludeSources.filter((item) => item !== entry),
    );
  }
}

defineExpose({
  commitPending: commitExcludeKeyword,
  getPendingExcludeKeywords: () => {
    const raw = excludeInput.value.trim();
    if (!raw) return [...props.excludeKeywords];
    const next = [...props.excludeKeywords];
    for (const token of parseTokens(raw)) {
      if (!next.includes(token) && next.length < MAX_EXCLUDE_KEYWORDS) {
        next.push(token);
      }
    }
    return next;
  },
});
</script>

<template>
  <section class="space-y-4 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5">
    <div class="flex items-center justify-between gap-2">
      <span class="text-xs font-semibold text-[var(--ph-text)]">降噪过滤</span>
      <span
        v-if="activeFilterCount > 0"
        class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
      >
        已设 {{ activeFilterCount }} 项
      </span>
    </div>

    <!-- Exclude Keywords -->
    <div>
      <label
        :for="`${idPrefix}-exclude-keywords`"
        class="block text-xs font-medium text-[var(--ph-text-secondary)]"
      >
        排除关键词
        <span class="ph-tabular font-normal text-[var(--ph-text-muted)]">
          （{{ excludeKeywords.length }} / {{ MAX_EXCLUDE_KEYWORDS }}）
        </span>
      </label>
      <div class="mt-1.5 flex gap-2">
        <input
          :id="`${idPrefix}-exclude-keywords`"
          v-model="excludeInput"
          type="text"
          maxlength="40"
          :disabled="excludeKeywords.length >= MAX_EXCLUDE_KEYWORDS"
          placeholder="输入不想看到的词，回车添加"
          :data-testid="`${idPrefix}-exclude-keyword-input`"
          class="ph-input flex-1 rounded-xl bg-[var(--ph-surface)] px-3 py-1.5 text-xs placeholder:text-[var(--ph-text-muted)] disabled:opacity-50"
          @keydown="handleExcludeKeydown"
          @blur="commitExcludeKeyword"
        />
        <button
          type="button"
          :disabled="excludeKeywords.length >= MAX_EXCLUDE_KEYWORDS"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="commitExcludeKeyword"
        >
          添加
        </button>
      </div>
      <div v-if="excludeKeywords.length > 0" class="mt-2 flex flex-wrap gap-1.5">
        <span
          v-for="(word, idx) in excludeKeywords"
          :key="word"
          :data-testid="`${idPrefix}-exclude-keyword-tag`"
          class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-danger)]/25 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-xs font-medium text-[var(--ph-danger)]"
        >
          <span>− {{ word }}</span>
          <button
            type="button"
            :aria-label="`移除排除词 ${word}`"
            class="opacity-70 hover:opacity-100"
            @click="removeExcludeKeyword(idx)"
          >
            ×
          </button>
        </span>
      </div>
    </div>

    <!-- Source Allow/Deny Lists -->
    <div class="space-y-3 border-t border-[var(--ph-border)] pt-3">
      <div v-if="sources.length > 0 || sourcesLoading" class="flex items-center gap-2">
        <label :for="`${idPrefix}-source-search`" class="sr-only">筛选信源</label>
        <input
          :id="`${idPrefix}-source-search`"
          v-model="sourceSearch"
          type="search"
          placeholder="搜索信源名称快速勾选…"
          :data-testid="`${idPrefix}-source-search`"
          class="ph-input w-full rounded-lg bg-[var(--ph-surface)] px-2.5 py-1.5 text-xs placeholder:text-[var(--ph-text-muted)]"
        />
      </div>

      <p v-if="sourcesLoading" class="text-[11px] text-[var(--ph-text-muted)]">正在加载信源列表…</p>

      <template v-else-if="sources.length > 0">
        <!-- Include Sources (Allowlist) -->
        <div>
          <div class="flex items-center justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
              信源白名单
              <span class="font-normal text-[var(--ph-text-muted)]">（仅保留所选）</span>
            </span>
            <button
              v-if="includeSources.length > 0"
              type="button"
              class="text-[11px] text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
              @click="emit('update:includeSources', [])"
            >
              清空
            </button>
          </div>
          <div
            v-if="unmatchedIncludeEntries.length > 0"
            class="mt-1.5 flex flex-wrap gap-1.5"
          >
            <span
              v-for="entry in unmatchedIncludeEntries"
              :key="`inc-raw-${entry}`"
              class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] px-2 py-0.5 text-xs text-[var(--ph-accent)]"
            >
              <span>{{ resolveSourceLabel(entry) }}</span>
              <button
                type="button"
                :aria-label="`移除白名单信源 ${entry}`"
                @click="removeSourceEntry('include', entry)"
              >
                ×
              </button>
            </span>
          </div>
          <div
            v-if="filteredSources.length > 0"
            class="ph-scroll mt-1.5 flex max-h-28 flex-wrap gap-1.5 overflow-y-auto"
          >
            <button
              v-for="src in filteredSources"
              :key="`inc-${src.source_id}`"
              type="button"
              :aria-pressed="isSourceSelected(includeSources, src)"
              :data-testid="`${idPrefix}-include-source-${src.source_id}`"
              :class="[
                'rounded-lg border px-2 py-1 text-xs transition-colors',
                isSourceSelected(includeSources, src)
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="toggleSource('include', src)"
            >
              {{ src.name }}
            </button>
          </div>
        </div>

        <!-- Exclude Sources (Denylist) -->
        <div>
          <div class="flex items-center justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
              排除信源
              <span class="font-normal text-[var(--ph-text-muted)]">（仅当无其他信源时过滤）</span>
            </span>
            <button
              v-if="excludeSources.length > 0"
              type="button"
              class="text-[11px] text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
              @click="emit('update:excludeSources', [])"
            >
              清空
            </button>
          </div>
          <div
            v-if="unmatchedExcludeEntries.length > 0"
            class="mt-1.5 flex flex-wrap gap-1.5"
          >
            <span
              v-for="entry in unmatchedExcludeEntries"
              :key="`exc-raw-${entry}`"
              class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-2 py-0.5 text-xs text-[var(--ph-danger)]"
            >
              <span>{{ resolveSourceLabel(entry) }}</span>
              <button
                type="button"
                :aria-label="`移除排除信源 ${entry}`"
                @click="removeSourceEntry('exclude', entry)"
              >
                ×
              </button>
            </span>
          </div>
          <div
            v-if="filteredSources.length > 0"
            class="ph-scroll mt-1.5 flex max-h-28 flex-wrap gap-1.5 overflow-y-auto"
          >
            <button
              v-for="src in filteredSources"
              :key="`exc-${src.source_id}`"
              type="button"
              :aria-pressed="isSourceSelected(excludeSources, src)"
              :data-testid="`${idPrefix}-exclude-source-${src.source_id}`"
              :class="[
                'rounded-lg border px-2 py-1 text-xs transition-colors',
                isSourceSelected(excludeSources, src)
                  ? 'border-[var(--ph-danger)] bg-[var(--ph-danger-soft)] font-semibold text-[var(--ph-danger)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="toggleSource('exclude', src)"
            >
              {{ src.name }}
            </button>
          </div>
        </div>
      </template>

      <p v-else class="text-[11px] text-[var(--ph-text-muted)]">
        暂未加载到可选信源列表，排除关键词仍可正常生效。
      </p>
    </div>
  </section>
</template>

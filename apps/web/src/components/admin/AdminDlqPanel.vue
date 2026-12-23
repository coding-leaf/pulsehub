<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  batchDeleteAdminDlq,
  batchReplayAdminDlq,
  deleteAdminDlqEntry,
  fetchAdminDlq,
  replayAdminDlqEntry,
} from '@/services/admin';
import type { AdminDlqItem, AdminDlqListPayload } from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  fallbackCount: number;
}>();

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
  countUpdated: [count: number];
}>();

const dlqData = ref<AdminDlqListPayload | null>(null);
const dlqLoaded = ref(false);
const dlqLoading = ref(false);
const dlqError = ref<string | null>(null);
const replayingEntryId = ref<string | null>(null);
const deletingEntryId = ref<string | null>(null);
const selectedDlqIds = ref<string[]>([]);
const expandedDlqIds = ref<Record<string, boolean>>({});
const batchReplayingDlq = ref(false);
const batchDeletingDlq = ref(false);
const confirmDeleteDlqIds = ref<string[] | null>(null);

const dlqBusy = computed(() =>
  Boolean(
    replayingEntryId.value ||
    deletingEntryId.value ||
    batchReplayingDlq.value ||
    batchDeletingDlq.value,
  ),
);

const allDlqSelected = computed(() => {
  const list = dlqData.value?.items ?? [];
  return list.length > 0 && list.every((item) => selectedDlqIds.value.includes(item.entry_id));
});

function toggleSelectAllDlq(): void {
  const list = dlqData.value?.items ?? [];
  if (list.length === 0) return;
  if (allDlqSelected.value) {
    selectedDlqIds.value = [];
  } else {
    selectedDlqIds.value = list.map((item) => item.entry_id);
  }
}

function toggleDlqSelection(entryId: string): void {
  if (selectedDlqIds.value.includes(entryId)) {
    selectedDlqIds.value = selectedDlqIds.value.filter((id) => id !== entryId);
  } else {
    selectedDlqIds.value = [...selectedDlqIds.value, entryId];
  }
}

function toggleDlqPayload(entryId: string): void {
  expandedDlqIds.value = {
    ...expandedDlqIds.value,
    [entryId]: !expandedDlqIds.value[entryId],
  };
}

function formatDlqRawPayload(raw: string | null | undefined): string {
  const text = raw?.trim();
  if (!text) return '（该死信条目未附带原始载荷）';
  try {
    return JSON.stringify(JSON.parse(text), null, 2);
  } catch {
    return text;
  }
}

async function loadDlq(): Promise<void> {
  dlqLoading.value = true;
  dlqError.value = null;
  try {
    dlqData.value = await fetchAdminDlq(30);
    dlqLoaded.value = true;
    const validIds = new Set(dlqData.value.items.map((item) => item.entry_id));
    selectedDlqIds.value = selectedDlqIds.value.filter((id) => validIds.has(id));
    emit('countUpdated', dlqData.value.total_count);
  } catch (err) {
    dlqError.value = formatApiErrorMessage(err, '加载死信队列失败');
  } finally {
    dlqLoading.value = false;
  }
}

async function handleReplayDlq(item: AdminDlqItem): Promise<void> {
  if (dlqBusy.value) return;
  replayingEntryId.value = item.entry_id;
  try {
    const res = await replayAdminDlqEntry(item.entry_id);
    if (res.replayed) {
      emit('feedback', {
        type: 'success',
        text: `已重放死信 ${res.entry_id} 至 ${res.origin_stream}${res.replayed_entry_id ? `（新消息 ID：${res.replayed_entry_id}）` : ''}`,
      });
    } else {
      emit('feedback', { type: 'error', text: `死信 ${res.entry_id} 未能完成重放` });
    }
    await loadDlq();
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '重放死信条目失败') });
  } finally {
    replayingEntryId.value = null;
  }
}

async function handleBatchReplayDlq(): Promise<void> {
  if (dlqBusy.value || selectedDlqIds.value.length === 0) return;
  const targets = selectedDlqIds.value.slice(0, 50);
  batchReplayingDlq.value = true;
  try {
    const res = await batchReplayAdminDlq({ entry_ids: targets });
    if (res.failed === 0) {
      emit('feedback', {
        type: 'success',
        text: `已批量重放 ${res.succeeded} / ${res.requested} 条死信`,
      });
    } else {
      const firstErr = res.errors[0]
        ? `（首个错误 ${res.errors[0].entry_id}：${res.errors[0].error}）`
        : '';
      emit('feedback', {
        type: 'error',
        text: `批量重放完成：成功 ${res.succeeded} 条，失败 ${res.failed} 条${firstErr}`,
      });
    }
    selectedDlqIds.value = [];
    await loadDlq();
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '批量重放死信失败') });
  } finally {
    batchReplayingDlq.value = false;
  }
}

function requestDeleteDlq(entryIds: string[]): void {
  if (dlqBusy.value || entryIds.length === 0) return;
  confirmDeleteDlqIds.value = entryIds.slice(0, 50);
}

async function executeConfirmedDlqDelete(): Promise<void> {
  const targets = confirmDeleteDlqIds.value;
  if (!targets || targets.length === 0 || dlqBusy.value) return;

  if (targets.length === 1) {
    const entryId = targets[0];
    deletingEntryId.value = entryId;
    try {
      const res = await deleteAdminDlqEntry(entryId);
      confirmDeleteDlqIds.value = null;
      selectedDlqIds.value = selectedDlqIds.value.filter((id) => id !== entryId);
      emit('feedback', {
        type: res.deleted ? 'success' : 'error',
        text: res.deleted ? `已删除死信条目 ${res.entry_id}` : `死信条目 ${res.entry_id} 未能删除`,
      });
      await loadDlq();
    } catch (err) {
      emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '删除死信条目失败') });
    } finally {
      deletingEntryId.value = null;
    }
    return;
  }

  batchDeletingDlq.value = true;
  try {
    const res = await batchDeleteAdminDlq({ entry_ids: targets });
    confirmDeleteDlqIds.value = null;
    selectedDlqIds.value = [];
    emit('feedback', {
      type: 'success',
      text: `已批量删除 ${res.deleted} / ${res.requested} 条死信`,
    });
    await loadDlq();
  } catch (err) {
    emit('feedback', { type: 'error', text: formatApiErrorMessage(err, '批量删除死信失败') });
  } finally {
    batchDeletingDlq.value = false;
  }
}

async function reload(): Promise<void> {
  await loadDlq();
}

onMounted(() => {
  void loadDlq();
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="flex flex-wrap items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
        <span>Redis 死信队列（<code class="text-[var(--ph-text)]">pulse:dlq</code>）</span>
        <span
          class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text)]"
        >
          当前滞留 {{ dlqData?.total_count ?? props.fallbackCount }} 条
        </span>
        <span
          v-if="selectedDlqIds.length > 0"
          class="ph-tabular rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
        >
          已选 {{ selectedDlqIds.length }} 条
        </span>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <button
          v-if="dlqData && dlqData.items.length > 0"
          type="button"
          :disabled="dlqBusy || selectedDlqIds.length === 0"
          class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-accent-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-45"
          @click="handleBatchReplayDlq"
        >
          {{
            batchReplayingDlq
              ? '批量重放中...'
              : `批量重放${selectedDlqIds.length > 0 ? ` (${selectedDlqIds.length})` : ''}`
          }}
        </button>

        <button
          v-if="dlqData && dlqData.items.length > 0"
          type="button"
          :disabled="dlqBusy || selectedDlqIds.length === 0"
          class="rounded-lg border border-[var(--ph-danger)]/45 bg-[var(--ph-danger-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:cursor-not-allowed disabled:opacity-45"
          @click="requestDeleteDlq(selectedDlqIds)"
        >
          {{
            batchDeletingDlq
              ? '批量删除中...'
              : `批量删除${selectedDlqIds.length > 0 ? ` (${selectedDlqIds.length})` : ''}`
          }}
        </button>

        <button
          type="button"
          :disabled="dlqLoading"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadDlq"
        >
          {{ dlqLoading ? '刷新中...' : '刷新队列' }}
        </button>
      </div>
    </div>

    <FeedbackBanner v-if="dlqError && dlqLoaded" type="error" :text="dlqError" :dismissible="false">
      <template #actions>
        <button
          type="button"
          class="shrink-0 font-medium underline hover:opacity-80"
          @click="loadDlq"
        >
          重试
        </button>
      </template>
    </FeedbackBanner>

    <!-- Inline Delete Confirmation Banner -->
    <div
      v-if="confirmDeleteDlqIds && confirmDeleteDlqIds.length > 0"
      role="region"
      aria-label="确认删除死信条目"
      class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
    >
      <p class="min-w-0 leading-relaxed">
        确认从 <code class="font-mono font-semibold">pulse:dlq</code> 永久删除
        <strong v-if="confirmDeleteDlqIds.length === 1" class="font-mono">
          {{ confirmDeleteDlqIds[0] }}
        </strong>
        <strong v-else>{{ confirmDeleteDlqIds.length }} 条选中死信</strong>
        吗？删除后将写入审计日志且无法恢复。
      </p>
      <div class="flex shrink-0 items-center gap-2">
        <button
          type="button"
          :disabled="dlqBusy"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="confirmDeleteDlqIds = null"
        >
          取消
        </button>
        <button
          type="button"
          :disabled="dlqBusy"
          class="rounded-lg bg-[var(--ph-danger)] px-3 py-1 text-xs font-semibold text-[var(--ph-on-danger)] transition-opacity hover:opacity-90 disabled:opacity-55"
          @click="executeConfirmedDlqDelete"
        >
          {{ deletingEntryId || batchDeletingDlq ? '正在删除...' : '确认删除' }}
        </button>
      </div>
    </div>

    <div v-if="dlqLoading && !dlqLoaded" class="ph-card space-y-2 rounded-xl p-5" aria-busy="true">
      <div
        v-for="idx in 4"
        :key="idx"
        class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
      />
    </div>

    <div v-else-if="dlqError && !dlqLoaded" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm text-[var(--ph-text)]">{{ dlqError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
        @click="loadDlq"
      >
        重试
      </button>
    </div>

    <div
      v-else-if="!dlqData || dlqData.items.length === 0"
      class="ph-card rounded-xl p-10 text-center"
    >
      <p class="text-sm font-medium text-[var(--ph-text)]">当前无积压死信</p>
      <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
        当异步任务超出最大重试次数时将自动进入死信队列，可在此查看载荷、重放或清理
      </p>
    </div>

    <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
      <div class="min-w-0 overflow-x-auto">
        <table class="w-full min-w-[820px] border-collapse text-left text-xs">
          <thead>
            <tr
              class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
            >
              <th class="w-10 px-4 py-3">
                <input
                  type="checkbox"
                  aria-label="全选当前死信条目"
                  :checked="allDlqSelected"
                  class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
                  @change="toggleSelectAllDlq"
                />
              </th>
              <th class="px-3 py-3">原业务流</th>
              <th class="px-3 py-3">条目 / Trace</th>
              <th class="px-3 py-3 text-right">重试次数</th>
              <th class="px-3 py-3">错误原因</th>
              <th class="px-3 py-3 whitespace-nowrap">发生时间</th>
              <th class="px-4 py-3 text-right">操作</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-[var(--ph-border)]">
            <template v-for="item in dlqData.items" :key="item.entry_id">
              <tr class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50">
                <td class="px-4 py-3">
                  <input
                    type="checkbox"
                    :aria-label="`选择死信 ${item.entry_id}`"
                    :checked="selectedDlqIds.includes(item.entry_id)"
                    class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
                    @change="toggleDlqSelection(item.entry_id)"
                  />
                </td>
                <td class="px-3 py-3 font-medium text-[var(--ph-text)]">
                  <code>{{ item.origin_stream }}</code>
                </td>
                <td class="px-3 py-3">
                  <div class="ph-tabular text-[var(--ph-text-secondary)]">{{ item.entry_id }}</div>
                  <div v-if="item.trace_id" class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
                    {{ item.trace_id }}
                  </div>
                </td>
                <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text)]">
                  {{ item.attempts }}
                </td>
                <td class="max-w-[240px] px-3 py-3">
                  <span class="block truncate text-[var(--ph-danger)]" :title="item.error">
                    {{ item.error }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.occurred_at) }}
                </td>
                <td class="px-4 py-3">
                  <div class="flex items-center justify-end gap-1.5 whitespace-nowrap">
                    <button
                      type="button"
                      class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
                      @click="toggleDlqPayload(item.entry_id)"
                    >
                      {{ expandedDlqIds[item.entry_id] ? '收起载荷' : '查看载荷' }}
                    </button>

                    <button
                      type="button"
                      :disabled="dlqBusy"
                      class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-accent-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-50"
                      @click="handleReplayDlq(item)"
                    >
                      {{ replayingEntryId === item.entry_id ? '重放中...' : '重放' }}
                    </button>

                    <button
                      type="button"
                      :disabled="dlqBusy"
                      class="rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
                      @click="requestDeleteDlq([item.entry_id])"
                    >
                      {{ deletingEntryId === item.entry_id ? '删除中...' : '删除' }}
                    </button>
                  </div>
                </td>
              </tr>

              <tr v-if="expandedDlqIds[item.entry_id]" class="bg-[var(--ph-bg)]">
                <td colspan="7" class="px-5 py-3.5">
                  <div
                    class="mb-2 flex flex-wrap items-center gap-3 font-mono text-[11px] text-[var(--ph-text-muted)]"
                  >
                    <span>entry_id: {{ item.entry_id }}</span>
                    <span v-if="item.origin_entry_id"
                      >origin_entry_id: {{ item.origin_entry_id }}</span
                    >
                    <span v-if="item.trace_id">trace_id: {{ item.trace_id }}</span>
                  </div>
                  <p class="mb-1.5 text-[11px] font-medium text-[var(--ph-text-muted)]">
                    脱敏原始载荷 (raw_payload)
                  </p>
                  <pre
                    class="max-h-64 overflow-auto rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] p-3 font-mono text-[11px] leading-relaxed whitespace-pre-wrap break-all text-[var(--ph-text-secondary)]"
                    >{{ formatDlqRawPayload(item.raw_payload) }}</pre>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>

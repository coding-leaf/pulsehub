<script setup lang="ts">
import { ref, watch } from 'vue';
import { useEscapeKey } from '@/composables/useEscapeKey';
import { formatApiErrorMessage } from '@/services/api';
import { blockAdminEvent } from '@/services/admin';
import {
  ADMIN_BLOCK_REASON_OPTIONS,
  type AdminBlockReason,
  type AdminEventBlockPayload,
} from '@/types/admin';

const props = withDefaults(
  defineProps<{
    open: boolean;
    eventId: string;
    eventTitle?: string | null;
    titleText?: string;
    notePlaceholder?: string;
    idPrefix?: string;
  }>(),
  {
    eventTitle: null,
    titleText: '确认执行应急下架',
    notePlaceholder: '例如：合规巡检人工下架（最多 200 字）',
    idPrefix: 'admin-block-modal',
  },
);

const emit = defineEmits<{
  close: [];
  blocked: [payload: AdminEventBlockPayload];
}>();

const selectedReason = ref<AdminBlockReason>('manual_block');
const noteInput = ref('');
const submitting = ref(false);
const modalError = ref<string | null>(null);

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      selectedReason.value = 'manual_block';
      noteInput.value = '';
      modalError.value = null;
    }
  },
);

function closeModal(): void {
  if (submitting.value) return;
  modalError.value = null;
  emit('close');
}

function mapBlockError(err: unknown): string {
  return formatApiErrorMessage(err, '执行应急下架失败，请稍后重试', {
    notFound: `未找到事件 ${props.eventId}，请确认事件 ID 是否正确`,
    match(apiErr, msg) {
      if (apiErr.status === 400 || apiErr.code === 40001) {
        if (msg.includes('reason')) {
          return '下架原因选项无效，请重新选择';
        }
        if (msg.includes('note')) {
          return '备注长度不能超过 200 个字符';
        }
      }
      return null;
    },
  });
}

async function confirmBlockEvent(): Promise<void> {
  if (submitting.value || !props.eventId) return;
  const trimmedNote = noteInput.value.trim();
  if (trimmedNote.length > 200) {
    modalError.value = '备注长度不能超过 200 个字符';
    return;
  }

  submitting.value = true;
  modalError.value = null;
  try {
    const res = await blockAdminEvent(props.eventId, {
      reason: selectedReason.value,
      note: trimmedNote || undefined,
    });
    emit('blocked', res);
  } catch (err) {
    modalError.value = mapBlockError(err);
  } finally {
    submitting.value = false;
  }
}

useEscapeKey(closeModal, () => props.open && !submitting.value);
</script>

<template>
  <div
    v-if="open"
    class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
    role="dialog"
    aria-modal="true"
    :aria-labelledby="`${idPrefix}-title`"
    @click.self="closeModal"
  >
    <div class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl">
      <div class="flex items-start justify-between gap-3">
        <div>
          <h3 :id="`${idPrefix}-title`" class="text-base font-semibold text-[var(--ph-text)]">
            {{ titleText }}
          </h3>
          <p class="mt-0.5 font-mono text-xs text-[var(--ph-text-muted)]">
            目标事件：{{ eventId }}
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

      <p
        v-if="eventTitle"
        class="mt-3 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3 py-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
      >
        {{ eventTitle }}
      </p>

      <div
        role="alert"
        class="mt-3 rounded-xl border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs leading-relaxed text-[var(--ph-danger)]"
      >
        <strong>高风险不可逆操作：</strong>执行后该事件、关联原文及向量检索索引将永久标记为
        <code class="font-mono font-semibold">blocked</code>
        并立即从公开广场下线，系统不提供撤销或恢复入口。
      </div>

      <form class="mt-4 space-y-3.5" @submit.prevent="confirmBlockEvent">
        <div>
          <label
            :for="`${idPrefix}-reason`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            下架原因 <span class="text-[var(--ph-danger)]">*</span>
          </label>
          <select
            :id="`${idPrefix}-reason`"
            v-model="selectedReason"
            :disabled="submitting"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
          >
            <option v-for="opt in ADMIN_BLOCK_REASON_OPTIONS" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </option>
          </select>
        </div>

        <div>
          <div class="flex items-center justify-between gap-2">
            <label
              :for="`${idPrefix}-note`"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              补充备注
              <span class="font-normal text-[var(--ph-text-muted)]">（选填，勿填写原文标题）</span>
            </label>
            <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
              {{ noteInput.length }} / 200
            </span>
          </div>
          <textarea
            :id="`${idPrefix}-note`"
            v-model="noteInput"
            rows="2"
            maxlength="200"
            :disabled="submitting"
            :placeholder="notePlaceholder"
            class="mt-1.5 w-full resize-none rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <p
          v-if="modalError"
          role="alert"
          class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
        >
          {{ modalError }}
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
            class="rounded-xl bg-[var(--ph-danger)] px-4 py-2 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-55"
          >
            {{ submitting ? '正在执行下架...' : '确认不可逆下架' }}
          </button>
        </div>
      </form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import CopyButton from '@/components/common/CopyButton.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PasswordInput from '@/components/common/PasswordInput.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import { createReportShare, fetchReportShares, revokeReportShare } from '@/services/reports';
import type { CreateReportShareResponse, ReportShareItem } from '@/types/reports';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  open: boolean;
  reportId: string;
  reportTitle: string;
}>();

const emit = defineEmits<{
  close: [];
  changed: [];
}>();

const EXPIRY_OPTIONS: Array<{ label: string; value: 1 | 7 | 30 | null }> = [
  { label: '1 天', value: 1 },
  { label: '7 天', value: 7 },
  { label: '30 天', value: 30 },
  { label: '永久有效', value: null },
];

const shares = ref<ReportShareItem[]>([]);
const loading = ref(false);
const loadError = ref<string | null>(null);

const expiresInDays = ref<1 | 7 | 30 | null>(7);
const passcode = ref('');
const creating = ref(false);
const revokingId = ref<string | null>(null);
const actionError = ref<string | null>(null);
const createdShare = ref<CreateReportShareResponse | null>(null);

const fullShareUrl = computed(() => {
  if (!createdShare.value) return '';
  const origin = typeof window !== 'undefined' ? window.location.origin : '';
  return `${origin}${createdShare.value.share_path}`;
});

async function loadShares(): Promise<void> {
  if (!props.reportId) return;
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchReportShares(props.reportId);
    shares.value = res.items;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载分享记录失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

watch(
  () => [props.open, props.reportId] as const,
  ([isOpen]) => {
    if (isOpen) {
      expiresInDays.value = 7;
      passcode.value = '';
      actionError.value = null;
      createdShare.value = null;
      void loadShares();
    }
  },
  { immediate: true },
);

async function handleCreateShare(): Promise<void> {
  if (creating.value || !props.reportId) return;
  creating.value = true;
  actionError.value = null;
  try {
    const trimmedPasscode = passcode.value.trim();
    const res = await createReportShare(props.reportId, {
      expires_in_days: expiresInDays.value,
      passcode: trimmedPasscode || null,
    });
    createdShare.value = res;
    passcode.value = '';
    shares.value = [res.item, ...shares.value.filter((s) => s.share_id !== res.item.share_id)];
    emit('changed');
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '创建分享链接失败，请稍后重试');
  } finally {
    creating.value = false;
  }
}

async function handleRevoke(shareId: string): Promise<void> {
  if (revokingId.value || !props.reportId) return;
  revokingId.value = shareId;
  actionError.value = null;
  try {
    const updated = await revokeReportShare(props.reportId, shareId);
    shares.value = shares.value.map((item) => (item.share_id === shareId ? updated : item));
    if (createdShare.value?.item.share_id === shareId) {
      createdShare.value = null;
    }
    emit('changed');
  } catch (err) {
    actionError.value = formatApiErrorMessage(err, '撤销分享链接失败，请稍后重试');
  } finally {
    revokingId.value = null;
  }
}

function handleClose(): void {
  if (creating.value) return;
  emit('close');
}
</script>

<template>
  <PhDialog
    :open="open"
    mode="modal"
    labelled-by="report-share-title"
    :disabled-close="creating"
    panel-class="ph-card ph-scroll flex max-h-[88dvh] w-full max-w-xl flex-col overflow-y-auto rounded-2xl p-6 shadow-xl"
    @close="handleClose"
  >
    <div class="flex items-start justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
      <div class="min-w-0">
        <h2 id="report-share-title" class="text-base font-semibold text-[var(--ph-text)]">
          外部分享链接
        </h2>
        <p class="mt-0.5 truncate text-xs text-[var(--ph-text-muted)]">
          {{ reportTitle }}
        </p>
      </div>
      <button
        type="button"
        :disabled="creating"
        class="shrink-0 rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
        @click="handleClose"
      >
        关闭
      </button>
    </div>

    <div class="mt-4 space-y-5">
      <FeedbackBanner
        v-if="actionError"
        type="error"
        :text="actionError"
        @dismiss="actionError = null"
      />

      <!-- Create Form -->
      <form
        class="space-y-4 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4"
        @submit.prevent="handleCreateShare"
      >
        <div class="space-y-2">
          <span class="block text-xs font-semibold text-[var(--ph-text)]">有效期</span>
          <div class="flex flex-wrap gap-2" role="group" aria-label="分享链接有效期">
            <button
              v-for="opt in EXPIRY_OPTIONS"
              :key="String(opt.value)"
              type="button"
              :aria-pressed="expiresInDays === opt.value"
              :class="[
                'rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors',
                expiresInDays === opt.value
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="expiresInDays = opt.value"
            >
              {{ opt.label }}
            </button>
          </div>
        </div>

        <div>
          <label for="share-passcode-input" class="block text-xs font-semibold text-[var(--ph-text)]">
            访问口令（可选）
          </label>
          <PasswordInput
            id="share-passcode-input"
            v-model="passcode"
            autocomplete="new-password"
            :maxlength="32"
            placeholder="留空则持有链接即可免登录查看"
            toggle-label="访问口令"
          />
        </div>

        <div class="flex justify-end">
          <button
            type="submit"
            data-testid="create-share-btn"
            :disabled="creating"
            class="ph-btn ph-btn-primary"
          >
            {{ creating ? '生成中…' : '生成分享链接' }}
          </button>
        </div>
      </form>

      <!-- One-time Created URL Display -->
      <div
        v-if="createdShare"
        data-testid="created-share-banner"
        class="space-y-2.5 rounded-xl border border-[var(--ph-success)]/35 bg-[var(--ph-success-soft)] p-4"
      >
        <p class="text-xs font-semibold text-[var(--ph-success)]">
          分享链接已生成，请立即复制保存（完整链接仅展示一次）
        </p>
        <div class="flex flex-wrap items-center gap-2">
          <input
            type="text"
            readonly
            :value="fullShareUrl"
            aria-label="新生成的分享链接"
            data-testid="created-share-url-input"
            class="ph-input min-w-0 flex-1 rounded-lg bg-[var(--ph-surface)] px-3 py-1.5 font-mono text-xs"
          />
          <CopyButton :text="fullShareUrl" label="复制链接" copied-label="已复制" variant="primary" />
        </div>
      </div>

      <!-- Existing Shares List -->
      <section class="space-y-2.5">
        <div class="flex items-center justify-between">
          <h3 class="text-xs font-semibold text-[var(--ph-text)]">已创建链接</h3>
          <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
            共 {{ shares.length }} 条
          </span>
        </div>

        <div v-if="loading" class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />

        <FeedbackBanner
          v-else-if="loadError"
          type="error"
          :text="loadError"
          :dismissible="false"
        />

        <p
          v-else-if="shares.length === 0"
          class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-4 text-center text-xs text-[var(--ph-text-muted)]"
        >
          暂无外部分享记录
        </p>

        <ul v-else class="divide-y divide-[var(--ph-border)] rounded-xl border border-[var(--ph-border)]">
          <li
            v-for="item in shares"
            :key="item.share_id"
            :data-testid="`share-row-${item.share_id}`"
            class="flex flex-wrap items-center justify-between gap-3 px-4 py-3 text-xs"
          >
            <div class="min-w-0 space-y-1">
              <div class="flex flex-wrap items-center gap-2">
                <code class="font-mono text-xs font-semibold text-[var(--ph-text)]">
                  {{ item.token_prefix }}…
                </code>
                <span
                  :class="[
                    'rounded-md px-1.5 py-0.5 text-[11px] font-medium',
                    item.status === 'active'
                      ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                      : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
                  ]"
                >
                  {{ item.status === 'active' ? '生效中' : '已撤销' }}
                </span>
                <span
                  v-if="item.passcode_required"
                  class="rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
                >
                  口令保护
                </span>
              </div>
              <p class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                访问 {{ item.view_count }} 次 ·
                {{ item.expires_at ? `过期于 ${formatDateTime(item.expires_at)}` : '永久有效' }}
              </p>
            </div>

            <button
              v-if="item.status === 'active'"
              type="button"
              :data-testid="`revoke-share-${item.share_id}`"
              :disabled="revokingId === item.share_id"
              class="rounded-lg border border-[var(--ph-danger)]/35 px-2.5 py-1 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:bg-[var(--ph-danger-soft)] disabled:opacity-50"
              @click="handleRevoke(item.share_id)"
            >
              {{ revokingId === item.share_id ? '撤销中…' : '撤销' }}
            </button>
          </li>
        </ul>
      </section>
    </div>
  </PhDialog>
</template>

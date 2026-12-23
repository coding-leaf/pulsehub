<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PasswordInput from '@/components/common/PasswordInput.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import ReportBody from '@/components/reports/ReportBody.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { fetchPublicShare, unlockPublicShare } from '@/services/reports';
import {
  resolveReportTemplateLabel,
  type PublicShareResponse,
} from '@/types/reports';
import { formatDateTime } from '@/utils/format';

const route = useRoute();

const token = computed(() => {
  const raw = route.params.token;
  return typeof raw === 'string' ? raw.trim() : '';
});

const loading = ref(true);
const loadError = ref<string | null>(null);
const notFound = ref(false);
const shareData = ref<PublicShareResponse | null>(null);

const passcode = ref('');
const unlocking = ref(false);
const unlockError = ref<string | null>(null);

async function loadShare(): Promise<void> {
  if (!token.value) {
    loading.value = false;
    notFound.value = true;
    shareData.value = null;
    return;
  }
  loading.value = true;
  loadError.value = null;
  notFound.value = false;
  unlockError.value = null;
  passcode.value = '';
  try {
    shareData.value = await fetchPublicShare(token.value);
  } catch (err) {
    shareData.value = null;
    if (err instanceof ApiError && err.isNotFound) {
      notFound.value = true;
    } else {
      loadError.value = formatApiErrorMessage(err, '加载分享研报失败，请稍后重试', {
        rateLimited: '访问过于频繁，请稍后再试',
      });
    }
  } finally {
    loading.value = false;
  }
}

async function handleUnlock(): Promise<void> {
  const trimmed = passcode.value.trim();
  if (!trimmed || unlocking.value || !token.value) return;
  unlocking.value = true;
  unlockError.value = null;
  try {
    shareData.value = await unlockPublicShare(token.value, trimmed);
    passcode.value = '';
  } catch (err) {
    if (err instanceof ApiError && err.isNotFound) {
      shareData.value = null;
      notFound.value = true;
    } else if (err instanceof ApiError && (err.status === 400 || err.code === 40001)) {
      unlockError.value = formatApiErrorMessage(err, '访问口令不正确，请重新输入');
    } else {
      unlockError.value = formatApiErrorMessage(err, '验证口令失败，请稍后重试', {
        rateLimited: '尝试次数过多，请稍后再试',
      });
    }
  } finally {
    unlocking.value = false;
  }
}

function handlePrint(): void {
  if (typeof window !== 'undefined' && typeof window.print === 'function') {
    window.print();
  }
}

watch(
  token,
  () => {
    void loadShare();
  },
  { immediate: true },
);
</script>

<template>
  <div class="mx-auto flex min-h-dvh w-full max-w-[960px] flex-col px-4 py-8 sm:px-8 sm:py-10 print:max-w-none print:p-0">
    <!-- Minimal Public Header -->
    <header class="ph-no-print mb-6 flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
      <RouterLink
        to="/"
        class="inline-flex items-center gap-2 text-sm font-semibold text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
      >
        <span
          class="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]"
        >
          <svg
            class="h-3.5 w-3.5"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2.2"
            aria-hidden="true"
          >
            <circle cx="12" cy="12" r="3" />
            <path
              d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"
            />
          </svg>
        </span>
        <span>PulseHub 脉络智汇</span>
      </RouterLink>

      <button
        v-if="shareData && !shareData.locked && shareData.report"
        type="button"
        data-testid="public-share-print-btn"
        class="ph-btn ph-btn-secondary"
        @click="handlePrint"
      >
        打印 / 保存 PDF
      </button>
    </header>

    <main class="flex-1">
      <!-- Loading -->
      <div v-if="loading" class="ph-card h-72 animate-pulse rounded-2xl p-6" aria-busy="true" />

      <!-- 404 Expired / Revoked / All Blocked -->
      <PhStateCard
        v-else-if="notFound"
        data-testid="public-share-not-found"
        variant="blocked"
        code="404"
        title="该分享链接已失效或无法访问"
        description="链接可能已过期、被发布者撤销，或所引用报道已下架。"
      >
        <template #actions>
          <RouterLink to="/" class="ph-btn ph-btn-secondary">
            返回热点广场
          </RouterLink>
        </template>
      </PhStateCard>

      <!-- Transient Error -->
      <PhStateCard
        v-else-if="loadError"
        variant="error"
        :title="loadError"
      >
        <template #actions>
          <button type="button" class="ph-btn ph-btn-secondary" @click="loadShare">
            重试
          </button>
        </template>
      </PhStateCard>

      <!-- Locked Passcode Card -->
      <div
        v-else-if="shareData && shareData.locked"
        data-testid="public-share-lock-card"
        class="mx-auto mt-10 max-w-[440px] rounded-2xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-7 shadow-xs"
      >
        <h1 class="text-lg font-semibold text-[var(--ph-text)]">此研报受访问口令保护</h1>
        <p class="mt-1.5 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          请输入发布者提供的访问口令以查看只读报告内容。
        </p>

        <p
          v-if="shareData.expires_at"
          class="ph-tabular mt-2 text-[11px] text-[var(--ph-text-muted)]"
        >
          有效期至 {{ formatDateTime(shareData.expires_at) }}
        </p>

        <form class="mt-5 space-y-4" @submit.prevent="handleUnlock">
          <FeedbackBanner
            v-if="unlockError"
            data-testid="public-share-unlock-error"
            type="error"
            :text="unlockError"
            :dismissible="false"
          />

          <div>
            <label for="public-share-passcode" class="block text-xs font-medium text-[var(--ph-text)]">
              访问口令
            </label>
            <PasswordInput
              id="public-share-passcode"
              v-model="passcode"
              autocomplete="current-password"
              required
              placeholder="输入访问口令"
              toggle-label="访问口令"
            />
          </div>

          <button
            type="submit"
            data-testid="public-share-unlock-btn"
            :disabled="unlocking || !passcode.trim()"
            class="ph-btn ph-btn-primary w-full py-2.5 text-xs font-semibold"
          >
            {{ unlocking ? '验证中…' : '验证并查看研报' }}
          </button>
        </form>
      </div>

      <!-- Unlocked Read-Only Report -->
      <article
        v-else-if="shareData && shareData.report"
        data-testid="public-share-report"
        class="ph-card ph-print-surface space-y-6 rounded-2xl p-6 sm:p-8"
      >
        <FeedbackBanner
          v-if="shareData.report.redacted_event_count > 0"
          data-testid="public-share-redacted-banner"
          type="warning"
          :dismissible="false"
          :text="
            shareData.report.redacted_notice ||
            `部分关联报道已调整或下架（共 ${shareData.report.redacted_event_count} 起），对应引用与表述已按合规要求自动脱敏。`
          "
        />

        <header class="space-y-3 border-b border-[var(--ph-border)] pb-5">
          <div class="flex flex-wrap items-center gap-2 text-[11px]">
            <span
              class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 font-semibold text-[var(--ph-accent)]"
            >
              {{
                resolveReportTemplateLabel(
                  shareData.report.template_type,
                  shareData.report.template_name,
                )
              }}
            </span>
            <span
              class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-medium text-[var(--ph-text-secondary)]"
            >
              只读分享
            </span>
            <span
              v-if="typeof shareData.view_count === 'number'"
              class="ph-tabular text-[var(--ph-text-muted)]"
            >
              已浏览 {{ shareData.view_count }} 次
            </span>
            <time
              v-if="shareData.expires_at"
              class="ph-tabular ml-auto font-mono text-[var(--ph-text-muted)]"
            >
              有效至 {{ formatDateTime(shareData.expires_at) }}
            </time>
          </div>

          <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
            {{ shareData.report.title }}
          </h1>
        </header>

        <ReportBody
          :report-id="shareData.report.report_id"
          :executive-summary="shareData.report.executive_summary"
          :sections="shareData.report.sections"
          :key-takeaways="shareData.report.key_takeaways"
          :citations="shareData.report.citations"
          id-prefix="public-share-cite"
        />
      </article>
    </main>

    <footer class="mt-8 border-t border-[var(--ph-border)] pt-4 text-center text-[11px] text-[var(--ph-text-muted)]">
      由 PulseHub 脉络智汇生成 · 基于公开报道整理并保留原始出处，仅供参考，不构成投资建议。
    </footer>
  </div>
</template>

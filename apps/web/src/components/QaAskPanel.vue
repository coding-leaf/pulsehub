<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { askInCorpusQa } from '@/services/qa';
import { useAuthStore } from '@/stores/auth';
import type { QaAskPayload, QaScopeType } from '@/types/qa';
import { formatDateTime } from '@/utils/format';

let panelCounter = 0;

const props = withDefaults(
  defineProps<{
    scopeType: QaScopeType;
    scopeId?: string | null;
    title?: string;
    placeholder?: string;
    starterQuestions?: string[];
    compact?: boolean;
  }>(),
  {
    scopeId: null,
    title: '库内有据 AI 追问',
    placeholder: '围绕已审核信源提问，每条结论均附原文溯源…',
    starterQuestions: () => [],
    compact: false,
  },
);

const route = useRoute();
const authStore = useAuthStore();

const instanceId = ++panelCounter;
const citeIdPrefix = `qa-cite-${instanceId}`;
const inputId = `qa-input-${instanceId}`;

const questionInput = ref('');
const loading = ref(false);
const validationError = ref<string | null>(null);
const requestError = ref<{ text: string; needsLogin?: boolean } | null>(null);
const result = ref<QaAskPayload | null>(null);
const activeCiteId = ref<string | null>(null);
const citationsOpen = ref(true);

let highlightTimer: number | null = null;

const loginRedirectLocation = computed(() => ({
  path: '/login',
  query: { redirect: route.fullPath },
}));

const scopeBadgeLabel = computed(() => {
  switch (props.scopeType) {
    case 'event':
      return '当前事件语料';
    case 'radar':
      return '当前雷达命中语料';
    case 'channel':
      return '当前频道已审校语料';
    default:
      return '全站已审校语料';
  }
});

const validCiteIds = computed(() => {
  const set = new Set<string>();
  for (const cite of result.value?.citations ?? []) {
    set.add(cite.cite_id);
  }
  return set;
});

function clearHighlightTimer(): void {
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
    highlightTimer = null;
  }
}

async function handleSelectCite(citeId: string): Promise<void> {
  activeCiteId.value = citeId;
  citationsOpen.value = true;
  await nextTick();
  const targetEl = document.getElementById(`${citeIdPrefix}-${citeId}`);
  if (targetEl) {
    const prefersReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    targetEl.scrollIntoView({
      behavior: prefersReduced ? 'auto' : 'smooth',
      block: 'nearest',
    });
  }
  clearHighlightTimer();
  highlightTimer = window.setTimeout(() => {
    if (activeCiteId.value === citeId) {
      activeCiteId.value = null;
    }
  }, 5500);
}

async function submitQuestion(rawQuestion?: string): Promise<void> {
  if (loading.value) return;
  const candidate = (rawQuestion ?? questionInput.value).trim();
  if (rawQuestion !== undefined) {
    questionInput.value = rawQuestion;
  }

  validationError.value = null;
  requestError.value = null;

  if (!authStore.isAuthenticated) {
    requestError.value = {
      text: '请先登录后再使用库内有据 AI 追问功能。',
      needsLogin: true,
    };
    return;
  }

  if (candidate.length < 2) {
    validationError.value = '请输入至少 2 个字的问题。';
    return;
  }
  if (candidate.length > 300) {
    validationError.value = '问题长度请控制在 300 字以内。';
    return;
  }

  loading.value = true;
  activeCiteId.value = null;
  clearHighlightTimer();

  try {
    const payload = await askInCorpusQa({
      question: candidate,
      scope_type: props.scopeType,
      scope_id: props.scopeId ?? null,
    });
    result.value = payload;
    citationsOpen.value = payload.citations.length > 0;
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    if (err instanceof ApiError) {
      if (err.isUnauthorized) {
        requestError.value = {
          text: '登录状态已失效，请重新登录后继续追问。',
          needsLogin: true,
        };
      } else if (err.isQuotaExceeded) {
        requestError.value = {
          text: '今日 AI 追问配额已达上限，请明日再试。',
        };
      } else if (err.isRateLimited) {
        requestError.value = {
          text: '提问过于频繁，请稍后再试。',
        };
      } else if (err.isAiBudgetOrUnavailable) {
        requestError.value = {
          text: 'AI 公共服务预算已达上限或当前忙碌，请稍后再试。',
        };
      } else if (err.isTimeout) {
        requestError.value = {
          text: 'AI 分析耗时较长，请尝试精简问题或稍后重试。',
        };
      } else if (err.isNotFound) {
        requestError.value = {
          text: '当前追问对象尚未通过安全审核或暂不可用。',
        };
      } else {
        requestError.value = {
          text: formatApiErrorMessage(err, 'AI 追问请求失败，请稍后重试。'),
        };
      }
    } else {
      requestError.value = {
        text: err instanceof Error && err.message ? err.message : 'AI 追问请求失败，请稍后重试。',
      };
    }
  } finally {
    loading.value = false;
  }
}

watch(
  () => [props.scopeType, props.scopeId] as const,
  () => {
    result.value = null;
    validationError.value = null;
    requestError.value = null;
    activeCiteId.value = null;
    clearHighlightTimer();
  },
);

onUnmounted(() => {
  clearHighlightTimer();
});
</script>

<template>
  <section
    :class="[
      'ph-card min-w-0 rounded-2xl text-left',
      compact ? 'p-4 sm:p-5' : 'p-5 sm:p-6',
    ]"
    :aria-label="title"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="min-w-0">
        <h2 class="text-sm font-semibold text-[var(--ph-text)]">
          {{ title }}
        </h2>
        <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
          仅检索站内已过审信源 · 每条结论附带原文出处核验
        </p>
      </div>
      <span class="shrink-0 rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]">
        {{ scopeBadgeLabel }}
      </span>
    </div>

    <!-- Unauthenticated Inline Prompt -->
    <div
      v-if="!authStore.isAuthenticated"
      class="mt-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-4 py-3"
    >
      <p class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        登录后即可围绕站内已审核信源发起有据 AI 追问并查看溯源引文。
      </p>
      <RouterLink
        :to="loginRedirectLocation"
        class="inline-flex shrink-0 items-center gap-1 rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        <span>登录后追问</span>
        <span aria-hidden="true">→</span>
      </RouterLink>
    </div>

    <!-- Question Input Form -->
    <form class="mt-4 space-y-3" @submit.prevent="submitQuestion()">
      <div class="flex min-w-0 flex-col gap-2 sm:flex-row sm:items-center">
        <label :for="inputId" class="sr-only">{{ title }}</label>
        <input
          :id="inputId"
          v-model="questionInput"
          type="text"
          maxlength="300"
          :disabled="loading"
          :placeholder="placeholder"
          class="min-w-0 flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none disabled:opacity-60"
        />
        <button
          type="submit"
          :disabled="loading"
          class="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#0f1414]"
        >
          <span>{{ loading ? '整理回答中…' : '发起追问' }}</span>
        </button>
      </div>

      <!-- Starter Question Chips -->
      <div v-if="starterQuestions.length > 0" class="flex flex-wrap items-center gap-1.5">
        <span class="text-[11px] text-[var(--ph-text-muted)]">推荐问题：</span>
        <button
          v-for="sq in starterQuestions"
          :key="sq"
          type="button"
          :disabled="loading"
          class="rounded-full border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-left text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:bg-[var(--ph-accent-soft)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="submitQuestion(sq)"
        >
          {{ sq }}
        </button>
      </div>
    </form>

    <!-- Validation Error -->
    <p v-if="validationError" role="alert" class="mt-3 text-xs text-[var(--ph-danger)]">
      {{ validationError }}
    </p>

    <!-- Request Error -->
    <div
      v-if="requestError"
      role="alert"
      class="mt-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
    >
      <span>{{ requestError.text }}</span>
      <RouterLink
        v-if="requestError.needsLogin"
        :to="loginRedirectLocation"
        class="shrink-0 rounded-lg bg-[var(--ph-accent)] px-3 py-1 font-semibold text-white hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        前往登录
      </RouterLink>
    </div>

    <!-- Calm Inline Loading State -->
    <div
      v-if="loading"
      aria-live="polite"
      class="mt-4 space-y-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/60 p-4"
    >
      <div class="flex items-center gap-2.5 text-xs font-medium text-[var(--ph-text-secondary)]">
        <span class="h-2 w-2 animate-pulse rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
        <span>正在检索站内已审核信源并整理溯源回答…</span>
      </div>
      <div class="animate-pulse space-y-2">
        <div class="h-3.5 w-full rounded bg-[var(--ph-border)]" />
        <div class="h-3.5 w-5/6 rounded bg-[var(--ph-border)]" />
        <div class="h-3.5 w-2/3 rounded bg-[var(--ph-border)]" />
      </div>
    </div>

    <!-- Result Panel -->
    <div v-else-if="result" class="mt-5 space-y-4 border-t border-[var(--ph-border)] pt-4">
      <div class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
        <span class="font-medium text-[var(--ph-text-secondary)]">
          问题：{{ result.question }}
        </span>
        <time :datetime="result.created_at" class="ph-tabular font-mono">
          {{ formatDateTime(result.created_at) }}
        </time>
      </div>

      <!-- Refused Banner -->
      <div
        v-if="result.safety_status === 'refused'"
        role="status"
        class="rounded-xl border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] px-4 py-3 text-xs leading-relaxed text-[var(--ph-warning)]"
      >
        当前问题超出客观信息检索范围或触及内容合规限制，系统已按安全策略拒绝生成回答。
      </div>

      <!-- Insufficient Evidence Banner -->
      <template v-else-if="result.insufficient_evidence">
        <div
          role="status"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] px-4 py-3 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
        >
          <p class="font-semibold text-[var(--ph-text)]">站内已审核语料依据不足</p>
          <p class="mt-1">
            {{ result.answer || '当前已收录并通过安全门控的报道中暂无足够证据直接回答该问题，请尝试调整关键词或扩大检索范围。' }}
          </p>
        </div>
      </template>

      <!-- Passed Objective Answer -->
      <template v-else>
        <p class="whitespace-pre-line text-sm leading-[1.78] text-[var(--ph-text)]">
          {{ result.answer }}
        </p>

        <!-- Key Points with Interactive CiteChip -->
        <ul v-if="result.key_points.length > 0" class="space-y-2 rounded-xl bg-[var(--ph-surface-subtle)]/55 p-3.5">
          <li
            v-for="(kp, idx) in result.key_points"
            :key="`${idx}-${kp.cite_id ?? 'none'}`"
            class="flex items-start gap-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
          >
            <span class="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
            <span class="min-w-0 flex-1 text-[var(--ph-text)]">
              {{ kp.text }}
            </span>
            <CiteChip
              v-if="kp.cite_id && validCiteIds.has(kp.cite_id)"
              :cite-id="kp.cite_id"
              :active="activeCiteId === kp.cite_id"
              @select="handleSelectCite"
            />
          </li>
        </ul>
      </template>

      <!-- Collapsible Citations List -->
      <div v-if="result.citations.length > 0" class="border-t border-[var(--ph-border)] pt-3">
        <button
          type="button"
          :aria-expanded="citationsOpen"
          class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)] hover:underline"
          @click="citationsOpen = !citationsOpen"
        >
          <span>{{ citationsOpen ? '收起原文溯源' : '展开原文溯源' }}</span>
          <span class="ph-tabular font-mono">({{ result.citations.length }})</span>
        </button>

        <div v-show="citationsOpen" class="mt-3">
          <CitationSourceList
            :citations="result.citations"
            :active-cite-id="activeCiteId"
            :id-prefix="citeIdPrefix"
          />
        </div>
      </div>
    </div>
  </section>
</template>

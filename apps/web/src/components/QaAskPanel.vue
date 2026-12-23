<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import CitedText from '@/components/event/CitedText.vue';
import SourceChipStrip from '@/components/event/SourceChipStrip.vue';
import { useCitationHighlight } from '@/composables/useCitationHighlight';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { askInCorpusQa, fetchQaHistory } from '@/services/qa';
import { useAuthStore } from '@/stores/auth';
import type { QaAskPayload, QaScopeType, QaTurn } from '@/types/qa';
import { buildCitationIndex, extractCitedIds, lookupCitation } from '@/utils/citations';
import { formatDateTime, formatRelativeTime } from '@/utils/format';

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
    title: 'AI 问答',
    placeholder: '针对相关报道提问，每条结论均附原文出处…',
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
const sessionTurns = ref<QaTurn[]>([]);
const historyItems = ref<QaAskPayload[]>([]);
const historyLoading = ref(false);
const citationsOpen = ref(true);

const {
  activeCiteId,
  selectCite: handleSelectCite,
  clearHighlight: clearCiteHighlight,
} = useCitationHighlight({
  idPrefix: citeIdPrefix,
  onBeforeScroll: () => {
    citationsOpen.value = true;
  },
});

let historyRequestSeq = 0;

const loginRedirectLocation = computed(() => ({
  path: '/login',
  query: { redirect: route.fullPath },
}));

const currentEventId = computed(() => (props.scopeType === 'event' ? props.scopeId : null));

const scopeBadgeLabel = computed(() => {
  switch (props.scopeType) {
    case 'event':
      return '当前事件';
    case 'radar':
      return '当前雷达';
    case 'channel':
      return '当前频道';
    case 'library':
      return props.scopeId && props.scopeId !== 'all'
        ? `范围：文件夹「${props.scopeId}」`
        : '范围：全部收藏';
    default:
      return '全站资讯';
  }
});

const citationIndex = computed(() => buildCitationIndex(result.value?.citations));

function resolveKeyPointCite(kpText: string, citeId?: string | null) {
  const entry = lookupCitation(citationIndex.value, citeId);
  if (!entry) return null;
  if (extractCitedIds(kpText).has(entry.item.cite_id.toUpperCase())) {
    return null;
  }
  return entry;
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
      text: '请先登录后使用 AI 问答功能。',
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
  clearCiteHighlight();

  try {
    const payload = await askInCorpusQa({
      question: candidate,
      scope_type: props.scopeType,
      scope_id: props.scopeId ?? null,
      history: sessionTurns.value.slice(-5),
    });
    result.value = payload;
    if (payload.safety_status !== 'refused') {
      sessionTurns.value = [
        ...sessionTurns.value,
        { question: payload.question, answer: payload.answer },
      ].slice(-5);
    }
    citationsOpen.value = payload.citations.length > 0;
    historyItems.value = [
      payload,
      ...historyItems.value.filter((item) => item.qa_id !== payload.qa_id),
    ].slice(0, 10);
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    requestError.value = {
      text: formatApiErrorMessage(err, 'AI 问答请求失败，请稍后重试。', {
        unauthorized: '登录状态已失效，请重新登录后继续提问。',
        quotaExceeded: '今日 AI 问答次数已用完，请明天再试。',
        rateLimited: '提问过于频繁，请稍后再试。',
        unavailable: '当前提问人数较多，服务暂时繁忙，请稍后再试。',
        timeout: 'AI 分析耗时较长，请尝试精简问题或稍后重试。',
        notFound: '该内容暂不可用，请换个话题试试。',
      }),
      needsLogin: err instanceof ApiError && err.isUnauthorized,
    };
  } finally {
    loading.value = false;
  }
}

async function loadHistory(): Promise<void> {
  if (!authStore.isAuthenticated) {
    historyItems.value = [];
    historyLoading.value = false;
    return;
  }
  const reqId = ++historyRequestSeq;
  historyLoading.value = true;
  try {
    const payload = await fetchQaHistory({
      scope_type: props.scopeType,
      scope_id: props.scopeId ?? null,
      limit: 10,
    });
    if (reqId !== historyRequestSeq) return;
    historyItems.value = (payload.items ?? []).slice(0, 10);
  } catch {
    if (reqId !== historyRequestSeq) return;
    historyItems.value = [];
  } finally {
    if (reqId === historyRequestSeq) {
      historyLoading.value = false;
    }
  }
}

function selectHistoryItem(item: QaAskPayload): void {
  validationError.value = null;
  requestError.value = null;
  activeCiteId.value = null;
  clearCiteHighlight();
  result.value = item;
  citationsOpen.value = item.citations.length > 0;
}

function resetConversation(): void {
  sessionTurns.value = [];
  result.value = null;
  questionInput.value = '';
  validationError.value = null;
  requestError.value = null;
  clearCiteHighlight();
}

watch(
  () => [props.scopeType, props.scopeId] as const,
  () => {
    sessionTurns.value = [];
    result.value = null;
    validationError.value = null;
    requestError.value = null;
    activeCiteId.value = null;
    clearCiteHighlight();
  },
);

watch(
  () => [authStore.isAuthenticated, props.scopeType, props.scopeId] as const,
  ([authenticated]) => {
    if (authenticated) {
      void loadHistory();
    } else {
      historyRequestSeq++;
      historyItems.value = [];
      historyLoading.value = false;
    }
  },
  { immediate: true },
);
</script>

<template>
  <section
    :class="['ph-card min-w-0 rounded-2xl text-left', compact ? 'p-4 sm:p-5' : 'p-5 sm:p-6']"
    :aria-label="title"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="min-w-0">
        <h2 class="text-sm font-semibold text-[var(--ph-text)]">
          {{ title }}
        </h2>
        <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
          基于站内收录报道回答 · 每条结论可直达原文
        </p>
      </div>
      <div class="flex items-center gap-2">
        <button
          v-if="sessionTurns.length > 0"
          type="button"
          data-testid="qa-new-conversation-btn"
          class="rounded-md border border-[var(--ph-border)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          @click="resetConversation"
        >
          新对话
        </button>
        <span
          class="shrink-0 rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
        >
          {{ scopeBadgeLabel }}
        </span>
      </div>
    </div>

    <!-- Unauthenticated Inline Prompt -->
    <div
      v-if="!authStore.isAuthenticated"
      class="mt-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-4 py-3"
    >
      <p class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        登录后即可针对相关报道随时提问，并直接查看原文出处。
      </p>
      <RouterLink
        :to="loginRedirectLocation"
        class="inline-flex shrink-0 items-center gap-1 rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
      >
        <span>登录后提问</span>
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
          class="ph-input min-w-0 flex-1 rounded-xl px-3.5 py-2.5 text-sm placeholder:text-[var(--ph-text-muted)] disabled:opacity-60"
        />
        <button
          type="submit"
          :disabled="loading"
          class="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2.5 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60"
        >
          <span>{{ loading ? '整理回答中…' : '提问' }}</span>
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

    <!-- Active Multi-Turn Thread Preview -->
    <div
      v-if="sessionTurns.length > 1"
      data-testid="qa-conversation-thread"
      class="mt-3.5 space-y-2 border-t border-[var(--ph-border)] pt-3"
    >
      <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">
        当前对话上下文（{{ sessionTurns.length }} 轮）
      </p>
      <div
        v-for="(turn, idx) in sessionTurns.slice(0, -1)"
        :key="`turn-${idx}`"
        class="space-y-1 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3 py-2 text-xs"
      >
        <p class="font-medium text-[var(--ph-text)]">问：{{ turn.question }}</p>
        <p class="line-clamp-2 text-[var(--ph-text-secondary)]">答：{{ turn.answer }}</p>
      </div>
    </div>

    <!-- Recent Q&A History Strip -->
    <div
      v-if="authStore.isAuthenticated && (historyLoading || historyItems.length > 0)"
      class="mt-3.5 border-t border-[var(--ph-border)] pt-3"
    >
      <div class="flex items-center justify-between gap-2">
        <span class="text-[11px] font-medium text-[var(--ph-text-muted)]">最近提问</span>
        <span v-if="historyLoading" class="text-[11px] text-[var(--ph-text-muted)]">加载中…</span>
      </div>
      <div v-if="historyItems.length > 0" class="mt-2 flex flex-wrap gap-1.5">
        <button
          v-for="item in historyItems"
          :key="item.qa_id"
          type="button"
          :title="item.question"
          :aria-pressed="result?.qa_id === item.qa_id"
          :class="[
            'inline-flex max-w-full items-center gap-1.5 rounded-lg border px-2.5 py-1 text-left text-[11px] transition-colors',
            result?.qa_id === item.qa_id
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-medium text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/70 text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
          ]"
          @click="selectHistoryItem(item)"
        >
          <span class="max-w-[220px] truncate">{{ item.question }}</span>
          <span class="shrink-0 text-[10px] text-[var(--ph-text-muted)]">
            {{ formatRelativeTime(item.created_at) }}
          </span>
        </button>
      </div>
    </div>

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
        class="shrink-0 rounded-lg bg-[var(--ph-accent)] px-3 py-1 font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)]"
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
        <span>正在检索相关报道并整理回答…</span>
      </div>
      <div class="animate-pulse space-y-2">
        <div class="h-3.5 w-full rounded bg-[var(--ph-border)]" />
        <div class="h-3.5 w-5/6 rounded bg-[var(--ph-border)]" />
        <div class="h-3.5 w-2/3 rounded bg-[var(--ph-border)]" />
      </div>
    </div>

    <!-- Result Panel -->
    <div v-else-if="result" class="mt-5 space-y-4 border-t border-[var(--ph-border)] pt-4">
      <div
        class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]"
      >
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
        当前问题超出资讯客观整理范围，暂不支持回答。
      </div>

      <!-- Insufficient Evidence Banner -->
      <template v-else-if="result.insufficient_evidence">
        <div
          role="status"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] px-4 py-3 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
        >
          <p class="font-semibold text-[var(--ph-text)]">暂未找到足够的相关报道</p>
          <div class="mt-1">
            <CitedText
              :text="
                result.answer ||
                '目前收录的报道中暂无足够信息回答这个问题，可以换个问法或切换至更大范围再试试。'
              "
              :citations="result.citations"
              :active-cite-id="activeCiteId"
              @select-cite="handleSelectCite"
            />
          </div>
        </div>
      </template>

      <!-- Passed Objective Answer -->
      <template v-else>
        <!-- Top Perplexity-Style Source Strip -->
        <SourceChipStrip
          v-if="result.citations.length > 0"
          :citations="result.citations"
          :active-cite-id="activeCiteId"
          :current-event-id="currentEventId"
          @select-cite="handleSelectCite"
        />

        <div class="text-sm text-[var(--ph-text)]">
          <CitedText
            :text="result.answer"
            :citations="result.citations"
            :active-cite-id="activeCiteId"
            @select-cite="handleSelectCite"
          />
        </div>

        <!-- Key Points with Interactive CiteChip -->
        <ul
          v-if="result.key_points.length > 0"
          class="space-y-2 rounded-xl bg-[var(--ph-surface-subtle)]/55 p-3.5"
        >
          <li
            v-for="(kp, idx) in result.key_points"
            :key="`${idx}-${kp.cite_id ?? 'none'}`"
            class="flex items-start gap-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
          >
            <span
              class="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
              aria-hidden="true"
            />
            <span class="min-w-0 flex-1 text-[var(--ph-text)]">
              <CitedText
                :text="kp.text"
                :citations="result.citations"
                :active-cite-id="activeCiteId"
                inline
                @select-cite="handleSelectCite"
              />
            </span>
            <CiteChip
              v-if="resolveKeyPointCite(kp.text, kp.cite_id)"
              :cite-id="resolveKeyPointCite(kp.text, kp.cite_id)!.item.cite_id"
              :display-number="resolveKeyPointCite(kp.text, kp.cite_id)!.index"
              :source-name="resolveKeyPointCite(kp.text, kp.cite_id)!.item.source_name"
              :source-title="resolveKeyPointCite(kp.text, kp.cite_id)!.item.title"
              :active="activeCiteId === resolveKeyPointCite(kp.text, kp.cite_id)!.item.cite_id"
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
          <span>{{ citationsOpen ? '收起参考来源' : '展开参考来源' }}</span>
          <span class="ph-tabular font-mono">({{ result.citations.length }})</span>
        </button>

        <div v-show="citationsOpen" class="mt-3">
          <CitationSourceList
            :citations="result.citations"
            :active-cite-id="activeCiteId"
            :id-prefix="citeIdPrefix"
            :current-event-id="currentEventId"
          />
        </div>
      </div>
    </div>
  </section>
</template>

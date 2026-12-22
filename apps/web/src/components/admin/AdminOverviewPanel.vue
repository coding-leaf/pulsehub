<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminSafetyStats, resetAdminAiBudgetCircuit } from '@/services/admin';
import type { AdminOverviewPayload, AdminSafetyStatsPayload } from '@/types/admin';

const props = defineProps<{
  overview: AdminOverviewPayload | null;
}>();

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
  switchTab: [tab: 'billing'];
  overviewUpdated: [patch: Partial<AdminOverviewPayload>];
}>();

const SAFETY_REASON_LABELS: Record<string, string> = {
  keyword_blocklist: '敏感词规则命中',
  keyword_hit: '敏感词规则命中',
  sensitive_topic: '高敏话题拦截',
  financial_advice: '证券投顾合规拦截',
  stock_recommendation: '个股推荐合规拦截',
  policy_restricted: '内容规范受限',
  llm_safety_block: '语义安全门控拦截',
  llm_blocked: '语义安全门控拦截',
  manual_block: '人工复核拦截',
  unknown: '其他合规原因',
};

const safetyStats = ref<AdminSafetyStatsPayload | null>(null);
const safetyLoading = ref(false);
const safetyError = ref<string | null>(null);
const resettingAiCircuit = ref(false);
const aiBudgetDay = ref<string | null>(null);

const aiBudgetUsed = computed(() => props.overview?.ai_budget_used_usd ?? null);
const aiBudgetLimit = computed(() => props.overview?.ai_budget_limit_usd ?? null);
const aiCircuitOpen = computed(() => Boolean(props.overview?.ai_circuit_open));
const aiEmergencyStop = computed(() => Boolean(props.overview?.ai_emergency_stop));
const aiTokensUsed = computed(() => props.overview?.ai_tokens_used_today ?? null);
const aiTokenLimit = computed(() => props.overview?.ai_token_limit_today ?? null);

const aiBudgetPercent = computed(() => {
  if (aiBudgetUsed.value === null || aiBudgetLimit.value === null || aiBudgetLimit.value <= 0) {
    return 0;
  }
  return Math.min(100, Math.round((aiBudgetUsed.value / aiBudgetLimit.value) * 100));
});

const aiTokenPercent = computed(() => {
  if (aiTokensUsed.value === null || aiTokenLimit.value === null || aiTokenLimit.value <= 0) {
    return 0;
  }
  return Math.min(100, Math.round((aiTokensUsed.value / aiTokenLimit.value) * 100));
});

const safetyReasonMax = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.reduce((max, item) => Math.max(max, item.count), 0);
});

const safetyReasonTotal = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.reduce((sum, item) => sum + item.count, 0);
});

const sortedSafetyReasons = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.slice().sort((a, b) => b.count - a.count);
});

function formatUsd(amount: number | null): string {
  if (amount === null) return '—';
  if (amount > 0 && amount < 0.01) return `$${amount.toFixed(4)}`;
  return `$${amount.toFixed(2)}`;
}

function formatTokens(amount: number | null): string {
  if (amount === null) return '—';
  return amount.toLocaleString('zh-CN');
}

function resolveSafetyReasonLabel(reason: string): string {
  return SAFETY_REASON_LABELS[reason] ?? reason;
}

async function loadSafetyStats(): Promise<void> {
  safetyLoading.value = true;
  safetyError.value = null;
  try {
    safetyStats.value = await fetchAdminSafetyStats(7);
  } catch (err) {
    safetyError.value = formatApiErrorMessage(err, '加载安全门控统计失败');
  } finally {
    safetyLoading.value = false;
  }
}

async function handleResetAiBudgetCircuit(): Promise<void> {
  if (resettingAiCircuit.value) return;
  resettingAiCircuit.value = true;
  try {
    const res = await resetAdminAiBudgetCircuit();
    aiBudgetDay.value = res.day;
    emit('overviewUpdated', {
      ai_circuit_open: res.circuit_open,
      ai_budget_used_usd: res.total_cost_usd,
      ai_budget_limit_usd: res.budget_limit_usd,
      ai_emergency_stop: res.emergency_stop ?? props.overview?.ai_emergency_stop,
    });
    emit('feedback', {
      type: 'success',
      text: `已解除 ${res.day} 的 AI 预算熔断开关，综述生成能力已恢复`,
    });
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: formatApiErrorMessage(err, '解除 AI 预算熔断失败'),
    });
  } finally {
    resettingAiCircuit.value = false;
  }
}

async function reload(): Promise<void> {
  await loadSafetyStats();
}

onMounted(() => {
  void loadSafetyStats();
});

defineExpose({ reload, loading: safetyLoading });
</script>

<template>
  <div class="space-y-4">
    <!-- AI Daily Budget Card -->
    <article class="ph-card rounded-xl p-5">
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="min-w-0">
          <div class="flex flex-wrap items-center gap-2.5">
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">AI 今日预算</h2>
            <span
              :class="[
                'rounded-md px-2 py-0.5 text-[11px] font-medium',
                aiEmergencyStop
                  ? 'bg-rose-50 text-rose-700 dark:bg-rose-950/60 dark:text-rose-300'
                  : aiCircuitOpen
                    ? 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
                    : 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
              ]"
            >
              {{ aiEmergencyStop ? '手动急停中' : aiCircuitOpen ? '已触发熔断' : '额度正常' }}
            </span>
          </div>
          <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
            {{
              aiBudgetDay ? `统计日期：${aiBudgetDay} · ` : ''
            }}当日大模型调用累计消耗与自动预算保护开关
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <button
            v-if="aiCircuitOpen && !aiEmergencyStop"
            type="button"
            :disabled="resettingAiCircuit"
            class="rounded-xl border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
            @click="handleResetAiBudgetCircuit"
          >
            {{ resettingAiCircuit ? '解除中...' : '解除当日熔断' }}
          </button>

          <button
            type="button"
            class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
            @click="emit('switchTab', 'billing')"
          >
            管理计费与上限 →
          </button>
        </div>
      </div>

      <div class="mt-4 grid gap-4 sm:grid-cols-2">
        <div class="min-w-0">
          <div class="flex flex-wrap items-baseline justify-between gap-2">
            <p class="ph-tabular text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
              {{ formatUsd(aiBudgetUsed) }}
              <span class="text-sm font-normal text-[var(--ph-text-muted)]">
                / {{ formatUsd(aiBudgetLimit) }}
              </span>
            </p>
            <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
              费用 {{ aiBudgetPercent }}%
            </span>
          </div>

          <div class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]">
            <div
              :class="[
                'h-full rounded-full transition-all',
                aiEmergencyStop || aiCircuitOpen
                  ? 'bg-[var(--ph-danger)]'
                  : 'bg-[var(--ph-accent)]',
              ]"
              :style="{ width: `${aiBudgetPercent}%` }"
            />
          </div>
        </div>

        <div class="min-w-0">
          <div class="flex flex-wrap items-baseline justify-between gap-2">
            <p class="ph-tabular text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
              {{ formatTokens(aiTokensUsed) }}
              <span class="text-sm font-normal text-[var(--ph-text-muted)]">
                / {{ formatTokens(aiTokenLimit) }} Tokens
              </span>
            </p>
            <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
              Token {{ aiTokenPercent }}%
            </span>
          </div>

          <div class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]">
            <div
              :class="[
                'h-full rounded-full transition-all',
                aiEmergencyStop || aiCircuitOpen
                  ? 'bg-[var(--ph-danger)]'
                  : 'bg-[var(--ph-accent)]',
              ]"
              :style="{ width: `${aiTokenPercent}%` }"
            />
          </div>
        </div>
      </div>
    </article>

    <!-- 7-Day Desensitized Safety Gate Stats Card -->
    <article class="ph-card rounded-xl p-5">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">近 7 天安全门控统计</h2>
          <p class="mt-1 text-xs text-[var(--ph-text-muted)]">Stage-1 合规门控拦截分布与逐日趋势</p>
        </div>
        <button
          type="button"
          :disabled="safetyLoading"
          class="rounded-lg border border-[var(--ph-border)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadSafetyStats"
        >
          {{ safetyLoading ? '加载中...' : '刷新统计' }}
        </button>
      </div>

      <div v-if="safetyLoading && !safetyStats" class="mt-4 space-y-3" aria-busy="true">
        <div class="grid gap-3 sm:grid-cols-3">
          <div
            v-for="idx in 3"
            :key="idx"
            class="h-16 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
          />
        </div>
        <div class="h-28 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>

      <div
        v-else-if="safetyError && !safetyStats"
        class="mt-4 rounded-lg border border-[var(--ph-border)] p-6 text-center"
      >
        <p class="text-xs text-[var(--ph-text-secondary)]">{{ safetyError }}</p>
        <button
          type="button"
          class="mt-3 rounded-lg border border-[var(--ph-border-strong)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadSafetyStats"
        >
          重试
        </button>
      </div>

      <div v-else-if="safetyStats" class="mt-4 space-y-5">
        <div class="grid gap-3 sm:grid-cols-3">
          <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">已放行</p>
            <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-success)]">
              {{ safetyStats.total_passed }}
            </p>
          </div>
          <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">已拦截</p>
            <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-danger)]">
              {{ safetyStats.total_blocked }}
            </p>
          </div>
          <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">待审核</p>
            <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-text)]">
              {{ safetyStats.total_pending }}
            </p>
          </div>
        </div>

        <div class="grid gap-5 lg:grid-cols-2">
          <div class="min-w-0 space-y-3">
            <h3 class="text-xs font-medium text-[var(--ph-text-secondary)]">拦截原因分布</h3>
            <div
              v-if="sortedSafetyReasons.length === 0"
              class="rounded-lg border border-dashed border-[var(--ph-border)] px-4 py-6 text-center text-xs text-[var(--ph-text-muted)]"
            >
              近 {{ safetyStats.days }} 天暂无拦截记录
            </div>
            <ul v-else class="space-y-2.5">
              <li v-for="item in sortedSafetyReasons" :key="item.reason" class="space-y-1">
                <div class="flex items-center justify-between gap-2 text-xs">
                  <span class="truncate text-[var(--ph-text)]" :title="item.reason">
                    {{ resolveSafetyReasonLabel(item.reason) }}
                  </span>
                  <span class="ph-tabular shrink-0 text-[var(--ph-text-secondary)]">
                    {{ item.count }}
                    <span v-if="safetyReasonTotal > 0" class="text-[var(--ph-text-muted)]">
                      ({{ Math.round((item.count / safetyReasonTotal) * 100) }}%)
                    </span>
                  </span>
                </div>
                <div
                  class="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]"
                >
                  <div
                    class="h-full rounded-full bg-[var(--ph-accent)] transition-all"
                    :style="{
                      width:
                        safetyReasonMax > 0
                          ? `${Math.max(4, Math.round((item.count / safetyReasonMax) * 100))}%`
                          : '0%',
                    }"
                  />
                </div>
              </li>
            </ul>
          </div>

          <div class="min-w-0 space-y-3">
            <h3 class="text-xs font-medium text-[var(--ph-text-secondary)]">按日趋势简表</h3>
            <div
              v-if="safetyStats.daily_series.length === 0"
              class="rounded-lg border border-dashed border-[var(--ph-border)] px-4 py-6 text-center text-xs text-[var(--ph-text-muted)]"
            >
              暂无逐日汇总数据
            </div>
            <div v-else class="min-w-0 overflow-x-auto rounded-lg border border-[var(--ph-border)]">
              <table class="w-full border-collapse text-left text-xs">
                <thead>
                  <tr
                    class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
                  >
                    <th class="px-3 py-2">日期</th>
                    <th class="px-3 py-2 text-right">放行</th>
                    <th class="px-3 py-2 text-right">拦截</th>
                    <th class="px-3 py-2 text-right">拦截占比</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-[var(--ph-border)]">
                  <tr v-for="row in safetyStats.daily_series" :key="row.day">
                    <td class="ph-tabular px-3 py-2 text-[var(--ph-text)]">{{ row.day }}</td>
                    <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-success)]">
                      {{ row.passed }}
                    </td>
                    <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-danger)]">
                      {{ row.blocked }}
                    </td>
                    <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text-muted)]">
                      {{
                        row.passed + row.blocked > 0
                          ? `${Math.round((row.blocked / (row.passed + row.blocked)) * 100)}%`
                          : '0%'
                      }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>

        <p class="border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]">
          仅汇总脱敏计数，不展示被拦截原文
        </p>
      </div>
    </article>
  </div>
</template>

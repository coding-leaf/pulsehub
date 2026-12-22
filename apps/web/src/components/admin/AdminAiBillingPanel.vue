<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import AiBillingTrendChart from '@/components/admin/AiBillingTrendChart.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  fetchAdminAiBilling,
  resetAdminAiBudgetCircuit,
  setAdminAiEmergencyStop,
  updateAdminAiBudgetConfig,
} from '@/services/admin';
import type {
  AdminAiBillingPayload,
  AdminAiBudgetConfigPayload,
  AdminAiDailyBillingItem,
  AdminAiOperationBreakdownItem,
  AdminAiOperationKey,
} from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const emit = defineEmits<{
  (e: 'updated'): void;
}>();

const OPERATION_DEFAULTS: Array<{ operation: AdminAiOperationKey; label: string }> = [
  { operation: 'stage1_screen', label: 'Stage-1 合规审校' },
  { operation: 'stage2_summary', label: 'Stage-2 事件综述' },
  { operation: 'ai_qa', label: 'AI 问答' },
  { operation: 'radar_digest', label: '主题简报' },
];

const billing = ref<AdminAiBillingPayload | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);

const periodDays = ref<7 | 30>(7);
const chartCurrency = ref<'usd' | 'cny'>('usd');
const breakdownScope = ref<'period' | 'today'>('period');

const emergencyReason = ref('');
const togglingEmergency = ref(false);
const resettingCircuit = ref(false);
const savingConfig = ref(false);
const panelFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const configForm = reactive({
  daily_token_limit: 2_000_000,
  daily_budget_usd: 5.0,
  prompt_usd_per_1m: 0.27,
  completion_usd_per_1m: 1.1,
  usd_to_cny_rate: 7.2,
});

function syncFormFromConfig(cfg: AdminAiBudgetConfigPayload): void {
  configForm.daily_token_limit = cfg.daily_token_limit;
  configForm.daily_budget_usd = cfg.daily_budget_usd;
  configForm.prompt_usd_per_1m = cfg.prompt_usd_per_1m;
  configForm.completion_usd_per_1m = cfg.completion_usd_per_1m;
  configForm.usd_to_cny_rate = cfg.usd_to_cny_rate;
}

function setFeedback(type: 'success' | 'error', text: string): void {
  panelFeedback.value = { type, text };
}

function formatTokens(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return value.toLocaleString('zh-CN');
}

function formatUsd(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  if (value > 0 && value < 0.01) return `$${value.toFixed(4)}`;
  return `$${value.toFixed(2)}`;
}

function formatCny(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  if (value > 0 && value < 0.01) return `¥${value.toFixed(4)}`;
  return `¥${value.toFixed(2)}`;
}

const statusMeta = computed(() => {
  const cfg = billing.value?.config;
  const today = billing.value?.today;
  if (cfg?.emergency_stop) {
    return {
      label: '手动急停中',
      badgeClass: 'bg-rose-50 text-rose-700 dark:bg-rose-950/60 dark:text-rose-300',
      barClass: 'bg-rose-600 dark:bg-rose-400',
    };
  }
  if (today?.circuit_open || today?.effective_blocked) {
    return {
      label: '自动超限熔断',
      badgeClass: 'bg-amber-50 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300',
      barClass: 'bg-amber-600 dark:bg-amber-400',
    };
  }
  return {
    label: '运行正常',
    badgeClass: 'bg-emerald-50 text-emerald-700 dark:bg-emerald-950/60 dark:text-emerald-300',
    barClass: 'bg-[var(--ph-accent)]',
  };
});

const todayTokenPercent = computed(() => {
  const today = billing.value?.today;
  if (!today || today.token_limit <= 0) return 0;
  return Math.min(100, Math.round((today.total_tokens / today.token_limit) * 100));
});

const todayTokenRawPercent = computed(() => {
  const today = billing.value?.today;
  if (!today || today.token_limit <= 0) return 0;
  return Math.round((today.total_tokens / today.token_limit) * 100);
});

const todayCostPercent = computed(() => {
  const today = billing.value?.today;
  if (!today || today.budget_limit_usd <= 0) return 0;
  return Math.min(100, Math.round((today.total_cost_usd / today.budget_limit_usd) * 100));
});

const todayCostRawPercent = computed(() => {
  const today = billing.value?.today;
  if (!today || today.budget_limit_usd <= 0) return 0;
  return Math.round((today.total_cost_usd / today.budget_limit_usd) * 100);
});

const todayCostLimitCny = computed(() => {
  const today = billing.value?.today;
  const rate = billing.value?.config.usd_to_cny_rate ?? 7.2;
  if (!today) return 0;
  return today.budget_limit_usd * rate;
});

const isConfigDirty = computed(() => {
  const cfg = billing.value?.config;
  if (!cfg) return false;
  return (
    configForm.daily_token_limit !== cfg.daily_token_limit ||
    configForm.daily_budget_usd !== cfg.daily_budget_usd ||
    configForm.prompt_usd_per_1m !== cfg.prompt_usd_per_1m ||
    configForm.completion_usd_per_1m !== cfg.completion_usd_per_1m ||
    configForm.usd_to_cny_rate !== cfg.usd_to_cny_rate
  );
});

const activeBreakdownItems = computed<AdminAiOperationBreakdownItem[]>(() => {
  const data = billing.value;
  if (!data) return [];
  const sourceList =
    breakdownScope.value === 'today' ? data.today.breakdown : data.period_summary.breakdown;

  const byKey = new Map<string, AdminAiOperationBreakdownItem>();
  for (const item of sourceList) {
    byKey.set(item.operation, item);
  }

  const ordered: AdminAiOperationBreakdownItem[] = OPERATION_DEFAULTS.map((meta) => {
    const existing = byKey.get(meta.operation);
    if (existing) return existing;
    return {
      operation: meta.operation,
      label: meta.label,
      calls: 0,
      prompt_tokens: 0,
      completion_tokens: 0,
      total_tokens: 0,
      cost_usd: 0,
      cost_cny: 0,
      share_pct: 0,
    };
  });

  const otherItem = byKey.get('other');
  if (otherItem && (otherItem.calls > 0 || otherItem.total_tokens > 0 || otherItem.cost_usd > 0)) {
    ordered.push(otherItem);
  }

  return ordered;
});

const sortedDailyDesc = computed<AdminAiDailyBillingItem[]>(() => {
  const list = billing.value?.daily ?? [];
  return list.slice().sort((a, b) => b.day.localeCompare(a.day));
});

function resolveDayStatusMeta(row: AdminAiDailyBillingItem): { label: string; cls: string } {
  const cfg = billing.value?.config;
  const isToday = billing.value?.today.day === row.day;
  if (isToday && cfg?.emergency_stop) {
    return {
      label: '手动急停',
      cls: 'bg-rose-50 text-rose-700 dark:bg-rose-950/60 dark:text-rose-300',
    };
  }
  if (row.circuit_open) {
    return {
      label: '超限熔断',
      cls: 'bg-amber-50 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300',
    };
  }
  if (row.effective_blocked || row.blocked_count > 0) {
    return {
      label: '曾触发拦截',
      cls: 'bg-amber-50 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300',
    };
  }
  return {
    label: '正常',
    cls: 'bg-emerald-50 text-emerald-700 dark:bg-emerald-950/60 dark:text-emerald-300',
  };
}

async function loadBilling(preserveFeedback = false): Promise<void> {
  loading.value = true;
  loadError.value = null;
  if (!preserveFeedback) {
    panelFeedback.value = null;
  }
  try {
    const res = await fetchAdminAiBilling(periodDays.value);
    billing.value = res;
    syncFormFromConfig(res.config);
  } catch (err) {
    const message = formatApiErrorMessage(err, '加载 AI 计费与上限配置失败');
    loadError.value = message;
    if (billing.value) {
      setFeedback('error', message);
    }
  } finally {
    loading.value = false;
  }
}

async function switchPeriod(days: 7 | 30): Promise<void> {
  if (periodDays.value === days && billing.value) return;
  periodDays.value = days;
  await loadBilling(true);
}

async function handleToggleEmergencyStop(): Promise<void> {
  if (!billing.value || togglingEmergency.value) return;
  const nextEnabled = !billing.value.config.emergency_stop;
  togglingEmergency.value = true;
  try {
    const trimmedReason = emergencyReason.value.trim();
    const updatedCfg = await setAdminAiEmergencyStop({
      enabled: nextEnabled,
      reason: nextEnabled ? trimmedReason || null : null,
    });
    if (billing.value) {
      billing.value = { ...billing.value, config: updatedCfg };
    }
    if (!nextEnabled) {
      emergencyReason.value = '';
    }
    setFeedback(
      'success',
      nextEnabled
        ? '已开启 AI 全局手动急停，所有 AI 调用将立即拦截'
        : '已恢复 AI 服务（若今日用量仍超限，将受自动熔断保护）',
    );
    await loadBilling(true);
    emit('updated');
  } catch (err) {
    setFeedback('error', formatApiErrorMessage(err, '切换 AI 急停状态失败'));
  } finally {
    togglingEmergency.value = false;
  }
}

async function handleResetAutoCircuit(): Promise<void> {
  if (resettingCircuit.value) return;
  resettingCircuit.value = true;
  try {
    const res = await resetAdminAiBudgetCircuit();
    setFeedback(
      'success',
      res.circuit_open
        ? `已尝试复位 ${res.day} 熔断开关，但当前仍处于受限状态`
        : `已解除 ${res.day} 的自动超限熔断开关（若今日用量未调高上限，下次超限将再次触发保护）`,
    );
    await loadBilling(true);
    emit('updated');
  } catch (err) {
    setFeedback('error', formatApiErrorMessage(err, '解除自动熔断失败'));
  } finally {
    resettingCircuit.value = false;
  }
}

function resetConfigForm(): void {
  if (!billing.value) return;
  syncFormFromConfig(billing.value.config);
  panelFeedback.value = null;
}

function validateConfigForm(): string | null {
  if (
    !Number.isInteger(configForm.daily_token_limit) ||
    configForm.daily_token_limit < 1000 ||
    configForm.daily_token_limit > 1_000_000_000
  ) {
    return '每日 Token 上限需为 1,000 至 1,000,000,000 之间的整数';
  }
  if (
    !Number.isFinite(configForm.daily_budget_usd) ||
    configForm.daily_budget_usd < 0.01 ||
    configForm.daily_budget_usd > 10000
  ) {
    return '每日费用上限 (USD) 需在 0.01 至 10,000 之间';
  }
  if (
    !Number.isFinite(configForm.prompt_usd_per_1m) ||
    configForm.prompt_usd_per_1m < 0 ||
    configForm.prompt_usd_per_1m > 1000
  ) {
    return '输入单价 (USD / 1M Tokens) 需在 0 至 1,000 之间';
  }
  if (
    !Number.isFinite(configForm.completion_usd_per_1m) ||
    configForm.completion_usd_per_1m < 0 ||
    configForm.completion_usd_per_1m > 1000
  ) {
    return '输出单价 (USD / 1M Tokens) 需在 0 至 1,000 之间';
  }
  if (
    !Number.isFinite(configForm.usd_to_cny_rate) ||
    configForm.usd_to_cny_rate < 1 ||
    configForm.usd_to_cny_rate > 50
  ) {
    return '参考汇率 (CNY / USD) 需在 1 至 50 之间';
  }
  return null;
}

async function handleSaveConfig(): Promise<void> {
  if (savingConfig.value) return;
  const validationErr = validateConfigForm();
  if (validationErr) {
    setFeedback('error', validationErr);
    return;
  }

  savingConfig.value = true;
  try {
    const updated = await updateAdminAiBudgetConfig({
      daily_token_limit: Math.round(configForm.daily_token_limit),
      daily_budget_usd: Number(configForm.daily_budget_usd),
      prompt_usd_per_1m: Number(configForm.prompt_usd_per_1m),
      completion_usd_per_1m: Number(configForm.completion_usd_per_1m),
      usd_to_cny_rate: Number(configForm.usd_to_cny_rate),
    });
    if (billing.value) {
      billing.value = { ...billing.value, config: updated };
    }
    syncFormFromConfig(updated);
    setFeedback('success', 'AI 运行时上限与计费单价配置已保存并实时生效');
    await loadBilling(true);
    emit('updated');
  } catch (err) {
    setFeedback('error', formatApiErrorMessage(err, '保存 AI 计费配置失败'));
  } finally {
    savingConfig.value = false;
  }
}

onMounted(() => {
  void loadBilling();
});

defineExpose({
  reload: () => loadBilling(true),
});
</script>

<template>
  <div class="min-w-0 space-y-4">
    <!-- Panel Feedback Banner -->
    <div
      v-if="panelFeedback"
      role="status"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
        panelFeedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span class="min-w-0 break-words">{{ panelFeedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="panelFeedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Loading Skeleton -->
    <div v-if="loading && !billing" class="space-y-4" aria-busy="true">
      <div class="ph-card h-44 animate-pulse rounded-xl p-5" />
      <div class="ph-card h-52 animate-pulse rounded-xl p-5" />
      <div class="ph-card h-72 animate-pulse rounded-xl p-5" />
    </div>

    <!-- Error State -->
    <div v-else-if="loadError && !billing" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">{{ loadError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadBilling()"
      >
        重试
      </button>
    </div>

    <template v-else-if="billing">
      <!-- 1. Top Status & Emergency Stop Card -->
      <article class="ph-card min-w-0 rounded-xl p-5">
        <div class="flex flex-wrap items-start justify-between gap-4">
          <div class="min-w-0 flex-1 space-y-1">
            <div class="flex flex-wrap items-center gap-2.5">
              <h2 class="text-sm font-semibold text-[var(--ph-text)]">今日 AI 运行态与急停开关</h2>
              <span
                :class="['rounded-md px-2 py-0.5 text-[11px] font-medium', statusMeta.badgeClass]"
              >
                {{ statusMeta.label }}
              </span>
            </div>
            <p class="text-xs text-[var(--ph-text-muted)]">
              统计日期（UTC）：{{ billing.today.day }} · 今日调用
              <span class="ph-tabular font-medium text-[var(--ph-text-secondary)]">
                {{ formatTokens(billing.today.call_count) }}
              </span>
              次 · 已拦截
              <span class="ph-tabular font-medium text-[var(--ph-text-secondary)]">
                {{ formatTokens(billing.today.blocked_count) }}
              </span>
              次
            </p>
            <p
              v-if="billing.config.emergency_stop && billing.config.emergency_stop_reason"
              class="text-xs text-rose-700 dark:text-rose-300"
            >
              急停原因：{{ billing.config.emergency_stop_reason }}
            </p>
          </div>

          <div class="flex min-w-0 flex-wrap items-center gap-2">
            <input
              v-if="!billing.config.emergency_stop"
              v-model="emergencyReason"
              type="text"
              maxlength="120"
              placeholder="可选：填写急停原因，如调试或成本控制"
              aria-label="急停原因"
              class="w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] sm:w-64"
            />

            <button
              v-if="billing.today.circuit_open && !billing.config.emergency_stop"
              type="button"
              :disabled="resettingCircuit"
              class="shrink-0 rounded-xl border border-amber-500/40 bg-amber-50 px-3.5 py-1.5 text-xs font-medium text-amber-800 transition-colors hover:border-amber-600 disabled:opacity-50 dark:bg-amber-950/60 dark:text-amber-300"
              @click="handleResetAutoCircuit"
            >
              {{ resettingCircuit ? '解除中...' : '解除自动熔断' }}
            </button>

            <button
              type="button"
              :disabled="togglingEmergency"
              :class="[
                'shrink-0 rounded-xl px-4 py-1.5 text-xs font-medium text-white transition-colors disabled:opacity-50',
                billing.config.emergency_stop
                  ? 'bg-emerald-700 hover:bg-emerald-800 dark:bg-emerald-600 dark:hover:bg-emerald-500'
                  : 'bg-rose-600 hover:bg-rose-700 dark:bg-rose-600 dark:hover:bg-rose-500',
              ]"
              @click="handleToggleEmergencyStop"
            >
              {{
                togglingEmergency
                  ? '处理中...'
                  : billing.config.emergency_stop
                    ? '恢复 AI 服务'
                    : '一键急停 AI'
              }}
            </button>
          </div>
        </div>

        <!-- Dual Progress Bars -->
        <div class="mt-5 grid gap-4 md:grid-cols-2">
          <!-- Token Progress -->
          <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
            <div class="flex flex-wrap items-baseline justify-between gap-2">
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
                今日 Token 消耗
              </span>
              <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
                {{ todayTokenRawPercent }}%
              </span>
            </div>
            <p class="ph-tabular mt-1.5 text-xl font-semibold tracking-tight text-[var(--ph-text)]">
              {{ formatTokens(billing.today.total_tokens) }}
              <span class="text-xs font-normal text-[var(--ph-text-muted)]">
                / {{ formatTokens(billing.today.token_limit) }} Tokens
              </span>
            </p>
            <div
              class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]"
            >
              <div
                :class="['h-full rounded-full transition-all', statusMeta.barClass]"
                :style="{ width: `${todayTokenPercent}%` }"
              />
            </div>
            <p class="ph-tabular mt-2 text-[11px] text-[var(--ph-text-muted)]">
              输入 {{ formatTokens(billing.today.prompt_tokens) }} · 输出
              {{ formatTokens(billing.today.completion_tokens) }}
            </p>
          </div>

          <!-- Cost Progress -->
          <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
            <div class="flex flex-wrap items-baseline justify-between gap-2">
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
                今日估算费用
              </span>
              <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
                {{ todayCostRawPercent }}%
              </span>
            </div>
            <p class="ph-tabular mt-1.5 text-xl font-semibold tracking-tight text-[var(--ph-text)]">
              {{ formatUsd(billing.today.total_cost_usd) }}
              <span class="text-xs font-normal text-[var(--ph-text-muted)]">
                / {{ formatUsd(billing.today.budget_limit_usd) }}
              </span>
            </p>
            <div
              class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]"
            >
              <div
                :class="['h-full rounded-full transition-all', statusMeta.barClass]"
                :style="{ width: `${todayCostPercent}%` }"
              />
            </div>
            <p class="ph-tabular mt-2 text-[11px] text-[var(--ph-text-muted)]">
              ≈ {{ formatCny(billing.today.total_cost_cny) }} / 上限约
              {{ formatCny(todayCostLimitCny) }}（汇率
              {{ billing.config.usd_to_cny_rate.toFixed(2) }}）
            </p>
          </div>
        </div>
      </article>

      <!-- 2. Runtime Cap & Pricing Config Form Card -->
      <article class="ph-card min-w-0 rounded-xl p-5">
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0">
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">运行时限额与计费单价配置</h2>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              修改单价仅作用于后续新账单，保存后免重启实时生效
            </p>
          </div>
        </div>

        <form class="mt-4 space-y-4" @submit.prevent="handleSaveConfig">
          <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
            <label class="min-w-0 space-y-1.5">
              <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                每日 Token 上限
              </span>
              <input
                v-model.number="configForm.daily_token_limit"
                type="number"
                min="1000"
                max="1000000000"
                step="1"
                required
                class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)]"
              />
            </label>

            <label class="min-w-0 space-y-1.5">
              <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                每日费用上限 (USD)
              </span>
              <input
                v-model.number="configForm.daily_budget_usd"
                type="number"
                min="0.01"
                max="10000"
                step="any"
                required
                class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)]"
              />
            </label>

            <label class="min-w-0 space-y-1.5">
              <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                输入单价 (USD / 1M Tokens)
              </span>
              <input
                v-model.number="configForm.prompt_usd_per_1m"
                type="number"
                min="0"
                max="1000"
                step="any"
                required
                class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)]"
              />
            </label>

            <label class="min-w-0 space-y-1.5">
              <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                输出单价 (USD / 1M Tokens)
              </span>
              <input
                v-model.number="configForm.completion_usd_per_1m"
                type="number"
                min="0"
                max="1000"
                step="any"
                required
                class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)]"
              />
            </label>

            <label class="min-w-0 space-y-1.5">
              <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                参考汇率 (CNY / USD)
              </span>
              <input
                v-model.number="configForm.usd_to_cny_rate"
                type="number"
                min="1"
                max="50"
                step="any"
                required
                class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)]"
              />
            </label>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ph-border)] pt-3"
          >
            <p class="text-[11px] text-[var(--ph-text-muted)]">
              上次更新：{{ billing.config.updated_by || '系统默认' }} ·
              {{ formatDateTime(billing.config.updated_at) }}
            </p>

            <div class="flex flex-wrap items-center gap-2">
              <button
                type="button"
                :disabled="!isConfigDirty || savingConfig"
                class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-text)] disabled:opacity-50"
                @click="resetConfigForm"
              >
                恢复填写
              </button>
              <button
                type="submit"
                :disabled="!isConfigDirty || savingConfig"
                class="rounded-xl bg-[var(--ph-accent)] px-4 py-1.5 text-xs font-medium text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
              >
                {{ savingConfig ? '保存中...' : '保存配置' }}
              </button>
            </div>
          </div>
        </form>
      </article>

      <!-- 3. Operation Breakdown Card -->
      <article class="ph-card min-w-0 rounded-xl p-5">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div class="min-w-0">
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">分业务 AI 消耗拆解</h2>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              按调用环节统计 Token 占比与折算成本
            </p>
          </div>

          <div
            role="tablist"
            aria-label="消耗拆解统计范围"
            class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1"
          >
            <button
              type="button"
              role="tab"
              :aria-selected="breakdownScope === 'period'"
              :class="[
                'rounded-lg px-3 py-1 text-xs font-medium transition-colors',
                breakdownScope === 'period'
                  ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                  : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="breakdownScope = 'period'"
            >
              周期合计 ({{ billing.period_days }}天)
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="breakdownScope === 'today'"
              :class="[
                'rounded-lg px-3 py-1 text-xs font-medium transition-colors',
                breakdownScope === 'today'
                  ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                  : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
              ]"
              @click="breakdownScope = 'today'"
            >
              今日
            </button>
          </div>
        </div>

        <div class="mt-4 grid gap-3 sm:grid-cols-2">
          <div
            v-for="item in activeBreakdownItems"
            :key="item.operation"
            class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="truncate text-xs font-semibold text-[var(--ph-text)]">
                {{ item.label }}
              </span>
              <span
                class="ph-tabular shrink-0 rounded-md bg-[var(--ph-surface)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
              >
                占比 {{ item.share_pct.toFixed(1) }}%
              </span>
            </div>

            <div
              class="mt-2.5 h-1.5 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]"
            >
              <div
                class="h-full rounded-full bg-[var(--ph-accent)] transition-all"
                :style="{
                  width: `${Math.min(100, Math.max(item.share_pct > 0 ? 3 : 0, item.share_pct))}%`,
                }"
              />
            </div>

            <div class="mt-3 flex flex-wrap items-baseline justify-between gap-2">
              <span class="ph-tabular text-sm font-semibold text-[var(--ph-text)]">
                {{ formatTokens(item.total_tokens) }}
                <span class="text-[11px] font-normal text-[var(--ph-text-muted)]">Tokens</span>
              </span>
              <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
                {{ formatUsd(item.cost_usd) }}
                <span class="text-[var(--ph-text-muted)]">({{ formatCny(item.cost_cny) }})</span>
              </span>
            </div>

            <p class="ph-tabular mt-1.5 text-[11px] text-[var(--ph-text-muted)]">
              调用 {{ formatTokens(item.calls) }} 次 · 输入 {{ formatTokens(item.prompt_tokens) }} /
              输出
              {{ formatTokens(item.completion_tokens) }}
            </p>
          </div>
        </div>
      </article>

      <!-- 4. Trend Chart & Daily Billing Ledger Table -->
      <article class="ph-card min-w-0 rounded-xl p-5">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div class="min-w-0">
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">计费趋势与每日明细账单</h2>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              按 UTC 日期统计 Token 消耗量、折算费用与拦截记录
            </p>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <!-- Currency Toggle -->
            <div
              role="group"
              aria-label="图表计价币种"
              class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1"
            >
              <button
                type="button"
                :class="[
                  'rounded-lg px-2.5 py-1 text-xs font-medium transition-colors',
                  chartCurrency === 'usd'
                    ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                    : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="chartCurrency = 'usd'"
              >
                USD $
              </button>
              <button
                type="button"
                :class="[
                  'rounded-lg px-2.5 py-1 text-xs font-medium transition-colors',
                  chartCurrency === 'cny'
                    ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                    : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="chartCurrency = 'cny'"
              >
                CNY ¥
              </button>
            </div>

            <!-- Period Toggle -->
            <div
              role="group"
              aria-label="账单周期切换"
              class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1"
            >
              <button
                type="button"
                :disabled="loading"
                :class="[
                  'rounded-lg px-3 py-1 text-xs font-medium transition-colors disabled:opacity-60',
                  periodDays === 7
                    ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                    : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="switchPeriod(7)"
              >
                近 7 天
              </button>
              <button
                type="button"
                :disabled="loading"
                :class="[
                  'rounded-lg px-3 py-1 text-xs font-medium transition-colors disabled:opacity-60',
                  periodDays === 30
                    ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                    : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
                ]"
                @click="switchPeriod(30)"
              >
                近 30 天
              </button>
            </div>
          </div>
        </div>

        <div class="mt-4 min-w-0">
          <AiBillingTrendChart :daily="billing.daily" :currency="chartCurrency" />
        </div>

        <div class="mt-5 min-w-0 overflow-x-auto rounded-lg border border-[var(--ph-border)]">
          <table class="w-full min-w-[740px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-2.5">日期</th>
                <th class="px-3 py-2.5 text-right">调用次数</th>
                <th class="px-3 py-2.5 text-right">输入 Token</th>
                <th class="px-3 py-2.5 text-right">输出 Token</th>
                <th class="px-3 py-2.5 text-right">总 Token</th>
                <th class="px-3 py-2.5 text-right">费用 (USD / ¥)</th>
                <th class="px-3 py-2.5 text-right">拦截次数</th>
                <th class="px-4 py-2.5 text-right">状态</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr v-for="row in sortedDailyDesc" :key="row.day">
                <td
                  class="ph-tabular whitespace-nowrap px-4 py-2.5 font-medium text-[var(--ph-text)]"
                >
                  {{ row.day }}
                </td>
                <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                  {{ formatTokens(row.call_count) }}
                </td>
                <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                  {{ formatTokens(row.prompt_tokens) }}
                </td>
                <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                  {{ formatTokens(row.completion_tokens) }}
                </td>
                <td class="ph-tabular px-3 py-2.5 text-right font-medium text-[var(--ph-text)]">
                  {{ formatTokens(row.total_tokens) }}
                </td>
                <td
                  class="ph-tabular whitespace-nowrap px-3 py-2.5 text-right text-[var(--ph-text)]"
                >
                  {{ formatUsd(row.total_cost_usd) }}
                  <span class="text-[var(--ph-text-muted)]"
                    >/ {{ formatCny(row.total_cost_cny) }}</span
                  >
                </td>
                <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                  {{ formatTokens(row.blocked_count) }}
                </td>
                <td class="whitespace-nowrap px-4 py-2.5 text-right">
                  <span
                    :class="[
                      'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                      resolveDayStatusMeta(row).cls,
                    ]"
                  >
                    {{ resolveDayStatusMeta(row).label }}
                  </span>
                </td>
              </tr>
            </tbody>
            <tfoot>
              <tr
                class="border-t-2 border-[var(--ph-border-strong)] bg-[var(--ph-bg)] font-semibold text-[var(--ph-text)]"
              >
                <td class="whitespace-nowrap px-4 py-3">{{ billing.period_days }} 日合计</td>
                <td class="ph-tabular px-3 py-3 text-right">
                  {{ formatTokens(billing.period_summary.call_count) }}
                </td>
                <td class="ph-tabular px-3 py-3 text-right">
                  {{ formatTokens(billing.period_summary.prompt_tokens) }}
                </td>
                <td class="ph-tabular px-3 py-3 text-right">
                  {{ formatTokens(billing.period_summary.completion_tokens) }}
                </td>
                <td class="ph-tabular px-3 py-3 text-right">
                  {{ formatTokens(billing.period_summary.total_tokens) }}
                </td>
                <td class="ph-tabular whitespace-nowrap px-3 py-3 text-right">
                  {{ formatUsd(billing.period_summary.total_cost_usd) }}
                  <span class="font-normal text-[var(--ph-text-muted)]">
                    / {{ formatCny(billing.period_summary.total_cost_cny) }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 text-right">
                  {{ formatTokens(billing.period_summary.blocked_count) }}
                </td>
                <td
                  class="px-4 py-3 text-right text-[11px] font-normal text-[var(--ph-text-muted)]"
                >
                  汇总
                </td>
              </tr>
            </tfoot>
          </table>
        </div>
      </article>
    </template>
  </div>
</template>

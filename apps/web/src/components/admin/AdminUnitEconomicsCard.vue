<script setup lang="ts">
import { computed } from 'vue';
import type { AdminAiUnitEconomicsDto } from '@/types/admin';

const props = defineProps<{
  unitEconomics: AdminAiUnitEconomicsDto;
}>();

const basisMeta = computed(() => {
  if (props.unitEconomics.cost_basis === 'observed') {
    return {
      label: '实测样本',
      badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
    };
  }
  return {
    label: '理论基线',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  };
});

const netMarginClass = computed(() => {
  const val = props.unitEconomics.net_margin_cny;
  if (val < 0) return 'text-[var(--ph-danger)]';
  if (val > 0) return 'text-[var(--ph-success)]';
  return 'text-[var(--ph-text)]';
});

const typicalMarginMeta = computed(() => {
  const val = props.unitEconomics.pro_stress_test.typical_gross_margin_pct;
  if (val < 0) {
    return {
      label: '成本倒挂',
      badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      valueClass: 'text-[var(--ph-danger)]',
    };
  }
  return {
    label: '正向毛利',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
    valueClass: 'text-[var(--ph-success)]',
  };
});

const fullLoadMarginMeta = computed(() => {
  const val = props.unitEconomics.pro_stress_test.full_load_gross_margin_pct;
  if (val < 0) {
    return {
      label: '成本倒挂',
      badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      valueClass: 'text-[var(--ph-danger)]',
    };
  }
  return {
    label: '正向毛利',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
    valueClass: 'text-[var(--ph-success)]',
  };
});

function formatInt(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return Math.round(value).toLocaleString('zh-CN');
}

function formatCny(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  const sign = value < 0 ? '-' : '';
  const abs = Math.abs(value);
  if (abs > 0 && abs < 0.01) return `${sign}¥${abs.toFixed(4)}`;
  return `${sign}¥${abs.toFixed(2)}`;
}

function formatUnitCny(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return `¥${value.toFixed(4)}`;
}

function formatUnitUsd(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return `$${value.toFixed(4)}`;
}

function formatPct(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return `${value.toFixed(2)}%`;
}

function formatPlanPrice(value: number): string {
  return Number.isInteger(value) ? String(value) : value.toFixed(2);
}
</script>

<template>
  <article
    data-testid="admin-unit-economics-card"
    class="ph-card min-w-0 space-y-5 rounded-xl p-5"
  >
    <!-- Header -->
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div class="min-w-0 space-y-1">
        <div class="flex flex-wrap items-center gap-2.5">
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">单位经济与满载毛利测算</h2>
          <span
            data-testid="unit-economics-basis-badge"
            :class="['rounded-md px-2 py-0.5 text-[11px] font-medium', basisMeta.badgeClass]"
          >
            {{ basisMeta.label }}
          </span>
        </div>
        <p class="text-xs text-[var(--ph-text-muted)]">
          近 {{ unitEconomics.period_days }} 天参考营收、AI 算力成本与 Pro（¥{{
            formatPlanPrice(unitEconomics.pro_monthly_price_cny)
          }}/月）保底毛利压力测试
        </p>
      </div>
    </div>

    <p
      v-if="unitEconomics.cost_basis === 'theoretical_baseline'"
      class="rounded-lg border border-[var(--ph-warning)]/30 bg-[var(--ph-warning-soft)] px-3 py-2 text-xs text-[var(--ph-warning)]"
    >
      当前周期暂无实测调用样本，单次操作成本与压力测试按理论基线估算。
    </p>

    <!-- 4 KPI Cards -->
    <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
      <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">有效 Pro 席位数</p>
        <p
          data-testid="ue-kpi-active-pro"
          class="ph-tabular mt-1.5 text-xl font-semibold tracking-tight text-[var(--ph-text)]"
        >
          {{ formatInt(unitEconomics.active_pro_users) }}
        </p>
      </div>

      <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">周期参考营收</p>
        <p
          data-testid="ue-kpi-revenue"
          class="ph-tabular mt-1.5 text-xl font-semibold tracking-tight text-[var(--ph-text)]"
        >
          {{ formatCny(unitEconomics.total_reference_revenue_cny) }}
        </p>
      </div>

      <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">周期 AI 算力成本</p>
        <p
          data-testid="ue-kpi-ai-cost"
          class="ph-tabular mt-1.5 text-xl font-semibold tracking-tight text-[var(--ph-text)]"
        >
          {{ formatCny(unitEconomics.total_ai_cost_cny) }}
        </p>
      </div>

      <div class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">周期净毛利</p>
        <p
          data-testid="ue-kpi-net-margin"
          :class="['ph-tabular mt-1.5 text-xl font-semibold tracking-tight', netMarginClass]"
        >
          {{ formatCny(unitEconomics.net_margin_cny) }}
        </p>
      </div>
    </div>

    <!-- Per-Operation Unit Cost Table -->
    <div class="space-y-2">
      <h3 class="text-xs font-semibold text-[var(--ph-text-secondary)]">单次操作均摊成本明细</h3>
      <div class="min-w-0 overflow-x-auto rounded-lg border border-[var(--ph-border)]">
        <table class="w-full min-w-[540px] border-collapse text-left text-xs">
          <thead>
            <tr
              class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
            >
              <th class="px-4 py-2.5">操作</th>
              <th class="px-3 py-2.5 text-right">调用次数</th>
              <th class="px-3 py-2.5 text-right">单次均摊 Tokens</th>
              <th class="px-4 py-2.5 text-right">单次均价 (CNY / USD)</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-[var(--ph-border)]">
            <tr v-if="unitEconomics.operation_unit_costs.length === 0">
              <td colspan="4" class="px-4 py-4 text-center text-xs text-[var(--ph-text-muted)]">
                暂无操作级单位成本记录
              </td>
            </tr>
            <tr
              v-for="row in unitEconomics.operation_unit_costs"
              :key="row.operation"
              :data-testid="`ue-op-row-${row.operation}`"
            >
              <td class="whitespace-nowrap px-4 py-2.5 font-medium text-[var(--ph-text)]">
                {{ row.label }}
              </td>
              <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                {{ formatInt(row.calls) }}
              </td>
              <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                {{ formatInt(row.avg_tokens_per_call) }}
              </td>
              <td class="ph-tabular whitespace-nowrap px-4 py-2.5 text-right text-[var(--ph-text)]">
                {{ formatUnitCny(row.avg_cost_cny_per_call) }}
                <span class="text-[var(--ph-text-muted)]">
                  / {{ formatUnitUsd(row.avg_cost_usd_per_call) }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Pro Stress Test Cards -->
    <div class="space-y-2">
      <h3 class="text-xs font-semibold text-[var(--ph-text-secondary)]">
        Pro（¥{{ formatPlanPrice(unitEconomics.pro_stress_test.pro_monthly_price_cny) }}/月）月度保底毛利测算
      </h3>
      <div class="grid gap-3 md:grid-cols-2">
        <div
          data-testid="stress-test-typical"
          class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4"
        >
          <div class="flex flex-wrap items-start justify-between gap-2">
            <p class="text-xs font-semibold text-[var(--ph-text)]">
              典型重度 Pro 用户（月 150 追问 + 30 简报 + 8 研报）
            </p>
            <span
              :class="[
                'shrink-0 rounded-md px-2 py-0.5 text-[11px] font-medium',
                typicalMarginMeta.badgeClass,
              ]"
            >
              {{ typicalMarginMeta.label }}
            </span>
          </div>
          <div class="mt-3 flex flex-wrap items-baseline justify-between gap-3">
            <div>
              <span class="block text-[11px] text-[var(--ph-text-muted)]">月度预估成本</span>
              <span class="ph-tabular text-lg font-semibold text-[var(--ph-text)]">
                {{ formatCny(unitEconomics.pro_stress_test.typical_monthly_cost_cny) }}
              </span>
            </div>
            <div class="text-right">
              <span class="block text-[11px] text-[var(--ph-text-muted)]">保底毛利率</span>
              <span
                :class="['ph-tabular text-lg font-semibold', typicalMarginMeta.valueClass]"
              >
                {{ formatPct(unitEconomics.pro_stress_test.typical_gross_margin_pct) }}
              </span>
            </div>
          </div>
          <p class="ph-tabular mt-2.5 text-[11px] text-[var(--ph-text-muted)]">
            单价参考：追问 {{ formatUnitCny(unitEconomics.pro_stress_test.qa_unit_cost_cny) }} ·
            简报 {{ formatUnitCny(unitEconomics.pro_stress_test.digest_unit_cost_cny) }} · 研报
            {{ formatUnitCny(unitEconomics.pro_stress_test.report_unit_cost_cny) }}
          </p>
        </div>

        <div
          data-testid="stress-test-full-load"
          class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4"
        >
          <div class="flex flex-wrap items-start justify-between gap-2">
            <p class="text-xs font-semibold text-[var(--ph-text)]">
              极端 100% 满载压力测试（30天打满配额）
            </p>
            <span
              :class="[
                'shrink-0 rounded-md px-2 py-0.5 text-[11px] font-medium',
                fullLoadMarginMeta.badgeClass,
              ]"
            >
              {{ fullLoadMarginMeta.label }}
            </span>
          </div>
          <div class="mt-3 flex flex-wrap items-baseline justify-between gap-3">
            <div>
              <span class="block text-[11px] text-[var(--ph-text-muted)]">月度满载成本</span>
              <span class="ph-tabular text-lg font-semibold text-[var(--ph-text)]">
                {{ formatCny(unitEconomics.pro_stress_test.full_load_monthly_cost_cny) }}
              </span>
            </div>
            <div class="text-right">
              <span class="block text-[11px] text-[var(--ph-text-muted)]">保底毛利率</span>
              <span
                :class="['ph-tabular text-lg font-semibold', fullLoadMarginMeta.valueClass]"
              >
                {{ formatPct(unitEconomics.pro_stress_test.full_load_gross_margin_pct) }}
              </span>
            </div>
          </div>
          <p class="ph-tabular mt-2.5 text-[11px] text-[var(--ph-text-muted)]">
            日配额上限：追问 {{ formatInt(unitEconomics.pro_stress_test.daily_ai_qa_limit) }} 次 ·
            简报 {{ formatInt(unitEconomics.pro_stress_test.daily_radar_digest_limit) }} 次（按 30
            天满载测算）
          </p>
        </div>
      </div>
    </div>
  </article>
</template>

<script setup lang="ts">
import * as echarts from 'echarts/core';
import { BarChart, LineChart, type BarSeriesOption, type LineSeriesOption } from 'echarts/charts';
import {
  GridComponent,
  type GridComponentOption,
  LegendComponent,
  type LegendComponentOption,
  TooltipComponent,
  type TooltipComponentOption,
} from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';
import { ref } from 'vue';
import { escapeChartHtml, useEChart, type ChartPalette } from '@/composables/useEChart';
import type { AdminAiDailyBillingItem } from '@/types/admin';

echarts.use([
  BarChart,
  LineChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer,
]);

type ChartOption = echarts.ComposeOption<
  | BarSeriesOption
  | LineSeriesOption
  | GridComponentOption
  | TooltipComponentOption
  | LegendComponentOption
>;

interface Props {
  daily: AdminAiDailyBillingItem[];
  currency?: 'usd' | 'cny';
  height?: number;
}

const props = withDefaults(defineProps<Props>(), {
  currency: 'usd',
  height: 260,
});

const containerEl = ref<HTMLElement | null>(null);

function formatCompactTokens(value: number): string {
  if (!Number.isFinite(value) || value <= 0) return '0';
  if (value >= 1_000_000) {
    const m = value / 1_000_000;
    return `${Number.isInteger(m) ? m.toFixed(0) : m.toFixed(1)}M`;
  }
  if (value >= 1_000) {
    const k = value / 1_000;
    return `${Number.isInteger(k) ? k.toFixed(0) : k.toFixed(1)}K`;
  }
  return String(Math.round(value));
}

function formatCostAxis(value: number, currency: 'usd' | 'cny'): string {
  const symbol = currency === 'cny' ? '¥' : '$';
  if (!Number.isFinite(value) || value <= 0) return `${symbol}0`;
  if (value < 0.01) return `${symbol}${value.toFixed(4)}`;
  if (value < 0.1) return `${symbol}${value.toFixed(3)}`;
  return `${symbol}${value.toFixed(2)}`;
}

function formatCostTooltip(value: number, currency: 'usd' | 'cny'): string {
  const symbol = currency === 'cny' ? '¥' : '$';
  if (!Number.isFinite(value) || value <= 0) return `${symbol}0.00`;
  if (value < 0.01) return `${symbol}${value.toFixed(4)}`;
  return `${symbol}${value.toFixed(2)}`;
}

function buildOption(palette: ChartPalette): ChartOption {
  const isCny = props.currency === 'cny';
  const costSeriesName = isCny ? '每日费用 (CNY)' : '每日费用 (USD)';

  const xLabels = props.daily.map((item) => (item.day.length >= 10 ? item.day.slice(5) : item.day));
  const tokenValues = props.daily.map((item) => item.total_tokens);
  const costValues = props.daily.map((item) => (isCny ? item.total_cost_cny : item.total_cost_usd));

  return {
    animationDuration: 260,
    grid: {
      top: 42,
      right: 24,
      bottom: 14,
      left: 12,
      containLabel: true,
    },
    legend: {
      top: 4,
      left: 0,
      itemWidth: 12,
      itemHeight: 8,
      itemGap: 16,
      textStyle: {
        color: palette.textSecondary,
        fontSize: 11,
      },
      data: ['总 Token', costSeriesName],
    },
    tooltip: {
      trigger: 'axis',
      confine: true,
      backgroundColor: palette.surface,
      borderColor: palette.border,
      borderWidth: 1,
      padding: [8, 11],
      textStyle: {
        color: palette.text,
        fontSize: 12,
      },
      axisPointer: {
        type: 'shadow',
      },
      formatter: (params: unknown) => {
        const list = Array.isArray(params) ? params : [params];
        const first = list[0] as { dataIndex?: number } | undefined;
        const idx = first?.dataIndex ?? -1;
        const item = idx >= 0 ? props.daily[idx] : undefined;
        if (!item) return '';

        const primaryCost = isCny
          ? formatCostTooltip(item.total_cost_cny, 'cny')
          : formatCostTooltip(item.total_cost_usd, 'usd');
        const secondaryCost = isCny
          ? formatCostTooltip(item.total_cost_usd, 'usd')
          : formatCostTooltip(item.total_cost_cny, 'cny');

        return [
          `<div style="font-weight:600;margin-bottom:4px;">${escapeChartHtml(item.day)}</div>`,
          `<div style="line-height:1.55;">`,
          `<div>总 Token：<strong>${item.total_tokens.toLocaleString('zh-CN')}</strong> <span style="opacity:0.72;">(输入 ${item.prompt_tokens.toLocaleString('zh-CN')} / 输出 ${item.completion_tokens.toLocaleString('zh-CN')})</span></div>`,
          `<div>费用：<strong>${escapeChartHtml(primaryCost)}</strong> <span style="opacity:0.72;">(≈ ${escapeChartHtml(secondaryCost)})</span></div>`,
          `<div style="opacity:0.82;">调用 ${item.call_count.toLocaleString('zh-CN')} 次 · 拦截 ${item.blocked_count.toLocaleString('zh-CN')} 次</div>`,
          `</div>`,
        ].join('');
      },
    },
    xAxis: {
      type: 'category',
      data: xLabels,
      axisLine: {
        lineStyle: { color: palette.gridLine },
      },
      axisTick: { show: false },
      axisLabel: {
        color: palette.textMuted,
        fontSize: 11,
        margin: 8,
        hideOverlap: true,
      },
    },
    yAxis: [
      {
        type: 'value',
        name: 'Token',
        min: 0,
        splitNumber: 4,
        nameTextStyle: {
          color: palette.textMuted,
          fontSize: 10,
          align: 'left',
        },
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: {
          color: palette.textMuted,
          fontSize: 10,
          formatter: (val: number) => formatCompactTokens(val),
        },
        splitLine: {
          lineStyle: {
            color: palette.gridLine,
            type: 'dashed',
          },
        },
      },
      {
        type: 'value',
        name: isCny ? 'CNY' : 'USD',
        min: 0,
        splitNumber: 4,
        nameTextStyle: {
          color: palette.textMuted,
          fontSize: 10,
          align: 'right',
        },
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: {
          color: palette.textMuted,
          fontSize: 10,
          formatter: (val: number) => formatCostAxis(val, props.currency),
        },
        splitLine: { show: false },
      },
    ],
    series: [
      {
        name: '总 Token',
        type: 'bar',
        yAxisIndex: 0,
        barMaxWidth: 22,
        itemStyle: {
          color: palette.accent,
          borderRadius: [4, 4, 0, 0],
        },
        data: tokenValues,
      },
      {
        name: costSeriesName,
        type: 'line',
        yAxisIndex: 1,
        smooth: 0.25,
        showSymbol: props.daily.length <= 14,
        symbol: 'circle',
        symbolSize: 6,
        itemStyle: {
          color: palette.costLine,
        },
        lineStyle: {
          color: palette.costLine,
          width: 2,
        },
        data: costValues,
      },
    ],
  };
}

useEChart<ChartOption>({
  containerEl,
  hasData: () => props.daily.length > 0,
  buildOption,
  watchSources: [() => props.daily, () => props.currency],
});
</script>

<template>
  <div class="w-full min-w-0">
    <div
      v-if="daily.length === 0"
      class="flex items-center justify-center rounded-lg border border-dashed border-[var(--ph-border)] text-xs text-[var(--ph-text-muted)]"
      :style="{ height: `${height}px` }"
    >
      暂无计费趋势数据
    </div>
    <div
      v-else
      ref="containerEl"
      role="img"
      aria-label="每日 AI Token 消耗与费用趋势图"
      class="w-full min-w-0 select-none"
      :style="{ height: `${height}px` }"
    />
  </div>
</template>

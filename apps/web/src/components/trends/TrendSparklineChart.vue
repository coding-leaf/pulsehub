<script setup lang="ts">
import * as echarts from 'echarts/core';
import { LineChart, type LineSeriesOption } from 'echarts/charts';
import {
  GridComponent,
  type GridComponentOption,
  TooltipComponent,
  type TooltipComponentOption,
} from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';
import { onMounted, onUnmounted, ref, watch } from 'vue';
import { useThemeStore } from '@/stores/theme';

echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer]);

type ChartOption = echarts.ComposeOption<
  LineSeriesOption | GridComponentOption | TooltipComponentOption
>;

export interface SparklinePoint {
  label: string;
  value: number;
  tooltipTitle?: string;
  tooltipLines?: string[];
}

interface Props {
  points: SparklinePoint[];
  height?: number;
  valueLabel?: string;
  ariaLabel?: string;
}

const props = withDefaults(defineProps<Props>(), {
  height: 156,
  valueLabel: '热度',
  ariaLabel: '热度趋势折线图',
});

const themeStore = useThemeStore();
const containerEl = ref<HTMLElement | null>(null);

let chart: echarts.ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;

function readThemePalette(): {
  accent: string;
  accentTop: string;
  accentBottom: string;
  gridLine: string;
  textMuted: string;
  surface: string;
  border: string;
  text: string;
} {
  const dark = themeStore.isDark;
  if (typeof window === 'undefined') {
    return {
      accent: dark ? '#3BA3B8' : '#1F7A8C',
      accentTop: dark ? 'rgba(59, 163, 184, 0.24)' : 'rgba(31, 122, 140, 0.20)',
      accentBottom: dark ? 'rgba(59, 163, 184, 0.01)' : 'rgba(31, 122, 140, 0.01)',
      gridLine: dark ? '#363B42' : '#E5E7EB',
      textMuted: dark ? '#868E96' : '#6B7280',
      surface: dark ? '#26292D' : '#FFFFFF',
      border: dark ? '#4A515A' : '#D1D5DB',
      text: dark ? '#F1F3F4' : '#111827',
    };
  }

  const styles = window.getComputedStyle(document.documentElement);
  const accent = styles.getPropertyValue('--ph-accent').trim() || (dark ? '#3BA3B8' : '#1F7A8C');
  const gridLine = styles.getPropertyValue('--ph-border').trim() || (dark ? '#363B42' : '#E5E7EB');
  const textMuted = styles.getPropertyValue('--ph-text-muted').trim() || (dark ? '#868E96' : '#6B7280');
  const surface = styles.getPropertyValue('--ph-surface').trim() || (dark ? '#26292D' : '#FFFFFF');
  const border = styles.getPropertyValue('--ph-border-strong').trim() || (dark ? '#4A515A' : '#D1D5DB');
  const text = styles.getPropertyValue('--ph-text').trim() || (dark ? '#F1F3F4' : '#111827');

  return {
    accent,
    accentTop: dark ? 'rgba(59, 163, 184, 0.24)' : 'rgba(31, 122, 140, 0.20)',
    accentBottom: dark ? 'rgba(59, 163, 184, 0.01)' : 'rgba(31, 122, 140, 0.01)',
    gridLine,
    textMuted,
    surface,
    border,
    text,
  };
}

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function renderChart(): void {
  if (!containerEl.value) return;
  if (props.points.length === 0) {
    chart?.clear();
    return;
  }

  if (!chart) {
    chart = echarts.init(containerEl.value);
  }

  const palette = readThemePalette();
  const labels = props.points.map((p) => p.label);
  const values = props.points.map((p) => p.value);

  const option: ChartOption = {
    animationDuration: 280,
    grid: {
      top: 10,
      right: 22,
      bottom: 22,
      left: 6,
      containLabel: true,
    },
    tooltip: {
      trigger: 'axis',
      confine: true,
      backgroundColor: palette.surface,
      borderColor: palette.border,
      borderWidth: 1,
      padding: [8, 10],
      textStyle: {
        color: palette.text,
        fontSize: 12,
      },
      axisPointer: {
        type: 'line',
        lineStyle: {
          color: palette.border,
          width: 1,
          type: 'dashed',
        },
      },
      formatter: (params: unknown) => {
        const list = Array.isArray(params) ? params : [params];
        const first = list[0] as { dataIndex?: number } | undefined;
        const idx = first?.dataIndex ?? -1;
        const pt = idx >= 0 ? props.points[idx] : undefined;
        if (!pt) return '';
        const header = escapeHtml(pt.tooltipTitle || pt.label);
        const lines =
          pt.tooltipLines && pt.tooltipLines.length > 0
            ? pt.tooltipLines.map((line) => `<div>${escapeHtml(line)}</div>`).join('')
            : `<div>${escapeHtml(props.valueLabel)}：<strong>${pt.value}</strong></div>`;
        return `<div style="font-weight:600;margin-bottom:4px;">${header}</div><div style="opacity:0.88;line-height:1.5;">${lines}</div>`;
      },
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: labels,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        color: palette.textMuted,
        fontSize: 10,
        margin: 8,
        hideOverlap: true,
      },
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      splitNumber: 3,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        color: palette.textMuted,
        fontSize: 10,
      },
      splitLine: {
        lineStyle: {
          color: palette.gridLine,
          type: 'dashed',
        },
      },
    },
    series: [
      {
        name: props.valueLabel,
        type: 'line',
        smooth: 0.32,
        showSymbol: props.points.length <= 8,
        symbol: 'circle',
        symbolSize: 5,
        data: values,
        itemStyle: {
          color: palette.accent,
        },
        lineStyle: {
          color: palette.accent,
          width: 2,
        },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: palette.accentTop },
            { offset: 1, color: palette.accentBottom },
          ]),
        },
      },
    ],
  };

  chart.setOption(option, true);
}

onMounted(() => {
  renderChart();
  if (containerEl.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      if (!chart || !containerEl.value) return;
      if (containerEl.value.clientWidth > 0 && containerEl.value.clientHeight > 0) {
        chart.resize();
      }
    });
    resizeObserver.observe(containerEl.value);
  }
});

watch(
  () => props.points,
  () => {
    renderChart();
  },
  { deep: true },
);

watch(
  () => themeStore.isDark,
  () => {
    renderChart();
  },
);

onUnmounted(() => {
  if (resizeObserver) {
    resizeObserver.disconnect();
    resizeObserver = null;
  }
  if (chart) {
    chart.dispose();
    chart = null;
  }
});
</script>

<template>
  <div
    ref="containerEl"
    role="img"
    :aria-label="ariaLabel"
    class="w-full select-none"
    :style="{ height: `${height}px` }"
  />
</template>

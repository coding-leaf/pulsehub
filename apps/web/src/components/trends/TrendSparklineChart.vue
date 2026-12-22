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
import { ref } from 'vue';
import { escapeChartHtml, useEChart, type ChartPalette } from '@/composables/useEChart';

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

const containerEl = ref<HTMLElement | null>(null);

function buildOption(palette: ChartPalette): ChartOption {
  const labels = props.points.map((p) => p.label);
  const values = props.points.map((p) => p.value);

  return {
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
        const header = escapeChartHtml(pt.tooltipTitle || pt.label);
        const lines =
          pt.tooltipLines && pt.tooltipLines.length > 0
            ? pt.tooltipLines.map((line) => `<div>${escapeChartHtml(line)}</div>`).join('')
            : `<div>${escapeChartHtml(props.valueLabel)}：<strong>${pt.value}</strong></div>`;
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
}

useEChart<ChartOption>({
  containerEl,
  hasData: () => props.points.length > 0,
  buildOption,
  watchSources: [() => props.points],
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

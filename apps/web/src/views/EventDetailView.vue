<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRoute } from 'vue-router';
import * as echarts from 'echarts';
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';

const route = useRoute();
const eventId = computed(() => String(route.params.id ?? 'unknown'));
const chartEl = ref<HTMLDivElement | null>(null);
let chartInstance: echarts.ECharts | null = null;

onMounted(() => {
  if (!chartEl.value) return;
  chartInstance = echarts.init(chartEl.value);
  chartInstance.setOption({
    title: {
      text: '30 天热度趋势图占位 (ECharts)',
      left: 'center',
      textStyle: { fontSize: 12, color: '#64748b', fontWeight: 500 },
    },
    grid: { left: 36, right: 20, top: 36, bottom: 24 },
    xAxis: { type: 'category', data: ['D-6', 'D-5', 'D-4', 'D-3', 'D-2', 'D-1', 'Today'] },
    yAxis: { type: 'value' },
    series: [{ type: 'line', smooth: true, data: [0, 0, 0, 0, 0, 0, 0] }],
  });
});

onUnmounted(() => {
  chartInstance?.dispose();
  chartInstance = null;
});
</script>

<template>
  <ViewPlaceholder
    :title="`事件脉络详情：${eventId}`"
    subtitle="展示多源拼图、关键数据卡、cite_id 逐句溯源时间线、30 天时序趋势与 Markdown 简报导出。"
    route-path="/events/:id"
    milestone="M5"
    :capabilities="[
      '多源客观拼图（国内垂直源 + 海外一手源视角对比）',
      '结构化关键数据卡与 cite_id 逐句可点击溯源',
      'MongoDB Time-Series 驱动的 30 天热度趋势图',
      '带溯源引用的 Markdown 简报一键导出',
    ]"
  >
    <div ref="chartEl" class="h-52 w-full rounded-lg border border-slate-200 bg-slate-50" />
  </ViewPlaceholder>
</template>

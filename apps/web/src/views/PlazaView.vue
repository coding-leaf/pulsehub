<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';

const defaultChannels = [
  { key: 'ai_tech', label: 'AI 与科技' },
  { key: 'business_industry', label: '商业与产业' },
  { key: 'policy_macro', label: '政策与宏观' },
  { key: 'global_pulse', label: '全球动态' },
  { key: 'general_hot', label: '综合热点' },
];
</script>

<template>
  <ViewPlaceholder
    title="公共垂直事件广场"
    subtitle="客观多源汇总、零 LLM 热点统计与可配置合规频道入口（不做辟谣裁定，严禁证券投顾）。"
    route-path="/"
    milestone="M5"
    :capabilities="[
      '首批 5 个可配置合规频道筛选与个人默认偏好',
      '多源事件聚簇卡片（含信源覆盖度与热度指标）',
      '零 LLM 实时热词榜与 Burst 突发感知',
      'Fail-Closed 安全网关过滤，拦截后绝不曝光',
    ]"
  >
    <div class="space-y-4">
      <div>
        <h3 class="text-xs font-semibold tracking-wider text-slate-500 uppercase">
          首批内置合规频道（配置驱动）
        </h3>
        <div class="mt-2 flex flex-wrap gap-2">
          <span
            v-for="ch in defaultChannels"
            :key="ch.key"
            class="rounded-full border border-slate-200 bg-white px-3 py-1 text-xs font-medium text-slate-700"
          >
            {{ ch.label }}
            <span class="ml-1 font-mono text-[11px] text-slate-400">{{ ch.key }}</span>
          </span>
        </div>
      </div>

      <div class="flex items-center justify-between rounded-lg border border-dashed border-slate-300 bg-slate-50 p-4">
        <div class="text-sm text-slate-600">
          Phase 0 占位示例：点击预览事件脉络详情页路由占位。
        </div>
        <RouterLink
          to="/events/demo-001"
          class="rounded-md bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900"
        >
          查看占位事件 /events/demo-001
        </RouterLink>
      </div>
    </div>
  </ViewPlaceholder>
</template>

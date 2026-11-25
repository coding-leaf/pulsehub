<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    badge="运营管理台 · 建设中"
    title="风控与运行观测后台"
    subtitle="面向平台管理员提供内容安全合规审计、信源采集健康度与每日模型预算状态观测。"
    :highlights="[
      '内容安全拦截统计与合规红线审核记录',
      '境内外信源采集延迟、连通状态与异常熔断监控',
      '每日摘要生成调用量与成本预算熔断开关',
      '后台异步任务队列积压与异常重试观测',
    ]"
  />
</template>

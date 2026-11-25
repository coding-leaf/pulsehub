<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    title="风控与可观测管理台"
    subtitle="统一观测 Stage-1 安全/禁投顾拦截、信源采集健康度（含代理与熔断）及每日 AI 预算熔断。"
    route-path="/admin"
    milestone="M7"
    :capabilities="[
      'Fail-Closed 安全网关拦截统计与投顾红线审计',
      '国内/海外信源采集延迟、代理使用与单源熔断状态',
      '全局 ai_budget_daily Token 消耗与预算熔断开关',
      'Redis Streams 积压与 DLQ 死信重放观测',
    ]"
  />
</template>

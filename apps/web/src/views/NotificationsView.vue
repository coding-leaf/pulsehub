<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    title="消息中心与推送渠道"
    subtitle="管理站内通知、飞书/钉钉/企微 Webhook、可选邮件以及个人专属雷达 RSS。"
    route-path="/notifications"
    milestone="M6"
    :capabilities="[
      '站内雷达命中消息流与已读状态管理',
      '飞书 / 钉钉 / 企业微信 Webhook 绑定与连通测试',
      '可选 SMTP 邮件提醒与个人专属 RSS Feed Token',
      '基于 delivery_logs.idempotency_key 的幂等防重投递记录',
    ]"
  />
</template>

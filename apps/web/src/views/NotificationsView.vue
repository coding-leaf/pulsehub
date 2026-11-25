<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    badge="即将开放"
    title="消息中心与订阅推送"
    subtitle="集中管理主题雷达的命中提醒，按你的阅读节奏投递到站内收件箱或常用协作工具。"
    :highlights="[
      '站内雷达命中消息流与一键已读归档',
      '支持飞书、钉钉与企业微信机器人提醒配置',
      '可选邮件摘要与个人专属 RSS 订阅地址',
      '自动合并同一事件的重复提醒，保持收件箱安静克制',
    ]"
  />
</template>

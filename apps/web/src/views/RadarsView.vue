<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    badge="即将开放"
    title="我的主题雷达"
    subtitle="订阅你长期关注的行业、企业或议题关键词，当多源报道形成新脉络时自动为你聚合追踪。"
    :highlights="[
      '按关键词、核心实体与自然语言描述创建个人追踪雷达',
      '支持中文关注词跨语言匹配海外一手科技与产业动态',
      '自定义频道范围与匹配灵敏度，过滤无关噪音',
      '命中事件后自动汇总最新进展并关联原句溯源',
    ]"
  />
</template>

<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    title="我的个人主题雷达"
    subtitle="配置关键词、实体与 bge-m3 跨语言语义描述，持续追踪关注话题。"
    route-path="/radars"
    milestone="M6"
    :capabilities="[
      '关键词 / 实体 + 语义向量混合匹配规则 CRUD',
      '中文雷达描述跨语言命中海外英文一手科技/商业事件',
      '匹配阈值与频道范围配置（受免费公测配额引擎保护）',
      '关联 Redis Streams pulse:radar_matches 实时触发推送',
    ]"
  />
</template>

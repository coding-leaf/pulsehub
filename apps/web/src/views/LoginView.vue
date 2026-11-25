<script setup lang="ts">
import ViewPlaceholder from '@/components/ViewPlaceholder.vue';
</script>

<template>
  <ViewPlaceholder
    title="登录与公测账号"
    subtitle="个人邮箱登录入口（底层预留 workspace_id）；公测期间限时全免费，仍受真实配额引擎保护。"
    route-path="/login"
    milestone="M2"
    :capabilities="[
      '邮箱验证码 / 密码登录与 JWT 会话签发',
      '新用户默认关注频道与个人 RSS Token 初始化',
      '免费公测期 quota_usage 配额余量展示',
      '未来 Pro 套餐切换与支付回调接口预留',
    ]"
  />
</template>

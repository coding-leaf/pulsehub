<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useHealthStore } from '@/stores/health';

const healthStore = useHealthStore();

const navLinks = [
  { to: '/', label: '事件广场' },
  { to: '/events/demo-001', label: '脉络示例' },
  { to: '/radars', label: '我的雷达' },
  { to: '/notifications', label: '消息中心' },
  { to: '/admin', label: '风控后台' },
  { to: '/login', label: '登录' },
];

const statusBadge = computed(() => {
  switch (healthStore.state) {
    case 'online':
      return {
        label: `API UP (${healthStore.payload?.version ?? 'v0.1'})`,
        cls: 'border-emerald-200 bg-emerald-50 text-emerald-800',
        dot: 'bg-emerald-500',
      };
    case 'checking':
      return {
        label: '探测 /api/v1/health...',
        cls: 'border-amber-200 bg-amber-50 text-amber-800',
        dot: 'bg-amber-500',
      };
    case 'offline':
      return {
        label: `API 离线 (${healthStore.errorMessage ?? 'unreachable'})`,
        cls: 'border-rose-200 bg-rose-50 text-rose-800',
        dot: 'bg-rose-500',
      };
    default:
      return {
        label: '未探测',
        cls: 'border-slate-200 bg-slate-100 text-slate-700',
        dot: 'bg-slate-400',
      };
  }
});

onMounted(() => {
  void healthStore.probe();
});
</script>

<template>
  <div class="flex min-h-dvh flex-col">
    <header class="border-b border-slate-200 bg-white">
      <div class="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-4 py-3 sm:px-6">
        <RouterLink
          to="/"
          class="flex items-center gap-2 font-semibold text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900"
        >
          <span class="inline-flex h-7 w-7 items-center justify-center rounded-lg bg-slate-900 text-xs font-bold text-white">
            PH
          </span>
          <span>PulseHub 脉络智汇</span>
        </RouterLink>

        <nav aria-label="Primary" class="flex flex-wrap items-center gap-1 sm:gap-2">
          <RouterLink
            v-for="link in navLinks"
            :key="link.to"
            :to="link.to"
            class="border-b-2 border-transparent px-2.5 py-1.5 text-sm font-medium text-slate-600 transition-colors hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900"
            exact-active-class="border-slate-900 text-slate-950 font-semibold"
          >
            {{ link.label }}
          </RouterLink>
        </nav>

        <button
          type="button"
          :class="['inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-medium transition-opacity hover:opacity-85 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900', statusBadge.cls]"
          title="点击重新探测 /api/v1/health"
          @click="healthStore.probe()"
        >
          <span :class="['h-2 w-2 rounded-full', statusBadge.dot]" aria-hidden="true" />
          <span>{{ statusBadge.label }}</span>
        </button>
      </div>
    </header>

    <main class="mx-auto w-full max-w-6xl flex-1 px-4 py-8 sm:px-6">
      <RouterView />
    </main>

    <footer class="border-t border-slate-200 bg-white py-4 text-center text-xs text-slate-500">
      PulseHub V1 Foundation · 仅提供客观多源事件脉络汇总与主题雷达，不做辟谣/真伪裁定，严禁任何证券投顾与个股推荐。
    </footer>
  </div>
</template>

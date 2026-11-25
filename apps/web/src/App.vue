<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useRoute } from 'vue-router';
import { useHealthStore } from '@/stores/health';
import { useThemeStore } from '@/stores/theme';

const route = useRoute();
const healthStore = useHealthStore();
const themeStore = useThemeStore();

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
        cls: 'border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-800/70 dark:bg-emerald-950/50 dark:text-emerald-300',
        dot: 'bg-emerald-500',
      };
    case 'checking':
      return {
        label: '探测 /api/v1/health...',
        cls: 'border-amber-200 bg-amber-50 text-amber-800 dark:border-amber-800/70 dark:bg-amber-950/50 dark:text-amber-300',
        dot: 'bg-amber-500',
      };
    case 'offline':
      return {
        label: `API 离线 (${healthStore.errorMessage ?? 'unreachable'})`,
        cls: 'border-rose-200 bg-rose-50 text-rose-800 dark:border-rose-800/70 dark:bg-rose-950/50 dark:text-rose-300',
        dot: 'bg-rose-500',
      };
    default:
      return {
        label: '未探测',
        cls: 'border-slate-200 bg-slate-100 text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300',
        dot: 'bg-slate-400',
      };
  }
});

onMounted(() => {
  void healthStore.probe();
});
</script>

<template>
  <div class="flex min-h-dvh flex-col bg-slate-50 text-slate-900 dark:bg-slate-950 dark:text-slate-100">
    <header class="border-b border-slate-200 bg-white dark:border-slate-800 dark:bg-slate-900">
      <div class="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-4 py-3 sm:px-6">
        <RouterLink
          to="/"
          class="flex items-center gap-2 font-semibold text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:text-slate-100 dark:focus-visible:outline-slate-100"
        >
          <span
            class="inline-flex h-7 w-7 items-center justify-center rounded-lg bg-slate-900 text-xs font-bold text-white dark:bg-slate-100 dark:text-slate-900"
          >
            PH
          </span>
          <span>PulseHub 脉络智汇</span>
        </RouterLink>

        <nav aria-label="Primary" class="flex flex-wrap items-center gap-1 sm:gap-2">
          <RouterLink
            v-for="link in navLinks"
            :key="link.to"
            :to="link.to"
            :class="[
              'border-b-2 px-2.5 py-1.5 text-sm transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:focus-visible:outline-slate-100',
              route.path === link.to
                ? 'border-slate-900 font-semibold text-slate-950 dark:border-slate-100 dark:text-white'
                : 'border-transparent font-medium text-slate-600 hover:text-slate-950 dark:text-slate-400 dark:hover:text-white',
            ]"
          >
            {{ link.label }}
          </RouterLink>
        </nav>

        <div class="flex items-center gap-2">
          <button
            type="button"
            :aria-pressed="themeStore.isDark"
            :aria-label="themeStore.isDark ? '切换为浅色主题' : '切换为深色主题'"
            class="inline-flex items-center gap-1.5 rounded-full border border-slate-200 bg-slate-50 px-3 py-1 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200 dark:hover:bg-slate-700 dark:focus-visible:outline-slate-100"
            @click="themeStore.toggle()"
          >
            <svg
              v-if="themeStore.isDark"
              class="h-3.5 w-3.5"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="4" />
              <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41" />
            </svg>
            <svg
              v-else
              class="h-3.5 w-3.5"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              aria-hidden="true"
            >
              <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
            </svg>
            <span>{{ themeStore.isDark ? '深色' : '浅色' }}</span>
          </button>

          <button
            type="button"
            :class="[
              'inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-medium transition-opacity hover:opacity-85 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900 dark:focus-visible:outline-slate-100',
              statusBadge.cls,
            ]"
            title="点击重新探测 /api/v1/health"
            @click="healthStore.probe()"
          >
            <span :class="['h-2 w-2 rounded-full', statusBadge.dot]" aria-hidden="true" />
            <span>{{ statusBadge.label }}</span>
          </button>
        </div>
      </div>
    </header>

    <main class="mx-auto w-full max-w-6xl flex-1 px-4 py-8 sm:px-6">
      <RouterView />
    </main>

    <footer class="border-t border-slate-200 bg-white py-4 text-center text-xs text-slate-500 dark:border-slate-800 dark:bg-slate-900 dark:text-slate-400">
      PulseHub V1 · 仅提供客观多源事件脉络汇总与主题雷达，不做辟谣/真伪裁定，严禁任何证券投顾与个股推荐。
    </footer>
  </div>
</template>

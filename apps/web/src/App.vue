<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useRoute } from 'vue-router';
import { useHealthStore } from '@/stores/health';
import { useThemeStore } from '@/stores/theme';

const route = useRoute();
const healthStore = useHealthStore();
const themeStore = useThemeStore();

interface NavItem {
  to: string;
  label: string;
  matchPrefix?: string;
  icon: 'compass' | 'radar' | 'bell';
}

const primaryNav: NavItem[] = [
  { to: '/', label: '探索', matchPrefix: '/events', icon: 'compass' },
  { to: '/radars', label: '雷达', icon: 'radar' },
  { to: '/notifications', label: '消息', icon: 'bell' },
];

function isNavActive(item: NavItem): boolean {
  if (route.path === item.to) return true;
  if (item.matchPrefix && route.path.startsWith(item.matchPrefix)) return true;
  return false;
}

const healthDotClass = computed(() => {
  switch (healthStore.state) {
    case 'online':
      return 'bg-[var(--ph-success)]';
    case 'checking':
      return 'bg-[var(--ph-warning)] animate-pulse';
    case 'offline':
      return 'bg-[var(--ph-danger)]';
    default:
      return 'bg-[var(--ph-text-muted)]';
  }
});

const healthTitle = computed(() => {
  if (healthStore.state === 'online') {
    return `后端服务在线 (${healthStore.payload?.version ?? 'v0.1'}) · 点击刷新`;
  }
  if (healthStore.state === 'offline') {
    return `后端服务离线 (${healthStore.errorMessage ?? 'unreachable'}) · 点击重试`;
  }
  return '点击探测服务状态';
});

onMounted(() => {
  void healthStore.probe();
});
</script>

<template>
  <div class="flex min-h-dvh flex-col bg-[var(--ph-bg)] text-[var(--ph-text)] sm:flex-row">
    <!-- Real Perplexity-Style 64px Slim Icon Rail (Always visible on sm >= 640px, incl. split-pane) -->
    <aside
      class="hidden sm:fixed sm:inset-y-0 sm:left-0 sm:z-30 sm:flex sm:w-16 sm:flex-col sm:items-center sm:justify-between sm:border-r sm:border-[var(--ph-border)] sm:bg-[var(--ph-surface)] sm:py-4"
    >
      <!-- Top Brand Mark + Primary Icon Navigation -->
      <div class="flex w-full flex-col items-center gap-5">
        <RouterLink
          to="/"
          aria-label="PulseHub 首页"
          title="PulseHub 脉络智汇"
          class="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
        >
          <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" aria-hidden="true">
            <circle cx="12" cy="12" r="3" />
            <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
          </svg>
        </RouterLink>

        <nav aria-label="Primary" class="flex w-full flex-col items-center gap-1.5 px-1.5">
          <RouterLink
            v-for="item in primaryNav"
            :key="item.to"
            :to="item.to"
            :aria-current="isNavActive(item) ? 'page' : undefined"
            :class="[
              'relative flex w-full flex-col items-center gap-1 rounded-xl py-2 text-[10px] transition-colors',
              isNavActive(item)
                ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'font-medium text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
            ]"
          >
            <span
              v-if="isNavActive(item)"
              class="absolute inset-y-2 left-0 w-[3px] rounded-r-full bg-[var(--ph-accent)]"
              aria-hidden="true"
            />
            <svg
              v-if="item.icon === 'compass'"
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="9" />
              <polygon points="15.8 8.2 13.7 13.7 8.2 15.8 10.3 10.3 15.8 8.2" />
            </svg>
            <svg
              v-else-if="item.icon === 'radar'"
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="9" />
              <circle cx="12" cy="12" r="5" />
              <path d="M12 12l5-5" />
            </svg>
            <svg
              v-else
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
              <path d="M13.73 21a2 2 0 0 1-3.46 0" />
            </svg>
            <span>{{ item.label }}</span>
          </RouterLink>
        </nav>
      </div>

      <!-- Bottom Compact Utility Icons -->
      <div class="flex flex-col items-center gap-2">
        <button
          type="button"
          :aria-pressed="themeStore.isDark"
          :aria-label="themeStore.isDark ? '切换为浅色主题' : '切换为深色主题'"
          :title="themeStore.isDark ? '切换浅色主题' : '切换深色主题'"
          class="inline-flex h-9 w-9 items-center justify-center rounded-xl text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
          @click="themeStore.toggle()"
        >
          <svg
            v-if="themeStore.isDark"
            class="h-[18px] w-[18px]"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.9"
            aria-hidden="true"
          >
            <circle cx="12" cy="12" r="4" />
            <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41" />
          </svg>
          <svg
            v-else
            class="h-[18px] w-[18px]"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.9"
            aria-hidden="true"
          >
            <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
          </svg>
        </button>

        <RouterLink
          to="/login"
          :aria-current="route.path === '/login' ? 'page' : undefined"
          aria-label="账号登录"
          title="账号登录"
          :class="[
            'inline-flex h-9 w-9 items-center justify-center rounded-xl border transition-colors',
            route.path === '/login'
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
          ]"
        >
          <svg class="h-[17px] w-[17px]" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
            <circle cx="12" cy="8" r="4" />
            <path d="M4 20c1.6-3.6 4.7-5.5 8-5.5s6.4 1.9 8 5.5" />
          </svg>
        </RouterLink>

        <RouterLink
          to="/admin"
          :aria-current="route.path === '/admin' ? 'page' : undefined"
          aria-label="管理入口"
          title="管理入口"
          :class="[
            'inline-flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text-secondary)]',
            route.path === '/admin' ? 'bg-[var(--ph-surface-subtle)] text-[var(--ph-accent)]' : '',
          ]"
        >
          <svg class="h-3.5 w-3.5" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="M12 3l7 4v5c0 5-3.5 8-7 9-3.5-1-7-4-7-9V7l7-4z" />
          </svg>
        </RouterLink>
      </div>
    </aside>

    <!-- Compact Mobile Header (< 640px only) -->
    <header class="sticky top-0 z-30 border-b border-[var(--ph-border)] bg-[var(--ph-surface)] px-4 py-2.5 sm:hidden">
      <div class="flex items-center justify-between gap-3">
        <RouterLink to="/" class="flex items-center gap-2 font-semibold text-[var(--ph-text)]">
          <span class="inline-flex h-7 w-7 items-center justify-center rounded-lg bg-[var(--ph-accent-soft)] text-xs font-bold text-[var(--ph-accent)]">
            PH
          </span>
          <span class="text-sm">PulseHub</span>
        </RouterLink>

        <nav aria-label="Primary" class="flex items-center gap-1">
          <RouterLink
            v-for="item in primaryNav"
            :key="item.to"
            :to="item.to"
            :aria-current="isNavActive(item) ? 'page' : undefined"
            :class="[
              'rounded-lg px-2.5 py-1 text-xs',
              isNavActive(item)
                ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'font-medium text-[var(--ph-text-secondary)]',
            ]"
          >
            {{ item.label }}
          </RouterLink>
        </nav>

        <button
          type="button"
          :aria-pressed="themeStore.isDark"
          :aria-label="themeStore.isDark ? '切换为浅色主题' : '切换为深色主题'"
          class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-xs text-[var(--ph-text-secondary)]"
          @click="themeStore.toggle()"
        >
          {{ themeStore.isDark ? '浅' : '深' }}
        </button>
      </div>
    </header>

    <!-- Right Main Content Canvas -->
    <div class="flex min-h-dvh flex-1 flex-col sm:pl-16">
      <main class="mx-auto w-full max-w-[1140px] flex-1 px-4 py-8 sm:px-8 sm:py-10">
        <RouterView />
      </main>

      <footer class="border-t border-[var(--ph-border)] px-6 py-4">
        <div class="mx-auto flex max-w-[1140px] flex-wrap items-center justify-between gap-3 text-[11px] text-[var(--ph-text-muted)]">
          <p>PulseHub 脉络智汇 · 客观热点摘要与主题追踪，不做真伪裁定，严禁任何证券投顾与个股推荐。</p>

          <button
            type="button"
            class="inline-flex items-center gap-1.5 transition-colors hover:text-[var(--ph-text-secondary)]"
            :title="healthTitle"
            @click="healthStore.probe()"
          >
            <span :class="['h-1.5 w-1.5 rounded-full', healthDotClass]" aria-hidden="true" />
            <span>{{ healthStore.state === 'online' ? '服务在线' : healthStore.state === 'offline' ? '服务离线' : '探测状态' }}</span>
          </button>
        </div>
      </footer>
    </div>
  </div>
</template>

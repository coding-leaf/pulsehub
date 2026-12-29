<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { useHealthStore } from '@/stores/health';
import { useThemeStore } from '@/stores/theme';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const healthStore = useHealthStore();
const themeStore = useThemeStore();

const accountMenuOpen = ref(false);
const railAccountContainer = ref<HTMLElement | null>(null);
const mobileAccountContainer = ref<HTMLElement | null>(null);

const isStandaloneShare = computed(
  () => route.name === 'public-share' || Boolean(route.meta.standalone),
);

interface NavItem {
  to: string;
  label: string;
  matchPrefixes?: string[];
  icon: 'compass' | 'radar' | 'bookmark' | 'document' | 'globe' | 'bell';
}

const primaryNav: NavItem[] = [
  { to: '/', label: '广场', matchPrefixes: ['/events', '/topics'], icon: 'compass' },
  { to: '/radars', label: '雷达', matchPrefixes: ['/radars'], icon: 'radar' },
  { to: '/library', label: '情报库', matchPrefixes: ['/library'], icon: 'bookmark' },
  { to: '/reports', label: '研报', matchPrefixes: ['/reports'], icon: 'document' },
  { to: '/notifications', label: '消息', icon: 'bell' },
];

const desktopLoopNav: NavItem[] = [
  { to: '/', label: '广场', matchPrefixes: ['/events', '/topics'], icon: 'compass' },
  { to: '/radars', label: '雷达', matchPrefixes: ['/radars'], icon: 'radar' },
  { to: '/library', label: '情报库', matchPrefixes: ['/library'], icon: 'bookmark' },
  { to: '/reports', label: '研报', matchPrefixes: ['/reports'], icon: 'document' },
];

const desktopUtilityNav: NavItem[] = [
  { to: '/sources', label: '信源', matchPrefixes: ['/sources'], icon: 'globe' },
  { to: '/notifications', label: '消息', icon: 'bell' },
];

function isNavActive(item: NavItem): boolean {
  if (route.path === item.to) return true;
  if (item.matchPrefixes?.some((prefix) => route.path.startsWith(prefix))) return true;
  return false;
}

const unreadBadgeText = computed(() => {
  if (!authStore.isAuthenticated || authStore.unreadCount <= 0) return '';
  return authStore.unreadCount > 99 ? '99+' : String(authStore.unreadCount);
});

const userInitial = computed(() => authStore.userInitial);

const userPlanLabel = computed(() => authStore.planTierLabel);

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
    return '服务运行正常 · 点击刷新';
  }
  if (healthStore.state === 'offline') {
    return '服务暂时离线 · 点击重试';
  }
  return '点击检查服务状态';
});

function toggleAccountMenu(): void {
  accountMenuOpen.value = !accountMenuOpen.value;
}

function closeAccountMenu(): void {
  accountMenuOpen.value = false;
}

async function handleLogout(): Promise<void> {
  accountMenuOpen.value = false;
  await authStore.logout();
  if (route.meta.requiresAuth) {
    await router.push({ path: '/' });
  }
}

function handleDocumentClick(ev: MouseEvent): void {
  if (!accountMenuOpen.value) return;
  const target = ev.target as Node | null;
  if (!target) return;
  if (railAccountContainer.value?.contains(target)) return;
  if (mobileAccountContainer.value?.contains(target)) return;
  accountMenuOpen.value = false;
}

function handleDocumentKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && accountMenuOpen.value) {
    accountMenuOpen.value = false;
  }
}

watch(
  () => route.fullPath,
  () => {
    accountMenuOpen.value = false;
  },
);

onMounted(() => {
  void healthStore.probe();
  document.addEventListener('click', handleDocumentClick);
  document.addEventListener('keydown', handleDocumentKeydown);
});

onUnmounted(() => {
  document.removeEventListener('click', handleDocumentClick);
  document.removeEventListener('keydown', handleDocumentKeydown);
});
</script>

<template>
  <div v-if="isStandaloneShare" class="min-h-dvh bg-[var(--ph-bg)] text-[var(--ph-text)]">
    <RouterView />
  </div>
  <div v-else class="flex min-h-dvh flex-col bg-[var(--ph-bg)] text-[var(--ph-text)] sm:flex-row">
    <!-- Real Perplexity-Style 64px Slim Icon Rail (Always visible on sm >= 640px, incl. split-pane) -->
    <aside
      class="ph-no-print hidden sm:fixed sm:inset-y-0 sm:left-0 sm:z-30 sm:flex sm:w-16 sm:flex-col sm:items-center sm:justify-between sm:border-r sm:border-[var(--ph-border)] sm:bg-[var(--ph-surface)] sm:py-4"
    >
      <!-- Top Brand Mark + Primary Icon Navigation -->
      <div class="flex w-full flex-col items-center gap-5">
        <RouterLink
          to="/"
          aria-label="PulseHub 首页"
          title="PulseHub 脉络智汇"
          class="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
        >
          <svg
            class="h-4 w-4"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2.2"
            aria-hidden="true"
          >
            <circle cx="12" cy="12" r="3" />
            <path
              d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"
            />
          </svg>
        </RouterLink>

        <nav aria-label="Primary" class="flex w-full flex-col items-center gap-1.5 px-1.5">
          <RouterLink
            v-for="item in desktopLoopNav"
            :key="item.to"
            :to="item.to"
            :aria-current="isNavActive(item) ? 'page' : undefined"
            :class="[
              'relative flex w-full flex-col items-center gap-1 rounded-xl py-2 text-xs whitespace-nowrap transition-colors',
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
            <span class="relative inline-flex items-center justify-center">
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
                v-else-if="item.icon === 'bookmark'"
                class="h-[18px] w-[18px]"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.9"
                aria-hidden="true"
              >
                <path d="M6 4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v18l-7-4-7 4V4z" />
              </svg>
              <svg
                v-else-if="item.icon === 'document'"
                class="h-[18px] w-[18px]"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.9"
                aria-hidden="true"
              >
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                <path d="M14 2v6h6M8 13h8M8 17h6" />
              </svg>
            </span>
            <span>{{ item.label }}</span>
          </RouterLink>

          <div
            class="my-1 w-8 border-t border-[var(--ph-border)]"
            aria-hidden="true"
          />

          <RouterLink
            v-for="item in desktopUtilityNav"
            :key="item.to"
            :to="item.to"
            :aria-current="isNavActive(item) ? 'page' : undefined"
            :class="[
              'relative flex w-full flex-col items-center gap-1 rounded-xl py-2 text-xs whitespace-nowrap transition-colors',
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
            <span class="relative inline-flex items-center justify-center">
              <svg
                v-if="item.icon === 'globe'"
                class="h-[18px] w-[18px]"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.9"
                aria-hidden="true"
              >
                <circle cx="12" cy="12" r="9" />
                <path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18" />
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
              <span
                v-if="item.icon === 'bell' && unreadBadgeText"
                class="ph-tabular absolute -top-1.5 -right-2.5 flex h-4 min-w-[16px] items-center justify-center rounded-full bg-[var(--ph-danger)] px-1 text-[9px] font-semibold leading-none text-[var(--ph-on-danger)]"
              >
                {{ unreadBadgeText }}
              </span>
            </span>
            <span>{{ item.label }}</span>
          </RouterLink>

          <RouterLink
            v-if="authStore.isAdmin"
            to="/admin"
            :aria-current="route.path === '/admin' ? 'page' : undefined"
            :class="[
              'relative flex w-full flex-col items-center gap-1 rounded-xl py-2 text-xs whitespace-nowrap transition-colors',
              route.path === '/admin'
                ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                : 'font-medium text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
            ]"
          >
            <span
              v-if="route.path === '/admin'"
              class="absolute inset-y-2 left-0 w-[3px] rounded-r-full bg-[var(--ph-accent)]"
              aria-hidden="true"
            />
            <svg
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <path d="M12 3l7 4v5c0 5-3.5 8-7 9-3.5-1-7-4-7-9V7l7-4z" />
            </svg>
            <span>管理</span>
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
            <path
              d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41"
            />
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
          v-if="!authStore.isAuthenticated"
          to="/login"
          :aria-current="route.path === '/login' ? 'page' : undefined"
          aria-label="登录"
          title="登录账号"
          :class="[
            'flex w-12 flex-col items-center gap-0.5 rounded-xl border py-1.5 text-[11px] font-medium transition-colors',
            route.path === '/login'
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
          ]"
        >
          <svg
            class="h-4 w-4"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.9"
            aria-hidden="true"
          >
            <circle cx="12" cy="8" r="4" />
            <path d="M4 20c1.6-3.6 4.7-5.5 8-5.5s6.4 1.9 8 5.5" />
          </svg>
          <span>登录</span>
        </RouterLink>

        <div v-else ref="railAccountContainer" class="relative">
          <button
            type="button"
            :aria-expanded="accountMenuOpen"
            aria-haspopup="menu"
            :aria-label="`账号菜单：${authStore.user?.display_name || authStore.user?.email}`"
            :title="authStore.user?.display_name || authStore.user?.email"
            class="inline-flex h-9 w-9 items-center justify-center rounded-full border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
            @click="toggleAccountMenu"
          >
            {{ userInitial }}
          </button>

          <div
            v-if="accountMenuOpen"
            role="menu"
            class="ph-card absolute bottom-0 left-full z-40 ml-2.5 w-60 rounded-xl p-3.5 shadow-sm"
          >
            <div
              class="flex items-start justify-between gap-2 border-b border-[var(--ph-border)] pb-2.5"
            >
              <div class="min-w-0">
                <p class="truncate text-sm font-semibold text-[var(--ph-text)]">
                  {{ authStore.user?.display_name || 'PulseHub 用户' }}
                </p>
                <p class="truncate text-xs text-[var(--ph-text-muted)]">
                  {{ authStore.user?.email }}
                </p>
              </div>
              <span
                class="shrink-0 rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ph-accent)]"
              >
                {{ userPlanLabel }}
              </span>
            </div>

            <div class="mt-2.5 flex flex-col gap-1">
              <RouterLink
                to="/account"
                role="menuitem"
                :class="[
                  'rounded-lg px-2.5 py-1.5 text-xs transition-colors',
                  route.path === '/account'
                    ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                ]"
                @click="closeAccountMenu"
              >
                账户与配额
              </RouterLink>
              <RouterLink
                to="/radars"
                role="menuitem"
                class="rounded-lg px-2.5 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
                @click="closeAccountMenu"
              >
                我的雷达
              </RouterLink>
              <RouterLink
                to="/library"
                role="menuitem"
                class="rounded-lg px-2.5 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
                @click="closeAccountMenu"
              >
                情报库
              </RouterLink>
              <RouterLink
                to="/reports"
                role="menuitem"
                class="rounded-lg px-2.5 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
                @click="closeAccountMenu"
              >
                研报中心
              </RouterLink>
              <RouterLink
                to="/notifications"
                role="menuitem"
                class="flex items-center justify-between rounded-lg px-2.5 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
                @click="closeAccountMenu"
              >
                <span>消息</span>
                <span
                  v-if="unreadBadgeText"
                  class="ph-tabular text-[11px] font-medium text-[var(--ph-accent)]"
                >
                  {{ unreadBadgeText }} 条未读
                </span>
              </RouterLink>
              <button
                type="button"
                role="menuitem"
                class="mt-1 w-full rounded-lg border border-[var(--ph-border)] px-2.5 py-1.5 text-left text-xs font-medium text-[var(--ph-danger)] transition-colors hover:bg-[var(--ph-danger-soft)]"
                @click="handleLogout"
              >
                退出登录
              </button>
            </div>
          </div>
        </div>
      </div>
    </aside>

    <!-- Compact Mobile Header (< 640px only) -->
    <header
      class="ph-no-print sticky top-0 z-30 border-b border-[var(--ph-border)] bg-[var(--ph-surface)] px-4 py-2 sm:hidden"
    >
      <div class="flex items-center justify-between gap-3">
        <RouterLink
          to="/"
          class="inline-flex min-h-9 items-center gap-2 font-semibold text-[var(--ph-text)]"
        >
          <span
            class="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]"
          >
            <svg
              class="h-4 w-4"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2.2"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="3" />
              <path
                d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"
              />
            </svg>
          </span>
          <span class="text-sm tracking-tight">PulseHub</span>
        </RouterLink>

        <div class="flex items-center gap-2">
          <RouterLink
            v-if="!authStore.isAuthenticated"
            to="/sources"
            :aria-current="route.path.startsWith('/sources') ? 'page' : undefined"
            aria-label="信源目录"
            title="信源目录"
            :class="[
              'inline-flex h-9 w-9 items-center justify-center rounded-xl border transition-colors',
              route.path.startsWith('/sources')
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
            ]"
          >
            <svg
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="9" />
              <path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18" />
            </svg>
          </RouterLink>

          <button
            type="button"
            :aria-pressed="themeStore.isDark"
            :aria-label="themeStore.isDark ? '切换为浅色主题' : '切换为深色主题'"
            :title="themeStore.isDark ? '切换浅色主题' : '切换深色主题'"
            class="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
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
              <path
                d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41"
              />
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
            v-if="!authStore.isAuthenticated"
            to="/login"
            :aria-current="route.path === '/login' ? 'page' : undefined"
            class="inline-flex h-9 items-center justify-center rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
          >
            登录
          </RouterLink>

          <div v-else ref="mobileAccountContainer" class="relative">
            <button
              type="button"
              :aria-expanded="accountMenuOpen"
              aria-haspopup="menu"
              :aria-label="`账号菜单：${authStore.user?.display_name || authStore.user?.email}`"
              class="inline-flex h-9 w-9 items-center justify-center rounded-full border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
              @click="toggleAccountMenu"
            >
              {{ userInitial }}
            </button>

            <div
              v-if="accountMenuOpen"
              role="menu"
              class="ph-card absolute right-0 top-full z-40 mt-2 w-56 rounded-xl p-3 shadow-sm"
            >
              <div class="border-b border-[var(--ph-border)] pb-2">
                <p class="truncate text-xs font-semibold text-[var(--ph-text)]">
                  {{ authStore.user?.display_name || 'PulseHub 用户' }}
                </p>
                <p class="truncate text-[11px] text-[var(--ph-text-muted)]">
                  {{ authStore.user?.email }} · {{ userPlanLabel }}
                </p>
              </div>
              <div class="mt-2 flex flex-col gap-1">
                <RouterLink
                  to="/account"
                  role="menuitem"
                  :class="[
                    'rounded-lg px-2.5 py-2 text-xs transition-colors',
                    route.path === '/account'
                      ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                      : 'text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                  ]"
                  @click="closeAccountMenu"
                >
                  账户与配额
                </RouterLink>
                <RouterLink
                  to="/sources"
                  role="menuitem"
                  :class="[
                    'rounded-lg px-2.5 py-2 text-xs transition-colors',
                    route.path.startsWith('/sources')
                      ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                      : 'text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                  ]"
                  @click="closeAccountMenu"
                >
                  信源目录
                </RouterLink>
                <RouterLink
                  to="/reports"
                  role="menuitem"
                  :class="[
                    'rounded-lg px-2.5 py-2 text-xs transition-colors',
                    route.path.startsWith('/reports')
                      ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                      : 'text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                  ]"
                  @click="closeAccountMenu"
                >
                  研报中心
                </RouterLink>
                <RouterLink
                  v-if="authStore.isAdmin"
                  to="/admin"
                  role="menuitem"
                  :class="[
                    'rounded-lg px-2.5 py-2 text-xs transition-colors',
                    route.path === '/admin'
                      ? 'bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                      : 'text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]',
                  ]"
                  @click="closeAccountMenu"
                >
                  管理控制台
                </RouterLink>
                <button
                  type="button"
                  role="menuitem"
                  class="mt-1 w-full rounded-lg border border-[var(--ph-border)] px-2.5 py-2 text-left text-xs font-medium text-[var(--ph-danger)] hover:bg-[var(--ph-danger-soft)]"
                  @click="handleLogout"
                >
                  退出登录
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </header>

    <!-- Fixed Mobile Bottom Navigation (< 640px only) -->
    <nav
      aria-label="Primary"
      class="ph-no-print fixed inset-x-0 bottom-0 z-30 border-t border-[var(--ph-border)] bg-[var(--ph-surface)] pb-[env(safe-area-inset-bottom)] sm:hidden"
    >
      <div class="grid grid-cols-5">
        <RouterLink
          v-for="item in primaryNav"
          :key="`mobile-${item.to}`"
          :to="item.to"
          :aria-current="isNavActive(item) ? 'page' : undefined"
          :class="[
            'relative flex min-h-[52px] flex-col items-center justify-center gap-0.5 px-0.5 py-1.5 text-xs whitespace-nowrap transition-colors',
            isNavActive(item)
              ? 'bg-[var(--ph-accent-soft)]/60 font-semibold text-[var(--ph-accent)]'
              : 'font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
        >
          <span
            v-if="isNavActive(item)"
            class="absolute inset-x-3 top-0 h-[2px] rounded-b-full bg-[var(--ph-accent)]"
            aria-hidden="true"
          />
          <span class="relative inline-flex items-center justify-center">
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
              v-else-if="item.icon === 'bookmark'"
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <path d="M6 4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v18l-7-4-7 4V4z" />
            </svg>
            <svg
              v-else-if="item.icon === 'document'"
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
              <path d="M14 2v6h6M8 13h8M8 17h6" />
            </svg>
            <svg
              v-else-if="item.icon === 'globe'"
              class="h-[18px] w-[18px]"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.9"
              aria-hidden="true"
            >
              <circle cx="12" cy="12" r="9" />
              <path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18" />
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
            <span
              v-if="item.icon === 'bell' && unreadBadgeText"
              class="ph-tabular absolute -top-1.5 -right-2.5 flex h-4 min-w-[16px] items-center justify-center rounded-full bg-[var(--ph-danger)] px-1 text-[9px] font-semibold leading-none text-[var(--ph-on-danger)]"
            >
              {{ unreadBadgeText }}
            </span>
          </span>
          <span class="leading-tight">{{ item.label }}</span>
        </RouterLink>
      </div>
    </nav>

    <!-- Right Main Content Canvas -->
    <div
      class="flex min-h-dvh flex-1 flex-col pb-[calc(4.5rem+env(safe-area-inset-bottom))] sm:pb-0 sm:pl-16 print:pl-0 print:pb-0"
    >
      <main class="mx-auto w-full min-w-0 max-w-[1200px] flex-1 px-4 py-8 sm:px-8 sm:py-10 print:max-w-none print:p-0">
        <div
          v-if="authStore.hasTransientHydrateError"
          role="alert"
          class="ph-no-print mb-6 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-warning)]/40 bg-[var(--ph-warning-soft)] px-4 py-2.5 text-xs text-[var(--ph-warning)]"
        >
          <span>{{ authStore.hydrateError }}</span>
          <button
            type="button"
            class="rounded-md border border-[var(--ph-warning)]/40 bg-[var(--ph-surface)] px-3 py-1 font-medium text-[var(--ph-text)] hover:border-[var(--ph-accent)]"
            :disabled="authStore.loading"
            @click="authStore.hydrate()"
          >
            {{ authStore.loading ? '重试中…' : '重试连接' }}
          </button>
        </div>
        <RouterView />
      </main>

      <footer class="ph-no-print border-t border-[var(--ph-border)] px-6 py-4">
        <div
          class="mx-auto flex max-w-[1200px] flex-wrap items-center justify-between gap-3 text-[11px] text-[var(--ph-text-muted)]"
        >
          <p>PulseHub 脉络智汇 · 基于公开报道整理事件脉络与主题追踪，仅供参考，不构成投资建议。</p>

          <button
            type="button"
            class="inline-flex items-center gap-1.5 transition-colors hover:text-[var(--ph-text-secondary)]"
            :title="healthTitle"
            @click="healthStore.probe()"
          >
            <span :class="['h-1.5 w-1.5 rounded-full', healthDotClass]" aria-hidden="true" />
            <span>{{
              healthStore.state === 'online'
                ? '服务在线'
                : healthStore.state === 'offline'
                  ? '服务离线'
                  : '探测状态'
            }}</span>
          </button>
        </div>
      </footer>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import PushChannelsSummaryBanner from '@/components/notifications/PushChannelsSummaryBanner.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { fetchNotificationChannels } from '@/services/notifications';
import { useAuthStore } from '@/stores/auth';
import type { QuotaItem, QuotaMetric } from '@/types/auth';
import type { NotificationChannelItem } from '@/types/notifications';

const router = useRouter();
const authStore = useAuthStore();

interface QuotaMeta {
  metric: QuotaMetric;
  label: string;
  description: string;
}

const QUOTA_ORDER: QuotaMeta[] = [
  { metric: 'ai_qa', label: 'AI 问答', description: '热点事件与追踪雷达问答次数' },
  { metric: 'radar_digests', label: '主题简报', description: '主题雷达每日汇总简报生成' },
  { metric: 'radar_matches', label: '雷达命中', description: '热点事件命中规则与站内投递' },
  { metric: 'webhook_pushes', label: '外部消息推送', description: '飞书、钉钉、企微与邮件自动提醒' },
  { metric: 'exports', label: '简报导出', description: '事件简报 (.md) 下载导出' },
  { metric: 'api_requests', label: '每日访问额度', description: '个人账户每日 API 请求次数' },
];

const refreshing = ref(false);
const refreshError = ref<string | null>(null);
const deliveryChannels = ref<NotificationChannelItem[]>([]);
const deliveryChannelsLoading = ref(true);
const deliveryChannelsError = ref<string | null>(null);

// Profile editing state
const displayNameInput = ref(authStore.user?.display_name ?? '');
const savingProfile = ref(false);
const profileFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

// Password change state
const currentPassword = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const showCurrentPassword = ref(false);
const showNewPassword = ref(false);
const showConfirmPassword = ref(false);
const changingPassword = ref(false);
const passwordFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

// Session logout state
const loggingOutSingle = ref(false);
const loggingOutAll = ref(false);
const confirmLogoutAll = ref(false);

// RSS state
const copiedRss = ref(false);
const confirmRotateRss = ref(false);
const rotatingRss = ref(false);
const rssFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
let copyResetTimer: number | null = null;

const userInitial = computed(() => {
  const name = authStore.user?.display_name?.trim();
  if (name) return name.slice(0, 1).toUpperCase();
  const email = authStore.user?.email?.trim();
  if (email) return email.slice(0, 1).toUpperCase();
  return 'U';
});

const planTierLabel = computed(() =>
  authStore.user?.plan_tier === 'pro' ? '专业版' : '公测免费版',
);

const roleLabel = computed(() => (authStore.user?.role === 'admin' ? '管理员' : '成员'));

const isEmailVerified = computed(() => authStore.user?.email_verified !== false);

const createdAtText = computed(() => {
  const raw = authStore.user?.created_at;
  if (!raw) return '—';
  const date = new Date(raw);
  if (Number.isNaN(date.getTime())) return raw;
  return date.toLocaleDateString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  });
});

const profileChanged = computed(() => {
  const trimmed = displayNameInput.value.trim();
  const current = (authStore.user?.display_name ?? '').trim();
  return trimmed.length > 0 && trimmed !== current;
});

const radarPercent = computed(() => {
  if (authStore.radarLimit <= 0) return 0;
  return Math.min(100, Math.round((authStore.radarCount / authStore.radarLimit) * 100));
});

const quotaDayLabel = computed(() => {
  const firstDay = authStore.quotas.find((item) => item.day)?.day;
  if (firstDay) return firstDay;
  return new Date().toISOString().slice(0, 10);
});

const orderedQuotas = computed(() => {
  const map = new Map<QuotaMetric, QuotaItem>();
  for (const item of authStore.quotas) {
    map.set(item.metric, item);
  }
  return QUOTA_ORDER.map((meta) => {
    const item = map.get(meta.metric);
    const used = item?.used ?? 0;
    const limit = item?.limit ?? 0;
    const percent = limit > 0 ? Math.min(100, Math.round((used / limit) * 100)) : 0;
    return {
      ...meta,
      used,
      limit,
      percent,
    };
  });
});

const resolvedRssUrl = computed(() => {
  const raw = authStore.rssUrl?.trim();
  if (!raw) return '';
  if (raw.startsWith('http://') || raw.startsWith('https://')) return raw;
  if (typeof window !== 'undefined' && raw.startsWith('/')) {
    return `${window.location.origin}${raw}`;
  }
  return raw;
});

function progressBarClass(percent: number): string {
  if (percent >= 100) return 'bg-[var(--ph-danger)]';
  if (percent >= 80) return 'bg-[var(--ph-warning)]';
  return 'bg-[var(--ph-accent)]';
}

async function handleRefreshAccount(): Promise<void> {
  if (refreshing.value) return;
  refreshing.value = true;
  refreshError.value = null;
  const channelsPromise = loadDeliveryChannels();
  try {
    await authStore.refreshMe();
  } catch (err) {
    refreshError.value = formatApiErrorMessage(err, '刷新账户与配额信息失败，请稍后重试');
  } finally {
    await channelsPromise;
    refreshing.value = false;
  }
}

async function handleSaveDisplayName(): Promise<void> {
  if (savingProfile.value) return;
  profileFeedback.value = null;

  const trimmed = displayNameInput.value.trim();
  if (!trimmed) {
    profileFeedback.value = { type: 'error', text: '昵称不能为空' };
    return;
  }
  if (trimmed.length > 40) {
    profileFeedback.value = { type: 'error', text: '昵称长度不能超过 40 个字符' };
    return;
  }

  savingProfile.value = true;
  try {
    const updated = await authStore.updateDisplayName(trimmed);
    displayNameInput.value = updated.display_name;
    profileFeedback.value = { type: 'success', text: '个人昵称已保存' };
  } catch (err) {
    profileFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '更新昵称失败，请稍后重试'),
    };
  } finally {
    savingProfile.value = false;
  }
}

function resetDisplayNameInput(): void {
  displayNameInput.value = authStore.user?.display_name ?? '';
  profileFeedback.value = null;
}

const passwordLetterPattern = /[A-Za-z]/;
const passwordDigitPattern = /[0-9]/;
const PASSWORD_POLICY_MESSAGE = '密码需为 8–72 位，且同时包含英文字母和数字';

function isValidNewPassword(value: string): boolean {
  return (
    value.length >= 8 &&
    value.length <= 72 &&
    passwordLetterPattern.test(value) &&
    passwordDigitPattern.test(value)
  );
}

function mapChangePasswordError(err: unknown): string {
  if (err instanceof ApiError) {
    const msg = err.message.toLowerCase();
    if (err.isRateLimited || err.code === 42901) {
      return '修改密码过于频繁，请稍后再试';
    }
    if (err.code === 40001 || err.status === 400) {
      if (
        msg.includes('same') ||
        msg.includes('identical') ||
        msg.includes('differ') ||
        msg.includes('相同')
      ) {
        return '新密码不能与当前密码相同';
      }
      if (
        msg.includes('current') ||
        msg.includes('incorrect') ||
        msg.includes('wrong') ||
        msg.includes('mismatch') ||
        msg.includes('old') ||
        msg.includes('当前密码')
      ) {
        return '当前密码不正确，请重新输入';
      }
      if (
        msg.includes('length') ||
        msg.includes('password') ||
        msg.includes('weak') ||
        msg.includes('letter') ||
        msg.includes('digit') ||
        msg.includes('number')
      ) {
        return PASSWORD_POLICY_MESSAGE;
      }
      return '密码校验未通过，请检查输入后重试';
    }
  }
  return formatApiErrorMessage(err, '修改密码失败，请稍后重试');
}

async function handleChangePassword(): Promise<void> {
  if (changingPassword.value) return;
  passwordFeedback.value = null;

  if (!currentPassword.value) {
    passwordFeedback.value = { type: 'error', text: '请输入当前密码' };
    return;
  }
  if (!isValidNewPassword(newPassword.value)) {
    passwordFeedback.value = { type: 'error', text: PASSWORD_POLICY_MESSAGE };
    return;
  }
  if (newPassword.value === currentPassword.value) {
    passwordFeedback.value = { type: 'error', text: '新密码不能与当前密码相同' };
    return;
  }
  if (newPassword.value !== confirmPassword.value) {
    passwordFeedback.value = { type: 'error', text: '两次输入的新密码不一致' };
    return;
  }

  changingPassword.value = true;
  try {
    await authStore.changePassword({
      current_password: currentPassword.value,
      new_password: newPassword.value,
    });
    currentPassword.value = '';
    newPassword.value = '';
    confirmPassword.value = '';
    passwordFeedback.value = {
      type: 'success',
      text: '密码修改成功，当前设备会话已刷新，其他设备将自动下线',
    };
  } catch (err) {
    passwordFeedback.value = {
      type: 'error',
      text: mapChangePasswordError(err),
    };
  } finally {
    changingPassword.value = false;
  }
}

async function handleLogoutCurrent(): Promise<void> {
  if (loggingOutSingle.value || loggingOutAll.value) return;
  loggingOutSingle.value = true;
  try {
    await authStore.logout(false);
    await router.replace({ path: '/login' });
  } finally {
    loggingOutSingle.value = false;
  }
}

async function handleLogoutAllDevices(): Promise<void> {
  if (loggingOutSingle.value || loggingOutAll.value) return;
  loggingOutAll.value = true;
  try {
    await authStore.logout(true);
    confirmLogoutAll.value = false;
    await router.replace({ path: '/login' });
  } finally {
    loggingOutAll.value = false;
  }
}

async function handleCopyRss(): Promise<void> {
  const url = resolvedRssUrl.value;
  if (!url) return;
  rssFeedback.value = null;
  try {
    await navigator.clipboard.writeText(url);
    copiedRss.value = true;
    if (copyResetTimer !== null) {
      window.clearTimeout(copyResetTimer);
    }
    copyResetTimer = window.setTimeout(() => {
      copiedRss.value = false;
      copyResetTimer = null;
    }, 2000);
  } catch {
    rssFeedback.value = { type: 'error', text: '无法访问剪贴板，请手动选中链接复制' };
  }
}

async function handleRotateRss(): Promise<void> {
  if (rotatingRss.value) return;
  rotatingRss.value = true;
  rssFeedback.value = null;
  try {
    await authStore.rotateRssToken();
    confirmRotateRss.value = false;
    rssFeedback.value = {
      type: 'success',
      text: '个人 RSS 订阅链接已重置，旧链接已立即失效',
    };
  } catch (err) {
    rssFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '重置订阅链接失败，请稍后重试'),
    };
  } finally {
    rotatingRss.value = false;
  }
}

watch(
  () => authStore.user?.display_name,
  (nextName) => {
    if (!savingProfile.value && typeof nextName === 'string') {
      displayNameInput.value = nextName;
    }
  },
);

async function loadDeliveryChannels(): Promise<void> {
  deliveryChannelsLoading.value = true;
  deliveryChannelsError.value = null;
  try {
    deliveryChannels.value = await fetchNotificationChannels();
  } catch (err) {
    deliveryChannelsError.value = formatApiErrorMessage(err, '推送渠道状态加载失败');
  } finally {
    deliveryChannelsLoading.value = false;
  }
}

onMounted(() => {
  void handleRefreshAccount();
});

onUnmounted(() => {
  if (copyResetTimer !== null) {
    window.clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
});
</script>

<template>
  <div class="min-w-0 space-y-6">
    <!-- Page Header -->
    <header class="flex flex-wrap items-end justify-between gap-4 border-b border-[var(--ph-border)] pb-5">
      <div class="min-w-0">
        <p class="text-xs font-medium tracking-wide text-[var(--ph-accent)]">
          个人中心
        </p>
        <h1 class="mt-1 text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          账户与配额中心
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          管理个人资料、查看今日资源配额、维护密码与设备会话安全及专属 RSS 订阅。
        </p>
      </div>
      <button
        type="button"
        :disabled="refreshing"
        class="inline-flex shrink-0 items-center gap-1.5 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-60"
        @click="handleRefreshAccount"
      >
        <span>{{ refreshing ? '刷新中...' : '刷新用量' }}</span>
      </button>
    </header>

    <!-- Non-blocking refresh error banner -->
    <div
      v-if="refreshError"
      role="alert"
      class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
    >
      {{ refreshError }}
    </div>

    <!-- Main 2-Column Responsive Layout -->
    <div class="grid grid-cols-1 gap-6 lg:grid-cols-12">
      <!-- Left Column: Profile + Quota -->
      <div class="min-w-0 space-y-6 lg:col-span-7">
        <!-- 1. Profile Card -->
        <section class="ph-card min-w-0 rounded-2xl p-6">
          <div class="flex flex-wrap items-start justify-between gap-4">
            <div class="flex min-w-0 items-center gap-4">
              <span
                class="inline-flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-base font-semibold text-[var(--ph-accent)]"
                aria-hidden="true"
              >
                {{ userInitial }}
              </span>
              <div class="min-w-0">
                <div class="flex flex-wrap items-center gap-2">
                  <h2 class="truncate text-base font-semibold text-[var(--ph-text)]">
                    {{ authStore.user?.display_name || 'PulseHub 用户' }}
                  </h2>
                  <span
                    class="inline-flex shrink-0 items-center rounded-full bg-[var(--ph-accent-soft)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
                  >
                    {{ planTierLabel }}
                  </span>
                  <span
                    class="inline-flex shrink-0 items-center rounded-full border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                  >
                    {{ roleLabel }}
                  </span>
                </div>
                <div class="mt-1.5 flex flex-wrap items-center gap-2 text-xs text-[var(--ph-text-muted)]">
                  <span class="truncate">{{ authStore.user?.email || '—' }}</span>
                  <span
                    v-if="isEmailVerified"
                    class="inline-flex shrink-0 items-center gap-1 rounded-full bg-[var(--ph-success-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-success)]"
                  >
                    <svg class="h-3 w-3" viewBox="0 0 20 20" fill="currentColor" aria-hidden="true">
                      <path
                        fill-rule="evenodd"
                        d="M16.704 5.29a1 1 0 0 1 .006 1.414l-7.25 7.3a1 1 0 0 1-1.42 0l-3.25-3.27a1 1 0 1 1 1.42-1.41l2.54 2.556 6.54-6.584a1 1 0 0 1 1.414-.006Z"
                        clip-rule="evenodd"
                      />
                    </svg>
                    <span>邮箱已验证</span>
                  </span>
                  <span
                    v-else
                    class="inline-flex shrink-0 items-center rounded-full bg-[var(--ph-warning-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-warning)]"
                  >
                    邮箱未验证
                  </span>
                </div>
              </div>
            </div>
            <div class="text-right text-[11px] text-[var(--ph-text-muted)]">
              <p>注册日期</p>
              <p class="ph-tabular mt-0.5 font-medium text-[var(--ph-text-secondary)]">
                {{ createdAtText }}
              </p>
            </div>
          </div>

          <!-- Inline Display Name Edit Form -->
          <form class="mt-6 border-t border-[var(--ph-border)] pt-5" novalidate @submit.prevent="handleSaveDisplayName">
            <label for="account-display-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              修改显示昵称
            </label>
            <div class="mt-2 flex flex-wrap items-center gap-2.5">
              <input
                id="account-display-name"
                v-model="displayNameInput"
                name="display_name"
                type="text"
                autocomplete="name"
                maxlength="40"
                placeholder="输入个人显示昵称（最多 40 字）"
                class="min-w-0 flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
              />
              <button
                type="submit"
                :disabled="savingProfile || !profileChanged"
                class="inline-flex shrink-0 items-center justify-center rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-55 dark:text-[#0f1414]"
              >
                {{ savingProfile ? '保存中...' : '保存昵称' }}
              </button>
              <button
                v-if="profileChanged"
                type="button"
                class="inline-flex shrink-0 items-center justify-center rounded-xl border border-[var(--ph-border)] px-3 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
                @click="resetDisplayNameInput"
              >
                还原
              </button>
            </div>

            <p
              v-if="profileFeedback"
              :role="profileFeedback.type === 'error' ? 'alert' : 'status'"
              aria-live="polite"
              :class="[
                'mt-2.5 text-xs',
                profileFeedback.type === 'error'
                  ? 'text-[var(--ph-danger)]'
                  : 'text-[var(--ph-success)]',
              ]"
            >
              {{ profileFeedback.text }}
            </p>
          </form>
        </section>

        <!-- 2. Today's Quota & Radar Usage Card -->
        <section class="ph-card min-w-0 rounded-2xl p-6">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 class="text-base font-semibold text-[var(--ph-text)]">
                今日配额与雷达用量
              </h2>
              <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
                统计日期 <span class="ph-tabular font-medium text-[var(--ph-text-secondary)]">{{ quotaDayLabel }}</span> · 每日 08:00（北京时间）重置
              </p>
            </div>
            <RouterLink
              to="/radars"
              class="text-xs font-medium text-[var(--ph-accent)] transition-colors hover:text-[var(--ph-accent-hover)]"
            >
              管理主题雷达 →
            </RouterLink>
          </div>

          <!-- Radar Count / Limit Highlight Bar -->
          <div class="mt-5 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4">
            <div class="flex items-center justify-between gap-2 text-xs">
              <div class="min-w-0">
                <span class="font-medium text-[var(--ph-text)]">主题雷达总数</span>
                <span class="ml-2 text-[var(--ph-text-muted)]">当前套餐允许创建的规则上限</span>
              </div>
              <span class="ph-tabular shrink-0 font-semibold text-[var(--ph-text)]">
                {{ authStore.radarCount }} / {{ authStore.radarLimit }}
              </span>
            </div>
            <div
              class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-recessed)]"
              role="progressbar"
              :aria-valuenow="authStore.radarCount"
              aria-valuemin="0"
              :aria-valuemax="authStore.radarLimit"
              aria-label="主题雷达用量"
            >
              <div
                class="h-full rounded-full transition-all duration-300"
                :class="progressBarClass(radarPercent)"
                :style="{ width: `${radarPercent}%` }"
              />
            </div>
          </div>

          <!-- All 6 Daily Quota Metrics -->
          <div class="mt-5 grid grid-cols-1 gap-3.5 sm:grid-cols-2">
            <div
              v-for="item in orderedQuotas"
              :key="item.metric"
              class="min-w-0 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-3.5"
            >
              <div class="flex items-baseline justify-between gap-2">
                <span class="truncate text-xs font-semibold text-[var(--ph-text)]">
                  {{ item.label }}
                </span>
                <span class="ph-tabular shrink-0 text-xs font-medium text-[var(--ph-text-secondary)]">
                  {{ item.used }} / {{ item.limit }}
                </span>
              </div>
              <p class="mt-0.5 truncate text-[11px] text-[var(--ph-text-muted)]">
                {{ item.description }}
              </p>
              <div class="mt-2.5 flex items-center gap-2.5">
                <div
                  class="h-1.5 min-w-0 flex-1 overflow-hidden rounded-full bg-[var(--ph-surface-recessed)]"
                  role="progressbar"
                  :aria-valuenow="item.used"
                  aria-valuemin="0"
                  :aria-valuemax="item.limit"
                  :aria-label="`${item.label}今日配额`"
                >
                  <div
                    class="h-full rounded-full transition-all duration-300"
                    :class="progressBarClass(item.percent)"
                    :style="{ width: `${item.percent}%` }"
                  />
                </div>
                <span class="ph-tabular w-9 shrink-0 text-right text-[11px] text-[var(--ph-text-muted)]">
                  {{ item.percent }}%
                </span>
              </div>
            </div>
          </div>
          <!-- Bound Push Channels Summary -->
          <PushChannelsSummaryBanner
            class="mt-4"
            variant="inline"
            :channels="deliveryChannels"
            :loading="deliveryChannelsLoading"
            :error="deliveryChannelsError"
          />
        </section>
      </div>

      <!-- Right Column: Security + Personal RSS -->
      <div class="min-w-0 space-y-6 lg:col-span-5">
        <!-- 3. Password & Session Security Card -->
        <section class="ph-card min-w-0 rounded-2xl p-6">
          <h2 class="text-base font-semibold text-[var(--ph-text)]">
            密码与会话安全
          </h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            修改密码后，其他已登录设备将自动退出，当前设备保持在线。
          </p>

          <form class="mt-5 space-y-3.5" novalidate @submit.prevent="handleChangePassword">
            <div>
              <label for="account-current-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                当前密码
              </label>
              <div class="relative mt-1.5">
                <input
                  id="account-current-password"
                  v-model="currentPassword"
                  name="current_password"
                  :type="showCurrentPassword ? 'text' : 'password'"
                  autocomplete="current-password"
                  required
                  placeholder="请输入当前登录密码"
                  class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
                />
                <button
                  type="button"
                  :aria-pressed="showCurrentPassword"
                  :aria-label="showCurrentPassword ? '隐藏当前密码' : '显示当前密码'"
                  class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
                  @click="showCurrentPassword = !showCurrentPassword"
                >
                  {{ showCurrentPassword ? '隐藏' : '显示' }}
                </button>
              </div>
            </div>

            <div>
              <label for="account-new-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                新密码
              </label>
              <div class="relative mt-1.5">
                <input
                  id="account-new-password"
                  v-model="newPassword"
                  name="new_password"
                  :type="showNewPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  minlength="8"
                  maxlength="72"
                  required
                  placeholder="8–72 位，需同时包含英文字母和数字"
                  class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
                />
                <button
                  type="button"
                  :aria-pressed="showNewPassword"
                  :aria-label="showNewPassword ? '隐藏新密码' : '显示新密码'"
                  class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
                  @click="showNewPassword = !showNewPassword"
                >
                  {{ showNewPassword ? '隐藏' : '显示' }}
                </button>
              </div>
              <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-muted)]">
                {{ PASSWORD_POLICY_MESSAGE }}
              </p>
            </div>

            <div>
              <label for="account-confirm-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                确认新密码
              </label>
              <div class="relative mt-1.5">
                <input
                  id="account-confirm-password"
                  v-model="confirmPassword"
                  name="confirm_password"
                  :type="showConfirmPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  minlength="8"
                  maxlength="72"
                  required
                  placeholder="请再次输入新密码"
                  class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
                />
                <button
                  type="button"
                  :aria-pressed="showConfirmPassword"
                  :aria-label="showConfirmPassword ? '隐藏确认密码' : '显示确认密码'"
                  class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
                  @click="showConfirmPassword = !showConfirmPassword"
                >
                  {{ showConfirmPassword ? '隐藏' : '显示' }}
                </button>
              </div>
            </div>

            <div
              v-if="passwordFeedback"
              :role="passwordFeedback.type === 'error' ? 'alert' : 'status'"
              aria-live="polite"
              :class="[
                'rounded-xl border px-3.5 py-2.5 text-xs leading-relaxed',
                passwordFeedback.type === 'error'
                  ? 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]'
                  : 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
              ]"
            >
              {{ passwordFeedback.text }}
            </div>

            <button
              type="submit"
              :disabled="changingPassword"
              class="inline-flex w-full items-center justify-center rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#0f1414]"
            >
              {{ changingPassword ? '正在更新密码...' : '更新密码' }}
            </button>
          </form>

          <!-- Session Revocation Controls -->
          <div class="mt-6 border-t border-[var(--ph-border)] pt-5">
            <h3 class="text-xs font-semibold text-[var(--ph-text)]">
              设备会话管理
            </h3>
            <p class="mt-1 text-[11px] leading-relaxed text-[var(--ph-text-muted)]">
              退出后当前设备将立即失效；如怀疑账号异常，可一键下线所有设备。
            </p>

            <div class="mt-3.5 flex flex-wrap gap-2.5">
              <button
                type="button"
                :disabled="loggingOutSingle || loggingOutAll"
                class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] px-3 py-2 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-text-secondary)] disabled:cursor-not-allowed disabled:opacity-60"
                @click="handleLogoutCurrent"
              >
                {{ loggingOutSingle ? '正在退出...' : '退出当前设备' }}
              </button>
              <button
                type="button"
                :disabled="loggingOutSingle || loggingOutAll"
                class="flex-1 rounded-xl border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:cursor-not-allowed disabled:opacity-60"
                @click="confirmLogoutAll = true"
              >
                一键下线全部设备
              </button>
            </div>

            <!-- Inline Confirmation for All-Device Logout -->
            <div
              v-if="confirmLogoutAll"
              role="region"
              aria-label="确认下线全部设备"
              class="mt-3 rounded-xl border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] p-3.5"
            >
              <p class="text-xs leading-relaxed text-[var(--ph-danger)]">
                确认立即下线包括当前浏览器在内的所有已登录设备吗？下线后需重新输入密码登录。
              </p>
              <div class="mt-3 flex items-center justify-end gap-2">
                <button
                  type="button"
                  :disabled="loggingOutAll"
                  class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
                  @click="confirmLogoutAll = false"
                >
                  取消
                </button>
                <button
                  type="button"
                  :disabled="loggingOutAll"
                  class="rounded-lg bg-[var(--ph-danger)] px-3 py-1.5 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-60"
                  @click="handleLogoutAllDevices"
                >
                  {{ loggingOutAll ? '正在下线...' : '确认全部下线' }}
                </button>
              </div>
            </div>
          </div>
        </section>

        <!-- 4. Personal RSS Subscription Card -->
        <section class="ph-card min-w-0 rounded-2xl p-6">
          <h2 class="text-base font-semibold text-[var(--ph-text)]">
            个人 RSS 订阅
          </h2>
          <p class="mt-0.5 text-xs leading-relaxed text-[var(--ph-text-muted)]">
            使用专属私密链接在任意 RSS 阅读器中订阅你的主题雷达命中更新。请勿公开分享该链接。
          </p>

          <div class="mt-4">
            <label for="account-rss-url" class="sr-only">个人 RSS 订阅地址</label>
            <input
              id="account-rss-url"
              :value="resolvedRssUrl || '暂未生成个人 RSS 链接'"
              type="text"
              readonly
              class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 font-mono text-xs text-[var(--ph-text-secondary)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <div class="mt-3 flex flex-wrap gap-2.5">
            <button
              type="button"
              :disabled="!resolvedRssUrl"
              class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] px-3 py-2 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-50"
              @click="handleCopyRss"
            >
              {{ copiedRss ? '已复制链接' : '复制链接' }}
            </button>
            <button
              type="button"
              :disabled="rotatingRss"
              class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-warning)] hover:text-[var(--ph-warning)] disabled:cursor-not-allowed disabled:opacity-50"
              @click="confirmRotateRss = true"
            >
              重置订阅链接
            </button>
          </div>

          <div
            v-if="confirmRotateRss"
            role="region"
            aria-label="确认重置订阅链接"
            class="mt-3 rounded-xl border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] p-3.5"
          >
            <p class="text-xs leading-relaxed text-[var(--ph-warning)]">
              重置后将生成新的专属订阅链接，旧地址会立即失效，需要在阅读器中更新。
            </p>
            <div class="mt-3 flex items-center justify-end gap-2">
              <button
                type="button"
                :disabled="rotatingRss"
                class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
                @click="confirmRotateRss = false"
              >
                取消
              </button>
              <button
                type="button"
                :disabled="rotatingRss"
                class="rounded-lg bg-[var(--ph-warning)] px-3 py-1.5 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-60 dark:text-[#1a1508]"
                @click="handleRotateRss"
              >
                {{ rotatingRss ? '重置中...' : '确认重置' }}
              </button>
            </div>
          </div>

          <p
            v-if="rssFeedback"
            :role="rssFeedback.type === 'error' ? 'alert' : 'status'"
            aria-live="polite"
            :class="[
              'mt-3 text-xs',
              rssFeedback.type === 'error'
                ? 'text-[var(--ph-danger)]'
                : 'text-[var(--ph-success)]',
            ]"
          >
            {{ rssFeedback.text }}
          </p>
        </section>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { fetchAuthConfig, resetPasswordAccount, sendEmailCode } from '@/services/auth';
import { resolveSafeRedirect } from '@/router';
import { useAuthStore } from '@/stores/auth';
import { useThemeStore } from '@/stores/theme';
import type { AuthConfigPayload, EmailCodePurpose } from '@/types/auth';

type AuthMode = 'login' | 'register' | 'reset';

interface TurnstileApi {
  render: (
    container: HTMLElement,
    options: {
      sitekey: string;
      theme?: 'light' | 'dark' | 'auto';
      callback?: (token: string) => void;
      'expired-callback'?: () => void;
      'error-callback'?: () => void;
    },
  ) => string;
  reset: (widgetId?: string) => void;
  remove: (widgetId?: string) => void;
}

declare global {
  interface Window {
    turnstile?: TurnstileApi;
  }
}

const TURNSTILE_SCRIPT_SRC =
  'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const themeStore = useThemeStore();

function parseModeQuery(raw: unknown): AuthMode {
  if (raw === 'register' || raw === 'reset' || raw === 'login') {
    return raw;
  }
  return 'login';
}

const mode = ref<AuthMode>(parseModeQuery(route.query.mode));
const authConfig = ref<AuthConfigPayload | null>(null);

const email = ref('');
const displayName = ref('');
const emailCode = ref('');
const password = ref('');
const confirmPassword = ref('');
const showPassword = ref(false);
const showConfirmPassword = ref(false);

const submitting = ref(false);
const sendingCode = ref(false);
const cooldownSeconds = ref(0);
const devPreviewCode = ref<string | null>(null);
const errorMessage = ref<string | null>(null);
const statusMessage = ref<string | null>(null);

const turnstileContainer = ref<HTMLElement | null>(null);
const turnstileToken = ref('');
const turnstileError = ref<string | null>(null);
let turnstileWidgetId: string | null = null;
let cooldownTimer: number | null = null;

const isLogin = computed(() => mode.value === 'login');
const isRegister = computed(() => mode.value === 'register');
const isReset = computed(() => mode.value === 'reset');
const needsEmailCode = computed(() => isRegister.value || isReset.value);
const turnstileActive = computed(() =>
  Boolean(authConfig.value?.turnstile_enabled && authConfig.value?.turnstile_site_key?.trim()),
);

const headingTitle = computed(() => {
  if (isRegister.value) return '创建 PulseHub 账号';
  if (isReset.value) return '重置账号密码';
  return '登录 PulseHub';
});

const headingSubtitle = computed(() => {
  if (isRegister.value) return '验证电子邮箱后即可开启专属主题雷达与消息推送';
  if (isReset.value) return '通过邮箱验证码安全重置密码，旧设备会话将自动下线';
  return '管理个人主题雷达、站内消息与专属订阅';
});

const submitLabel = computed(() => {
  if (submitting.value) {
    if (isRegister.value) return '正在创建账号...';
    if (isReset.value) return '正在重置密码...';
    return '正在登录...';
  }
  if (isRegister.value) return '注册并进入';
  if (isReset.value) return '重置密码';
  return '登录';
});

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const otpPattern = /^\d{6}$/;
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

function clearCooldownTimer(): void {
  if (cooldownTimer !== null) {
    window.clearInterval(cooldownTimer);
    cooldownTimer = null;
  }
}

function startCooldown(seconds: number): void {
  clearCooldownTimer();
  const initial = Math.max(1, Math.round(seconds));
  cooldownSeconds.value = initial;
  cooldownTimer = window.setInterval(() => {
    if (cooldownSeconds.value <= 1) {
      cooldownSeconds.value = 0;
      clearCooldownTimer();
    } else {
      cooldownSeconds.value -= 1;
    }
  }, 1000);
}

function resetTurnstile(): void {
  turnstileToken.value = '';
  if (turnstileWidgetId && typeof window !== 'undefined' && window.turnstile) {
    try {
      window.turnstile.reset(turnstileWidgetId);
    } catch {
      // Ignore reset errors if widget was unmounted.
    }
  }
}

function unmountTurnstile(): void {
  if (turnstileWidgetId && typeof window !== 'undefined' && window.turnstile) {
    try {
      window.turnstile.remove(turnstileWidgetId);
    } catch {
      // Ignore cleanup errors.
    }
  }
  turnstileWidgetId = null;
  turnstileToken.value = '';
}

function loadTurnstileScript(): Promise<TurnstileApi | null> {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return Promise.resolve(null);
  }
  if (window.turnstile) {
    return Promise.resolve(window.turnstile);
  }
  return new Promise((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>(
      'script[data-pulsehub-turnstile="true"]',
    );
    if (existing) {
      existing.addEventListener('load', () => resolve(window.turnstile ?? null), { once: true });
      existing.addEventListener('error', () => reject(new Error('turnstile script load failed')), {
        once: true,
      });
      return;
    }
    const script = document.createElement('script');
    script.src = TURNSTILE_SCRIPT_SRC;
    script.async = true;
    script.defer = true;
    script.dataset.pulsehubTurnstile = 'true';
    script.onload = () => resolve(window.turnstile ?? null);
    script.onerror = () => reject(new Error('turnstile script load failed'));
    document.head.appendChild(script);
  });
}

async function mountTurnstileIfEnabled(): Promise<void> {
  if (!turnstileActive.value || !authConfig.value?.turnstile_site_key) return;
  await nextTick();
  if (!turnstileContainer.value) return;

  turnstileError.value = null;
  try {
    const api = await loadTurnstileScript();
    if (!api || !turnstileContainer.value) return;
    unmountTurnstile();
    turnstileWidgetId = api.render(turnstileContainer.value, {
      sitekey: authConfig.value.turnstile_site_key,
      theme: themeStore.isDark ? 'dark' : 'light',
      callback: (token: string) => {
        turnstileToken.value = token;
        turnstileError.value = null;
      },
      'expired-callback': () => {
        turnstileToken.value = '';
      },
      'error-callback': () => {
        turnstileToken.value = '';
        turnstileError.value = '人机验证组件加载异常，请刷新重试';
      },
    });
  } catch {
    turnstileError.value = '人机验证组件暂不可用，请检查网络连接';
  }
}

function switchMode(next: AuthMode, preserveStatus = false): void {
  const changed = mode.value !== next;
  mode.value = next;
  errorMessage.value = null;
  if (!preserveStatus) {
    statusMessage.value = null;
  }
  if (changed) {
    confirmPassword.value = '';
    emailCode.value = '';
    devPreviewCode.value = null;
    if (next === 'reset') {
      password.value = '';
    }
    if (turnstileActive.value) {
      resetTurnstile();
    }
  }
  const currentQueryMode = route.query.mode;
  if (currentQueryMode !== next) {
    void router.replace({
      query: {
        ...route.query,
        mode: next,
      },
    });
  }
}

function handleEmailCodeInput(ev: Event): void {
  const input = ev.target as HTMLInputElement | null;
  if (!input) return;
  const digits = input.value.replace(/\D/g, '').slice(0, 6);
  emailCode.value = digits;
  if (input.value !== digits) {
    input.value = digits;
  }
}

function applyDevPreviewCode(): void {
  if (!devPreviewCode.value) return;
  emailCode.value = devPreviewCode.value;
  errorMessage.value = null;
  statusMessage.value = '已自动填入本地演示验证码，可继续完成验证';
}

function mapAuthError(err: unknown, context: 'send_code' | AuthMode): string {
  if (err instanceof ApiError) {
    const msg = err.message.toLowerCase();

    if (err.status === 503 || err.code === 50301) {
      return context === 'send_code'
        ? '验证邮件发送失败，请稍后重试'
        : '认证服务暂不可用，请稍后重试';
    }

    if (
      (err.status === 429 || err.isRateLimited || err.code === 42901) &&
      context === 'login' &&
      msg.includes('locked')
    ) {
      return '连续输错密码次数过多，账号已临时锁定 15 分钟，请稍后再试或使用忘记密码';
    }

    if (err.isRateLimited || err.code === 42901) {
      if (msg.includes('cooldown') || msg.includes('wait') || msg.includes('冷却')) {
        return '验证码发送过于频繁，请等待倒计时结束后再试';
      }
      return '操作过于频繁，请稍后再试';
    }

    if (err.code === 40001 || err.status === 400 || err.status === 409) {
      if (msg.includes('turnstile') || msg.includes('captcha') || msg.includes('human')) {
        return '人机验证未通过或已过期，请重新完成验证';
      }
      if (
        msg.includes('attempt') ||
        msg.includes('locked') ||
        msg.includes('too many') ||
        msg.includes('max')
      ) {
        return '验证码错误次数过多已失效，请重新获取验证码';
      }
      if (
        msg.includes('otp') ||
        msg.includes('email_code') ||
        msg.includes('code') ||
        msg.includes('verification') ||
        msg.includes('expired') ||
        msg.includes('验证码')
      ) {
        return '邮箱验证码无效或已过期，请检查或重新获取';
      }
      if (
        msg.includes('already') ||
        msg.includes('exist') ||
        msg.includes('duplicate') ||
        msg.includes('注册')
      ) {
        return '该邮箱已注册，请直接登录或使用忘记密码找回';
      }
      if (
        msg.includes('not found') ||
        msg.includes('no account') ||
        msg.includes('does not exist') ||
        msg.includes('unknown user') ||
        msg.includes('不存在')
      ) {
        return '未找到该邮箱对应的账号，请检查邮箱地址';
      }
      if (msg.includes('password') || msg.includes('密码')) {
        return PASSWORD_POLICY_MESSAGE;
      }
      if (msg.includes('email') || msg.includes('邮箱')) {
        return '请输入有效的电子邮箱地址';
      }
      if (msg.includes('display_name') || msg.includes('昵称')) {
        return '昵称长度或格式无效，请调整后重试';
      }
      return '提交信息校验未通过，请检查后重试';
    }

    if (
      err.isUnauthorized ||
      msg.includes('invalid email') ||
      msg.includes('invalid credentials')
    ) {
      return '邮箱或密码不正确，请检查后重试';
    }

    if (err.status === 403 && msg.includes('disabled')) {
      return '当前账号暂不可用，请联系管理员';
    }
  }

  const fallback =
    context === 'send_code'
      ? '发送验证码失败，请稍后重试'
      : context === 'register'
        ? '注册失败，请稍后重试'
        : context === 'reset'
          ? '重置密码失败，请稍后重试'
          : '登录失败，请稍后重试';
  return formatApiErrorMessage(err, fallback);
}

async function handleSendEmailCode(): Promise<void> {
  if (sendingCode.value || cooldownSeconds.value > 0) return;
  errorMessage.value = null;
  statusMessage.value = null;

  const normalizedEmail = email.value.trim().toLowerCase();
  if (!normalizedEmail || !emailPattern.test(normalizedEmail)) {
    errorMessage.value = '请先输入有效的电子邮箱地址';
    return;
  }

  if (turnstileActive.value && !turnstileToken.value) {
    errorMessage.value = '请先完成下方人机验证后再发送验证码';
    return;
  }

  const purpose: EmailCodePurpose = isReset.value ? 'reset_password' : 'register';
  sendingCode.value = true;
  try {
    const res = await sendEmailCode({
      email: normalizedEmail,
      purpose,
      turnstile_token: turnstileActive.value ? turnstileToken.value : undefined,
    });
    const cd = res.cooldown_seconds || authConfig.value?.otp_cooldown_seconds || 60;
    startCooldown(cd);
    devPreviewCode.value = res.dev_preview_code?.trim() ? res.dev_preview_code.trim() : null;
    statusMessage.value = devPreviewCode.value
      ? `验证码已生成（本地演示模式），有效期 ${Math.round((res.expires_in_seconds || 600) / 60)} 分钟`
      : `6 位验证码已发送至 ${normalizedEmail}，请在 ${Math.round((res.expires_in_seconds || 600) / 60)} 分钟内填写`;
  } catch (err) {
    errorMessage.value = mapAuthError(err, 'send_code');
  } finally {
    sendingCode.value = false;
    if (turnstileActive.value) {
      resetTurnstile();
    }
  }
}

function validateForm(): string | null {
  const normalizedEmail = email.value.trim();
  if (!normalizedEmail || !emailPattern.test(normalizedEmail)) {
    return '请输入有效的电子邮箱地址';
  }

  if (needsEmailCode.value) {
    const code = emailCode.value.trim();
    if (!otpPattern.test(code)) {
      return '请输入 6 位数字邮箱验证码';
    }
  }

  if (!password.value) {
    return isReset.value ? '请输入新密码' : '请输入密码';
  }

  if (isRegister.value || isReset.value) {
    if (!isValidNewPassword(password.value)) {
      return PASSWORD_POLICY_MESSAGE;
    }
    if (password.value !== confirmPassword.value) {
      return '两次输入的密码不一致，请重新确认';
    }
  }

  if (isRegister.value && displayName.value.trim().length > 40) {
    return '昵称长度不能超过 40 个字符';
  }

  if (turnstileActive.value && !turnstileToken.value) {
    return '请先完成人机验证后再提交';
  }

  return null;
}

async function handleSubmit(): Promise<void> {
  if (submitting.value) return;
  errorMessage.value = null;
  statusMessage.value = null;

  const validationError = validateForm();
  if (validationError) {
    errorMessage.value = validationError;
    return;
  }

  submitting.value = true;
  try {
    const normalizedEmail = email.value.trim().toLowerCase();
    const tokenPayload = turnstileActive.value ? turnstileToken.value : undefined;

    if (isRegister.value) {
      await authStore.register({
        email: normalizedEmail,
        password: password.value,
        display_name: displayName.value.trim() || undefined,
        email_code: emailCode.value.trim(),
        turnstile_token: tokenPayload,
      });
      const target = resolveSafeRedirect(route.query.redirect);
      await router.replace(target);
      return;
    }

    if (isReset.value) {
      await resetPasswordAccount({
        email: normalizedEmail,
        email_code: emailCode.value.trim(),
        new_password: password.value,
        turnstile_token: tokenPayload,
      });
      password.value = '';
      confirmPassword.value = '';
      emailCode.value = '';
      devPreviewCode.value = null;
      statusMessage.value = '密码已重置成功，请使用新密码登录';
      switchMode('login', true);
      return;
    }

    await authStore.login({
      email: normalizedEmail,
      password: password.value,
      turnstile_token: tokenPayload,
    });
    const target = resolveSafeRedirect(route.query.redirect);
    await router.replace(target);
  } catch (err) {
    errorMessage.value = mapAuthError(err, mode.value);
    if (turnstileActive.value) {
      resetTurnstile();
    }
  } finally {
    submitting.value = false;
  }
}

watch(
  () => route.query.mode,
  (nextQueryMode) => {
    const parsed = parseModeQuery(nextQueryMode);
    if (parsed !== mode.value) {
      mode.value = parsed;
      errorMessage.value = null;
      confirmPassword.value = '';
      emailCode.value = '';
      devPreviewCode.value = null;
      if (turnstileActive.value) {
        resetTurnstile();
      }
    }
  },
);

watch(
  () => themeStore.isDark,
  () => {
    if (turnstileActive.value) {
      void mountTurnstileIfEnabled();
    }
  },
);

onMounted(async () => {
  try {
    authConfig.value = await fetchAuthConfig();
    if (turnstileActive.value) {
      await mountTurnstileIfEnabled();
    }
  } catch {
    // Non-blocking: fall back to default OTP cooldown and no Turnstile widget.
  }
});

onUnmounted(() => {
  clearCooldownTimer();
  unmountTurnstile();
});
</script>

<template>
  <div class="flex min-h-[calc(100dvh-13rem)] items-center justify-center py-4">
    <section class="ph-card w-full max-w-[440px] min-w-0 rounded-2xl p-6 sm:p-8">
      <!-- Brand Header -->
      <div class="flex items-center gap-3">
        <span
          class="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]"
          aria-hidden="true"
        >
          <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1">
            <circle cx="12" cy="12" r="3" />
            <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
          </svg>
        </span>
        <div class="min-w-0">
          <h1 class="text-lg font-semibold tracking-tight text-[var(--ph-text)]">
            {{ headingTitle }}
          </h1>
          <p class="text-xs leading-relaxed text-[var(--ph-text-muted)]">
            {{ headingSubtitle }}
          </p>
        </div>
      </div>

      <!-- Segmented 3-Mode Switcher -->
      <div
        role="tablist"
        aria-label="认证模式选择"
        class="mt-6 grid grid-cols-3 rounded-xl bg-[var(--ph-surface-recessed)] p-1"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="isLogin"
          :class="[
            'rounded-lg py-1.5 text-xs font-medium transition-colors',
            isLogin
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchMode('login')"
        >
          登录
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="isRegister"
          :class="[
            'rounded-lg py-1.5 text-xs font-medium transition-colors',
            isRegister
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchMode('register')"
        >
          注册
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="isReset"
          :class="[
            'rounded-lg py-1.5 text-xs font-medium transition-colors',
            isReset
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchMode('reset')"
        >
          忘记密码
        </button>
      </div>

      <!-- Status Feedback -->
      <div
        v-if="statusMessage"
        role="status"
        aria-live="polite"
        class="mt-4 rounded-xl border border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] px-3.5 py-2.5 text-xs leading-relaxed text-[var(--ph-success)]"
      >
        {{ statusMessage }}
      </div>

      <!-- Error Alert -->
      <div
        v-if="errorMessage"
        role="alert"
        class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs leading-relaxed text-[var(--ph-danger)]"
      >
        {{ errorMessage }}
      </div>

      <!-- Local Dev OTP Preview Banner -->
      <div
        v-if="devPreviewCode && needsEmailCode"
        role="status"
        aria-live="polite"
        class="mt-4 flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] px-3.5 py-2.5"
      >
        <div class="min-w-0">
          <p class="text-[11px] font-medium text-[var(--ph-accent)]">
            本地演示验证码（本地演示模式自动生成，无需查收邮件）
          </p>
          <p class="ph-tabular mt-0.5 font-mono text-base font-semibold tracking-[0.22em] text-[var(--ph-text)]">
            {{ devPreviewCode }}
          </p>
        </div>
        <button
          type="button"
          class="shrink-0 rounded-lg border border-[var(--ph-accent)] bg-[var(--ph-surface)] px-2.5 py-1.5 text-xs font-medium text-[var(--ph-accent)] transition-colors hover:bg-[var(--ph-accent)] hover:text-white dark:hover:text-[#0f1414]"
          @click="applyDevPreviewCode"
        >
          一键填入
        </button>
      </div>

      <!-- Form -->
      <form class="mt-5 space-y-4" novalidate @submit.prevent="handleSubmit">
        <div>
          <label for="auth-email" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            邮箱地址
          </label>
          <input
            id="auth-email"
            v-model="email"
            name="email"
            type="email"
            autocomplete="username"
            spellcheck="false"
            enterkeyhint="next"
            required
            placeholder="name@example.com"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <!-- 6-digit Email OTP Row (Register & Reset modes) -->
        <div v-if="needsEmailCode">
          <label for="auth-email-code" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            邮箱验证码
          </label>
          <div class="mt-1.5 flex items-stretch gap-2">
            <input
              id="auth-email-code"
              :value="emailCode"
              name="email_code"
              type="text"
              inputmode="numeric"
              autocomplete="one-time-code"
              pattern="[0-9]{6}"
              maxlength="6"
              enterkeyhint="next"
              required
              placeholder="输入 6 位数字验证码"
              class="ph-tabular min-w-0 flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 font-mono text-sm tracking-[0.18em] text-[var(--ph-text)] placeholder:font-sans placeholder:tracking-normal placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
              @input="handleEmailCodeInput"
            />
            <button
              type="button"
              :disabled="sendingCode || cooldownSeconds > 0"
              class="ph-tabular shrink-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] px-3 py-2 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-55"
              @click="handleSendEmailCode"
            >
              {{
                sendingCode
                  ? '发送中...'
                  : cooldownSeconds > 0
                    ? `${cooldownSeconds}s 后重发`
                    : '发送验证码'
              }}
            </button>
          </div>
        </div>

        <div v-if="isRegister">
          <label for="auth-display-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            昵称 <span class="font-normal text-[var(--ph-text-muted)]">(选填)</span>
          </label>
          <input
            id="auth-display-name"
            v-model="displayName"
            name="display_name"
            type="text"
            autocomplete="name"
            maxlength="40"
            enterkeyhint="next"
            placeholder="留空将默认使用邮箱前缀"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <div>
          <div class="flex items-center justify-between gap-2">
            <label for="auth-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              {{ isRegister ? '设置密码' : isReset ? '设置新密码' : '密码' }}
            </label>
            <button
              v-if="isLogin"
              type="button"
              class="text-xs font-medium text-[var(--ph-accent)] transition-colors hover:text-[var(--ph-accent-hover)]"
              @click="switchMode('reset')"
            >
              忘记密码？
            </button>
          </div>
          <div class="relative mt-1.5">
            <input
              id="auth-password"
              v-model="password"
              name="password"
              :type="showPassword ? 'text' : 'password'"
              :autocomplete="isLogin ? 'current-password' : 'new-password'"
              :minlength="isLogin ? undefined : 8"
              :maxlength="isLogin ? undefined : 72"
              :enterkeyhint="isLogin ? 'done' : 'next'"
              required
              :placeholder="isLogin ? '请输入登录密码' : '8–72 位，需同时包含英文字母和数字'"
              class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
            <button
              type="button"
              :aria-pressed="showPassword"
              :aria-label="showPassword ? '隐藏密码' : '显示密码'"
              class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:text-[var(--ph-text)]"
              @click="showPassword = !showPassword"
            >
              {{ showPassword ? '隐藏' : '显示' }}
            </button>
          </div>
          <p
            v-if="isRegister || isReset"
            class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-muted)]"
          >
            {{ PASSWORD_POLICY_MESSAGE }}
          </p>
        </div>

        <div v-if="isRegister || isReset">
          <label for="auth-confirm-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            {{ isReset ? '确认新密码' : '确认密码' }}
          </label>
          <div class="relative mt-1.5">
            <input
              id="auth-confirm-password"
              v-model="confirmPassword"
              name="confirm_password"
              :type="showConfirmPassword ? 'text' : 'password'"
              autocomplete="new-password"
              minlength="8"
              maxlength="72"
              enterkeyhint="done"
              required
              placeholder="请再次输入密码"
              class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
            <button
              type="button"
              :aria-pressed="showConfirmPassword"
              :aria-label="showConfirmPassword ? '隐藏确认密码' : '显示确认密码'"
              class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:text-[var(--ph-text)]"
              @click="showConfirmPassword = !showConfirmPassword"
            >
              {{ showConfirmPassword ? '隐藏' : '显示' }}
            </button>
          </div>
        </div>

        <!-- Optional Cloudflare Turnstile Widget -->
        <div v-if="turnstileActive" class="pt-1">
          <div ref="turnstileContainer" class="min-h-[65px]" />
          <p v-if="turnstileError" role="alert" class="mt-1.5 text-xs text-[var(--ph-danger)]">
            {{ turnstileError }}
          </p>
        </div>

        <button
          type="submit"
          :disabled="submitting"
          class="inline-flex w-full items-center justify-center rounded-xl bg-[var(--ph-accent)] px-4 py-2.5 text-sm font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#0f1414]"
        >
          {{ submitLabel }}
        </button>
      </form>

      <div class="mt-5 border-t border-[var(--ph-border)] pt-4 text-center">
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-accent)]"
        >
          <span>先逛逛热点广场</span>
          <span aria-hidden="true">→</span>
        </RouterLink>
      </div>
    </section>
  </div>
</template>

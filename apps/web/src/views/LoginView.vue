<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { resolveSafeRedirect } from '@/router';
import { useAuthStore } from '@/stores/auth';

type AuthMode = 'login' | 'register';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const mode = ref<AuthMode>('login');
const email = ref('');
const displayName = ref('');
const password = ref('');
const confirmPassword = ref('');
const submitting = ref(false);
const errorMessage = ref<string | null>(null);

const isRegister = computed(() => mode.value === 'register');

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

function switchMode(next: AuthMode): void {
  if (mode.value === next) return;
  mode.value = next;
  errorMessage.value = null;
  confirmPassword.value = '';
}

function mapAuthError(err: unknown): string {
  if (err instanceof ApiError) {
    const msg = err.message.toLowerCase();
    if (err.isRateLimited) {
      return '操作过于频繁，请稍后再试';
    }
    if (err.status === 409 || msg.includes('already') || msg.includes('exist') || msg.includes('注册')) {
      return '该邮箱已注册，请直接登录或更换其他邮箱';
    }
    if (err.isUnauthorized || msg.includes('invalid email') || msg.includes('invalid credentials') || msg.includes('password')) {
      return mode.value === 'login'
        ? '邮箱或密码不正确，请检查后重试'
        : '请输入有效的邮箱与至少 8 位密码';
    }
    if (err.status === 403 && msg.includes('disabled')) {
      return '当前账号暂不可用，请联系管理员';
    }
  }
  return formatApiErrorMessage(
    err,
    mode.value === 'login' ? '登录失败，请稍后重试' : '注册失败，请稍后重试',
  );
}

function validateForm(): string | null {
  const normalizedEmail = email.value.trim();
  if (!normalizedEmail || !emailPattern.test(normalizedEmail)) {
    return '请输入有效的电子邮箱地址';
  }
  if (!password.value) {
    return '请输入密码';
  }
  if (isRegister.value) {
    if (password.value.length < 8) {
      return '密码长度至少为 8 位字符';
    }
    if (password.value.length > 72) {
      return '密码长度不能超过 72 位字符';
    }
    if (password.value !== confirmPassword.value) {
      return '两次输入的密码不一致，请重新确认';
    }
    if (displayName.value.trim().length > 40) {
      return '昵称长度不能超过 40 个字符';
    }
  }
  return null;
}

async function handleSubmit(): Promise<void> {
  if (submitting.value) return;
  errorMessage.value = null;

  const validationError = validateForm();
  if (validationError) {
    errorMessage.value = validationError;
    return;
  }

  submitting.value = true;
  try {
    const normalizedEmail = email.value.trim().toLowerCase();
    if (isRegister.value) {
      await authStore.register({
        email: normalizedEmail,
        password: password.value,
        display_name: displayName.value.trim() || undefined,
      });
    } else {
      await authStore.login({
        email: normalizedEmail,
        password: password.value,
      });
    }
    const target = resolveSafeRedirect(route.query.redirect);
    await router.replace(target);
  } catch (err) {
    errorMessage.value = mapAuthError(err);
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="flex min-h-[calc(100dvh-13rem)] items-center justify-center py-4">
    <section class="ph-card w-full max-w-[420px] rounded-2xl p-6 sm:p-8">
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
        <div>
          <h1 class="text-lg font-semibold tracking-tight text-[var(--ph-text)]">
            {{ isRegister ? '创建 PulseHub 账号' : '登录 PulseHub' }}
          </h1>
          <p class="text-xs text-[var(--ph-text-muted)]">
            管理个人主题雷达、站内消息与专属订阅
          </p>
        </div>
      </div>

      <!-- Segmented Mode Switcher -->
      <div
        role="tablist"
        aria-label="登录或注册"
        class="mt-6 grid grid-cols-2 rounded-xl bg-[var(--ph-surface-recessed)] p-1"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="mode === 'login'"
          :class="[
            'rounded-lg py-1.5 text-xs font-medium transition-colors',
            mode === 'login'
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
          :aria-selected="mode === 'register'"
          :class="[
            'rounded-lg py-1.5 text-xs font-medium transition-colors',
            mode === 'register'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchMode('register')"
        >
          注册
        </button>
      </div>

      <!-- Error Alert -->
      <div
        v-if="errorMessage"
        role="alert"
        class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs leading-relaxed text-[var(--ph-danger)]"
      >
        {{ errorMessage }}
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
            type="email"
            autocomplete="email"
            required
            placeholder="name@example.com"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <div v-if="isRegister">
          <label for="auth-display-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            昵称 <span class="font-normal text-[var(--ph-text-muted)]">(选填)</span>
          </label>
          <input
            id="auth-display-name"
            v-model="displayName"
            type="text"
            autocomplete="nickname"
            maxlength="40"
            placeholder="留空将默认使用邮箱前缀"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <div>
          <label for="auth-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            {{ isRegister ? '设置密码' : '密码' }}
          </label>
          <input
            id="auth-password"
            v-model="password"
            type="password"
            :autocomplete="isRegister ? 'new-password' : 'current-password'"
            required
            :placeholder="isRegister ? '至少 8 位字符' : '请输入登录密码'"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <div v-if="isRegister">
          <label for="auth-confirm-password" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            确认密码
          </label>
          <input
            id="auth-confirm-password"
            v-model="confirmPassword"
            type="password"
            autocomplete="new-password"
            required
            placeholder="请再次输入密码"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <button
          type="submit"
          :disabled="submitting"
          class="inline-flex w-full items-center justify-center rounded-xl bg-[var(--ph-accent)] px-4 py-2.5 text-sm font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#0f1414]"
        >
          {{
            submitting
              ? isRegister
                ? '正在创建账号...'
                : '正在登录...'
              : isRegister
                ? '注册并进入'
                : '登录'
          }}
        </button>
      </form>

      <div class="mt-5 border-t border-[var(--ph-border)] pt-4 text-center">
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-accent)]"
        >
          <span>先逛逛公共事件广场</span>
          <span aria-hidden="true">→</span>
        </RouterLink>
      </div>
    </section>
  </div>
</template>

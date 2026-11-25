<script setup lang="ts">
</script>

<template>
  <div class="flex min-h-[calc(100dvh-13rem)] items-center justify-center py-4">
    <section class="ph-card w-full max-w-[440px] rounded-2xl p-6 sm:p-8">
      <div class="flex items-center gap-3">
        <span
          class="inline-flex h-9 w-9 items-center justify-center rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]"
          aria-hidden="true"
        >
          <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1">
            <circle cx="12" cy="12" r="3" />
            <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
          </svg>
        </span>
        <div>
          <span class="inline-flex items-center rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]">
            公测免登录畅读中
          </span>
          <h1 class="mt-1 text-xl font-semibold tracking-tight text-[var(--ph-text)]">
            登录 PulseHub
          </h1>
        </div>
      </div>

      <p class="mt-4 text-sm leading-relaxed text-[var(--ph-text-secondary)]">
        当前公测阶段已开放免登录浏览全部热点摘要与原文引用；个人邮箱登录、主题雷达同步与每日配额记录即将上线。
      </p>

      <!-- Explicitly disabled preview form (no non-functional fake actions) -->
      <form class="mt-6 space-y-3 border-t border-[var(--ph-border)] pt-5" @submit.prevent>
        <div>
          <label for="login-email-preview" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            个人邮箱
          </label>
          <input
            id="login-email-preview"
            type="email"
            disabled
            placeholder="name@example.com（账号体系即将开放）"
            class="mt-1.5 w-full cursor-not-allowed rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-3 py-2 text-sm text-[var(--ph-text-muted)] opacity-75"
          />
        </div>

        <button
          type="button"
          disabled
          class="w-full cursor-not-allowed rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-4 py-2 text-xs font-medium text-[var(--ph-text-muted)] opacity-75"
        >
          邮箱验证码登录（即将开放）
        </button>
      </form>

      <div class="mt-5 border-t border-[var(--ph-border)] pt-5">
        <RouterLink
          to="/"
          class="inline-flex w-full items-center justify-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
        >
          <span>免登录前往探索广场</span>
          <span aria-hidden="true">→</span>
        </RouterLink>
      </div>
    </section>
  </div>
</template>

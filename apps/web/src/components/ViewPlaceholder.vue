<script setup lang="ts">
defineProps<{
  badge: string;
  title: string;
  subtitle: string;
  highlights: string[];
}>();
</script>

<template>
  <section class="mx-auto mt-4 max-w-[680px] space-y-8">
    <header class="space-y-3 border-b border-[var(--ph-border)] pb-6">
      <span class="inline-flex items-center rounded-md bg-[var(--ph-accent-soft)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]">
        {{ badge }}
      </span>
      <h1 class="text-2xl font-semibold tracking-[-0.02em] text-[var(--ph-text)] sm:text-[26px]">
        {{ title }}
      </h1>
      <p class="max-w-[60ch] text-sm leading-relaxed text-[var(--ph-text-secondary)]">
        {{ subtitle }}
      </p>
    </header>

    <div class="space-y-3">
      <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
        即将带来的体验
      </h2>
      <ul class="divide-y divide-[var(--ph-border)] border-y border-[var(--ph-border)]">
        <li
          v-for="item in highlights"
          :key="item"
          class="flex items-start gap-3 py-3.5 text-sm leading-relaxed text-[var(--ph-text-secondary)]"
        >
          <span class="mt-2 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
          <span>{{ item }}</span>
        </li>
      </ul>
    </div>

    <div class="flex flex-wrap items-center gap-3 pt-1">
      <RouterLink
        to="/"
        class="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        <span>返回热点广场</span>
        <span aria-hidden="true">→</span>
      </RouterLink>
    </div>
  </section>
</template>

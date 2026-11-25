<script setup lang="ts">
defineProps<{
  title: string;
  subtitle: string;
  routePath: string;
  milestone: string;
  capabilities: string[];
}>();
</script>

<template>
  <section class="rounded-xl border border-slate-200 bg-white p-6 shadow-xs dark:border-slate-800 dark:bg-slate-900">
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-100 pb-4 dark:border-slate-800">
      <div>
        <div class="flex items-center gap-2">
          <span class="rounded bg-slate-100 px-2 py-0.5 font-mono text-xs text-slate-600 dark:bg-slate-800 dark:text-slate-300">
            {{ routePath }}
          </span>
          <span class="rounded bg-indigo-50 px-2 py-0.5 text-xs font-medium text-indigo-700 dark:bg-indigo-950/60 dark:text-indigo-300">
            {{ milestone }} 规划占位
          </span>
        </div>
        <h1 class="mt-2 text-xl font-semibold text-slate-900 dark:text-slate-100">{{ title }}</h1>
        <p class="mt-1 text-sm text-slate-600 dark:text-slate-400">{{ subtitle }}</p>
      </div>
    </div>

    <div class="mt-5">
      <h2 class="text-xs font-semibold tracking-wider text-slate-500 uppercase dark:text-slate-400">
        后续迭代核心能力边界
      </h2>
      <ul class="mt-3 grid gap-2 sm:grid-cols-2">
        <li
          v-for="item in capabilities"
          :key="item"
          class="rounded-lg border border-slate-100 bg-slate-50 px-3 py-2 text-sm text-slate-700 dark:border-slate-800 dark:bg-slate-800/60 dark:text-slate-300"
        >
          {{ item }}
        </li>
      </ul>
    </div>

    <div v-if="$slots.default" class="mt-6 border-t border-slate-100 pt-5 dark:border-slate-800">
      <slot />
    </div>
  </section>
</template>

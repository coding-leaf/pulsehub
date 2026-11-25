<script setup lang="ts">
import type { CitationItem } from '@/types/events';

defineProps<{
  citations: CitationItem[];
  activeCiteId: string | null;
}>();

function isSafeHttpUrl(rawUrl: string): boolean {
  return /^https?:\/\//i.test(rawUrl.trim());
}
</script>

<template>
  <section aria-labelledby="citations-heading" class="space-y-3">
    <div class="flex items-center justify-between gap-2">
      <h2 id="citations-heading" class="text-base font-semibold text-slate-900 dark:text-slate-100">
        原始信源引用索引
      </h2>
      <span class="text-xs text-slate-500 dark:text-slate-400">
        点击上方任意 [cite_id] 标签可自动定位并高亮对应原句
      </span>
    </div>

    <div v-if="citations.length === 0" class="rounded-xl border border-dashed border-slate-200 bg-slate-50 px-4 py-5 text-sm text-slate-500 dark:border-slate-800 dark:bg-slate-900/50 dark:text-slate-400">
      暂无原始溯源引用条目。
    </div>

    <ul v-else class="space-y-3">
      <li
        v-for="cite in citations"
        :id="`cite-${cite.cite_id}`"
        :key="cite.cite_id"
        :class="[
          'scroll-mt-24 rounded-xl border p-4 transition-all duration-300',
          activeCiteId === cite.cite_id
            ? 'border-indigo-500 bg-indigo-50/70 ring-2 ring-indigo-500/30 dark:border-indigo-400 dark:bg-indigo-950/40 dark:ring-indigo-400/30'
            : 'border-slate-200 bg-white shadow-xs dark:border-slate-800 dark:bg-slate-900',
        ]"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <span class="rounded bg-slate-900 px-2 py-0.5 font-mono text-xs font-semibold text-white dark:bg-slate-100 dark:text-slate-900">
              [{{ cite.cite_id }}]
            </span>
            <span class="rounded-full border border-slate-200 bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-700 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-300">
              {{ cite.source_name }}
            </span>
          </div>

          <a
            v-if="isSafeHttpUrl(cite.url)"
            :href="cite.url"
            target="_blank"
            rel="noopener noreferrer"
            class="inline-flex items-center gap-1 text-xs font-medium text-indigo-700 underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 dark:text-indigo-400"
          >
            <span>查看原文</span>
            <span aria-hidden="true">↗</span>
          </a>
        </div>

        <h3 class="mt-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
          {{ cite.title }}
        </h3>

        <blockquote class="mt-2 border-l-2 border-slate-300 pl-3 text-sm leading-relaxed text-slate-600 dark:border-slate-700 dark:text-slate-300">
          {{ cite.verbatim_quote }}
        </blockquote>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import type { CitationItem } from '@/types/events';

const props = withDefaults(
  defineProps<{
    citations: CitationItem[];
    activeCiteId: string | null;
    idPrefix?: string;
  }>(),
  {
    idPrefix: 'cite',
  },
);

function isSafeHttpUrl(rawUrl: string): boolean {
  return /^https?:\/\//i.test(rawUrl.trim());
}
</script>

<template>
  <section aria-labelledby="citations-heading" class="space-y-3">
    <div class="flex items-center justify-between gap-2 border-b border-[var(--ph-border)] pb-3">
      <div>
        <h2 id="citations-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
          参考来源
        </h2>
        <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
          点击正文中的引用编号，即可定位对应原文
        </p>
      </div>
      <span class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 font-mono text-[11px] text-[var(--ph-text-secondary)]">
        {{ citations.length }}
      </span>
    </div>

    <div
      v-if="citations.length === 0"
      class="rounded-lg bg-[var(--ph-surface-subtle)]/70 px-4 py-4 text-xs text-[var(--ph-text-muted)]"
    >
      暂无参考来源。
    </div>

    <ul v-else class="divide-y divide-[var(--ph-border)]">
      <li
        v-for="cite in citations"
        :id="`${props.idPrefix}-${cite.cite_id}`"
        :key="cite.cite_id"
        :class="[
          'scroll-mt-6 border-l-2 py-4 pr-2 pl-3 transition-colors duration-200',
          activeCiteId === cite.cite_id
            ? 'rounded-r-lg border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
            : 'border-transparent hover:bg-[var(--ph-surface-subtle)]/45',
        ]"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <span
              :class="[
                'rounded-md px-1.5 py-0.5 font-mono text-[11px] font-semibold',
                activeCiteId === cite.cite_id
                  ? 'bg-[var(--ph-accent)] text-white dark:text-[#0f1414]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text)]',
              ]"
            >
              {{ cite.cite_id }}
            </span>
            <span class="text-xs font-medium text-[var(--ph-text-secondary)]">
              {{ cite.source_name }}
            </span>
          </div>

          <a
            v-if="isSafeHttpUrl(cite.url)"
            :href="cite.url"
            target="_blank"
            rel="noopener noreferrer"
            class="inline-flex items-center gap-0.5 text-[11px] font-medium text-[var(--ph-accent)] underline-offset-2 hover:underline"
          >
            <span>原文</span>
            <span aria-hidden="true">↗</span>
          </a>
        </div>

        <h3 class="mt-2 text-xs font-semibold leading-snug text-[var(--ph-text)]">
          {{ cite.title }}
        </h3>

        <blockquote class="mt-2 border-l border-[var(--ph-border-strong)] pl-2.5 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          {{ cite.verbatim_quote }}
        </blockquote>
      </li>
    </ul>
  </section>
</template>

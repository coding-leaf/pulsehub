<script setup lang="ts">
withDefaults(
  defineProps<{
    page: number;
    totalPages: number;
    total?: number;
    loading?: boolean;
    ariaLabel?: string;
    showTotal?: boolean;
    bordered?: boolean;
  }>(),
  {
    total: undefined,
    loading: false,
    ariaLabel: '列表分页',
    showTotal: true,
    bordered: false,
  },
);

const emit = defineEmits<{
  change: [nextPage: number];
}>();
</script>

<template>
  <nav
    :aria-label="ariaLabel"
    :class="[
      'flex flex-wrap items-center justify-between gap-3 text-xs text-[var(--ph-text-muted)]',
      bordered ? 'border-t border-[var(--ph-border)] pt-5' : 'pt-1',
    ]"
  >
    <span class="ph-tabular">
      第 {{ page }} / {{ totalPages }} 页<template v-if="showTotal && total !== undefined"
        >（共 {{ total }} 条）</template
      >
    </span>
    <div class="flex items-center gap-2">
      <button
        type="button"
        :disabled="loading || page <= 1"
        class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:cursor-not-allowed disabled:opacity-45"
        @click="emit('change', page - 1)"
      >
        上一页
      </button>
      <button
        type="button"
        :disabled="loading || page >= totalPages"
        class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:cursor-not-allowed disabled:opacity-45"
        @click="emit('change', page + 1)"
      >
        下一页
      </button>
    </div>
  </nav>
</template>

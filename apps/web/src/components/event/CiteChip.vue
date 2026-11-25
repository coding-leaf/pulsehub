<script setup lang="ts">
defineProps<{
  citeId: string;
  active?: boolean;
}>();

const emit = defineEmits<{
  select: [citeId: string];
}>();
</script>

<template>
  <button
    type="button"
    :aria-pressed="Boolean(active)"
    :aria-label="`定位溯源引用 ${citeId}`"
    :class="[
      'shrink-0 rounded-md border px-1.5 py-0.5 font-mono text-[11px] leading-none',
      active
        ? 'border-[var(--ph-accent)] bg-[var(--ph-accent)] font-semibold text-white ring-2 ring-[var(--ph-accent-ring)] dark:text-[#0f1414]'
        : 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:bg-[var(--ph-accent-soft)] hover:text-[var(--ph-accent)]',
    ]"
    @click="emit('select', citeId)"
  >
    {{ citeId }}
  </button>
</template>

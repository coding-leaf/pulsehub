<script setup lang="ts">
import { computed } from 'vue';

const props = withDefaults(
  defineProps<{
    citeId: string;
    active?: boolean;
    displayNumber?: number;
    sourceName?: string;
    sourceTitle?: string;
    compact?: boolean;
  }>(),
  {
    active: false,
    compact: false,
  },
);

const emit = defineEmits<{
  select: [citeId: string];
}>();

const badgeLabel = computed(() =>
  props.displayNumber != null ? `[${props.displayNumber}]` : props.citeId,
);

const tooltipText = computed(() => {
  const parts = [props.sourceName?.trim(), props.sourceTitle?.trim()].filter(Boolean);
  if (parts.length > 0) return parts.join(' · ');
  if (props.displayNumber != null) return `查看第 ${props.displayNumber} 条参考来源`;
  return '查看参考来源';
});

const accessibleLabel = computed(() => {
  if (props.displayNumber != null) {
    return props.sourceName
      ? `查看第 ${props.displayNumber} 条参考来源：${props.sourceName}`
      : `查看第 ${props.displayNumber} 条参考来源`;
  }
  return `查看参考来源 ${props.citeId}`;
});
</script>

<template>
  <button
    type="button"
    :aria-pressed="Boolean(active)"
    :aria-label="accessibleLabel"
    :title="tooltipText"
    :class="[
      'inline-flex shrink-0 items-center justify-center whitespace-nowrap rounded-md border font-mono leading-none transition-colors duration-150',
      compact ? 'px-1 py-0.5 text-[10px]' : 'px-1.5 py-0.5 text-[11px]',
      active
        ? 'border-[var(--ph-accent)] bg-[var(--ph-accent)] font-semibold text-white ring-2 ring-[var(--ph-accent-ring)] dark:text-[#0f1414]'
        : 'border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:bg-[var(--ph-accent-soft)] hover:text-[var(--ph-accent)]',
    ]"
    @click="emit('select', citeId)"
  >
    {{ badgeLabel }}
  </button>
</template>

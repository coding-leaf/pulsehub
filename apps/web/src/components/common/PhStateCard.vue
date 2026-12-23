<script setup lang="ts">
import { computed } from 'vue';

export interface PhStateCardProps {
  variant?: 'empty' | 'error' | 'blocked';
  code?: string;
  title: string;
  description?: string;
  compact?: boolean;
}

const props = withDefaults(defineProps<PhStateCardProps>(), {
  variant: 'empty',
  code: undefined,
  description: undefined,
  compact: false,
});

const containerClasses = computed(() => {
  const padding = props.compact ? 'rounded-xl px-4 py-5' : 'rounded-2xl px-6 py-10';
  if (props.variant === 'error') {
    return `${padding} border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)]`;
  }
  if (props.variant === 'blocked') {
    return `${padding} border border-[var(--ph-danger)]/35 bg-[var(--ph-surface)]`;
  }
  return `${padding} ph-card`;
});

const codeClasses = computed(() => {
  if (props.variant === 'empty') {
    return 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]';
  }
  return 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]';
});

const titleClasses = computed(() => {
  const size = props.compact ? 'text-sm' : 'text-base';
  const color = props.variant === 'error' ? 'text-[var(--ph-danger)]' : 'text-[var(--ph-text)]';
  return `${size} font-semibold ${color}`;
});

const descClasses = computed(() => {
  const size = props.compact ? 'text-xs' : 'text-sm';
  return `mt-1.5 max-w-md ${size} leading-relaxed text-[var(--ph-text-secondary)]`;
});
</script>

<template>
  <div
    :role="variant === 'error' ? 'alert' : undefined"
    :class="['flex flex-col items-center text-center', containerClasses]"
    data-ph-state-card
    :data-variant="variant"
  >
    <span
      v-if="code"
      :class="[
        'mb-2.5 inline-flex items-center rounded-full px-2.5 py-0.5 text-[11px] font-medium ph-tabular',
        codeClasses,
      ]"
    >
      {{ code }}
    </span>

    <h3 :class="titleClasses">{{ title }}</h3>

    <p v-if="description" :class="descClasses">
      {{ description }}
    </p>

    <div v-if="$slots.default" class="mt-3 w-full">
      <slot />
    </div>

    <div
      v-if="$slots.actions"
      :class="['flex flex-wrap items-center justify-center gap-2', compact ? 'mt-3.5' : 'mt-5']"
    >
      <slot name="actions" />
    </div>
  </div>
</template>

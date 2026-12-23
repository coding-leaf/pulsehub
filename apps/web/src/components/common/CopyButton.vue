<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';

const props = withDefaults(
  defineProps<{
    text: string;
    label?: string;
    copiedLabel?: string;
    ariaLabel?: string;
    variant?: 'secondary' | 'primary' | 'ghost';
    size?: 'sm' | 'md';
    disabled?: boolean;
  }>(),
  {
    label: '复制',
    copiedLabel: '已复制',
    ariaLabel: undefined,
    variant: 'secondary',
    size: 'sm',
    disabled: false,
  },
);

const emit = defineEmits<{
  copied: [text: string];
  error: [err: unknown];
}>();

const copied = ref(false);
let resetTimer: number | null = null;

function clearResetTimer(): void {
  if (resetTimer !== null) {
    window.clearTimeout(resetTimer);
    resetTimer = null;
  }
}

const variantClasses = computed(() => {
  if (props.variant === 'primary') {
    return 'ph-btn ph-btn-primary';
  }
  if (props.variant === 'ghost') {
    return 'ph-btn border border-transparent bg-transparent text-[var(--ph-text-secondary)] hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]';
  }
  return 'ph-btn ph-btn-secondary';
});

const sizeClasses = computed(() => {
  if (props.size === 'md') {
    return 'px-3.5 py-2 text-xs';
  }
  return 'px-2.5 py-1 text-xs';
});

const resolvedAriaLabel = computed(() => {
  if (copied.value) return props.copiedLabel;
  return props.ariaLabel ?? props.label;
});

async function handleCopy(): Promise<void> {
  if (props.disabled || !props.text) return;
  try {
    if (!navigator.clipboard || typeof navigator.clipboard.writeText !== 'function') {
      throw new Error('Clipboard API unavailable');
    }
    await navigator.clipboard.writeText(props.text);
    copied.value = true;
    clearResetTimer();
    resetTimer = window.setTimeout(() => {
      copied.value = false;
      resetTimer = null;
    }, 2000);
    emit('copied', props.text);
  } catch (err) {
    copied.value = false;
    emit('error', err);
  }
}

onBeforeUnmount(() => {
  clearResetTimer();
});
</script>

<template>
  <button
    type="button"
    :disabled="disabled || !text"
    :aria-label="resolvedAriaLabel"
    :data-copied="copied ? 'true' : 'false'"
    :class="[
      variantClasses,
      sizeClasses,
      copied && variant !== 'primary'
        ? 'border-[var(--ph-success)]/45 text-[var(--ph-success)]'
        : '',
    ]"
    @click="handleCopy"
  >
    <svg
      v-if="copied"
      class="h-3.5 w-3.5 shrink-0"
      viewBox="0 0 20 20"
      fill="currentColor"
      aria-hidden="true"
    >
      <path
        fill-rule="evenodd"
        d="M16.704 5.29a1 1 0 0 1 .006 1.414l-7.25 7.3a1 1 0 0 1-1.42 0l-3.25-3.27a1 1 0 1 1 1.42-1.41l2.54 2.556 6.54-6.584a1 1 0 0 1 1.414-.006Z"
        clip-rule="evenodd"
      />
    </svg>
    <svg
      v-else
      class="h-3.5 w-3.5 shrink-0"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="1.8"
      stroke-linecap="round"
      stroke-linejoin="round"
      aria-hidden="true"
    >
      <rect x="9" y="9" width="13" height="13" rx="2" ry="2" />
      <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1" />
    </svg>
    <span aria-live="polite">{{ copied ? copiedLabel : label }}</span>
  </button>
</template>

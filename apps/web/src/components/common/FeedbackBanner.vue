<script setup lang="ts">
withDefaults(
  defineProps<{
    type?: 'success' | 'error' | 'warning';
    text: string;
    dismissible?: boolean;
    compact?: boolean;
  }>(),
  {
    type: 'success',
    dismissible: true,
    compact: false,
  },
);

const emit = defineEmits<{
  dismiss: [];
}>();
</script>

<template>
  <div
    :role="type === 'error' ? 'alert' : 'status'"
    aria-live="polite"
    :class="[
      'flex items-center justify-between gap-3 rounded-xl border text-xs',
      compact ? 'px-3.5 py-2' : 'px-4 py-2.5',
      type === 'success'
        ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
        : type === 'warning'
          ? 'border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
    ]"
  >
    <span class="min-w-0 break-words">{{ text }}</span>
    <div class="flex shrink-0 items-center gap-3">
      <slot name="actions" />
      <button
        v-if="dismissible"
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="emit('dismiss')"
      >
        关闭
      </button>
    </div>
  </div>
</template>

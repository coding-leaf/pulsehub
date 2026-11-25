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
    :aria-label="`定位溯源引用 ${citeId}`"
    :class="[
      'shrink-0 rounded px-1.5 py-0.5 font-mono text-[11px] font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600',
      active
        ? 'bg-indigo-600 text-white dark:bg-indigo-500'
        : 'border border-indigo-200 bg-indigo-50 text-indigo-700 hover:bg-indigo-100 dark:border-indigo-800/70 dark:bg-indigo-950/60 dark:text-indigo-300 dark:hover:bg-indigo-900/60',
    ]"
    @click="emit('select', citeId)"
  >
    [{{ citeId }}]
  </button>
</template>

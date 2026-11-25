<script setup lang="ts">
import { computed, ref, watch } from 'vue';

interface Props {
  src?: string | null;
  alt: string;
  aspectClass?: string;
  imgClass?: string;
}

const props = withDefaults(defineProps<Props>(), {
  src: null,
  aspectClass: 'aspect-[16/10]',
  imgClass: '',
});

const emit = defineEmits<{
  (e: 'failed'): void;
}>();

const hasError = ref(false);

const normalizedSrc = computed<string | null>(() => {
  const raw = props.src?.trim();
  if (!raw) return null;
  return /^https?:\/\//i.test(raw) ? raw : null;
});

const isVisible = computed<boolean>(() => Boolean(normalizedSrc.value) && !hasError.value);

watch(
  () => props.src,
  () => {
    hasError.value = false;
  },
);

function markFailed(): void {
  if (hasError.value) return;
  hasError.value = true;
  emit('failed');
}

function handleLoad(event: Event): void {
  const img = event.target as HTMLImageElement | null;
  if (img && (img.naturalWidth <= 1 || img.naturalHeight <= 1)) {
    markFailed();
  }
}
</script>

<template>
  <div
    v-if="isVisible"
    :class="['overflow-hidden bg-[var(--ph-surface-subtle)]', aspectClass]"
  >
    <img
      :src="normalizedSrc!"
      :alt="alt"
      referrerpolicy="no-referrer"
      loading="lazy"
      decoding="async"
      :class="['h-full w-full object-cover', imgClass]"
      @error="markFailed"
      @load="handleLoad"
    />
  </div>
</template>

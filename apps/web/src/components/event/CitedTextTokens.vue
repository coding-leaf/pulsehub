<script setup lang="ts">
import CiteChip from '@/components/event/CiteChip.vue';
import type { CitedInlineToken } from '@/utils/citations';

withDefaults(
  defineProps<{
    tokens: readonly CitedInlineToken[];
    activeCiteId?: string | null;
  }>(),
  {
    activeCiteId: null,
  },
);

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();
</script>

<template>
  <template v-for="(token, idx) in tokens" :key="idx">
    <template v-if="token.type === 'text'">{{ token.text }}</template>
    <strong v-else-if="token.type === 'strong'" class="font-semibold text-[var(--ph-text)]">
      {{ token.text }}
    </strong>
    <CiteChip
      v-else
      :cite-id="token.citeId"
      :display-number="token.index"
      :source-name="token.item.source_name"
      :source-title="token.item.title"
      :active="activeCiteId === token.citeId"
      compact
      class="mx-0.5 align-baseline"
      @select="emit('selectCite', $event)"
    />
  </template>
</template>

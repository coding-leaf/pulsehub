<script setup lang="ts">
import { computed } from 'vue';

import CitedTextTokens from '@/components/event/CitedTextTokens.vue';
import type { CitationItem } from '@/types/events';
import {
  buildCitationIndex,
  parseCitedBlocks,
  parseInlineCitedTokens,
  type CitedBlock,
  type CitedInlineToken,
} from '@/utils/citations';

const props = withDefaults(
  defineProps<{
    text?: string | null;
    citations?: readonly CitationItem[];
    activeCiteId?: string | null;
    inline?: boolean;
  }>(),
  {
    text: '',
    citations: () => [],
    activeCiteId: null,
    inline: false,
  },
);

const emit = defineEmits<{
  selectCite: [citeId: string];
}>();

const citationIndex = computed(() => buildCitationIndex(props.citations));

const inlineTokens = computed<CitedInlineToken[]>(() => {
  if (!props.inline) return [];
  const raw = (props.text ?? '').replace(/\r\n/g, '\n').replace(/\n+/g, ' ').trim();
  if (!raw) return [];
  return parseInlineCitedTokens(raw, citationIndex.value);
});

const blocks = computed<CitedBlock[]>(() => {
  if (props.inline) return [];
  return parseCitedBlocks(props.text, citationIndex.value);
});
</script>

<template>
  <span v-if="inline" class="inline">
    <CitedTextTokens
      :tokens="inlineTokens"
      :active-cite-id="activeCiteId"
      @select-cite="emit('selectCite', $event)"
    />
  </span>

  <div v-else class="space-y-2.5">
    <template v-for="(block, bIdx) in blocks" :key="bIdx">
      <p v-if="block.type === 'paragraph'" class="leading-[1.78]">
        <CitedTextTokens
          :tokens="block.tokens"
          :active-cite-id="activeCiteId"
          @select-cite="emit('selectCite', $event)"
        />
      </p>

      <component
        :is="block.type === 'ul' ? 'ul' : 'ol'"
        v-else
        :class="[
          'space-y-1.5 pl-5 leading-[1.72]',
          block.type === 'ul' ? 'list-disc' : 'list-decimal',
        ]"
      >
        <li v-for="(itemTokens, iIdx) in block.items" :key="iIdx">
          <CitedTextTokens
            :tokens="itemTokens"
            :active-cite-id="activeCiteId"
            @select-cite="emit('selectCite', $event)"
          />
        </li>
      </component>
    </template>
  </div>
</template>

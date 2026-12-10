<script setup lang="ts">
import { computed } from 'vue';

import CiteChip from '@/components/event/CiteChip.vue';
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
    <template v-for="(token, idx) in inlineTokens" :key="idx">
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
  </span>

  <div v-else class="space-y-2.5">
    <template v-for="(block, bIdx) in blocks" :key="bIdx">
      <p v-if="block.type === 'paragraph'" class="leading-[1.78]">
        <template v-for="(token, tIdx) in block.tokens" :key="tIdx">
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
      </p>

      <ul v-else-if="block.type === 'ul'" class="list-disc space-y-1.5 pl-5 leading-[1.72]">
        <li v-for="(itemTokens, iIdx) in block.items" :key="iIdx">
          <template v-for="(token, tIdx) in itemTokens" :key="tIdx">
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
        </li>
      </ul>

      <ol v-else class="list-decimal space-y-1.5 pl-5 leading-[1.72]">
        <li v-for="(itemTokens, iIdx) in block.items" :key="iIdx">
          <template v-for="(token, tIdx) in itemTokens" :key="tIdx">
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
        </li>
      </ol>
    </template>
  </div>
</template>

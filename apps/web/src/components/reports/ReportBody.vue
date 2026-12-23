<script setup lang="ts">
import { computed, nextTick, ref } from 'vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import CitedText from '@/components/event/CitedText.vue';
import SourceChipStrip from '@/components/event/SourceChipStrip.vue';
import type { CitationItem } from '@/types/events';
import type { ReportBulletPoint, ReportSection } from '@/types/reports';
import {
  buildCitationIndex,
  extractCitedIds,
  lookupCitation,
  type IndexedCitation,
} from '@/utils/citations';

const props = withDefaults(
  defineProps<{
    executiveSummary: string;
    sections: ReportSection[];
    keyTakeaways: ReportBulletPoint[];
    citations: CitationItem[];
    idPrefix?: string;
  }>(),
  {
    idPrefix: 'report-cite',
  },
);

const activeCiteId = ref<string | null>(null);
const citationIndex = computed(() => buildCitationIndex(props.citations));

function resolveBulletChip(point: ReportBulletPoint): IndexedCitation | null {
  const citeId = (point.cite_id ?? '').trim();
  if (!citeId) return null;
  if (extractCitedIds(point.text).has(citeId.toUpperCase())) return null;
  return lookupCitation(citationIndex.value, citeId) ?? null;
}

async function handleSelectCite(citeId: string): Promise<void> {
  activeCiteId.value = citeId;
  await nextTick();
  const target = document.getElementById(`${props.idPrefix}-${citeId}`);
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }
}
</script>

<template>
  <div class="space-y-6">
    <!-- Top Source Overview Strip -->
    <div v-if="citations.length > 0" class="ph-no-print">
      <SourceChipStrip
        :citations="citations"
        :active-cite-id="activeCiteId"
        :max-visible="6"
        label="引用来源"
        @select-cite="handleSelectCite"
      />
    </div>

    <!-- Executive Summary -->
    <section v-if="executiveSummary" class="ph-print-avoid-break space-y-2">
      <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
        执行摘要
      </h2>
      <div
        data-testid="report-executive-summary"
        class="border-l-2 border-[var(--ph-accent)] pl-4 text-sm leading-relaxed text-[var(--ph-text)]"
      >
        <CitedText
          :text="executiveSummary"
          :citations="citations"
          :active-cite-id="activeCiteId"
          @select-cite="handleSelectCite"
        />
      </div>
    </section>

    <!-- Structured Sections -->
    <section
      v-for="(section, sIdx) in sections"
      :key="`${section.heading}-${sIdx}`"
      class="ph-print-avoid-break space-y-2.5 border-t border-[var(--ph-border)] pt-5"
    >
      <h2 class="text-base font-semibold tracking-tight text-[var(--ph-text)]">
        {{ section.heading }}
      </h2>

      <div
        v-if="section.content"
        class="text-sm leading-relaxed text-[var(--ph-text-secondary)]"
      >
        <CitedText
          :text="section.content"
          :citations="citations"
          :active-cite-id="activeCiteId"
          @select-cite="handleSelectCite"
        />
      </div>

      <ul
        v-if="section.bullet_points && section.bullet_points.length > 0"
        class="space-y-2 rounded-xl bg-[var(--ph-surface-subtle)]/55 px-4 py-3.5 text-sm text-[var(--ph-text)]"
      >
        <li
          v-for="(bp, bIdx) in section.bullet_points"
          :key="`bp-${sIdx}-${bIdx}`"
          class="flex items-start gap-2.5 leading-relaxed"
        >
          <span
            class="mt-2 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]"
            aria-hidden="true"
          />
          <span class="min-w-0 flex-1 space-x-1">
            <CitedText
              :text="bp.text"
              :citations="citations"
              :active-cite-id="activeCiteId"
              inline
              @select-cite="handleSelectCite"
            />
            <CiteChip
              v-if="resolveBulletChip(bp)"
              :cite-id="resolveBulletChip(bp)!.item.cite_id"
              :display-number="resolveBulletChip(bp)!.index"
              :source-name="resolveBulletChip(bp)!.item.source_name"
              :source-title="resolveBulletChip(bp)!.item.title"
              :active="activeCiteId === resolveBulletChip(bp)!.item.cite_id"
              compact
              @select="handleSelectCite"
            />
          </span>
        </li>
      </ul>
    </section>

    <!-- Key Takeaways -->
    <section
      v-if="keyTakeaways && keyTakeaways.length > 0"
      class="ph-print-avoid-break space-y-2.5 border-t border-[var(--ph-border)] pt-5"
    >
      <h2 class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
        核心结论与观察点
      </h2>
      <ol class="space-y-2.5" data-testid="report-key-takeaways">
        <li
          v-for="(item, idx) in keyTakeaways"
          :key="`takeaway-${idx}`"
          class="flex items-start gap-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3 text-sm leading-relaxed text-[var(--ph-text)]"
        >
          <span
            class="ph-tabular mt-0.5 inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-md bg-[var(--ph-accent-soft)] font-mono text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            {{ idx + 1 }}
          </span>
          <span class="min-w-0 flex-1 space-x-1">
            <CitedText
              :text="item.text"
              :citations="citations"
              :active-cite-id="activeCiteId"
              inline
              @select-cite="handleSelectCite"
            />
            <CiteChip
              v-if="resolveBulletChip(item)"
              :cite-id="resolveBulletChip(item)!.item.cite_id"
              :display-number="resolveBulletChip(item)!.index"
              :source-name="resolveBulletChip(item)!.item.source_name"
              :source-title="resolveBulletChip(item)!.item.title"
              :active="activeCiteId === resolveBulletChip(item)!.item.cite_id"
              compact
              @select="handleSelectCite"
            />
          </span>
        </li>
      </ol>
    </section>

    <!-- Citations List -->
    <section class="ph-print-avoid-break border-t border-[var(--ph-border)] pt-5">
      <CitationSourceList
        :citations="citations"
        :active-cite-id="activeCiteId"
        :id-prefix="idPrefix"
      />
    </section>
  </div>
</template>

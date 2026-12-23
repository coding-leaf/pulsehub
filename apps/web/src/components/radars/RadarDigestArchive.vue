<script setup lang="ts">
import { ref, watch } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchRadarDigests } from '@/services/radars';
import type { RadarDigestArchiveItem } from '@/types/radars';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  radarId: string;
}>();

const emit = defineEmits<{
  select: [digest: RadarDigestArchiveItem];
}>();

const expanded = ref(false);
const loading = ref(false);
const loaded = ref(false);
const error = ref<string | null>(null);
const items = ref<RadarDigestArchiveItem[]>([]);
const selectedId = ref<string | null>(null);

async function loadArchive(): Promise<void> {
  if (loading.value) return;
  loading.value = true;
  error.value = null;
  try {
    const res = await fetchRadarDigests(props.radarId, 20);
    items.value = res.items;
    loaded.value = true;
  } catch (err) {
    error.value = formatApiErrorMessage(err, '加载历史简报归档失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

function toggleArchive(): void {
  expanded.value = !expanded.value;
  if (expanded.value && !loaded.value) {
    void loadArchive();
  }
}

function selectDigest(item: RadarDigestArchiveItem): void {
  selectedId.value = item.digest_id;
  emit('select', item);
}

watch(
  () => props.radarId,
  () => {
    expanded.value = false;
    loaded.value = false;
    items.value = [];
    selectedId.value = null;
    error.value = null;
  },
);
</script>

<template>
  <div class="mt-4 border-t border-[var(--ph-border)] pt-3">
    <button
      type="button"
      data-testid="toggle-digest-archive-btn"
      :aria-expanded="expanded"
      class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-accent)]"
      @click="toggleArchive"
    >
      <span>{{ expanded ? '收起历史简报归档' : '历史简报归档' }}</span>
      <span v-if="loaded" class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
        ({{ items.length }})
      </span>
    </button>

    <div v-if="expanded" class="mt-3 space-y-2" data-testid="digest-archive-panel">
      <div v-if="loading" class="space-y-2" aria-busy="true">
        <div class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
        <div class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>

      <p
        v-else-if="error"
        role="alert"
        class="rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
      >
        {{ error }}
      </p>

      <p
        v-else-if="items.length === 0"
        class="rounded-lg border border-dashed border-[var(--ph-border)] px-3 py-3 text-center text-xs text-[var(--ph-text-muted)]"
      >
        暂无历史简报归档记录
      </p>

      <ul v-else class="space-y-1.5">
        <li v-for="item in items" :key="item.digest_id">
          <button
            type="button"
            :data-testid="`archive-digest-${item.digest_id}`"
            :class="[
              'w-full rounded-xl border px-3.5 py-2.5 text-left transition-colors',
              selectedId === item.digest_id
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-bg)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="selectDigest(item)"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
              <span class="ph-tabular font-mono">{{ formatDateTime(item.created_at) }}</span>
              <span class="ph-tabular">覆盖 {{ item.covered_event_count }} 起事件</span>
            </div>
            <p class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text)]">
              {{ stripInlineCiteTags(item.summary) }}
            </p>
          </button>
        </li>
      </ul>
    </div>
  </div>
</template>

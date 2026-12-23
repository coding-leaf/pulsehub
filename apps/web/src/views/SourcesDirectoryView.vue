<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchSourcesDirectory } from '@/services/discovery';
import { useChannelsStore } from '@/stores/channels';
import type { SourceDirectoryItem, SourceHealthStatus } from '@/types/discovery';
import { formatDateTime } from '@/utils/format';

const channelsStore = useChannelsStore();

const items = ref<SourceDirectoryItem[]>([]);
const total = ref(0);
const loading = ref(true);
const error = ref<string | null>(null);

const selectedChannel = ref('');
const selectedRegion = ref<'' | 'domestic' | 'overseas'>('');

const channels = computed(() => channelsStore.channels);

const STATUS_META: Record<SourceHealthStatus, { label: string; dotClass: string; badgeClass: string }> = {
  healthy: {
    label: '正常',
    dotClass: 'bg-[var(--ph-success)]',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  degraded: {
    label: '波动',
    dotClass: 'bg-[var(--ph-warning)]',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  cooldown: {
    label: '冷却中',
    dotClass: 'bg-[var(--ph-danger)]',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
};

function resolveStatusMeta(status: SourceHealthStatus) {
  return STATUS_META[status] ?? STATUS_META.healthy;
}

function resolveRegionLabel(region: string): string {
  if (region === 'domestic') return '国内';
  if (region === 'overseas') return '海外';
  return region;
}

async function loadDirectory(): Promise<void> {
  loading.value = true;
  error.value = null;
  try {
    const res = await fetchSourcesDirectory({
      channel: selectedChannel.value || undefined,
      region: selectedRegion.value || undefined,
    });
    items.value = res.items;
    total.value = res.total;
  } catch (err) {
    error.value = formatApiErrorMessage(err, '加载信源目录失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

function selectRegion(region: '' | 'domestic' | 'overseas'): void {
  if (selectedRegion.value === region) return;
  selectedRegion.value = region;
  void loadDirectory();
}

function selectChannel(channelKey: string): void {
  if (selectedChannel.value === channelKey) return;
  selectedChannel.value = channelKey;
  void loadDirectory();
}

onMounted(() => {
  void channelsStore.ensureLoaded();
  void loadDirectory();
});
</script>

<template>
  <div class="mx-auto max-w-[1000px] space-y-6">
    <header class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">信源目录</h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          公开收录的资讯信源健康度与近 7 天报道覆盖概览
        </p>
      </div>
      <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">共 {{ total }} 个信源</span>
    </header>

    <!-- Filter Bar -->
    <section class="ph-card flex flex-wrap items-center justify-between gap-3 rounded-xl p-4">
      <div role="group" aria-label="频道筛选" class="flex flex-wrap items-center gap-1.5">
        <button
          type="button"
          :aria-pressed="selectedChannel === ''"
          :class="[
            'rounded-lg border px-2.5 py-1 text-xs transition-colors',
            selectedChannel === ''
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
          ]"
          @click="selectChannel('')"
        >
          全部频道
        </button>
        <button
          v-for="ch in channels"
          :key="ch.channel_key"
          type="button"
          :aria-pressed="selectedChannel === ch.channel_key"
          :class="[
            'rounded-lg border px-2.5 py-1 text-xs transition-colors',
            selectedChannel === ch.channel_key
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
          ]"
          @click="selectChannel(ch.channel_key)"
        >
          {{ ch.display_name }}
        </button>
      </div>

      <div
        role="group"
        aria-label="地区筛选"
        class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1 text-xs"
      >
        <button
          v-for="opt in [
            { value: '' as const, label: '全部地区' },
            { value: 'domestic' as const, label: '国内' },
            { value: 'overseas' as const, label: '海外' },
          ]"
          :key="opt.value || 'all'"
          type="button"
          :data-testid="`source-region-${opt.value || 'all'}`"
          :aria-pressed="selectedRegion === opt.value"
          :class="[
            'rounded-lg px-3 py-1 font-medium transition-colors',
            selectedRegion === opt.value
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="selectRegion(opt.value)"
        >
          {{ opt.label }}
        </button>
      </div>
    </section>

    <div v-if="loading" class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-busy="true">
      <div v-for="idx in 6" :key="idx" class="ph-card h-28 animate-pulse rounded-xl p-4" />
    </div>

    <PhStateCard
      v-else-if="error"
      variant="error"
      :title="error"
      compact
    >
      <template #actions>
        <button
          type="button"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          @click="loadDirectory"
        >
          重新加载
        </button>
      </template>
    </PhStateCard>

    <PhStateCard
      v-else-if="items.length === 0"
      variant="empty"
      title="当前筛选条件下暂无公开信源"
      compact
    />

    <div
      v-else
      data-testid="sources-directory-grid"
      class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3"
    >
      <RouterLink
        v-for="src in items"
        :key="src.source_id"
        :to="{ path: '/', query: { source: src.name } }"
        :data-testid="`source-card-${src.source_id}`"
        class="ph-card-interactive flex flex-col justify-between gap-3 rounded-xl p-4"
      >
        <div class="space-y-2">
          <div class="flex items-start justify-between gap-2">
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">{{ src.name }}</h2>
            <span
              :class="[
                'inline-flex shrink-0 items-center gap-1.5 rounded-md px-2 py-0.5 text-[11px] font-medium',
                resolveStatusMeta(src.status).badgeClass,
              ]"
            >
              <span :class="['h-1.5 w-1.5 rounded-full', resolveStatusMeta(src.status).dotClass]" />
              <span>{{ resolveStatusMeta(src.status).label }}</span>
            </span>
          </div>

          <div class="flex flex-wrap items-center gap-1.5 text-[11px] text-[var(--ph-text-secondary)]">
            <span class="rounded bg-[var(--ph-surface-subtle)] px-2 py-0.5">
              {{ channelsStore.resolveLabel(src.channel_key) }}
            </span>
            <span class="rounded bg-[var(--ph-surface-subtle)] px-2 py-0.5">
              {{ resolveRegionLabel(src.region) }}
            </span>
          </div>
        </div>

        <div
          class="flex items-center justify-between border-t border-[var(--ph-border)] pt-2.5 text-[11px] text-[var(--ph-text-muted)]"
        >
          <span class="ph-tabular">近 7 天 {{ src.recent_event_count_7d }} 起事件</span>
          <span class="ph-tabular font-mono">
            {{ src.last_fetched_at ? formatDateTime(src.last_fetched_at) : '—' }}
          </span>
        </div>
      </RouterLink>
    </div>
  </div>
</template>

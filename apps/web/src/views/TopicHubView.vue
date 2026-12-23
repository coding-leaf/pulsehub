<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import PhStateCard from '@/components/common/PhStateCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchTopicHub } from '@/services/discovery';
import { useChannelsStore } from '@/stores/channels';
import type { TopicHubPayload } from '@/types/discovery';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';

const route = useRoute();
const router = useRouter();
const channelsStore = useChannelsStore();

const topic = computed(() => String(route.params.topic ?? '').trim());

const data = ref<TopicHubPayload | null>(null);
const loading = ref(true);
const error = ref<string | null>(null);

const maxDailyCount = computed(() => {
  const counts = (data.value?.daily_trend ?? []).map((p) => p.count);
  return Math.max(1, ...counts);
});

async function loadTopic(): Promise<void> {
  if (!topic.value) {
    data.value = null;
    loading.value = false;
    return;
  }
  loading.value = true;
  error.value = null;
  try {
    data.value = await fetchTopicHub(topic.value, 20);
  } catch (err) {
    data.value = null;
    error.value = formatApiErrorMessage(err, '加载主题页失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

function handleTrackTopic(): void {
  if (!topic.value) return;
  void router.push({ path: '/radars', query: { topic: topic.value } });
}

watch(
  topic,
  () => {
    void channelsStore.ensureLoaded();
    void loadTopic();
  },
  { immediate: true },
);
</script>

<template>
  <div class="mx-auto max-w-[960px] space-y-6">
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div class="space-y-1">
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
        >
          <span>←</span>
          <span>热点广场</span>
        </RouterLink>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">{{ topic }}</h1>
      </div>

      <button
        v-if="data && !data.blocked"
        type="button"
        data-testid="track-topic-btn"
        class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
        @click="handleTrackTopic"
      >
        追踪该主题
      </button>
    </header>

    <div v-if="loading" class="space-y-3" aria-busy="true">
      <div class="ph-card h-28 animate-pulse rounded-xl p-5" />
      <div class="ph-card h-44 animate-pulse rounded-xl p-5" />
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
          @click="loadTopic"
        >
          重试
        </button>
      </template>
    </PhStateCard>

    <PhStateCard
      v-else-if="data?.blocked"
      variant="blocked"
      data-testid="topic-blocked-state"
      title="该主题暂不支持聚合展示"
      description="当前关键词超出公开聚合范围，请返回广场浏览其他主题。"
    >
      <template #actions>
        <RouterLink
          to="/"
          class="inline-flex rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
        >
          返回热点广场
        </RouterLink>
      </template>
    </PhStateCard>

    <template v-else-if="data">
      <!-- Summary: 7d Trend Bars & Channel Breakdown -->
      <section class="grid gap-4 sm:grid-cols-2">
        <div class="ph-card space-y-3 rounded-xl p-4">
          <div class="flex items-center justify-between text-xs">
            <span class="font-semibold text-[var(--ph-text)]">近 7 天热度分布</span>
            <span class="ph-tabular text-[var(--ph-text-muted)]">
              累计 {{ data.total_events }} 起事件
            </span>
          </div>
          <div
            v-if="data.daily_trend.length > 0"
            class="flex h-20 items-end gap-1.5 pt-2"
            data-testid="topic-trend-bars"
          >
            <div
              v-for="pt in data.daily_trend"
              :key="pt.date"
              class="flex flex-1 flex-col items-center gap-1"
              :title="`${pt.date}: ${pt.count} 起事件`"
            >
              <div
                class="w-full rounded-t bg-[var(--ph-accent)]/75 transition-all"
                :style="{ height: `${Math.max(6, Math.round((pt.count / maxDailyCount) * 56))}px` }"
              />
              <span class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                {{ pt.date.slice(5) }}
              </span>
            </div>
          </div>
          <p v-else class="py-4 text-center text-xs text-[var(--ph-text-muted)]">暂无趋势数据</p>
        </div>

        <div class="ph-card space-y-3 rounded-xl p-4">
          <span class="block text-xs font-semibold text-[var(--ph-text)]">频道分布</span>
          <div v-if="data.channels.length > 0" class="flex flex-wrap gap-2">
            <span
              v-for="ch in data.channels"
              :key="ch.channel_key"
              class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)]"
            >
              <span>{{ channelsStore.resolveLabel(ch.channel_key) }}</span>
              <span class="ph-tabular font-semibold text-[var(--ph-text)]">{{ ch.count }}</span>
            </span>
          </div>
          <p v-else class="py-4 text-center text-xs text-[var(--ph-text-muted)]">暂无频道数据</p>
        </div>
      </section>

      <!-- Event List -->
      <PhStateCard
        v-if="data.items.length === 0"
        variant="empty"
        :title="`近 30 天内暂未收录与「${topic}」直接相关的公开事件`"
        compact
      />

      <div v-else class="space-y-3" data-testid="topic-events-list">
        <article
          v-for="item in data.items"
          :key="item.event_id"
          class="ph-card-interactive rounded-xl p-5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
            <span class="font-medium text-[var(--ph-accent)]">
              {{ channelsStore.resolveLabel(item.channel_key) }}
            </span>
            <time class="ph-tabular font-mono">{{ formatDateTime(item.updated_at) }}</time>
          </div>
          <RouterLink
            :to="`/events/${encodeURIComponent(item.event_id)}`"
            class="mt-1.5 block text-base font-semibold leading-snug text-[var(--ph-text)] hover:text-[var(--ph-accent)]"
          >
            {{ item.title }}
          </RouterLink>
          <p
            v-if="item.summary_lead"
            class="mt-1.5 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
          >
            {{ stripInlineCiteTags(item.summary_lead) }}
          </p>
        </article>
      </div>
    </template>
  </div>
</template>

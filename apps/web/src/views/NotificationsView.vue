<script setup lang="ts">
import { onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import NotificationChannelsTab from '@/components/notifications/NotificationChannelsTab.vue';
import NotificationInboxTab from '@/components/notifications/NotificationInboxTab.vue';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useRadarsStore } from '@/stores/radars';

type ActiveTab = 'hits' | 'channels';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const channelsStore = useChannelsStore();
const radarsStore = useRadarsStore();

function resolveTabFromQuery(rawTab: unknown): ActiveTab {
  const first = Array.isArray(rawTab) ? rawTab[0] : rawTab;
  return first === 'channels' ? 'channels' : 'hits';
}

const activeTab = ref<ActiveTab>(resolveTabFromQuery(route.query.tab));
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

function showFeedback(payload: { type: 'success' | 'error'; text: string }): void {
  feedback.value = payload;
}

function switchTab(tab: ActiveTab): void {
  activeTab.value = tab;
  const nextQuery = { ...route.query };
  if (tab === 'channels') {
    nextQuery.tab = 'channels';
  } else {
    delete nextQuery.tab;
  }
  void router.replace({ query: nextQuery });
}

watch(
  () => route.query.tab,
  (rawTab) => {
    const nextTab = resolveTabFromQuery(rawTab);
    if (activeTab.value !== nextTab) {
      activeTab.value = nextTab;
    }
  },
);

onMounted(() => {
  void radarsStore.ensureLoaded();
  void channelsStore.ensureLoaded();
});
</script>

<template>
  <div class="mx-auto max-w-[920px] space-y-6">
    <!-- Header -->
    <header class="flex flex-wrap items-end justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          消息中心
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          查看雷达命中提醒，管理个人专属 RSS 与外部推送渠道
        </p>
      </div>

      <!-- Dual Tabs -->
      <div
        role="tablist"
        aria-label="消息中心分类"
        class="inline-flex rounded-xl bg-[var(--ph-surface-recessed)] p-1"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'hits'"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'hits'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('hits')"
        >
          <span>雷达命中</span>
          <span
            v-if="authStore.unreadCount > 0"
            class="ph-tabular rounded-full bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]"
          >
            {{ authStore.unreadCount }}
          </span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'channels'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'channels'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('channels')"
        >
          推送与订阅
        </button>
      </div>
    </header>

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <NotificationInboxTab
      v-if="activeTab === 'hits'"
      @feedback="showFeedback"
    />

    <NotificationChannelsTab
      v-else
      @feedback="showFeedback"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';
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

const notificationTabs = computed<PhTabItem[]>(() => [
  {
    key: 'hits',
    label: '雷达命中',
    badge: authStore.unreadCount > 0 ? authStore.unreadCount : undefined,
    badgeTone: 'neutral',
  },
  {
    key: 'channels',
    label: '推送与订阅',
  },
]);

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
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">消息</h1>
      </div>

      <!-- Dual Tabs -->
      <PhTabs
        :model-value="activeTab"
        :tabs="notificationTabs"
        ariaLabel="消息分类"
        id-prefix="notifications"
        size="sm"
        @update:model-value="(key) => switchTab(key as ActiveTab)"
      />
    </header>

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <div
      id="notifications-panel-hits"
      v-if="activeTab === 'hits'"
      role="tabpanel"
      aria-labelledby="notifications-tab-hits"
    >
      <NotificationInboxTab @feedback="showFeedback" />
    </div>

    <div
      id="notifications-panel-channels"
      v-else
      role="tabpanel"
      aria-labelledby="notifications-tab-channels"
    >
      <NotificationChannelsTab @feedback="showFeedback" />
    </div>
  </div>
</template>

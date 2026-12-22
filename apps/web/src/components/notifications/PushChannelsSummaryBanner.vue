<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useNotificationChannelsStore } from '@/stores/notificationChannels';
import {
  filterEnabledExternalChannels,
  filterExternalChannels,
  formatChannelDisplayName,
} from '@/utils/notificationChannels';

const props = withDefaults(
  defineProps<{
    variant?: 'card' | 'inline';
    showTriggerHint?: boolean;
    actionLabel?: string;
  }>(),
  {
    variant: 'card',
    showTriggerHint: false,
    actionLabel: undefined,
  },
);

const notificationChannelsStore = useNotificationChannelsStore();

onMounted(() => {
  void notificationChannelsStore.ensureLoaded();
});

const loading = computed(
  () => notificationChannelsStore.loading && !notificationChannelsStore.loaded,
);
const error = computed(() => notificationChannelsStore.error);
const externalChannels = computed(() => filterExternalChannels(notificationChannelsStore.channels));
const enabledExternalChannels = computed(() =>
  filterEnabledExternalChannels(notificationChannelsStore.channels),
);
const hasEnabledExternal = computed(() => enabledExternalChannels.value.length > 0);

const isPrimaryPrompt = computed(() => !loading.value && !error.value && !hasEnabledExternal.value);

const resolvedActionLabel = computed(() => {
  if (props.actionLabel) return props.actionLabel;
  if (loading.value || error.value || hasEnabledExternal.value) {
    return '管理推送渠道';
  }
  return '配置推送渠道（飞书/钉钉/企微/邮件）';
});

const containerClass = computed(() => {
  if (props.variant === 'inline') {
    return 'rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-3 text-xs';
  }
  return 'ph-card rounded-xl px-4 py-3 text-xs';
});
</script>

<template>
  <div :class="containerClass">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="min-w-0 flex-1 space-y-1.5">
        <div v-if="loading" class="flex items-center gap-2 text-[var(--ph-text-muted)]">
          <span
            class="h-2 w-2 animate-pulse rounded-full bg-[var(--ph-border-strong)]"
            aria-hidden="true"
          />
          <span>正在加载外部推送渠道状态…</span>
        </div>

        <div v-else-if="error" class="flex flex-wrap items-center gap-2 text-[var(--ph-warning)]">
          <span>{{ error }}</span>
        </div>

        <div v-else-if="hasEnabledExternal" class="flex flex-wrap items-center gap-2">
          <span class="inline-flex items-center gap-1.5 font-medium text-[var(--ph-text)]">
            <span class="h-2 w-2 rounded-full bg-[var(--ph-success)]" aria-hidden="true" />
            <span>外部推送已启用（{{ enabledExternalChannels.length }}）</span>
          </span>

          <div class="flex flex-wrap items-center gap-1.5">
            <span
              v-for="ch in enabledExternalChannels"
              :key="ch.channel_config_id"
              class="inline-flex items-center gap-1 rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-0.5 text-[11px] text-[var(--ph-text-secondary)]"
            >
              <span>{{ formatChannelDisplayName(ch) }}</span>
              <span
                v-if="!ch.verified"
                class="rounded bg-[var(--ph-warning-soft)] px-1 text-[10px] font-medium text-[var(--ph-warning)]"
              >
                待测试
              </span>
            </span>
          </div>
        </div>

        <div v-else class="flex flex-wrap items-center gap-1.5 text-[var(--ph-text-secondary)]">
          <span class="h-2 w-2 shrink-0 rounded-full bg-[var(--ph-warning)]" aria-hidden="true" />
          <span v-if="externalChannels.length > 0">
            已配置
            {{ externalChannels.length }} 个外部推送渠道但当前均已停用，雷达提醒仅保留在站内消息。
          </span>
          <span v-else> 尚未绑定外部推送渠道，雷达命中与每日简报目前仅保留在站内消息。 </span>
        </div>

        <p v-if="showTriggerHint" class="text-[11px] leading-relaxed text-[var(--ph-text-muted)]">
          触发方式：每 5 分钟新事件自动匹配推送 +
          每日定时简报，将自动发送至站内消息及已启用的外部渠道。
        </p>
      </div>

      <RouterLink
        to="/notifications?tab=channels"
        :class="[
          'inline-flex shrink-0 items-center gap-1 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors',
          isPrimaryPrompt
            ? 'border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] text-[var(--ph-accent)] hover:border-[var(--ph-accent)]'
            : 'border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
        ]"
      >
        <span>{{ resolvedActionLabel }}</span>
        <span aria-hidden="true">→</span>
      </RouterLink>
    </div>
  </div>
</template>

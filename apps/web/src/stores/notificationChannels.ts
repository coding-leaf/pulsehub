import { defineStore } from 'pinia';
import { ref, watch } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchNotificationChannels } from '@/services/notifications';
import { useAuthStore } from '@/stores/auth';
import type { NotificationChannelItem } from '@/types/notifications';

export const useNotificationChannelsStore = defineStore('notificationChannels', () => {
  const authStore = useAuthStore();

  const channels = ref<NotificationChannelItem[]>([]);
  const loaded = ref<boolean>(false);
  const loading = ref<boolean>(false);
  const error = ref<string | null>(null);
  let inflight: Promise<NotificationChannelItem[]> | null = null;
  let version = 0;

  function reset(): void {
    version += 1;
    channels.value = [];
    loaded.value = false;
    loading.value = false;
    error.value = null;
    inflight = null;
  }

  async function refresh(): Promise<NotificationChannelItem[]> {
    if (!authStore.isAuthenticated) {
      reset();
      return [];
    }

    const reqVersion = ++version;
    loading.value = true;
    error.value = null;

    const promise = fetchNotificationChannels()
      .then((list) => {
        if (reqVersion === version) {
          channels.value = list;
          loaded.value = true;
        }
        return list;
      })
      .catch((err) => {
        if (reqVersion === version) {
          error.value = formatApiErrorMessage(err, '推送渠道状态加载失败');
        }
        return channels.value;
      })
      .finally(() => {
        if (reqVersion === version) {
          loading.value = false;
          inflight = null;
        }
      });

    inflight = promise;
    return promise;
  }

  async function ensureLoaded(): Promise<NotificationChannelItem[]> {
    if (!authStore.isAuthenticated) {
      reset();
      return [];
    }
    if (loaded.value) {
      return channels.value;
    }
    if (inflight) {
      return inflight;
    }
    return refresh();
  }

  function upsertChannel(item: NotificationChannelItem): void {
    const idx = channels.value.findIndex(
      (existing) => existing.channel_config_id === item.channel_config_id,
    );
    if (idx >= 0) {
      channels.value = channels.value.map((existing) =>
        existing.channel_config_id === item.channel_config_id ? item : existing,
      );
    } else {
      channels.value = [...channels.value, item];
    }
    loaded.value = true;
  }

  function removeChannel(channelConfigId: string): void {
    channels.value = channels.value.filter(
      (existing) => existing.channel_config_id !== channelConfigId,
    );
  }

  function markVerified(channelConfigId: string): void {
    channels.value = channels.value.map((existing) =>
      existing.channel_config_id === channelConfigId ? { ...existing, verified: true } : existing,
    );
  }

  watch(
    () => authStore.isAuthenticated,
    (authed) => {
      if (!authed) {
        reset();
      }
    },
  );

  return {
    channels,
    loaded,
    loading,
    error,
    ensureLoaded,
    refresh,
    upsertChannel,
    removeChannel,
    markVerified,
    reset,
  };
});

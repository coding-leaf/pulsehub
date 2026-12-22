import { defineStore } from 'pinia';
import { ref } from 'vue';
import { fetchChannels } from '@/services/events';
import type { ChannelItem } from '@/types/events';
import { DEFAULT_CHANNEL_NAMES, resolveChannelLabel } from '@/utils/format';

export const FALLBACK_CHANNELS: Array<{ channel_key: string; display_name: string }> =
  Object.entries(DEFAULT_CHANNEL_NAMES).map(([channel_key, display_name]) => ({
    channel_key,
    display_name,
  }));

export const useChannelsStore = defineStore('channels', () => {
  const channels = ref<ChannelItem[]>([]);
  const loaded = ref<boolean>(false);
  const loading = ref<boolean>(false);
  let inflight: Promise<ChannelItem[]> | null = null;

  async function ensureLoaded(force = false): Promise<ChannelItem[]> {
    if (loaded.value && !force) {
      return channels.value;
    }
    if (inflight && !force) {
      return inflight;
    }

    loading.value = true;
    const promise = fetchChannels()
      .then((list) => {
        channels.value = list;
        loaded.value = true;
        return list;
      })
      .catch(() => channels.value)
      .finally(() => {
        loading.value = false;
        if (inflight === promise) {
          inflight = null;
        }
      });

    inflight = promise;
    return promise;
  }

  function resolveLabel(channelKey: string): string {
    return resolveChannelLabel(channelKey, channels.value);
  }

  function syncFromAdmin(list: ChannelItem[]): void {
    channels.value = list
      .filter((ch) => ch.enabled)
      .slice()
      .sort((a, b) => a.sort_order - b.sort_order);
    loaded.value = true;
  }

  function invalidate(): void {
    loaded.value = false;
  }

  return {
    channels,
    loaded,
    loading,
    ensureLoaded,
    resolveLabel,
    syncFromAdmin,
    invalidate,
  };
});

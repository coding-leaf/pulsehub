import { defineStore } from 'pinia';
import { computed, ref, watch } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchRadars, trackRadarFromEvent } from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import type { RadarItem, RadarTrackFromEventPayload } from '@/types/radars';

export const useRadarsStore = defineStore('radars', () => {
  const authStore = useAuthStore();

  const radars = ref<RadarItem[]>([]);
  const eventRadarAliases = ref<Record<string, string>>({});
  const loaded = ref<boolean>(false);
  const loading = ref<boolean>(false);
  const error = ref<string | null>(null);
  let inflight: Promise<RadarItem[]> | null = null;
  let version = 0;

  const trackedRadarByCluster = computed<Record<string, string>>(() => {
    const map: Record<string, string> = { ...eventRadarAliases.value };
    for (const r of radars.value) {
      if (r.origin_cluster_id) {
        map[r.origin_cluster_id] = r.radar_id;
      }
    }
    return map;
  });

  function resolveTrackedRadarId(eventId: string, clusterId?: string | null): string | null {
    const map = trackedRadarByCluster.value;
    if (map[eventId]) return map[eventId];
    if (clusterId && map[clusterId]) return map[clusterId];
    return null;
  }

  function reset(): void {
    version += 1;
    radars.value = [];
    eventRadarAliases.value = {};
    loaded.value = false;
    loading.value = false;
    error.value = null;
    inflight = null;
  }

  async function refresh(options: { throwOnError?: boolean } = {}): Promise<RadarItem[]> {
    if (!authStore.isAuthenticated) {
      reset();
      return [];
    }

    const reqVersion = ++version;
    loading.value = true;
    error.value = null;

    const promise = fetchRadars()
      .then((list) => {
        if (reqVersion === version) {
          radars.value = list;
          loaded.value = true;
        }
        return list;
      })
      .catch((err) => {
        if (reqVersion === version) {
          error.value = formatApiErrorMessage(err, '加载雷达列表失败，请稍后重试');
        }
        if (options.throwOnError) {
          throw err;
        }
        return radars.value;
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

  async function ensureLoaded(force = false): Promise<RadarItem[]> {
    if (!authStore.isAuthenticated) {
      reset();
      return [];
    }
    if (loaded.value && !force) {
      return radars.value;
    }
    if (inflight && !force) {
      return inflight;
    }
    return refresh();
  }

  function upsertRadar(item: RadarItem): void {
    const idx = radars.value.findIndex((existing) => existing.radar_id === item.radar_id);
    if (idx >= 0) {
      radars.value = radars.value.map((existing) =>
        existing.radar_id === item.radar_id ? item : existing,
      );
    } else {
      radars.value = [item, ...radars.value];
    }
    if (item.origin_cluster_id) {
      eventRadarAliases.value = {
        ...eventRadarAliases.value,
        [item.origin_cluster_id]: item.radar_id,
      };
    }
  }

  function removeRadar(radarId: string): void {
    radars.value = radars.value.filter((existing) => existing.radar_id !== radarId);
    const nextAliases: Record<string, string> = {};
    for (const [key, value] of Object.entries(eventRadarAliases.value)) {
      if (value !== radarId) {
        nextAliases[key] = value;
      }
    }
    eventRadarAliases.value = nextAliases;
  }

  async function trackFromEvent(
    eventId: string,
    clusterId?: string | null,
  ): Promise<RadarTrackFromEventPayload> {
    const payload = await trackRadarFromEvent(eventId);
    upsertRadar(payload.radar);
    const nextAliases: Record<string, string> = {
      ...eventRadarAliases.value,
      [eventId]: payload.radar.radar_id,
    };
    if (clusterId) {
      nextAliases[clusterId] = payload.radar.radar_id;
    }
    eventRadarAliases.value = nextAliases;
    void authStore.refreshMe().catch(() => {});
    return payload;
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
    radars,
    loaded,
    loading,
    error,
    trackedRadarByCluster,
    resolveTrackedRadarId,
    ensureLoaded,
    refresh,
    upsertRadar,
    removeRadar,
    trackFromEvent,
    reset,
  };
});

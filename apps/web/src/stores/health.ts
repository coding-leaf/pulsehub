import { defineStore } from 'pinia';
import { ref } from 'vue';
import { fetchHealth, type HealthPayload } from '@/services/api';

export type ProbeState = 'idle' | 'checking' | 'online' | 'offline';

export const useHealthStore = defineStore('health', () => {
  const state = ref<ProbeState>('idle');
  const payload = ref<HealthPayload | null>(null);
  const errorMessage = ref<string | null>(null);

  async function probe(): Promise<void> {
    state.value = 'checking';
    errorMessage.value = null;
    try {
      payload.value = await fetchHealth();
      state.value = 'online';
    } catch (err) {
      payload.value = null;
      state.value = 'offline';
      errorMessage.value = err instanceof Error ? err.message : 'unavailable';
    }
  }

  return {
    state,
    payload,
    errorMessage,
    probe,
  };
});

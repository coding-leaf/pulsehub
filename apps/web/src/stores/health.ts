import { defineStore } from 'pinia';
import { ref } from 'vue';
import { fetchHealth, type HealthPayload } from '@/services/health';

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
    } catch {
      payload.value = null;
      state.value = 'offline';
      errorMessage.value = '服务暂时离线';
    }
  }

  return {
    state,
    payload,
    errorMessage,
    probe,
  };
});

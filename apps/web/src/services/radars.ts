import { requestApi, requestVoid } from '@/services/api';
import type { RadarItem, RadarPatchRequest, RadarUpsertRequest } from '@/types/radars';

export async function fetchRadars(): Promise<RadarItem[]> {
  return requestApi<RadarItem[]>('/api/v1/radars');
}

export async function createRadar(payload: RadarUpsertRequest): Promise<RadarItem> {
  return requestApi<RadarItem>('/api/v1/radars', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateRadar(radarId: string, payload: RadarPatchRequest): Promise<RadarItem> {
  return requestApi<RadarItem>(`/api/v1/radars/${encodeURIComponent(radarId)}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export async function deleteRadar(radarId: string): Promise<void> {
  return requestVoid(`/api/v1/radars/${encodeURIComponent(radarId)}`, {
    method: 'DELETE',
  });
}

import { requestApi, requestVoid } from '@/services/api';
import type {
  RadarDigestArchivePayload,
  RadarDigestDeliverPayload,
  RadarDigestPayload,
  RadarItem,
  RadarPatchRequest,
  RadarPreviewPayload,
  RadarPreviewRequest,
  RadarTemplateListPayload,
  RadarTrackFromEventPayload,
  RadarUpsertRequest,
  RadarWorkspacePayload,
} from '@/types/radars';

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

export async function trackRadarFromEvent(eventId: string): Promise<RadarTrackFromEventPayload> {
  return requestApi<RadarTrackFromEventPayload>(
    `/api/v1/radars/from-event/${encodeURIComponent(eventId)}`,
    {
      method: 'POST',
    },
  );
}

export async function fetchRadarWorkspace(
  radarId: string,
  limit?: number,
): Promise<RadarWorkspacePayload> {
  const qs = typeof limit === 'number' && limit > 0 ? `?limit=${limit}` : '';
  return requestApi<RadarWorkspacePayload>(
    `/api/v1/radars/${encodeURIComponent(radarId)}/workspace${qs}`,
  );
}

export async function markRadarViewed(radarId: string): Promise<void> {
  return requestVoid(`/api/v1/radars/${encodeURIComponent(radarId)}/mark-viewed`, {
    method: 'POST',
  });
}

export async function generateRadarDigest(
  radarId: string,
  force = false,
): Promise<RadarDigestPayload> {
  return requestApi<RadarDigestPayload>(`/api/v1/radars/${encodeURIComponent(radarId)}/digest`, {
    method: 'POST',
    body: JSON.stringify({ force }),
  });
}

export async function fetchRadarDigests(
  radarId: string,
  limit = 20,
): Promise<RadarDigestArchivePayload> {
  const params = new URLSearchParams({ limit: String(limit) });
  return requestApi<RadarDigestArchivePayload>(
    `/api/v1/radars/${encodeURIComponent(radarId)}/digests?${params.toString()}`,
  );
}

export async function deliverRadarDigest(radarId: string): Promise<RadarDigestDeliverPayload> {
  return requestApi<RadarDigestDeliverPayload>(
    `/api/v1/radars/${encodeURIComponent(radarId)}/digest/deliver`,
    {
      method: 'POST',
    },
  );
}

export async function fetchRadarTemplates(): Promise<RadarTemplateListPayload> {
  return requestApi<RadarTemplateListPayload>('/api/v1/radars/templates');
}

export async function previewRadarRule(payload: RadarPreviewRequest): Promise<RadarPreviewPayload> {
  return requestApi<RadarPreviewPayload>('/api/v1/radars/preview', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

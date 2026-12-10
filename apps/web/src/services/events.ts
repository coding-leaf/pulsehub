import { ApiError, getAccessToken, requestApi } from '@/services/api';
import type {
  ChannelItem,
  EventDetail,
  EventListQuery,
  EventPagePayload,
  SummaryRequestPayload,
} from '@/types/events';

export async function fetchChannels(): Promise<ChannelItem[]> {
  const channels = await requestApi<ChannelItem[]>('/api/v1/channels');
  return channels
    .filter((ch) => ch.enabled)
    .slice()
    .sort((a, b) => a.sort_order - b.sort_order);
}

export async function fetchEvents(query: EventListQuery = {}): Promise<EventPagePayload> {
  const params = new URLSearchParams();
  if (query.channel_key) params.set('channel_key', query.channel_key);
  if (query.q?.trim()) params.set('q', query.q.trim());
  if (query.sort) params.set('sort', query.sort);
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));

  const qs = params.toString();
  const url = qs ? `/api/v1/events?${qs}` : '/api/v1/events';
  return requestApi<EventPagePayload>(url);
}

export async function fetchEventDetail(eventId: string): Promise<EventDetail> {
  return requestApi<EventDetail>(`/api/v1/events/${encodeURIComponent(eventId)}`);
}

export async function requestEventSummary(clusterId: string): Promise<SummaryRequestPayload> {
  return requestApi<SummaryRequestPayload>(
    `/api/v1/events/${encodeURIComponent(clusterId)}/summarize`,
    { method: 'POST' },
  );
}

export async function downloadEventMarkdown(eventId: string, filename?: string): Promise<void> {
  const headers: Record<string, string> = { Accept: 'text/markdown' };
  const token = getAccessToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  const response = await fetch(`/api/v1/events/${encodeURIComponent(eventId)}/export.md`, {
    headers,
  });
  if (!response.ok) {
    const contentType = response.headers.get('content-type') ?? '';
    let envelope: { code?: number; message?: string } | null = null;
    if (contentType.includes('application/json')) {
      try {
        envelope = (await response.json()) as { code?: number; message?: string };
      } catch {
        envelope = null;
      }
    }
    throw new ApiError(
      envelope?.message || `HTTP ${response.status}`,
      response.status,
      envelope?.code,
    );
  }

  const markdown = await response.text();
  const blob = new Blob([markdown], { type: 'text/markdown;charset=utf-8' });
  const objectUrl = URL.createObjectURL(blob);

  const safeBase = (filename || `pulsehub-${eventId}`)
    .replace(/[\\/:*?"<>|]/g, '-')
    .trim();
  const resolvedName = safeBase.endsWith('.md') ? safeBase : `${safeBase}.md`;

  try {
    const anchor = document.createElement('a');
    anchor.href = objectUrl;
    anchor.download = resolvedName;
    document.body.appendChild(anchor);
    anchor.click();
    document.body.removeChild(anchor);
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
}

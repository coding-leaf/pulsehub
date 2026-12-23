import { requestApi, requestText } from '@/services/api';
import type {
  ChannelItem,
  EventDetail,
  EventListQuery,
  EventPagePayload,
  RelatedEventsPayload,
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
  if (query.search_mode) params.set('search_mode', query.search_mode);
  if (query.time_range && query.time_range !== 'all') params.set('time_range', query.time_range);
  if (query.region && query.region !== 'all') params.set('region', query.region);
  if (query.source?.trim()) params.set('source', query.source.trim());
  if (query.summary_status && query.summary_status !== 'all') {
    params.set('summary_status', query.summary_status);
  }
  if (query.sort) params.set('sort', query.sort);
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));

  const qs = params.toString();
  const url = qs ? `/api/v1/events?${qs}` : '/api/v1/events';
  return requestApi<EventPagePayload>(url);
}

export async function fetchRelatedEvents(eventId: string, limit = 6): Promise<RelatedEventsPayload> {
  const params = new URLSearchParams({ limit: String(limit) });
  return requestApi<RelatedEventsPayload>(
    `/api/v1/events/${encodeURIComponent(eventId)}/related?${params.toString()}`,
  );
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
  const markdown = await requestText(
    `/api/v1/events/${encodeURIComponent(eventId)}/export.md`,
    'text/markdown',
  );
  const blob = new Blob([markdown], { type: 'text/markdown;charset=utf-8' });
  const objectUrl = URL.createObjectURL(blob);

  const safeBase = (filename || `pulsehub-${eventId}`).replace(/[\\/:*?"<>|]/g, '-').trim();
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

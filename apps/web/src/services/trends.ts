import { requestApi } from '@/services/api';
import type { EventTrend, TrendOverview } from '@/types/events';

export async function fetchTrendOverview(channelKey?: string, days = 7): Promise<TrendOverview> {
  const params = new URLSearchParams();
  if (channelKey && channelKey !== 'all') {
    params.set('channel_key', channelKey);
  }
  if (days > 0) {
    params.set('days', String(days));
  }
  const qs = params.toString();
  const url = qs ? `/api/v1/trends/overview?${qs}` : '/api/v1/trends/overview';
  return requestApi<TrendOverview>(url);
}

export async function fetchEventTrend(eventId: string, days = 7): Promise<EventTrend> {
  const params = new URLSearchParams();
  if (days > 0) {
    params.set('days', String(days));
  }
  const qs = params.toString();
  const base = `/api/v1/events/${encodeURIComponent(eventId)}/trend`;
  return requestApi<EventTrend>(qs ? `${base}?${qs}` : base);
}

import type { EventListItem } from '@/types/events';

export type SourceHealthStatus = 'healthy' | 'degraded' | 'cooldown';

export interface SourceDirectoryItem {
  source_id: string;
  name: string;
  channel_key: string;
  region: 'domestic' | 'overseas' | string;
  connector_type: string;
  status: SourceHealthStatus;
  last_fetched_at: string | null;
  recent_event_count_7d: number;
  run_count_7d?: number;
  fetch_success_rate_7d?: number | null;
  effective_cluster_rate_7d?: number | null;
  inserted_articles_7d?: number;
}

export interface SourceDirectoryQuery {
  channel?: string;
  region?: '' | 'domestic' | 'overseas';
}

export interface SourceDirectoryPayload {
  items: SourceDirectoryItem[];
  total: number;
}

export interface TopicChannelCount {
  channel_key: string;
  count: number;
}

export interface TopicDailyTrendPoint {
  date: string;
  count: number;
  avg_heat: number;
}

export interface TopicHubPayload {
  topic: string;
  blocked: boolean;
  total_events: number;
  channels: TopicChannelCount[];
  daily_trend: TopicDailyTrendPoint[];
  items: EventListItem[];
}

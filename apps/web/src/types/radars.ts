import type { CitationItem } from '@/types/events';

export interface RadarUpsertRequest {
  name: string;
  semantic_query?: string | null;
  keywords?: string[];
  entities?: string[];
  channel_keys?: string[];
  min_match_score?: number;
  enabled?: boolean;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
}

export type RadarCreateRequest = RadarUpsertRequest;

export interface RadarPatchRequest {
  name?: string;
  semantic_query?: string;
  keywords?: string[];
  entities?: string[];
  channel_keys?: string[];
  min_match_score?: number;
  enabled?: boolean;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
}

export interface RadarItem {
  radar_id: string;
  name: string;
  semantic_query: string;
  keywords: string[];
  entities: string[];
  channel_keys: string[];
  min_match_score: number;
  enabled: boolean;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
  last_scheduled_digest_day?: string | null;
  origin_cluster_id?: string | null;
  last_viewed_at?: string | null;
  last_matched_at?: string | null;
  unread_count?: number;
  total_matched_count?: number;
  latest_digest_summary?: string | null;
  latest_digest_at?: string | null;
  created_at: string;
  updated_at: string;
}

export interface RadarDigestKeyChange {
  fact: string;
  event_id?: string | null;
  cite_id?: string | null;
}

export interface RadarDigestPayload {
  digest_id: string;
  summary: string;
  key_changes: RadarDigestKeyChange[];
  citations: CitationItem[];
  covered_event_count: number;
  source_event_ids: string[];
  cached?: boolean;
  generated_at: string;
}

export interface RadarDigestDeliverPayload {
  delivered_channels: number;
  skipped_channels: number;
  digest: RadarDigestPayload;
}

export interface RadarTrackFromEventPayload {
  radar: RadarItem;
  already_tracked: boolean;
}

export interface RadarActivityPoint {
  date: string;
  count: number;
}

export interface RadarFeedItem {
  delivery_id: string;
  event_id: string;
  title: string;
  summary_lead?: string | null;
  cover_image_url?: string | null;
  channel_key: string;
  source_names?: string[];
  article_count?: number;
  distinct_sources?: number;
  heat_score?: number;
  match_score: number;
  matched_terms: string[];
  is_new: boolean;
  matched_at: string;
  published_at?: string | null;
}

export interface RadarOriginEvent {
  event_id: string;
  title: string;
  channel_key: string;
}

export interface RadarWorkspacePayload {
  radar: RadarItem;
  origin_event?: RadarOriginEvent | null;
  latest_digest?: RadarDigestPayload | null;
  unread_count: number;
  total_matched_count: number;
  activity_7d: RadarActivityPoint[];
  items: RadarFeedItem[];
}

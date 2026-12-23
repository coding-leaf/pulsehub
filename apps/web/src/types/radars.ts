import type { CitationItem } from '@/types/events';
import type { ReportLengthTier, ReportTemplateType, ReportWritingStyle } from '@/types/reports';

export type RadarSyncStatus = 'synced' | 'lexical_only' | 'pending';

export type RadarReportScheduleFrequency = 'weekly_monday' | 'daily';

export interface RadarUpsertRequest {
  name: string;
  semantic_query?: string | null;
  keywords?: string[];
  entities?: string[];
  exclude_keywords?: string[];
  channel_keys?: string[];
  include_sources?: string[];
  exclude_sources?: string[];
  notification_channel_ids?: string[];
  min_match_score?: number;
  enabled?: boolean;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
  report_schedule_enabled?: boolean;
  report_schedule_frequency?: RadarReportScheduleFrequency;
  report_schedule_time?: string;
  report_schedule_template_type?: ReportTemplateType;
  report_schedule_custom_template_id?: string | null;
  report_schedule_writing_style?: ReportWritingStyle | null;
  report_schedule_length_tier?: ReportLengthTier | null;
  report_schedule_custom_style_note?: string | null;
  report_schedule_notify_external?: boolean;
}

export interface RadarPatchRequest {
  name?: string;
  semantic_query?: string;
  keywords?: string[];
  entities?: string[];
  exclude_keywords?: string[];
  channel_keys?: string[];
  include_sources?: string[];
  exclude_sources?: string[];
  notification_channel_ids?: string[];
  min_match_score?: number;
  enabled?: boolean;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
  report_schedule_enabled?: boolean;
  report_schedule_frequency?: RadarReportScheduleFrequency;
  report_schedule_time?: string;
  report_schedule_template_type?: ReportTemplateType;
  report_schedule_custom_template_id?: string | null;
  report_schedule_writing_style?: ReportWritingStyle | null;
  report_schedule_length_tier?: ReportLengthTier | null;
  report_schedule_custom_style_note?: string | null;
  report_schedule_notify_external?: boolean;
}

export interface RadarItem {
  radar_id: string;
  name: string;
  semantic_query: string;
  keywords: string[];
  entities: string[];
  exclude_keywords?: string[];
  channel_keys: string[];
  include_sources?: string[];
  exclude_sources?: string[];
  notification_channel_ids?: string[];
  min_match_score: number;
  enabled: boolean;
  sync_status?: RadarSyncStatus;
  last_synced_at?: string | null;
  digest_schedule_enabled?: boolean;
  digest_schedule_time?: string;
  last_scheduled_digest_day?: string | null;
  report_schedule_enabled?: boolean;
  report_schedule_frequency?: RadarReportScheduleFrequency;
  report_schedule_time?: string;
  report_schedule_template_type?: ReportTemplateType;
  report_schedule_custom_template_id?: string | null;
  report_schedule_writing_style?: ReportWritingStyle | null;
  report_schedule_length_tier?: ReportLengthTier | null;
  report_schedule_custom_style_note?: string | null;
  report_schedule_notify_external?: boolean;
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

export type RadarAlertType = 'new_match' | 'evolution_update' | 'heat_spike';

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
  alert_type?: RadarAlertType;
  alert_reason?: string | null;
  is_new: boolean;
  matched_at: string;
  published_at?: string | null;
}

export interface RadarDigestArchiveItem {
  digest_id: string;
  radar_id: string;
  summary: string;
  key_changes: RadarDigestKeyChange[];
  citations: CitationItem[];
  covered_event_count: number;
  source_event_ids: string[];
  model?: string | null;
  created_at: string;
}

export interface RadarDigestArchivePayload {
  items: RadarDigestArchiveItem[];
  total: number;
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

export interface RadarTemplate {
  template_id: string;
  name: string;
  description: string;
  category: string;
  semantic_query: string;
  keywords: string[];
  entities: string[];
  channel_keys: string[];
  min_match_score: number;
  digest_schedule_enabled: boolean;
  digest_schedule_time: string;
}

export interface RadarTemplateListPayload {
  items: RadarTemplate[];
}

export interface RadarPreviewRequest {
  name?: string;
  semantic_query?: string;
  keywords?: string[];
  entities?: string[];
  exclude_keywords?: string[];
  channel_keys?: string[];
  include_sources?: string[];
  exclude_sources?: string[];
  min_match_score?: number;
  hours?: number;
  limit?: number;
}

export interface RadarIgnoredTerm {
  term: string;
  reason: string;
  message: string;
}

export interface RadarPreviewMatch {
  event_id: string;
  cluster_id: string;
  title: string;
  summary_lead?: string | null;
  channel_key: string;
  heat_score: number;
  updated_at: string;
  match_score: number;
  lexical_score: number;
  semantic_score: number | null;
  matched_terms: string[];
  match_reason: string;
}

export interface RadarPreviewPayload {
  evaluated_event_count: number;
  matched_count: number;
  effective_terms: string[];
  ignored_terms: RadarIgnoredTerm[];
  warnings: string[];
  matches: RadarPreviewMatch[];
}

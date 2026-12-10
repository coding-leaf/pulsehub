export type SummaryStatus = 'pending' | 'generating' | 'ready' | 'failed';

export type TimelineNodeType = '首发' | '权威发布' | '跟进' | '补充细节';

export type EventSortOrder = 'heat' | 'latest';

export interface ChannelItem {
  channel_key: string;
  display_name: string;
  description: string;
  sort_order: number;
  enabled: boolean;
}

export interface EventListItem {
  event_id: string;
  cluster_id: string;
  channel_key: string;
  title: string;
  summary_lead: string | null;
  summary_status: SummaryStatus;
  cover_image_url?: string | null;
  article_count: number;
  distinct_sources: number;
  source_names: string[];
  heat_score: number;
  published_at?: string | null;
  updated_at: string;
}

export interface EventPagePayload {
  page: number;
  page_size: number;
  total: number;
  items: EventListItem[];
}

export interface EventListQuery {
  channel_key?: string;
  q?: string;
  sort?: EventSortOrder;
  page?: number;
  page_size?: number;
}

export interface KeyMetricItem {
  label: string;
  value: string;
  context?: string | null;
  cite_id: string;
}

export interface SourceMosaicItem {
  source_id: string;
  source_name: string;
  angle: string;
  cite_id: string;
}

export interface TimelineNodeItem {
  ts: string;
  node_type: TimelineNodeType;
  fact: string;
  cite_id: string;
}

export interface CitationItem {
  cite_id: string;
  article_id: string;
  url: string;
  source_name: string;
  title: string;
  verbatim_quote: string;
  event_id?: string | null;
}

export interface EventDetail {
  event_id: string;
  cluster_id: string;
  channel_key: string;
  title: string;
  summary_lead: string | null;
  summary_status: SummaryStatus;
  cover_image_url?: string | null;
  article_count: number;
  distinct_sources: number;
  source_names: string[];
  heat_score: number;
  key_metrics: KeyMetricItem[];
  source_mosaic: SourceMosaicItem[];
  timeline: TimelineNodeItem[];
  citations: CitationItem[];
  published_at?: string | null;
  updated_at: string;
}

export interface SummaryRequestPayload {
  cluster_id: string;
  summary_status: SummaryStatus;
  accepted: boolean;
}

export interface TrendSeriesPoint {
  bucket: string;
  event_count: number;
  article_count: number;
  avg_heat: number;
  max_heat: number;
}

export interface HotKeywordItem {
  keyword: string;
  count: number;
  burst_ratio: number;
  channel_key?: string | null;
  sample_event_id?: string | null;
}

export interface TrendOverview {
  channel_key: string;
  days: number;
  series: TrendSeriesPoint[];
  hot_keywords: HotKeywordItem[];
  active_sources_count: number;
  total_passed_events: number;
  updated_at: string;
}

export interface EventTrendPoint {
  ts: string;
  heat_score: number;
  article_velocity: number;
  source_diversity: number;
}

export interface EventTrend {
  event_id: string;
  channel_key: string;
  points: EventTrendPoint[];
}

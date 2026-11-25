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
}

export interface EventDetail {
  event_id: string;
  cluster_id: string;
  channel_key: string;
  title: string;
  summary_lead: string | null;
  summary_status: SummaryStatus;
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

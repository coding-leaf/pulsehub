import type { SummaryStatus } from '@/types/events';

export interface SavedEventSummary {
  event_id: string;
  cluster_id: string;
  title: string;
  summary_lead: string | null;
  channel_key: string;
  heat_score: number;
  source_count: number;
  source_names: string[];
  cover_image_url?: string | null;
  updated_at: string;
  summary_status: SummaryStatus;
}

export interface SavedEventItem {
  saved_id: string;
  event_id: string;
  cluster_id: string;
  folder: string;
  tags: string[];
  note: string | null;
  pinned: boolean;
  created_at: string;
  updated_at: string;
  event: SavedEventSummary;
}

export interface LibraryFolderCount {
  name: string;
  count: number;
}

export interface LibraryListQuery {
  folder?: string;
  q?: string;
  tag?: string;
  pinned_only?: boolean;
  page?: number;
  page_size?: number;
}

export interface LibraryListPayload {
  items: SavedEventItem[];
  total: number;
  folders: LibraryFolderCount[];
  all_tags: string[];
}

export interface LibraryStatusPayload {
  saved_event_ids: string[];
}

export interface SaveLibraryItemRequest {
  event_id: string;
  folder?: string;
  tags?: string[];
  note?: string;
  pinned?: boolean;
}

export interface UpdateLibraryItemRequest {
  folder?: string;
  tags?: string[];
  note?: string;
  pinned?: boolean;
}

export interface LibraryExportRequest {
  saved_ids?: string[];
  folder?: string;
  title?: string;
}

export interface LibraryGroupItem {
  saved_id: string;
  event_id: string;
  cluster_id: string;
  title: string;
  summary_lead?: string | null;
  channel_key: string;
  folder: string;
  tags: string[];
  suggested_tags: string[];
  source_count: number;
  heat_score: number;
  updated_at: string;
}

export interface LibraryTopicGroup {
  group_id: string;
  suggested_label: string;
  shared_keywords: string[];
  avg_similarity: number;
  items: LibraryGroupItem[];
}

export interface LibraryGroupSummary {
  total_events: number;
  grouped_events: number;
  group_count: number;
  outlier_count: number;
}

export interface LibraryGroupsPayload {
  groups: LibraryTopicGroup[];
  outliers: LibraryGroupItem[];
  summary: LibraryGroupSummary;
}

export interface LibrarySuggestionsPayload {
  event_id: string;
  suggested_folder?: string | null;
  suggested_folder_reason?: string | null;
  suggested_tags: string[];
}

export type CohesionLevel = 'single' | 'high' | 'partial' | 'low';

export interface CohesionGroupSummary {
  group_id: string;
  suggested_label: string;
  shared_keywords: string[];
  event_ids: string[];
  avg_similarity: number;
}

export interface CohesionCheckPayload {
  cohesion_level: CohesionLevel;
  cohesion_score: number;
  groups: CohesionGroupSummary[];
  outlier_event_ids: string[];
  skipped_count: number;
  warning?: string | null;
}

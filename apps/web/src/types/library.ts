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

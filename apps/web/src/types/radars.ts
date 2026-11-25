export interface RadarUpsertRequest {
  name: string;
  semantic_query?: string | null;
  keywords?: string[];
  entities?: string[];
  channel_keys?: string[];
  min_match_score?: number;
  enabled?: boolean;
}

export interface RadarPatchRequest {
  name?: string;
  semantic_query?: string;
  keywords?: string[];
  entities?: string[];
  channel_keys?: string[];
  min_match_score?: number;
  enabled?: boolean;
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
  last_matched_at?: string | null;
  created_at: string;
  updated_at: string;
}

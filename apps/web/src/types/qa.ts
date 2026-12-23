import type { CitationItem } from '@/types/events';

export type QaScopeType = 'global' | 'channel' | 'event' | 'radar' | 'library';

export type QaSafetyStatus = 'passed' | 'refused';

export interface QaTurn {
  question: string;
  answer: string;
}

export interface QaAskRequest {
  question: string;
  scope_type: QaScopeType;
  scope_id?: string | null;
  history?: QaTurn[];
}

export interface QaKeyPoint {
  text: string;
  cite_id?: string | null;
}

export interface QaAskPayload {
  qa_id: string;
  scope_type: QaScopeType;
  scope_id?: string | null;
  question: string;
  answer: string;
  key_points: QaKeyPoint[];
  citations: CitationItem[];
  insufficient_evidence: boolean;
  safety_status: QaSafetyStatus;
  created_at: string;
}

export interface QaHistoryPayload {
  items: QaAskPayload[];
}

export interface QaHistoryQuery {
  scope_type: QaScopeType;
  scope_id?: string | null;
  limit?: number;
}

export interface EventCompareRequest {
  event_ids: string[];
  focus?: string;
}

export interface EventCompareDifference {
  dimension: string;
  summary: string;
  cite_ids: string[];
}

export interface EventCompareMatrixRow {
  event_id: string;
  title: string;
  channel_key: string;
  heat_score: number;
  core_takeaway: string;
}

export interface EventComparePayload {
  status: string;
  safety_status: string;
  title: string;
  executive_summary: string;
  common_threads: string[];
  key_differences: EventCompareDifference[];
  event_matrix: EventCompareMatrixRow[];
  citations: CitationItem[];
  model?: string | null;
}

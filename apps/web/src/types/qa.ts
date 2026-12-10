import type { CitationItem } from '@/types/events';

export type QaScopeType = 'global' | 'channel' | 'event' | 'radar';

export type QaSafetyStatus = 'passed' | 'refused';

export interface QaAskRequest {
  question: string;
  scope_type: QaScopeType;
  scope_id?: string | null;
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
